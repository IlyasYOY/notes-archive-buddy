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

  static final int OUTLINE_SIZE = 800;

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

  // Estimate the usable camera range without letting a single lamp or black
  // pixel determine the edge and focus thresholds.
  static int range(Mat gray, Pool p) {
    Mat sample = p.mat();
    resize(gray, sample, new Size(80, 60), 0, 0, INTER_AREA);
    byte[] pixels = new byte[4800];
    sample.get(0, 0, pixels);
    int[] hist = new int[256];
    for (byte b : pixels) hist[b & 255]++;
    int lo = 0,
      hi = 255;
    for (int count = 0; count + hist[lo] < 96; lo++) count += hist[lo];
    for (int count = 0; count + hist[hi] < 96; hi--) count += hist[hi];
    return hi - lo;
  }

  static Point[] outline(Mat gray) {
    try (Pool p = new Pool()) {
      return outline(gray, range(gray, p));
    }
  }

  static Point[] outline(Mat gray, int range) {
    if (range < 9) return null;
    try (Pool p = new Pool()) {
      Mat smooth = p.mat(),
        mask = p.mat();
      GaussianBlur(gray, smooth, new Size(5, 5), 0);
      double level = threshold(smooth, mask, 0, 255, THRESH_OTSU);
      int step = Math.max(2, (int) Math.round(range * .10));
      Mat close = p.keep(getStructuringElement(MORPH_RECT, new Size(7, 7)));
      Mat open = p.keep(getStructuringElement(MORPH_ELLIPSE, new Size(17, 17)));
      Candidates found = new Candidates(gray);
      // Shadows across paper and bright objects touching the book move the
      // optimal threshold in opposite directions.
      for (int offset : new int[] { 0, step, -step }) {
        threshold(smooth, mask, level + offset, 255, THRESH_BINARY);
        morphologyEx(mask, mask, MORPH_CLOSE, close);
        morphologyEx(mask, mask, MORPH_OPEN, open);
        found.inspect(mask, true);
      }
      // Reject small fragments of a larger clipped surface. A verified
      // crease below is different: both sides of it may be the same paper.
      if (
        found.touches &&
        found.corners != null &&
        found.best < gray.total() * .45 &&
        range > 45 &&
        !paperBoundary(smooth, found.corners)
      ) {
        found.corners = null;
        found.best = gray.total() * .145;
        found.score = 0;
      }
      if (found.touches && found.best < gray.total() * .45) {
        // A complete page can end at the fold even when its neighbour
        // extends outside the photo. Only cut on a visible crease.
        Mat blurred = p.mat();
        GaussianBlur(gray, blurred, new Size(9, 9), 2);
        Point[] fold = foldAtMargin(blurred, range, p);
        if (fold != null) {
          threshold(smooth, mask, level, 255, THRESH_BINARY);
          morphologyEx(mask, mask, MORPH_CLOSE, close);
          morphologyEx(mask, mask, MORPH_OPEN, open);
          fillConvexPoly(mask, p.keep(new MatOfPoint(fold)), Scalar.all(0));
          found.inspect(mask, true);
        }
      }
      // Preserve the edge path for dark covers and light desks.
      Canny(smooth, mask, Math.max(5, range * .13), Math.max(14, range * .38));
      morphologyEx(mask, mask, MORPH_CLOSE, close);
      Point[] solid = found.corners;
      found.inspect(mask, false);
      if (found.touches && found.corners != solid && !paperBoundary(smooth, found.corners)) {
        found.corners = solid;
      }
      if (found.corners == null && found.touches) {
        GaussianBlur(gray, smooth, new Size(5, 5), 1.5);
        found.corners = PageEdges.recover(smooth, p);
      }
      if (found.corners == null) return recoverSheet(gray, p);
      // A global brightness cut can stop halfway across a shaded page.
      // Replace it only when a larger outline also has four supported sides.
      if (found.best < gray.total() * .62 && found.score > 0) {
        Point[] wider = recoverSheet(gray, p);
        if (wider != null && contourArea(p.keep(new MatOfPoint(wider))) > found.best * 1.26) return wider;
      }
      return found.corners;
    }
  }

  // A smaller page, heavy perspective or a light desk can defeat the global
  // threshold. Search at half scale, requiring four supported sides before
  // accepting the lower area limit. Do not extrapolate beyond the frame.
  private static Point[] recoverSheet(Mat gray, Pool p) {
    Mat small = p.mat(),
      mask = p.mat();
    resize(gray, small, new Size(), .5, .5, INTER_AREA);
    GaussianBlur(small, small, new Size(5, 5), 1);
    byte[] pixels = new byte[(int) small.total()];
    small.get(0, 0, pixels);
    Mat kernel = p.keep(getStructuringElement(MORPH_RECT, new Size(7, 7)));
    double best = 0;
    Point[] result = null;
    Mat gradient = p.mat();
    morphologyEx(small, gradient, MORPH_GRADIENT, p.keep(getStructuringElement(MORPH_RECT, new Size(7, 7))));
    for (int level : new int[] {
      -9,
      -12,
      -24,
      -36,
      -72,
      0,
      51,
      68,
      85,
      102,
      119,
      136,
      153,
      170,
      187,
      204,
      221,
    }) {
      if (level == 0) Canny(small, mask, 10, 28);
      else if (level < 0) threshold(gradient, mask, -level, 255, THRESH_BINARY);
      else threshold(small, mask, level, 255, THRESH_BINARY);
      morphologyEx(mask, mask, MORPH_CLOSE, kernel);
      try (Pool pass = new Pool()) {
        List<MatOfPoint> contours = new ArrayList<>();
        findContours(mask, contours, pass.mat(), RETR_LIST, CHAIN_APPROX_SIMPLE);
        for (MatOfPoint c : contours) {
          pass.keep(c);
          double area = contourArea(c);
          if (
            area < small.total() * (level < -24 ? .035 : .063) || (level >= 0 && area < best * .72)
          ) continue;
          Rect r = boundingRect(c);
          if (
            r.x < 2 || r.y < 2 || r.x + r.width > small.cols() - 2 || r.y + r.height > small.rows() - 2
          ) continue;
          MatOfInt indices = pass.keep(new MatOfInt());
          convexHull(c, indices);
          Point[] all = c.toArray();
          MatOfPoint2f hull = pass.keep(
            new MatOfPoint2f(
              Arrays.stream(indices.toArray())
                .mapToObj(i -> all[i])
                .toArray(Point[]::new)
            )
          );
          MatOfPoint2f quad = pass.keep(new MatOfPoint2f());
          approxPolyDP(hull, quad, .037 * arcLength(hull, true), true);
          Point[] corners = quad.toArray();
          if (
            corners.length != 4 ||
            area < (level < 0 ? .075 : .8) * contourArea(hull) ||
            contourArea(quad) < small.total() * .07 ||
            contourArea(quad) < .85 * contourArea(hull)
          ) continue;
          Arrays.sort(corners, Comparator.comparingDouble(q -> q.y));
          if (corners[0].x > corners[1].x) Collections.swap(Arrays.asList(corners), 0, 1);
          if (corners[2].x < corners[3].x) Collections.swap(Arrays.asList(corners), 2, 3);
          // Dense ink on a pale sheet can have either polarity against a light desk.
          boolean textured = level < 0 && area > .72 * contourArea(hull);
          double score = contourArea(quad) * support(corners, pixels, small.cols(), small.rows(), textured);
          if (score > best) {
            best = score;
            result = corners;
          }
        }
      }
    }
    if (result != null) for (Point q : result) {
      q.x *= 2;
      q.y *= 2;
    }
    return result;
  }

  private static double support(Point[] q, byte[] img, int w, int h, boolean textured) {
    int total = 0;
    for (int i = 0; i < 4; i++) {
      Point a = q[i],
        b = q[(i + 1) % 4],
        c = q[(i + 2) % 4];
      double length = dist(a, b),
        ratio = length / dist(b, c);
      double dx = (b.x - a.x) / length,
        dy = (b.y - a.y) / length;
      if (ratio < .37 || ratio > 2.7 || (dx * (c.y - b.y) - dy * (c.x - b.x)) < .63 * dist(b, c)) return 0;
      int brighter = 0,
        darker = 0;
      for (int j = 1; j <= 15; j++) {
        double x = a.x + (dx * length * j) / 16,
          y = a.y + (dy * length * j) / 16;
        // Sample beyond the width of a stroke, including mask dilation.
        double d = Math.min(12, Math.min(Math.min(x, w - 1 - x), Math.min(y, h - 1 - y)));
        int u = (int) Math.round(y + d * dx) * w + (int) Math.round(x - d * dy);
        int v = (int) Math.round(y - d * dx) * w + (int) Math.round(x + d * dy);
        int diff = (img[u] & 255) - (img[v] & 255);
        if (diff > (textured ? 5 : 9)) brighter++;
        if (diff < (textured ? -5 : -9)) darker++;
      }
      int hits = Math.max(brighter, darker);
      if (textured && brighter + darker >= 10) hits = Math.max(hits, 8);
      if (hits < 8) return 0;
      total += hits;
    }
    return total / 60.;
  }

  // A printed box on a cropped page can form a closed Canny contour.
  // Check the surfaces beyond the stroke, on both sides of each edge.
  private static boolean paperBoundary(Mat gray, Point[] a) {
    int edges = 0;
    for (int i = 0; i < 4; i++) {
      Point u = a[i],
        v = a[(i + 1) % 4];
      double dx = v.x - u.x,
        dy = v.y - u.y,
        step = 10 / dist(u, v);
      int hits = 0;
      for (int j = 1; j < 10; j++) {
        double x = u.x + (dx * j) / 10.,
          y = u.y + (dy * j) / 10.;
        if (x < 11 || x >= gray.cols() - 11 || y < 11 || y >= gray.rows() - 11) continue;
        double inner = gray.get((int) (y + dx * step), (int) (x - dy * step))[0];
        double outer = gray.get((int) (y - dx * step), (int) (x + dy * step))[0];
        if (Math.abs(inner - outer) > 7) hits++;
      }
      if (hits < 2) return false;
      if (hits >= 4) edges++;
    }
    return edges >= 2;
  }

  private static class Candidates {

    final int width, height;
    double best, score;
    Point[] corners;
    boolean touches;

    Candidates(Mat gray) {
      width = gray.cols();
      height = gray.rows();
      best = gray.total() * .145;
    }

    void inspect(Mat mask, boolean solid) {
      try (Pool p = new Pool()) {
        List<MatOfPoint> contours = new ArrayList<>();
        findContours(mask, contours, p.mat(), solid ? RETR_EXTERNAL : RETR_LIST, CHAIN_APPROX_SIMPLE);
        for (MatOfPoint c : contours) {
          p.keep(c);
          double area = contourArea(c);
          if (area < Math.max(score * .85, width * height * .12)) continue;
          Rect box = boundingRect(c);
          if (box.x < 2 || box.y < 2 || box.x + box.width > width - 2 || box.y + box.height > height - 2) {
            touches |= solid;
            continue;
          }
          MatOfInt indices = p.keep(new MatOfInt());
          convexHull(c, indices);
          Point[] all = c.toArray();
          Point[] hull = Arrays.stream(indices.toArray())
            .mapToObj(i -> all[i])
            .toArray(Point[]::new);
          MatOfPoint2f curve = p.keep(new MatOfPoint2f(hull)),
            poly = p.keep(new MatOfPoint2f());
          approxPolyDP(curve, poly, .026 * arcLength(curve, true), true);
          Point[] a = poly.toArray();
          // Keep the measured perspective on skewed sheets with rounded corners.
          if (a.length != 4 || contourArea(poly) < (solid ? .88 : .94) * contourArea(curve)) {
            // Rounded corners, fingers and shadows often leave 5–6 vertices.
            // Require a mostly filled rectangle, never use the frame itself.
            if (!solid || a.length < 4) continue;
            RotatedRect rect = minAreaRect(curve);
            if (area < .78 * rect.size.area() || contourArea(curve) < .84 * rect.size.area()) continue;
            a = new Point[4];
            rect.points(a);
            // With a skewed page the fitted box can protrude past the sensor.
            // Only use the bounds of an already fully visible contour.
            if (Arrays.stream(a).anyMatch(q -> q.x < 2 || q.y < 2 || q.x > width - 3 || q.y > height - 3)) {
              if (area < box.area() * .78) continue;
              a = new Point[] {
                box.tl(),
                new Point(box.br().x - 1, box.y),
                new Point(box.br().x - 1, box.br().y - 1),
                new Point(box.x, box.br().y - 1),
              };
            }
          }
          if (
            Arrays.stream(a).anyMatch(q -> q.x < 2 || q.y < 2 || q.x > width - 3 || q.y > height - 3)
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
          double size = contourArea(p.keep(new MatOfPoint(a)));
          // Reward rectangular support, so a hand joining the paper mask
          // does not win simply by enlarging the crop.
          double quality = area * Math.min(1, area / size);
          if (size > width * height * .145 && quality > score && area >= size * .74) {
            score = quality;
            best = size;
            corners = a;
          }
        }
      }
    }
  }

  private static Point[] foldAtMargin(Mat gray, int range, Pool p) {
    Mat edges = p.mat(),
      lines = p.mat();
    Mat kernel = p.keep(getStructuringElement(MORPH_RECT, new Size(35, 35)));
    morphologyEx(gray, edges, MORPH_BLACKHAT, kernel);
    threshold(edges, edges, Math.max(6, range * .075), 255, THRESH_BINARY);
    HoughLinesP(edges, lines, 1, Math.PI / 360, 75, Math.min(gray.cols(), gray.rows()) * .4, 10);
    double best = 0;
    Point[] result = null;
    for (int i = 0; i < lines.rows(); i++) {
      double[] l = lines.get(i, 0);
      boolean vertical = Math.abs(l[3] - l[1]) > Math.abs(l[2] - l[0]);
      int x = vertical ? 1 : 0,
        y = 1 - x;
      int width = vertical ? gray.rows() : gray.cols(),
        height = vertical ? gray.cols() : gray.rows();
      double length = Math.abs(l[x + 2] - l[x]);
      if (length < width * .4 || length < best) continue;
      double slope = (l[y + 2] - l[y]) / (l[x + 2] - l[x]);
      double intercept = l[y] - slope * l[x];
      double center = intercept + (slope * width) / 2;
      double margin = Math.min(center, height - center) / height;
      if (Math.abs(slope) > .24 || margin < .045 || margin > .34) continue;
      int hits = 0;
      for (int j = 1; j < 16; j++) {
        int u = (int) Math.round(l[x] + ((l[x + 2] - l[x]) * j) / 16.);
        int v = (int) Math.round(intercept + u * slope);
        if (v < 18 || v >= height - 18) continue;
        double valley = 255;
        for (int k = -6; k <= 6; k += 2) valley = Math.min(valley, sample(gray, vertical, u, v + k));
        double paper = Math.min(sample(gray, vertical, u, v - 17), sample(gray, vertical, u, v + 17));
        if (paper - valley > Math.max(6, range * .055)) hits++;
      }
      if (hits < 9) continue;
      best = length;
      double border = center < height / 2. ? 0 : height;
      result = new Point[] {
        new Point(0, border),
        new Point(width, border),
        new Point(width, intercept + slope * width),
        new Point(0, intercept),
      };
      if (vertical) for (Point q : result) {
        double t = q.x;
        q.x = q.y;
        q.y = t;
      }
    }
    return result;
  }

  private static double sample(Mat image, boolean vertical, int u, int v) {
    return vertical ? image.get(u, v)[0] : image.get(v, u)[0];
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

  record Fold(int top, int bottom) {}

  // A wide A5 sheet and a pair of upright pages have the same aspect ratio.
  // Look for a persistent shadow with paper on BOTH sides, allowing the
  // crease to lean. A single stroke or a partial diagram is not enough.
  static Fold seam(Mat sheet, Pool p) {
    Mat small = p.mat(),
      gray = p.mat(),
      bands = p.mat();
    resize(sheet, small, new Size(480, 320), 0, 0, INTER_AREA);
    cvtColor(small, gray, COLOR_BGR2GRAY);
    resize(gray, bands, new Size(480, 16), 0, 0, INTER_AREA);
    byte[] l = new byte[480 * 16];
    bands.get(0, 0, l);
    double best = 0;
    Fold result = null;
    for (int top = 201; top <= 279; top++) for (int drift = -32; drift <= 32; drift += 2) {
      int bottom = top + drift;
      if (bottom < 201 || bottom > 279) continue;
      int hits = 0,
        ends = 0;
      double score = 0;
      for (int y = 0; y < 16; y++) {
        int i = 480 * y + top + Math.round(((y + .5f) * drift) / 16);
        double before = 0,
          after = 0;
        for (int k = 11; k <= 19; k++) {
          before += l[i - k] & 255;
          after += l[i + k] & 255;
        }
        double paper = Math.min(before, after) / 9.;
        double shadow = paper - (l[i] & 255);
        double shoulders = paper - ((l[i - 2] & 255) + (l[i + 2] & 255)) * .5;
        if (shadow >= 8 && shoulders >= 3) {
          hits++;
          if (y < 4) ends |= 1;
          if (y >= 12) ends |= 2;
          score += Math.min(42, shadow) + Math.min(15, shoulders);
        }
      }
      score -= Math.abs(top + bottom - 480) + Math.abs(drift) * .4;
      if (hits >= 11 && ends == 3 && score > best) {
        best = score;
        result = new Fold(
          Math.round((sheet.cols() * top) / 480f),
          Math.round((sheet.cols() * bottom) / 480f)
        );
      }
    }
    return result;
  }

  private Mat portion(Mat sheet, Fold fold, int side, Pool p) {
    if (fold == null) return sheet;
    if (fold.top == fold.bottom) return p.keep(
      sheet.colRange(side == 0 ? 0 : fold.top, side == 0 ? fold.top : sheet.width())
    );
    int right = sheet.width() - 1,
      bottom = sheet.height() - 1;
    return warp(
      sheet,
      new Point[] {
        new Point(side == 0 ? 0 : fold.top, 0),
        new Point(side == 0 ? fold.top - 1 : right, 0),
        new Point(side == 0 ? fold.bottom - 1 : right, bottom),
        new Point(side == 0 ? 0 : fold.bottom, bottom),
      },
      p
    );
  }

  // Cover assignment happens later. On the smoothed 48x64 lighting map,
  // look for a light label surrounded by a predominantly dark surface.
  // A lit edge of a page in shadow and small reflections don't qualify.
  private static boolean lightLabelOnDarkSurface(Mat base, Pool p) {
    Mat mask = p.mat();
    Core.compare(base, Scalar.all(100), mask, Core.CMP_LT);
    if (Core.countNonZero(mask) * 3 < base.total() * 2) return false;
    Core.compare(base, Scalar.all(175), mask, Core.CMP_GE);
    Mat stats = p.mat();
    int count = connectedComponentsWithStats(mask, p.mat(), stats, p.mat());
    int[] region = new int[CC_STAT_MAX];
    for (int i = 1; i < count; i++) {
      stats.get(i, 0, region);
      if (
        region[CC_STAT_AREA] >= base.total() * .02 &&
        region[CC_STAT_LEFT] > 0 &&
        region[CC_STAT_TOP] > 0 &&
        region[CC_STAT_LEFT] + region[CC_STAT_WIDTH] < base.cols() &&
        region[CC_STAT_TOP] + region[CC_STAT_HEIGHT] < base.rows()
      ) return true;
    }
    return false;
  }

  static Mat enhance(Mat sheet, Pool p) {
    Mat gray = p.mat(),
      base = p.mat(),
      mask = p.mat(),
      out = p.mat();
    cvtColor(sheet, gray, COLOR_BGR2GRAY);
    resize(gray, base, new Size(48, 64), 0, 0, INTER_AREA);
    GaussianBlur(base, base, new Size(9, 9), 2);
    double light = Core.mean(base).val[0];
    if (light < 115) {
      // Limit amplification and leave nearly uniform or black surfaces alone.
      if (light < 12 || lightLabelOnDarkSurface(base, p) || deviation(gray, p) < 3) return sheet;
      sheet.convertTo(out, -1, Math.min(6, 160 / light));
      return out;
    }
    resize(base, mask, sheet.size());
    cvtColor(mask, mask, COLOR_GRAY2BGR);
    Core.addWeighted(sheet, 1.13, mask, -.65, 141, out);
    return out;
  }

  // Reject a broad dark intrusion from a margin into the writing area.
  // Sample against both flanks so gradual lighting changes don't count.
  static boolean obstructed(Mat page, Pool p) {
    Mat tiny = p.mat();
    resize(page, tiny, new Size(64, 64), 0, 0, INTER_AREA);
    byte[] pixels = new byte[4096];
    tiny.get(0, 0, pixels);
    for (int edge = 0; edge < 4; edge++) {
      int step = edge < 2 ? 1 : 64;
      for (int u = 10; u < 54; u++) {
        int hits = 0;
        for (int depth = 1; depth <= 15; depth++) {
          int row = edge % 2 == 0 ? depth : 63 - depth;
          int pos = row * (edge < 2 ? 64 : 1) + u * step;
          int paper = Math.min(pixels[pos - 10 * step] & 255, pixels[pos + 10 * step] & 255);
          int dark = 0;
          for (int x = -3; x <= 3; x++) dark += pixels[pos + x * step] & 255;
          if (dark < 7 * (paper - 50)) hits++;
        }
        if (hits >= 13) return true;
      }
    }
    return false;
  }

  // Express analysis corners in the upright JPEG coordinate system. The
  // front camera mirrors only the preview, not the saved image.
  static double[] normalized(Point[] quad, int w, int h, int degrees) {
    double[] points = new double[8];
    int n = degrees / 90;
    for (int i = 0; i < 4; i++) {
      double x = quad[i].x / w,
        y = quad[i].y / h;
      for (int k = 0; k < n; k++) {
        double old = x;
        x = 1 - y;
        y = old;
      }
      int j = 2 * ((i + n) % 4);
      points[j] = x;
      points[j + 1] = y;
    }
    return points;
  }

  static boolean matches(double[] a, double[] b) {
    for (int i = 0; i < 8; i += 2) if (Math.hypot(a[i] - b[i], a[i + 1] - b[i + 1]) > .115) return false;
    return true;
  }

  // Auto preparation only. Orientation changes to an archived scan are metadata.
  List<String> prepare(File file, boolean full, double[] expected) throws Exception {
    return prepare(file, full, expected, false);
  }

  // Explicit review action only: never infer a spread during single-page capture.
  static String spreadName(String source, int side) {
    return UUID.nameUUIDFromBytes(("spread/" + source + "/" + side)
      .getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".png";
  }

  List<String> prepareSpread(File file) throws Exception {
    try {
      return prepare(file, false, null, true);
    } catch (Exception | OutOfMemoryError error) {
      for (int side = 0; side < 2; side++)
        new File(file.getParentFile(), spreadName(file.getName(), side)).delete();
      throw error;
    }
  }

  private List<String> prepare(File file, boolean full, double[] expected, boolean spreadOnly) throws Exception {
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
        double ratio = Math.min(1, (double) OUTLINE_SIZE / Math.max(src.width(), src.height()));
        resize(src, small, new Size(), ratio, ratio, INTER_AREA);
        cvtColor(small, gray, COLOR_BGR2GRAY);
        Point[] corners = outline(gray);
        if (
          corners == null ||
          (expected != null &&
            (!matches(expected, normalized(corners, gray.width(), gray.height(), 0)) ||
              obstructed(warp(gray, corners, p), p)))
        ) throw new IOException("Не видны края бумаги");
        for (Point q : corners) {
          q.x /= ratio;
          q.y /= ratio;
        }
        src = warp(src, corners, p);
      }
      Mat sheet = turn(src, orientation(src, p), p);
      Fold fold = sheet.width() > sheet.height() * 1.09 ? seam(sheet, p) : null;
      if (spreadOnly && fold == null) throw new IOException("Не удалось определить разворот");
      List<String> pages = new ArrayList<>();
      for (int side = 0; side < (fold == null ? 1 : 2); side++) {
        try (Pool local = new Pool()) {
          Mat part = portion(sheet, fold, side, local);
          String name = spreadOnly ? spreadName(file.getName(), side) : UUID.randomUUID() + ".png";
          File saved = new File(file.getParentFile(), name);
          if (!Imgcodecs.imwrite(saved.getPath(), enhance(part, local))) throw new IOException(
            "Не удалось сохранить скан"
          );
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
