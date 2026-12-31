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

public final class Engine implements AutoCloseable {

  private final OrtEnvironment env = OrtEnvironment.getEnvironment();
  private final OrtSession ort;
  private final String input;

  public Engine(byte[] weights) throws Exception {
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
    long heldMs;
    byte[] signature, identity;
    double identityScore = -1,
      geometryShift = -1;
    boolean roi;
    boolean enhanced;
    double edgeConfidence = -1;
    Registration.Snapshot snapshot;
    int registeredInliers;
  }

  static double length(Point a, Point b) {
    return Math.hypot(a.x - b.x, a.y - b.y);
  }

  static Point[] detect(Engine self, Mat bgr, Pool p) throws Exception {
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
  private int count, misses;
  private double[] anchor;
  private byte[] saved;

  public void reset(boolean forget) {
    if (prev != null) {
      prev.release();
      prev = null;
    }
    count = 0;
    misses = 0;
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

  // Coordinates are normalized in the upright still buffer. Preview/still raw
  // normalizations are not interchangeable (a device may choose a square stream).
  static final class Expectation {

    final double[] norm;
    final byte[] identity;
    final Registration.Snapshot snapshot;
    final Registration.Match registration;

    Expectation(double[] norm, byte[] identity) {
      this(norm, identity, null, null);
    }

    Expectation(
      double[] norm,
      byte[] identity,
      Registration.Snapshot snapshot
    ) {
      this(norm, identity, snapshot, null);
    }

    Expectation(
      double[] norm,
      byte[] identity,
      Registration.Snapshot snapshot,
      Registration.Match registration
    ) {
      this.norm = norm;
      this.identity = identity;
      this.snapshot = snapshot;
      this.registration = registration;
    }
  }

  static final int IDW = 96,
    IDH = 128;

  static byte[] identity(Mat g, Pool p) {
    Mat small = p.newMat(),
      hp = p.newMat();
    resize(g, small, new Size(IDW, IDH), 0, 0, INTER_AREA);
    GaussianBlur(small, hp, new Size(7, 7), 1.5);
    Core.subtract(hp, small, hp);
    byte[] raw = new byte[IDW * IDH];
    hp.get(0, 0, raw);
    // Remove uniform notebook rules and lighting residuals without
    // interpreting any handwriting. Identity is transient and never stored.
    int[] row = new int[IDW];
    for (int y = 0; y < IDH; y++) {
      int off = y * IDW;
      for (int x = 0; x < IDW; x++) row[x] = raw[off + x] & 255;
      Arrays.sort(row);
      int floor = row[IDW / 2];
      for (int x = 0; x < IDW; x++) raw[off + x] = (byte) Math.max(
        0,
        (raw[off + x] & 255) - floor - 2
      );
    }
    return raw;
  }

  static boolean textured(byte[] a) {
    if (a == null || a.length != IDW * IDH) return false;
    int n = 0;
    for (byte b : a) if ((b & 255) >= 5) n++;
    return n >= 100;
  }

  static double alignedIdentity(byte[] a, byte[] b) {
    if (
      a == null || b == null || a.length != IDW * IDH || b.length != a.length
    ) return 0;
    double best = 0;
    // Tiny residual detector/perspective errors can shift the ink map. Bound
    // the search; this is not an unconstrained match to another page.
    for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
      double aa = 0,
        bb = 0,
        ab = 0;
      for (int y = 4; y < IDH - 4; y++) for (int x = 4; x < IDW - 4; x++) {
        int v = a[y * IDW + x] & 255,
          z = b[(y + dy) * IDW + x + dx] & 255;
        aa += v * v;
        bb += z * z;
        ab += v * z;
      }
      best = Math.max(best, ab / Math.sqrt(Math.max(1, aa * bb)));
    }
    return best;
  }

  static boolean samePage(Expectation e, Result r) {
    if (e == null) return true;
    if (e.norm != null) r.geometryShift = shift(e.norm, r.norm);
    r.identityScore = alignedIdentity(e.identity, r.identity);
    boolean bothTextured = textured(e.identity) && textured(r.identity);
    // With a valid shared sensor transform: ordinary small geometric
    // difference plus matched page content; somewhat larger difference only
    // if the still independently finds strong identity evidence.
    if (bothTextured) {
      // Registration is independent feature correspondence, not the
      // ink-map threshold alone. It requires a tightly agreeing detected quad.
      if (e.registration != null) {
        r.registeredInliers = e.registration.inliers;
        double d = shift(e.registration.norm, r.norm);
        if (
          e.registration.distributed && d <= .065 && r.identityScore >= .42
        ) return true;
        if (
          !e.registration.distributed && d <= .035 && r.identityScore >= .62
        ) return true;
        return false;
      }
      if (e.norm == null) return r.identityScore >= .74;
      if (r.geometryShift <= .105 && r.identityScore >= .54) return true;
      return r.geometryShift <= .18 && r.identityScore >= .74;
    }
    // Little ink: a content match is not reliable. Do not silently
    // interchange blank or ruled sheets. Only accept a tightly mapped page
    // with a compatible weak signature. Otherwise retain the original.
    return (
      e.norm != null &&
      r.geometryShift <= .035 &&
      !textured(e.identity) &&
      !textured(r.identity) &&
      r.identityScore >= .45
    );
  }

  static Rect roiFor(double[] norm, int w, int h) {
    if (norm == null || norm.length != 8) return null;
    double x0 = 1,
      y0 = 1,
      x1 = 0,
      y1 = 0;
    for (int i = 0; i < 8; i += 2) {
      double x = norm[i],
        y = norm[i + 1];
      if (
        !Double.isFinite(x) ||
        !Double.isFinite(y) ||
        x < -.04 ||
        x > 1.04 ||
        y < -.04 ||
        y > 1.04
      ) return null;
      x0 = Math.min(x0, x);
      x1 = Math.max(x1, x);
      y0 = Math.min(y0, y);
      y1 = Math.max(y1, y);
    }
    double dx = x1 - x0,
      dy = y1 - y0;
    if (dx < .20 || dy < .22) return null;
    int left = Math.max(0, (int) Math.floor((x0 - .23 * dx) * w)),
      top = Math.max(0, (int) Math.floor((y0 - .23 * dy) * h));
    int right = Math.min(w, (int) Math.ceil((x1 + .23 * dx) * w)),
      bottom = Math.min(h, (int) Math.ceil((y1 + .23 * dy) * h));
    if (
      right - left < 100 ||
      bottom - top < 100 ||
      (right - left) * (long) (bottom - top) > .93 * w * h
    ) return null;
    return new Rect(left, top, right - left, bottom - top);
  }

  Result assess(Mat bgr, Point[] q, boolean live, Expectation expected, Pool p)
    throws Exception {
    Result r = new Result();
    r.q = q;
    int w = bgr.cols(),
      h = bgr.rows();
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
    double rawRatio = (a + c) / (b + d);
    boolean turned = rawRatio > 1.04;
    // Keep sensor/overlay corners in image order. Only the leaf content
    // checks use a canonical portrait view, independent of handset rotation.
    r.ratio = turned ? 1 / rawRatio : rawRatio;
    Point[] contentQuad = turned ? new Point[] { q[1], q[2], q[3], q[0] } : q;
    MatOfPoint cp = p.add(new MatOfPoint(q));
    r.area = contourArea(cp) / (w * (double) h);
    // Keep every prior single-page / aspect / convexity / content guard.
    // For a previously validated page the sensor mapping, not a possibly
    // different still viewport center, determines the intended center.
    boolean targeted =
      expected != null &&
      expected.norm != null &&
      shift(expected.norm, r.norm) <= .18;
    if (
      !isContourConvex(cp) ||
      r.ratio > 1.04 ||
      r.ratio < .42 ||
      (!targeted && (r.dx > .175 || r.dy > .22))
    ) {
      r.why = "Наведите центр на одну страницу";
      return r;
    }
    if (r.margin < (live ? .015 : .003)) {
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
    // Near-square quads are allowed, but must have four physical edges.
    // In particular, a crop ending inside a neighboring page must not pass.
    if (turned || r.ratio >= .79 || (!live && expected == null)) {
      boolean wide = turned || r.ratio >= .79;
      if (wide && r.margin < .022) {
        r.why = "Проверьте границы одной страницы";
        return r;
      }
      Boundary.Evidence e = new Boundary.Gray(bgr, p).evidence(q);
      r.edgeConfidence = e.mean;
      if (wide ? !e.strict() : !e.enough()) {
        r.why = "Проверьте границы одной страницы";
        return r;
      }
    }
    Mat mini = warp(bgr, contentQuad, 320, 420, p),
      g = p.newMat(),
      sm = p.newMat(),
      hp = p.newMat();
    cvtColor(mini, g, COLOR_BGR2GRAY);
    boolean seam =
      fold(g, p) || ((turned || r.ratio >= .79) && Boundary.ruleGap(g, p));
    Mat originalAxes = g;
    if (turned) {
      // A complete upright spread can resemble a sideways single leaf.
      // Check both axes for a physical dark gutter. A repeated-rule gap
      // is meaningful ONLY along the established writing direction:
      // its orthogonal axis mistakes ordinary word spacing for a seam.
      originalAxes = p.newMat();
      cvtColor(warp(bgr, q, 320, 420, p), originalAxes, COLOR_BGR2GRAY);
      seam = seam || fold(originalAxes, p);
    }
    int inkAxis = Boundary.inkAxis(originalAxes, p);
    // An independently sideways text orientation confirms a wide leaf.
    // Conversely, sideways text on a tall image may be a rotated spread.
    // Blank/inconclusive wide rectangles are reviewable originals only.
    if ((turned && inkAxis != 2) || (!turned && inkAxis == 2)) seam = true;
    if (seam) {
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
    r.identity = identity(g, p);
    if (expected != null && !samePage(expected, r)) {
      r.why = "Не удалось сверить ту же страницу";
      return r;
    }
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
        since = prior;
        anchor = r.norm;
      } else count++;
      r.heldMs = Math.max(0, prior - since);
      r.fire = count >= 3 && r.heldMs >= 320;
      r.why = r.fire ? "Страница найдена" : "Страница найдена · замрите";
    } else r.why = "Проверьте края и текст";
    r.ok = true;
    if (live) r.snapshot = Registration.snapshot(bgr, r.norm, p);
    return r;
  }

  /** Independent edge evidence at each predicted boundary of a full-resolution still. */
  static boolean edgeSupport(Mat bgr, double[] norm, Pool p) {
    Mat gray = p.newMat(),
      small = p.newMat();
    cvtColor(bgr, gray, COLOR_BGR2GRAY);
    double scale = Math.min(1., 1200. / Math.max(gray.cols(), gray.rows()));
    resize(gray, small, new Size(), scale, scale, INTER_AREA);
    int w = small.cols(),
      h = small.rows();
    byte[] pixels = new byte[w * h];
    small.get(0, 0, pixels);
    int strong = 0;
    for (int i = 0; i < 4; i++) {
      int j = (i + 1) % 4;
      double ax = norm[2 * i] * w,
        ay = norm[2 * i + 1] * h,
        bx = norm[2 * j] * w,
        by = norm[2 * j + 1] * h;
      double len = Math.hypot(bx - ax, by - ay),
        nx = -(by - ay) / len,
        ny = (bx - ax) / len;
      if (len < 50) return false;
      int good = 0,
        very = 0,
        total = 0;
      int range = Math.max(3, (int) (.025 * Math.min(w, h)));
      for (int k = 2; k < 19; k++) {
        double t = k / 20.,
          x = ax + t * (bx - ax),
          y = ay + t * (by - ay);
        int max = 0;
        for (int d = -range; d <= range; d++) {
          int x1 = (int) Math.round(x + (d - 2) * nx),
            y1 = (int) Math.round(y + (d - 2) * ny),
            x2 = (int) Math.round(x + (d + 2) * nx),
            y2 = (int) Math.round(y + (d + 2) * ny);
          if (
            x1 < 1 ||
            x1 >= w - 1 ||
            x2 < 1 ||
            x2 >= w - 1 ||
            y1 < 1 ||
            y1 >= h - 1 ||
            y2 < 1 ||
            y2 >= h - 1
          ) continue;
          int v = 0;
          for (int off = -1; off <= 1; off++) {
            int dx = (int) Math.round((off * (bx - ax)) / len),
              dy = (int) Math.round((off * (by - ay)) / len);
            v += Math.abs(
              (pixels[(y2 + dy) * w + x2 + dx] & 255) -
                (pixels[(y1 + dy) * w + x1 + dx] & 255)
            );
          }
          max = Math.max(max, v / 3);
        }
        total++;
        if (max >= 10) good++;
        if (max >= 20) very++;
      }
      if (good < total * .53) return false;
      if (very >= total * .47) strong++;
    }
    return strong >= 3;
  }

  private Result detectInBox(Mat bgr, Rect box, Expectation expected, Pool p)
    throws Exception {
    Mat region = p.add(new Mat(bgr, box));
    Point[] local = detect(this, region, p);
    if (local == null) return null;
    double margin = .015 * Math.min(box.width, box.height);
    for (Point t : local) {
      if (
        t.x < margin ||
        t.y < margin ||
        t.x > box.width - margin ||
        t.y > box.height - margin
      ) return null;
      t.x += box.x;
      t.y += box.y;
    }
    Result candidate = assess(bgr, local, false, expected, p);
    candidate.roi = true;
    return candidate;
  }

  private Result retryRoi(Mat bgr, Expectation expected, Pool p)
    throws Exception {
    Rect box = roiFor(expected.norm, bgr.cols(), bgr.rows());
    return box == null ? null : detectInBox(bgr, box, expected, p);
  }

  private boolean geometryFailure(Result r) {
    return (
      r.q == null ||
      r.why.equals("Наведите центр на одну страницу") ||
      r.why.equals("Оставьте запас вокруг листа") ||
      r.why.equals("Поднесите камеру ближе") ||
      r.why.equals("Держите камеру ровнее") ||
      r.why.equals("Проверьте границы одной страницы") ||
      r.why.equals("Проверьте сгиб и соседнюю страницу")
    );
  }

  private void addContextCandidates(Mat enhanced, List<Point[]> options, Pool p)
    throws Exception {
    int w = enhanced.cols(),
      h = enhanced.rows();
    for (double offset : new double[] { .11, .15, .18 }) {
      int trim = (int) (w * offset);
      for (int side = 0; side < 2; side++) {
        int x = side == 0 ? 0 : trim;
        Rect box = new Rect(x, 0, w - trim, h);
        Mat view = p.add(new Mat(enhanced, box));
        Point[] q = detect(this, view, p);
        if (q == null) continue;
        boolean valid = true;
        for (Point pt : q) {
          if (pt.x < .02 * box.width || pt.x > .98 * box.width) {
            valid = false;
            break;
          }
        }
        if (valid) {
          for (Point pt : q) pt.x += x;
          options.add(q);
        }
      }
    }
  }

  private Result recover(Mat bgr, boolean live, Expectation expected, Pool p)
    throws Exception {
    // No alternate cropped page is allowed after a quality or identity
    // failure. Geometry recovery is bounded and all candidates are assessed
    // on the original (not contrast-enhanced) pixels.
    Boundary.Gray gray = new Boundary.Gray(bgr, p);
    // Models consume 256×256; avoid allocating multiple full-resolution
    // Lab/CLAHE images. Only geometry is enhanced, final crop uses full JPEG.
    Mat reduced = bgr;
    double scale = Math.min(1., 1400. / Math.max(bgr.cols(), bgr.rows()));
    if (scale < 1) {
      reduced = p.newMat();
      resize(bgr, reduced, new Size(), scale, scale, INTER_AREA);
    }
    final double sx = bgr.cols() / (double) reduced.cols(),
      sy = bgr.rows() / (double) reduced.rows();
    Mat improved = Boundary.enhance(reduced, p, false);
    List<Point[]> options = new ArrayList<>();
    Point[] one = detect(this, improved, p);
    if (one != null) options.add(one);
    if (!live) {
      Mat strong = Boundary.enhance(reduced, p, true);
      Point[] two = detect(this, strong, p);
      if (two != null) options.add(two);
    }
    for (Point[] q : options)
      for (Point pt : q) {
        pt.x *= sx;
        pt.y *= sy;
      }
    // Validate candidates independently. On live path run line search only
    // after enhanced model has no valid quad; still may compare both.
    List<Result> valid = new ArrayList<>();
    for (Point[] q : options) {
      Boundary.Evidence e = gray.evidence(q);
      if (!e.enough()) continue;
      Result candidate = assess(bgr, q, false, expected, p);
      if (candidate.ok) {
        candidate.edgeConfidence = e.mean;
        valid.add(candidate);
      }
    }
    if (valid.isEmpty() || !live) {
      List<Point[]> contexts = new ArrayList<>();
      addContextCandidates(improved, contexts, p);
      for (Point[] q : contexts) {
        for (Point pt : q) {
          pt.x *= sx;
          pt.y *= sy;
        }
        Boundary.Evidence e = gray.evidence(q);
        if (e.enough()) {
          Result candidate = assess(bgr, q, false, expected, p);
          if (candidate.ok) {
            candidate.edgeConfidence = e.mean;
            valid.add(candidate);
          }
        }
      }
    }
    if (valid.isEmpty()) {
      for (Point[] q : Boundary.lines(improved, gray, sx, sy, p)) {
        Boundary.Evidence e = gray.evidence(q);
        Result candidate = assess(bgr, q, false, expected, p);
        if (candidate.ok && e.enough()) {
          candidate.edgeConfidence = e.mean;
          valid.add(candidate);
        }
      }
    }
    valid.sort(
      Comparator.comparingDouble((Result r) ->
        -(r.edgeConfidence + .20 * r.area)
      )
    );
    if (valid.isEmpty()) return null;
    Result best = valid.get(0);
    // Multiple distinct plausible leaves are ambiguous. Prefer substantially
    // stronger independently supported edges, not a wider crop.
    for (int i = 1; i < valid.size(); i++) {
      Result other = valid.get(i);
      if (
        shift(best.norm, other.norm) > .085 &&
        best.edgeConfidence - other.edgeConfidence < .15
      ) return null;
    }
    if (live) best = assess(bgr, best.q, true, expected, p);
    if (!best.ok) return null;
    best.roi = true;
    best.enhanced = true;
    return best;
  }

  public Result run(
    Mat bgr,
    long now,
    boolean live,
    Expectation expected,
    String file
  ) throws Exception {
    return run(bgr, now, live, expected, file, null);
  }

  // This callback is after the final same-page/quality decision, not merely
  // shutter arrival or preview stability. Encoding a verified scan can wait.
  Result run(
    Mat bgr,
    long now,
    boolean live,
    Expectation expected,
    String file,
    java.util.function.Consumer<Result> accepted
  ) throws Exception {
    if (live && now - prior > 700) reset(false);
    if (live) prior = now;
    Result r = null;
    try (Pool p = new Pool()) {
      Point[] q = detect(this, bgr, p);
      // A usable sensor matrix is only a prior; independent feature
      // registration can recover from a Fold stream/crop mismatch.
      r = assess(bgr, q, live, expected, p);
      if (!live && !r.ok && expected != null && expected.snapshot != null) {
        Registration.Match match = Registration.find(expected.snapshot, bgr, p);
        if (match != null) {
          Expectation registered = new Expectation(
            match.norm,
            expected.identity,
            expected.snapshot,
            match
          );
          Result checked = assess(bgr, q, false, registered, p);
          if (checked.ok) r = checked;
          else {
            Result local = retryRoi(bgr, registered, p);
            if (local != null && local.ok) r = local;
            else if (match.distributed && edgeSupport(bgr, match.norm, p)) {
              // A distributed registration predicts the corners,
              // but do not use it unless the still itself confirms
              // every physical boundary near those corners.
              Point[] registeredQuad = new Point[4];
              for (int i = 0; i < 4; i++) registeredQuad[i] = new Point(
                match.norm[2 * i] * bgr.cols(),
                match.norm[2 * i + 1] * bgr.rows()
              );
              Result candidate = assess(
                bgr,
                registeredQuad,
                false,
                registered,
                p
              );
              if (candidate.ok) {
                candidate.roi = true;
                r = candidate;
              }
            }
          }
        }
      }
      if (!live && !r.ok && expected != null) {
        Result local = retryRoi(bgr, expected, p);
        if (local != null && local.ok) r = local;
      }
      if (!r.ok && geometryFailure(r)) {
        Result recovered = recover(bgr, live, expected, p);
        if (recovered != null) r = recovered;
      }
      // Manual capture is independent. Retry center crops only when full
      // inference has no reliable quad (never override a valid-shape
      // page that failed the fold, obstruction, light or sharpness guard).
      if (!live && !r.ok && expected == null && r.q == null) {
        Result best = null;
        boolean ambiguous = false;
        int w = bgr.cols(),
          h = bgr.rows();
        for (double fraction : new double[] { .86, .70 }) {
          int rw = (int) (w * fraction),
            rh = (int) (h * fraction);
          Result candidate = detectInBox(
            bgr,
            new Rect((w - rw) / 2, (h - rh) / 2, rw, rh),
            null,
            p
          );
          if (
            candidate != null &&
            candidate.ok &&
            new Boundary.Gray(bgr, p).evidence(candidate.q).enough()
          ) {
            if (
              best != null && shift(best.norm, candidate.norm) > .065
            ) ambiguous = true;
            if (best == null || candidate.area > best.area) best = candidate;
          }
        }
        if (best != null && !ambiguous) r = best;
      }
      if (r.ok && !live && file != null) {
        if (accepted != null) accepted.accept(r);
        int[] size = MediaBounds.fit(r.width, r.height);
        Mat out = warp(bgr, r.q, size[0], size[1], p);
        if (!Imgcodecs.imwrite(file, out)) throw new java.io.IOException("PNG");
      }
      return r;
    } finally {
      if (live) {
        if (r != null && r.ok) misses = 0;
        // One absent detection is a short gap, not a page/scene change.
        // A later capture still requires a fresh validated frame.
        else if (
          r == null || r.norm != null || count == 0 || ++misses > 1
        ) reset(false);
      }
    }
  }

  public void close() throws OrtException {
    reset(true);
    ort.close();
  }
}
