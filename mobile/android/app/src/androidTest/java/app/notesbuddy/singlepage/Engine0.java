package app.notesbuddy.singlepage;

import static org.opencv.imgproc.Imgproc.*;

import ai.onnxruntime.*;
import java.nio.FloatBuffer;
import java.util.*;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Moments;
import org.opencv.video.Video;

public final class Engine0 implements AutoCloseable {

  private final OrtEnvironment env = OrtEnvironment.getEnvironment();
  private final OrtSession ort;
  private final String input;

  public Engine0(byte[] weights) throws Exception {
    try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
      opts.setIntraOpNumThreads(2);
      ort = env.createSession(weights, opts);
    }
    input = ort.getInputNames().iterator().next();
    Core.setNumThreads(2);
  }

  static final class Pool implements AutoCloseable {

    final List<Mat> keep = new ArrayList<>();

    <T extends Mat> T add(T m) {
      keep.add(m);
      return m;
    }

    Mat newMat() {
      return add(new Mat());
    }

    public void close() {
      for (Mat m : keep) m.release();
    }
  }

  static final class Result {

    String why = "Покажите одну страницу целиком";
    Point[] q;
    double[] norm;
    double area, sharp, ratio, margin, dx, dy;
    boolean ok, fire;
    int width, height;
    byte[] signature;
  }

  static double length(Point a, Point b) {
    return Math.hypot(a.x - b.x, a.y - b.y);
  }

  static Point[] detect(Engine0 self, Mat bgr, Pool p) throws Exception {
    Mat s = p.newMat();
    resize(bgr, s, new Size(256, 256), 0, 0, INTER_LINEAR);
    byte[] raw = new byte[256 * 256 * 3];
    s.get(0, 0, raw);
    float[] in = new float[raw.length];
    for (int i = 0; i < 65536; i++) for (int ch = 0; ch < 3; ch++) in[ch *
        65536 +
      i] =
      (raw[i * 3 + ch] & 255) / 255f;
    Point[] q = new Point[4];
    try (
      OnnxTensor x = OnnxTensor.createTensor(
        self.env,
        FloatBuffer.wrap(in),
        new long[] { 1, 3, 256, 256 }
      );
      OrtSession.Result res = self.ort.run(
        Collections.singletonMap(self.input, x)
      )
    ) {
      OnnxTensor y = (OnnxTensor) res.get(0);
      long[] shape = y.getInfo().getShape();
      int h = (int) shape[2],
        w = (int) shape[3];
      FloatBuffer values = y.getFloatBuffer();
      float[] map = new float[w * h];
      Mat low = p.add(new Mat(h, w, CvType.CV_32FC1)),
        full = p.newMat(),
        bin = p.newMat(),
        hr = p.newMat();
      double scale = Math.min(1., 2400. / Math.max(bgr.cols(), bgr.rows()));
      for (int k = 0; k < 4; k++) {
        values.get(map);
        low.put(0, 0, map);
        resize(
          low,
          full,
          new Size(),
          (scale * bgr.cols()) / w,
          (scale * bgr.rows()) / h,
          INTER_LINEAR
        );
        threshold(full, full, .3, 1, THRESH_TOZERO);
        full.convertTo(bin, CvType.CV_8U, 255.);
        threshold(bin, bin, 0, 255, THRESH_OTSU | THRESH_BINARY);
        List<MatOfPoint> contours = new ArrayList<>();
        findContours(bin, contours, hr, RETR_EXTERNAL, CHAIN_APPROX_SIMPLE);
        double biggest = 0;
        for (MatOfPoint f : contours) {
          double a = contourArea(f);
          if (a > biggest) {
            Moments m = moments(f);
            biggest = a;
            q[k] = new Point(
              ((m.get_m10() / m.get_m00()) * bgr.cols()) / full.cols(),
              ((m.get_m01() / m.get_m00()) * bgr.rows()) / full.rows()
            );
          }
          f.release();
        }
        if (q[k] == null) return null;
      }
    }
    double cx = 0,
      cy = 0;
    for (Point pt : q) {
      cx += pt.x * .25;
      cy += pt.y * .25;
    }
    final double mx = cx,
      my = cy;
    Arrays.sort(
      q,
      Comparator.comparingDouble(v -> Math.atan2(v.y - my, v.x - mx))
    );
    int first = 0;
    for (int i = 1; i < 4; i++) if (
      q[i].x + q[i].y < q[first].x + q[first].y
    ) first = i;
    return new Point[] {
      q[first],
      q[(first + 1) % 4],
      q[(first + 2) % 4],
      q[(first + 3) % 4],
    };
  }

  static Mat warp(Mat im, Point[] q, int w, int h, Pool p) {
    Mat a = p.add(new MatOfPoint2f(q));
    Mat b = p.add(
      new MatOfPoint2f(
        new Point(0, 0),
        new Point(w - 1, 0),
        new Point(w - 1, h - 1),
        new Point(0, h - 1)
      )
    );
    Mat m = p.add(getPerspectiveTransform(a, b)),
      out = p.newMat();
    warpPerspective(
      im,
      out,
      m,
      new Size(w, h),
      INTER_LINEAR,
      Core.BORDER_REPLICATE
    );
    return out;
  }

  static boolean fold(Mat g, Pool p) {
    Mat s = p.newMat();
    resize(g, s, new Size(150, 140), 0, 0, INTER_AREA);
    blur(s, s, new Size(3, 9));
    byte[] pixels = new byte[21000];
    s.get(0, 0, pixels);
    for (int i = 27; i < 124; i++) {
      int n = 0;
      for (int j = i; j < pixels.length; j += 150) if (
        Math.min(pixels[j - 12] & 255, pixels[j + 12] & 255) -
          (pixels[j] & 255) >
        14
      ) n++;
      if (n > 95) return true;
    }
    return false;
  }

  static boolean obstruction(Mat g, Pool p) {
    Mat s = p.newMat();
    resize(g, s, new Size(64, 64), 0, 0, INTER_AREA);
    byte[] raw = new byte[4096];
    s.get(0, 0, raw);
    for (int dir = 0; dir < 4; dir++) {
      int u = dir < 2 ? 1 : 64,
        v = dir < 2 ? 64 : 1;
      for (int x = 10; x < 54; x++) {
        int hits = 0;
        for (int y = 1; y < 16; y++) {
          int pos = (dir % 2 == 0 ? y : 63 - y) * v + x * u;
          int ref = Math.min(raw[pos - 10 * u] & 255, raw[pos + 10 * u] & 255),
            sum = 0;
          for (int k = -3; k <= 3; k++) sum += raw[pos + k * u] & 255;
          if (sum < 7 * (ref - 50)) hits++;
        }
        if (hits >= 13) return true;
      }
    }
    return false;
  }

  static double shift(double[] a, double[] b) {
    if (a == null || b == null) return 1;
    double max = 0;
    for (int i = 0; i < 8; i += 2) max = Math.max(
      max,
      Math.hypot(a[i] - b[i], a[i + 1] - b[i + 1])
    );
    return max;
  }

  static double sim(byte[] a, byte[] b) {
    if (a == null || b == null) return 0;
    double u = 0,
      v = 0,
      m = 0;
    for (int i = 0; i < a.length; i++) {
      double x = a[i] & 255,
        y = b[i] & 255;
      u += x * x;
      v += y * y;
      m += x * y;
    }
    return m / Math.sqrt(Math.max(1, u * v));
  }

  private Mat prev;
  private long since, prior;
  private int count;
  private double[] anchor;
  private byte[] saved;

  public void reset(boolean forget) {
    if (prev != null) {
      prev.release();
      prev = null;
    }
    count = 0;
    if (forget) saved = null;
  }

  public void remember(byte[] s) {
    reset(false);
    saved = s;
  }

  static boolean steady(Mat a, Mat b, Pool p) {
    if (a == null || a.size().equals(b.size()) == false) return false;
    MatOfPoint kp = p.add(new MatOfPoint());
    goodFeaturesToTrack(a, kp, 96, .015, 9);
    if (kp.total() < 10) return false;
    MatOfPoint2f start = p.add(new MatOfPoint2f(kp.toArray())),
      end = p.add(new MatOfPoint2f());
    MatOfByte valid = p.add(new MatOfByte());
    MatOfFloat err = p.add(new MatOfFloat());
    Video.calcOpticalFlowPyrLK(
      a,
      b,
      start,
      end,
      valid,
      err,
      new Size(17, 17),
      2
    );
    Point[] x = start.toArray(),
      y = end.toArray();
    byte[] mask = valid.toArray();
    List<Point> src = new ArrayList<>(),
      dst = new ArrayList<>();
    int moved = 0;
    for (int i = 0; i < x.length; i++) if (mask[i] != 0) {
      src.add(x[i]);
      dst.add(y[i]);
      if (length(x[i], y[i]) > 10) moved++;
    }
    if (
      src.size() < Math.max(10, x.length * .8) || moved > src.size() * .32
    ) return false;
    MatOfPoint2f a1 = p.add(new MatOfPoint2f()),
      b1 = p.add(new MatOfPoint2f());
    a1.fromList(src);
    b1.fromList(dst);
    Mat good = p.newMat(),
      M = p.add(
        Calib3d.estimateAffinePartial2D(a1, b1, good, Calib3d.RANSAC, 2.2)
      );
    if (M.empty() || Core.countNonZero(good) < src.size() * .76) return false;
    Mat aligned = p.newMat(),
      diff = p.newMat();
    warpAffine(
      a,
      aligned,
      M,
      b.size(),
      INTER_LINEAR,
      Core.BORDER_REPLICATE,
      new Scalar(0)
    );
    Core.absdiff(aligned, b, diff);
    return Core.mean(diff).val[0] < 8.5;
  }

  public Result run(
    Mat bgr,
    long now,
    boolean live,
    double[] expected,
    String file
  ) throws Exception {
    Result r = new Result();
    int w = bgr.cols(),
      h = bgr.rows();
    if (live && now - prior > 1000) reset(false);
    if (live) prior = now;
    try (Pool p = new Pool()) {
      Point[] q = r.q = detect(this, bgr, p);
      if (q == null) return r;
      r.norm = new double[8];
      r.margin = 1;
      double x = 0,
        y = 0;
      for (int i = 0; i < 4; i++) {
        Point t = q[i];
        r.norm[2 * i] = t.x / w;
        r.norm[2 * i + 1] = t.y / h;
        x += (t.x / w) * .25;
        y += (t.y / h) * .25;
        r.margin = Math.min(
          r.margin,
          Math.min(Math.min(t.x, w - t.x), Math.min(t.y, h - t.y)) /
            Math.min(w, h)
        );
      }
      r.dx = Math.abs(x - .5);
      r.dy = Math.abs(y - .5);
      double a = length(q[0], q[1]),
        b = length(q[1], q[2]),
        c = length(q[2], q[3]),
        d = length(q[3], q[0]);
      r.width = (int) Math.round(Math.max(a, c));
      r.height = (int) Math.round(Math.max(b, d));
      r.ratio = (a + c) / (b + d);
      MatOfPoint cp = p.add(new MatOfPoint(q));
      r.area = contourArea(cp) / (w * (double) h);
      if (
        !isContourConvex(cp) ||
        r.ratio > 1.04 ||
        r.ratio < .42 ||
        r.dx > .175 ||
        r.dy > .22
      ) {
        r.why = "Наведите центр на одну страницу";
        return r;
      }
      if (r.margin < .015) {
        r.why = "Оставьте запас вокруг листа";
        return r;
      }
      if (r.area < (live ? .32 : .18)) {
        r.why = "Поднесите камеру ближе";
        return r;
      }
      if (
        Math.min(
          Math.min(a, c) / Math.max(a, c),
          Math.min(b, d) / Math.max(b, d)
        ) <
        (live ? .65 : .55)
      ) {
        r.why = "Держите камеру ровнее";
        return r;
      }
      if (expected != null && shift(expected, r.norm) > .105) {
        r.why = "Кадр изменился при съёмке";
        return r;
      }
      Mat mini = warp(bgr, q, 320, 420, p),
        g = p.newMat(),
        sm = p.newMat(),
        hp = p.newMat();
      cvtColor(mini, g, COLOR_BGR2GRAY);
      if (fold(g, p)) {
        r.why = "Проверьте сгиб и соседнюю страницу";
        return r;
      }
      if (obstruction(g, p)) {
        r.why = "Проверьте края и пальцы";
        return r;
      }
      MatOfDouble mean = p.add(new MatOfDouble()),
        std = p.add(new MatOfDouble());
      Laplacian(g, hp, CvType.CV_32F);
      Core.meanStdDev(hp, mean, std);
      r.sharp = std.toArray()[0];
      if (r.sharp < 5) {
        r.why = "Недостаточно резкости";
        return r;
      }
      if (Core.mean(g).val[0] < 65) {
        r.why = "Нужно больше света";
        return r;
      }
      threshold(g, hp, 251, 255, THRESH_BINARY);
      if (Core.countNonZero(hp) > g.total() * .73) {
        r.why = "Слишком яркий свет";
        return r;
      }
      resize(g, sm, new Size(48, 64), 0, 0, INTER_AREA);
      GaussianBlur(sm, hp, new Size(7, 7), 1.5);
      Core.subtract(hp, sm, hp);
      r.signature = new byte[48 * 64];
      hp.get(0, 0, r.signature);
      if (live) {
        if (sim(saved, r.signature) > .78) {
          r.why = "Уже снято · покажите следующий лист";
          return r;
        }
        boolean stable = steady(prev, g, p) && shift(anchor, r.norm) < .045;
        if (prev != null) prev.release();
        prev = g.clone();
        if (!stable || count == 0) {
          count = 1;
          since = now;
          anchor = r.norm;
        } else count++;
        r.fire = count >= 3 && now - since >= 320;
        r.why = r.fire ? "Страница найдена" : "Страница найдена · замрите";
      } else {
        if (file != null) {
          Mat out = warp(bgr, q, r.width, r.height, p);
          if (!Imgcodecs.imwrite(file, out)) throw new java.io.IOException(
            "PNG"
          );
        }
        r.why = "Проверьте края и текст";
      }
      r.ok = true;
      return r;
    } finally {
      if (live && !r.ok) reset(false);
    }
  }

  public void close() throws OrtException {
    reset(true);
    ort.close();
  }
}
