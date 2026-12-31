package app.notesbuddy.singlepage;

import static org.opencv.imgproc.Imgproc.*;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgproc.CLAHE;

/** Bounded fallback. All candidate edges are checked on original luminance,
 * never just on an enhanced mask or the model's raw confidence. */
final class Boundary {

  static Mat enhance(Mat bgr, Engine.Pool p, boolean strong) {
    Mat lab = p.newMat(),
      l = p.newMat();
    cvtColor(bgr, lab, COLOR_BGR2Lab);
    List<Mat> channels = new ArrayList<>();
    Core.split(lab, channels);
    for (Mat c : channels) p.add(c);
    CLAHE clahe = createCLAHE(strong ? 3.0 : 1.8, new Size(8, 8));
    try {
      clahe.apply(channels.get(0), l);
      channels.set(0, l);
      Core.merge(channels, lab);
      Mat out = p.newMat();
      cvtColor(lab, out, COLOR_Lab2BGR);
      return out;
    } finally {
      clahe.collectGarbage();
      clahe.clear();
    }
  }

  static final class Evidence {

    final double[] sides;
    final double min, mean;
    final int strong;

    Evidence(double[] s) {
      sides = s;
      double a = 1,
        m = 0;
      int n = 0;
      for (double v : s) {
        a = Math.min(a, v);
        m += v * .25;
        if (v >= .62) n++;
      }
      min = a;
      mean = m;
      strong = n;
    }

    boolean enough() {
      return min >= .31 && mean >= .51 && strong >= 2;
    }

    boolean strict() {
      return min >= .42 && mean >= .60 && strong >= 3;
    }
  }

  static final class Gray {

    final int w, h;
    final byte[] pixel;
    final double scale;

    Gray(Mat image, Engine.Pool p) {
      Mat g = p.newMat(),
        s = p.newMat();
      cvtColor(image, g, COLOR_BGR2GRAY);
      scale = Math.min(1., 940. / Math.max(g.cols(), g.rows()));
      resize(g, s, new Size(), scale, scale, INTER_AREA);
      GaussianBlur(s, s, new Size(3, 3), .65);
      w = s.cols();
      h = s.rows();
      pixel = new byte[w * h];
      s.get(0, 0, pixel);
    }

    double value(double x, double y) {
      int a = (int) Math.round(x),
        b = (int) Math.round(y);
      if (a < 0 || a >= w || b < 0 || b >= h) return Double.NaN;
      return pixel[b * w + a] & 255;
    }

    // Score a continuous, coherent edge, not a handful of character strokes.
    // A short thin rule without a broad two-sided change is weak evidence.
    double edge(Point a, Point b) {
      double ax = a.x * scale,
        ay = a.y * scale,
        bx = b.x * scale,
        by = b.y * scale,
        len = Math.hypot(bx - ax, by - ay);
      if (len < 45) return 0;
      double tx = (bx - ax) / len,
        ty = (by - ay) / len,
        nx = -ty,
        ny = tx;
      int range = Math.max(3, (int) (Math.min(w, h) * .024)),
        n = 26;
      int good = 0,
        positive = 0,
        negative = 0,
        wide = 0;
      double[] offsets = new double[n];
      int used = 0;
      for (int k = 0; k < n; k++) {
        double t = .10 + (.80 * k) / (n - 1),
          x = ax + t * (bx - ax),
          y = ay + t * (by - ay);
        double best = 0,
          sign = 0,
          offset = 0,
          broad = 0,
          rank = -1;
        for (int d = -range; d <= range; d++) {
          double sum = 0,
            s1 = 0,
            s2 = 0;
          for (int z = -2; z <= 2; z++) {
            double xx = x + z * tx,
              yy = y + z * ty;
            double v1 = value(xx + (d - 3) * nx, yy + (d - 3) * ny),
              v2 = value(xx + (d + 3) * nx, yy + (d + 3) * ny);
            double a1 = value(xx + (d - 7) * nx, yy + (d - 7) * ny),
              a2 = value(xx + (d + 7) * nx, yy + (d + 7) * ny);
            if (!Double.isFinite(v1 + v2 + a1 + a2)) {
              sum = Double.NaN;
              break;
            }
            sum += v2 - v1;
            s1 += a1;
            s2 += a2;
          }
          if (!Double.isFinite(sum)) continue;
          double g = sum / 5,
            bd = (s2 - s1) / 5;
          double score =
            Math.abs(g) * .45 +
            (Math.signum(g) == Math.signum(bd) ? Math.abs(bd) * .55 : 0);
          if (score > rank) {
            rank = score;
            best = g;
            sign = Math.signum(g);
            offset = d;
            broad = bd;
          }
        }
        if (
          Math.abs(best) >= 3.5 &&
          Math.abs(broad) >= 2.5 &&
          Math.signum(broad) == sign
        ) {
          good++;
          if (sign > 0) positive++;
          else negative++;
          offsets[used++] = offset;
          if (Math.signum(broad) == sign && Math.abs(broad) >= 3.5) wide++;
        }
      }
      if (good < 8) return 0;
      Arrays.sort(offsets, 0, used);
      double med = offsets[used / 2];
      int aligned = 0;
      for (int i = 0; i < used; i++) if (
        Math.abs(offsets[i] - med) <= Math.max(3, range * .48)
      ) aligned++;
      double coherent = Math.max(positive, negative) / (double) good;
      return (
        (good / (double) n) *
        (.32 + .26 * coherent + (.20 * aligned) / good + (.22 * wide) / good)
      );
    }

    Evidence evidence(Point[] q) {
      double[] s = new double[4];
      for (int i = 0; i < 4; i++) s[i] = edge(q[i], q[(i + 1) % 4]);
      return new Evidence(s);
    }
  }

  // Directional ink evidence independent of the outer page shape.
  // The four-edge geometry alone cannot distinguish a sideways page
  // from a seamless two-page spread. Abstain on blank/grid/weak evidence.
  // 1 = horizontal rows, 2 = vertical rows (sideways writing), 0 = unknown.
  static int inkAxis(Mat gray, Engine.Pool p) {
    Mat small = p.newMat(),
      ink = p.newMat(),
      rows = p.newMat(),
      cols = p.newMat();
    resize(gray, small, new Size(224, 224), 0, 0, INTER_AREA);
    Mat interior = p.add(small.submat(18, 206, 18, 206));
    GaussianBlur(interior, ink, new Size(0, 0), 4);
    Core.subtract(ink, interior, ink);
    threshold(ink, ink, 22, 1, THRESH_BINARY);
    Core.reduce(ink, rows, 1, Core.REDUCE_AVG, CvType.CV_32F);
    Core.reduce(ink, cols, 0, Core.REDUCE_AVG, CvType.CV_32F);
    double horizontal = projection(rows),
      vertical = projection(cols);
    if (horizontal > Math.max(.06, 1.65 * vertical)) return 1;
    if (vertical > Math.max(.06, 1.65 * horizontal)) return 2;
    return 0;
  }

  private static double projection(Mat values) {
    float[] data = new float[(int) values.total()];
    values.get(0, 0, data);
    double sum = 0,
      squares = 0;
    int runs = 0,
      first = -1,
      last = -1,
      gap = 4;
    for (int i = 0; i < data.length; i++) {
      float v = data[i];
      sum += v;
      squares += v * v;
      if (v >= .045) {
        if (gap >= 3) runs++;
        if (first < 0) first = i;
        last = i;
        gap = 0;
      } else gap++;
    }
    // Multiple separated bands, distributed over the page, not one crease
    // or printed margin. A continuous grid often remains ambiguous.
    if (runs < 4 || last - first < data.length * .28) return 0;
    double mean = sum / data.length;
    return Math.sqrt(Math.max(0, squares / data.length - mean * mean));
  }

  static boolean ruleGap(Mat g, Engine.Pool p) {
    Mat s = p.newMat(),
      d = p.newMat();
    resize(g, s, new Size(320, 420), 0, 0, INTER_AREA);
    blur(s, s, new Size(9, 1));
    Sobel(s, d, CvType.CV_32F, 0, 1, 3, .25, 0);
    float[] raw = new float[320 * 420];
    d.get(0, 0, raw);
    for (int x = 64; x <= 258; x += 2) {
      int hits = 0,
        absences = 0;
      double leftEnergy = 0,
        rightEnergy = 0,
        midEnergy = 0;
      int last = -20;
      for (int y = 35; y < 385; y++) {
        double a = 0,
          b = 0,
          c = 0;
        for (int z = -3; z <= 3; z++) {
          a += Math.abs(raw[y * 320 + x - 17 + z]);
          b += Math.abs(raw[y * 320 + x + 17 + z]);
          c += Math.abs(raw[y * 320 + x + z]);
        }
        a /= 7;
        b /= 7;
        c /= 7;
        leftEnergy += a;
        rightEnergy += b;
        midEnergy += c;
        if (a >= 2.2 && b >= 2.2 && y - last >= 6) {
          hits++;
          last = y;
          if (c < .48 * Math.min(a, b)) absences++;
        }
      }
      // Two ruled surfaces with a long break at the same interior x.
      // Used only for wider candidate quads. Ordinary ink/printed margin
      // does not trigger without repeated interrupted horizontal rules.
      if (
        hits >= 8 &&
        absences >= hits * .67 &&
        midEnergy < .58 * Math.min(leftEnergy, rightEnergy)
      ) return true;
    }
    return false;
  }

  static final class Line {

    final Point a, b;
    final double center, length;

    Line(Point a, Point b, boolean vertical) {
      this.a = a;
      this.b = b;
      length = Engine.length(a, b);
      center = vertical ? (a.x + b.x) * .5 : (a.y + b.y) * .5;
    }
  }

  static Point cross(Line a, Line b) {
    double x1 = a.a.x,
      y1 = a.a.y,
      x2 = a.b.x,
      y2 = a.b.y,
      x3 = b.a.x,
      y3 = b.a.y,
      x4 = b.b.x,
      y4 = b.b.y;
    double den = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4);
    if (Math.abs(den) < 1e-6) return null;
    return new Point(
      ((x1 * y2 - y1 * x2) * (x3 - x4) - (x1 - x2) * (x3 * y4 - y3 * x4)) / den,
      ((x1 * y2 - y1 * x2) * (y3 - y4) - (y1 - y2) * (x3 * y4 - y3 * x4)) / den
    );
  }

  static List<Line> limited(List<Line> source, double min, double max) {
    source.sort(Comparator.comparingDouble((Line l) -> -l.length));
    List<Line> out = new ArrayList<>();
    for (Line l : source) {
      if (l.center < min || l.center > max) continue;
      boolean near = false;
      for (Line v : out)
        if (Math.abs(v.center - l.center) < 9) {
          near = true;
          break;
        }
      if (!near) out.add(l);
      if (out.size() == 5) break;
    }
    return out;
  }

  /** At most five lines per side, rank geometry before expensive edge sampling. */
  static List<Point[]> lines(
    Mat enhanced,
    Gray gray,
    double sx,
    double sy,
    Engine.Pool p
  ) {
    Mat b = p.newMat(),
      g = p.newMat(),
      edge = p.newMat(),
      raw = p.newMat();
    double scale = Math.min(
      1.,
      760. / Math.max(enhanced.cols(), enhanced.rows())
    );
    resize(enhanced, b, new Size(), scale, scale, INTER_AREA);
    cvtColor(b, g, COLOR_BGR2GRAY);
    GaussianBlur(g, g, new Size(5, 5), 1);
    Canny(g, edge, 18, 54);
    HoughLinesP(
      edge,
      raw,
      1,
      Math.PI / 180,
      40,
      .23 * Math.min(g.cols(), g.rows()),
      .045 * Math.min(g.cols(), g.rows())
    );
    List<Line> horiz = new ArrayList<>(),
      vert = new ArrayList<>();
    for (int r = 0; r < raw.rows(); r++) {
      double[] v = raw.get(r, 0);
      if (v == null || v.length < 4) continue;
      double dx = v[2] - v[0],
        dy = v[3] - v[1];
      Point a = new Point(v[0], v[1]),
        z = new Point(v[2], v[3]);
      if (Math.abs(dx) > 2.0 * Math.abs(dy)) horiz.add(new Line(a, z, false));
      else if (Math.abs(dy) > 1.8 * Math.abs(dx)) vert.add(
        new Line(a, z, true)
      );
    }
    int w = g.cols(),
      h = g.rows();
    List<Line> left = limited(vert, .01 * w, .42 * w),
      right = limited(vert, .58 * w, .99 * w);
    List<Line> top = limited(horiz, .01 * h, .36 * h),
      bottom = limited(horiz, .64 * h, .99 * h);
    final class Candidate {

      Point[] q;
      double rank;

      Candidate(Point[] q, double r) {
        this.q = q;
        rank = r;
      }
    }
    List<Candidate> candidates = new ArrayList<>();
    for (Line l : left)
      for (Line r : right)
        for (Line t : top)
          for (Line d : bottom) {
            Point[] q = { cross(l, t), cross(r, t), cross(r, d), cross(l, d) };
            boolean valid = true;
            for (Point pt : q)
              if (
                pt == null ||
                pt.x < .007 * w ||
                pt.x > .993 * w ||
                pt.y < .007 * h ||
                pt.y > .993 * h
              ) {
                valid = false;
                break;
              }
            if (!valid) continue;
            double area = 0;
            for (int i = 0; i < 4; i++) {
              Point a = q[i],
                z = q[(i + 1) % 4];
              area += a.x * z.y - z.x * a.y;
            }
            area = (Math.abs(area) * .5) / (w * (double) h);
            if (area < .21 || area > .90) continue;
            double ratio =
              (Engine.length(q[0], q[1]) + Engine.length(q[2], q[3])) /
              (Engine.length(q[1], q[2]) + Engine.length(q[3], q[0]));
            if (ratio > 1.04) ratio = 1 / ratio;
            if (ratio < .42 || ratio > 1.04) continue;
            double covered =
              Math.min(1., l.length / Engine.length(q[0], q[3])) +
              Math.min(1., r.length / Engine.length(q[1], q[2])) +
              Math.min(1., t.length / Engine.length(q[0], q[1])) +
              Math.min(1., d.length / Engine.length(q[3], q[2]));
            for (Point pt : q) {
              pt.x = (pt.x / scale) * sx;
              pt.y = (pt.y / scale) * sy;
            }
            candidates.add(new Candidate(q, covered + area * .65));
          }
    candidates.sort(Comparator.comparingDouble((Candidate q) -> -q.rank));
    List<Point[]> out = new ArrayList<>();
    int count = 0;
    for (Candidate c : candidates) {
      if (count++ >= 14) break;
      if (gray.evidence(c.q).strict()) out.add(c.q);
      if (out.size() >= 4) break;
    }
    return out;
  }
}
