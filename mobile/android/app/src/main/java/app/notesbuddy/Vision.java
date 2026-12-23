package app.notesbuddy;

import static org.opencv.imgproc.Imgproc.*;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.Bitmap;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

final class Vision {

  static {
    if (!OpenCVLoader.initLocal()) throw new IllegalStateException("OpenCV");
  }

  private final Context context;
  private OrtSession session;
  private final OrtEnvironment runtime = OrtEnvironment.getEnvironment();

  Vision(Context c) {
    context = c;
  }

  // All large native buffers are scoped to one frame. Do not wait for Java GC.
  static class Pool implements AutoCloseable {

    final List<Mat> mats = new ArrayList<>();

    <T extends Mat> T keep(T m) {
      mats.add(m);
      return m;
    }

    Mat mat() {
      return keep(new Mat());
    }

    public void close() {
      for (Mat m : mats) m.release();
    }
  }

  static Point[] outline(Mat gray) {
    try (Pool p = new Pool()) {
      Mat edges = p.mat(),
        smooth = p.mat(),
        kernel = p.keep(getStructuringElement(MORPH_RECT, new Size(7, 7)));
      GaussianBlur(gray, smooth, new Size(5, 5), 0);
      double best = gray.total() * .145;
      Point[] result = null;
      for (int pass = 0; pass < 3; pass++) {
        if (pass == 0) Canny(smooth, edges, 28, 80);
        else threshold(smooth, edges, 0, 255, THRESH_OTSU | (pass == 1 ? THRESH_BINARY : THRESH_BINARY_INV));
        morphologyEx(edges, edges, MORPH_CLOSE, kernel);
        List<MatOfPoint> contours = new ArrayList<>();
        findContours(edges, contours, p.mat(), RETR_LIST, CHAIN_APPROX_SIMPLE);
        for (MatOfPoint c : contours) {
          p.keep(c);
          if (contourArea(c) < best) continue;
          MatOfPoint hull = p.keep(new MatOfPoint());
          MatOfInt idx = p.keep(new MatOfInt());
          convexHull(c, idx);
          Point[] all = c.toArray();
          hull.fromArray(
            Arrays.stream(idx.toArray())
              .mapToObj(i -> all[i])
              .toArray(Point[]::new)
          );
          MatOfPoint2f curve = p.keep(new MatOfPoint2f(hull.toArray())),
            poly = p.keep(new MatOfPoint2f());
          approxPolyDP(curve, poly, .026 * arcLength(curve, true), true);
          if (poly.total() != 4) continue;
          Point[] a = poly.toArray();
          if (
            Arrays.stream(a).anyMatch(
              q -> q.x < 3 || q.y < 3 || q.x > gray.cols() - 4 || q.y > gray.rows() - 4
            )
          ) continue;
          Arrays.sort(a, Comparator.comparingDouble(q -> q.y));
          if (a[0].x > a[1].x) Collections.swap(Arrays.asList(a), 0, 1);
          if (a[2].x < a[3].x) Collections.swap(Arrays.asList(a), 2, 3);
          double w = dist(a[0], a[1]),
            h = dist(a[1], a[2]);
          if (
            w / h < .44 ||
            w / h > 2.25 ||
            Math.abs(dist(a[2], a[3]) / w - 1) > .42 ||
            Math.abs(dist(a[3], a[0]) / h - 1) > .42
          ) continue;
          double area = contourArea(p.keep(new MatOfPoint(a)));
          if (area > best) {
            best = area;
            result = a;
          }
        }
      }
      return result;
    }
  }

  static double dist(Point a, Point b) {
    return Math.hypot(a.x - b.x, a.y - b.y);
  }

  static Mat warp(Mat src, Point[] a, Pool p) {
    int w = (int) Math.max(dist(a[0], a[1]), dist(a[2], a[3])),
      h = (int) Math.max(dist(a[1], a[2]), dist(a[3], a[0]));
    MatOfPoint2f dst = p.keep(
      new MatOfPoint2f(new Point(), new Point(w - 1, 0), new Point(w - 1, h - 1), new Point(0, h - 1))
    );
    Mat map = p.keep(getPerspectiveTransform(p.keep(new MatOfPoint2f(a)), dst)),
      out = p.mat();
    warpPerspective(src, out, map, new Size(w, h));
    return out;
  }

  static Mat turn(Mat src, int k, Pool p) {
    if (k % 4 == 0) return src;
    Mat out = p.mat();
    Core.rotate(
      src,
      out,
      k == 1 ? Core.ROTATE_90_COUNTERCLOCKWISE : k == 2 ? Core.ROTATE_180 : Core.ROTATE_90_CLOCKWISE
    );
    return out;
  }

  // Same four rotations, RGB normalization and abstention as margin/orientation.py.
  synchronized int orientation(Mat sheet, Pool p) throws Exception {
    if (session == null) {
      try (
        InputStream in = context.getAssets().open("orientation.onnx");
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions()
      ) {
        opts.setIntraOpNumThreads(2);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Store.copy(in, bytes, 10_000_000);
        session = runtime.createSession(bytes.toByteArray(), opts);
      }
    }
    int n = 224 * 224;
    Mat small = p.mat();
    resize(sheet, small, new Size(224, 224), 0, 0, INTER_AREA);
    float[] mean = { .485f, .456f, .406f },
      std = { .229f, .224f, .225f },
      input = new float[12 * n];
    byte[] pixel = new byte[3 * n];
    for (int k = 0; k < 4; k++) {
      turn(small, k, p).get(0, 0, pixel);
      for (int i = 0; i < n; i++) for (int c = 0; c < 3; c++) input[(k * 3 + c) * n + i] =
        ((pixel[3 * i + 2 - c] & 255) / 255f - mean[c]) / std[c];
    }
    try (
      OnnxTensor tensor = OnnxTensor.createTensor(
        runtime,
        FloatBuffer.wrap(input),
        new long[] { 4, 3, 224, 224 }
      );
      OrtSession.Result results = session.run(
        Collections.singletonMap(session.getInputNames().iterator().next(), tensor)
      )
    ) {
      float[][] scores = (float[][]) results.get(0).getValue();
      double[] sum = new double[4];
      int[] votes = new int[4];
      for (int i = 0; i < 4; i++) {
        int win = 0;
        for (int j = 0; j < 4; j++) {
          sum[(j + i) % 4] += scores[i][j];
          if (scores[i][j] > scores[i][win]) win = j;
        }
        votes[(win + i) % 4]++;
      }
      for (int i = 0; i < 4; i++) if (votes[i] >= 3 && sum[i] >= 2.8) return i;
    }
    Mat ink = p.mat(),
      gray = p.mat(),
      rows = p.mat(),
      cols = p.mat();
    cvtColor(small, gray, COLOR_BGR2GRAY);
    GaussianBlur(gray, ink, new Size(0, 0), 4);
    Core.subtract(ink, gray, ink);
    threshold(ink, ink, 28, 1, THRESH_BINARY);
    Core.reduce(ink, rows, 1, Core.REDUCE_AVG, CvType.CV_32F);
    Core.reduce(ink, cols, 0, Core.REDUCE_AVG, CvType.CV_32F);
    return deviation(cols, p) > Math.max(.025, 1.8 * deviation(rows, p)) ? 1 : 0;
  }

  static double deviation(Mat m, Pool p) {
    MatOfDouble dev = p.keep(new MatOfDouble());
    Core.meanStdDev(m, p.keep(new MatOfDouble()), dev);
    return dev.toArray()[0];
  }

  static int seam(Mat sheet, Pool p) {
    Mat small = p.mat(),
      gray = p.mat(),
      cols = p.mat();
    resize(sheet, small, new Size(480, 320));
    cvtColor(small, gray, COLOR_BGR2GRAY);
    Core.reduce(gray, cols, 0, Core.REDUCE_AVG, CvType.CV_32F);
    float[] light = new float[480];
    cols.get(0, 0, light);
    double best = 2;
    int center = 240;
    for (int i = 197; i <= 283; i++) {
      double score = (light[i - 12] + light[i + 12]) * .5 - light[i] - .28 * Math.abs(i - 240);
      if (score > best) {
        center = i;
        best = score;
      }
    }
    return Math.round((sheet.cols() * center) / 480f);
  }

  static Mat enhance(Mat sheet, Pool p) {
    Mat gray = p.mat(),
      base = p.mat(),
      mask = p.mat(),
      out = p.mat();
    cvtColor(sheet, gray, COLOR_BGR2GRAY);
    resize(gray, base, new Size(48, 64), 0, 0, INTER_AREA);
    GaussianBlur(base, base, new Size(9, 9), 2);
    if (Core.mean(base).val[0] < 115) return sheet;
    resize(base, mask, sheet.size());
    cvtColor(mask, mask, COLOR_GRAY2BGR);
    Core.addWeighted(sheet, 1.13, mask, -.65, 141, out);
    return out;
  }

  // A file name is immutable. Corrections and previews always write new files.
  List<String> prepare(File file, boolean full, int turns, int split, boolean correct) throws Exception {
    try (Pool p = new Pool()) {
      android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
      opts.inJustDecodeBounds = true;
      android.graphics.BitmapFactory.decodeFile(file.getPath(), opts);
      if (opts.outWidth < 96 || opts.outHeight < 96) throw new IOException("Нужна фотография листа");
      opts.inJustDecodeBounds = false;
      opts.inSampleSize = 1;
      while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 4000) opts.inSampleSize *= 2;
      Bitmap bitmap = android.graphics.BitmapFactory.decodeFile(file.getPath(), opts);
      if (bitmap == null) throw new IOException("Не удалось прочитать фото");
      Mat src = p.mat();
      org.opencv.android.Utils.bitmapToMat(bitmap, src);
      bitmap.recycle();
      cvtColor(src, src, COLOR_RGBA2BGR);
      ExifInterface exif = new ExifInterface(file);
      if (exif.isFlipped()) Core.flip(src, src, 1);
      src = turn(src, (4 - exif.getRotationDegrees() / 90) % 4, p);
      if (!full) {
        Mat gray = p.mat(),
          small = p.mat();
        double ratio = Math.min(1, 800.0 / Math.max(src.width(), src.height()));
        resize(src, small, new Size(), ratio, ratio, INTER_AREA);
        cvtColor(small, gray, COLOR_BGR2GRAY);
        Point[] corners = outline(gray);
        if (corners == null) throw new IOException("Не видны края бумаги");
        for (Point q : corners) {
          q.x /= ratio;
          q.y /= ratio;
        }
        src = warp(src, corners, p);
      }
      if (turns < 0) turns = (orientation(src, p) - 1 - turns) % 4;
      Mat sheet = turn(src, turns, p);
      int cut = split < 0
        ? (sheet.width() > sheet.height() * 1.09 ? seam(sheet, p) : 0)
        : (sheet.width() * split) / 100;
      List<String> pages = new ArrayList<>();
      for (int side = 0; side < (cut == 0 ? 1 : 2); side++) {
        try (Pool local = new Pool()) {
          Mat part = local.keep(
            sheet.colRange(side == 0 ? 0 : cut, side == 0 && cut > 0 ? cut : sheet.width())
          );
          if (correct) {
            Mat gray = local.mat(),
              lines = local.mat();
            cvtColor(part, gray, COLOR_BGR2GRAY);
            Canny(gray, gray, 45, 110);
            HoughLinesP(gray, lines, 1, Math.PI / 720, 44, part.width() * .19, 18);
            List<Double> angles = new ArrayList<>();
            for (int i = 0; i < lines.rows(); i++) {
              double[] v = lines.get(i, 0);
              double angle = Math.toDegrees(Math.atan2(v[3] - v[1], v[2] - v[0]));
              if (Math.abs(angle) < 12) angles.add(angle);
            }
            if (!angles.isEmpty()) {
              Collections.sort(angles);
              Mat out = local.mat();
              warpAffine(
                part,
                out,
                local.keep(
                  getRotationMatrix2D(
                    new Point(part.width() / 2., part.height() / 2.),
                    angles.get(angles.size() / 2),
                    1
                  )
                ),
                part.size(),
                INTER_LINEAR,
                Core.BORDER_REPLICATE
              );
              part = out;
            }
          }
          String name = UUID.randomUUID() + ".png";
          File saved = new File(file.getParentFile(), name);
          if (
            !Imgcodecs.imwrite(saved.getPath(), correct ? part : enhance(part, local))
          ) throw new IOException("Не удалось сохранить скан");
          try (FileOutputStream written = new FileOutputStream(saved, true)) {
            written.getFD().sync();
          }
          pages.add(name);
        }
      }
      return pages;
    }
  }
}
