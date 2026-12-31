package app.notesbuddy.singlepage;

import static org.opencv.imgproc.Imgproc.*;

import java.util.*;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import org.opencv.features2d.*;

/** Match only distributed, distinctive features within the selected preview page.
 * No descriptors are saved. An unverified crop or repeated notebook rules cannot map a page. */
final class Registration {

  static final int MAX = 1250;

  static final class Snapshot {

    final int w, h;
    final byte[] gray;
    final double[] page;

    Snapshot(int w, int h, byte[] gray, double[] page) {
      this.w = w;
      this.h = h;
      this.gray = gray;
      this.page = page.clone();
    }
  }

  static Snapshot snapshot(Mat bgr, double[] q, Engine.Pool p) {
    Mat gray = p.newMat(),
      scaled = p.newMat();
    cvtColor(bgr, gray, COLOR_BGR2GRAY);
    double scale = Math.min(
      1.,
      MAX / (double) Math.max(gray.cols(), gray.rows())
    );
    resize(gray, scaled, new Size(), scale, scale, INTER_AREA);
    byte[] data = new byte[(int) scaled.total()];
    scaled.get(0, 0, data);
    return new Snapshot(scaled.cols(), scaled.rows(), data, q);
  }

  static final class Match {

    final double[] norm;
    final int inliers;
    final double fraction, coverage, error;
    final boolean distributed;

    Match(double[] n, int i, double f, double c, double e, boolean d) {
      norm = n;
      inliers = i;
      fraction = f;
      coverage = c;
      error = e;
      distributed = d;
    }
  }

  private static MatOfPoint polygon(double[] n, int w, int h, Engine.Pool p) {
    Point[] q = new Point[4];
    for (int i = 0; i < 4; i++) q[i] = new Point(
      n[2 * i] * w,
      n[2 * i + 1] * h
    );
    return p.add(new MatOfPoint(q));
  }

  private static final class Feature {

    MatOfKeyPoint kp;
    Mat desc;
  }

  private static Feature features(ORB orb, Mat image, Mat mask, Engine.Pool p) {
    Feature f = new Feature();
    f.kp = p.add(new MatOfKeyPoint());
    f.desc = p.newMat();
    orb.detectAndCompute(image, mask, f.kp, f.desc);
    return f;
  }

  private static Map<Integer, DMatch> reliable(
    BFMatcher matcher,
    Mat a,
    Mat b
  ) {
    List<MatOfDMatch> list = new ArrayList<>();
    Map<Integer, DMatch> out = new HashMap<>();
    try {
      matcher.knnMatch(a, b, list, 2);
      for (MatOfDMatch item : list) {
        DMatch[] m = item.toArray();
        if (
          m.length == 2 &&
          m[0].distance < .76 * m[1].distance &&
          m[0].distance <= 65
        ) out.put(m[0].queryIdx, m[0]);
      }
    } finally {
      for (MatOfDMatch item : list) item.release();
    }
    return out;
  }

  static Match find(Snapshot snap, Mat still, Engine.Pool p) {
    if (snap == null) return null;
    Mat a = p.add(new Mat(snap.h, snap.w, CvType.CV_8UC1));
    a.put(0, 0, snap.gray);
    Mat b = p.newMat(),
      gray = p.newMat();
    cvtColor(still, gray, COLOR_BGR2GRAY);
    double scale = Math.min(
      1.,
      MAX / (double) Math.max(gray.cols(), gray.rows())
    );
    resize(gray, b, new Size(), scale, scale, INTER_AREA);
    Mat mask = p.add(Mat.zeros(a.size(), CvType.CV_8UC1));
    fillConvexPoly(
      mask,
      polygon(snap.page, snap.w, snap.h, p),
      new Scalar(255)
    );
    // Remove page outline and adjacent/background features from matching.
    Mat kernel = p.add(getStructuringElement(MORPH_RECT, new Size(17, 17)));
    erode(mask, mask, kernel);
    ORB orb = ORB.create(2400, 1.18f, 10, 24, 0, 2, ORB.HARRIS_SCORE, 31, 10);
    BFMatcher matcher = BFMatcher.create(Core.NORM_HAMMING, false);
    try {
      Feature f = features(orb, a, mask, p),
        g = features(orb, b, p.newMat(), p);
      if (f.desc.rows() < 24 || g.desc.rows() < 24) return null;
      Map<Integer, DMatch> forward = reliable(matcher, f.desc, g.desc),
        back = reliable(matcher, g.desc, f.desc);
      KeyPoint[] x = f.kp.toArray(),
        y = g.kp.toArray();
      List<Point> u = new ArrayList<>(),
        v = new ArrayList<>();
      for (DMatch m : forward.values()) {
        DMatch z = back.get(m.trainIdx);
        if (z != null && z.trainIdx == m.queryIdx) {
          u.add(x[m.queryIdx].pt);
          v.add(y[m.trainIdx].pt);
        }
      }
      if (u.size() < 18) return null;
      MatOfPoint2f src = p.add(new MatOfPoint2f()),
        dst = p.add(new MatOfPoint2f());
      src.fromList(u);
      dst.fromList(v);
      Mat inlier = p.newMat(),
        H = p.add(
          Calib3d.findHomography(
            src,
            dst,
            Calib3d.RANSAC,
            3.0,
            inlier,
            1400,
            .995
          )
        );
      if (H.empty()) return null;
      byte[] good = new byte[u.size()];
      inlier.get(0, 0, good);
      int n = 0;
      double minx = 1,
        miny = 1,
        maxx = 0,
        maxy = 0;
      int cells = 0;
      MatOfPoint2f page = p.add(new MatOfPoint2f());
      page.fromArray(
        new Point(snap.page[0] * snap.w, snap.page[1] * snap.h),
        new Point(snap.page[2] * snap.w, snap.page[3] * snap.h),
        new Point(snap.page[4] * snap.w, snap.page[5] * snap.h),
        new Point(snap.page[6] * snap.w, snap.page[7] * snap.h)
      );
      MatOfPoint2f unit = p.add(
        new MatOfPoint2f(
          new Point(0, 0),
          new Point(1, 0),
          new Point(1, 1),
          new Point(0, 1)
        )
      );
      Mat toUnit = p.add(getPerspectiveTransform(page, unit));
      MatOfPoint2f uv = p.add(new MatOfPoint2f()),
        mapped = p.add(new MatOfPoint2f());
      Core.perspectiveTransform(src, uv, toUnit);
      Core.perspectiveTransform(src, mapped, H);
      Point[] normalized = uv.toArray(),
        projected = mapped.toArray();
      double err = 0;
      for (int i = 0; i < good.length; i++) if (good[i] != 0) {
        n++;
        Point pt = normalized[i];
        minx = Math.min(minx, pt.x);
        maxx = Math.max(maxx, pt.x);
        miny = Math.min(miny, pt.y);
        maxy = Math.max(maxy, pt.y);
        int cx = Math.max(0, Math.min(2, (int) (pt.x * 3))),
          cy = Math.max(0, Math.min(2, (int) (pt.y * 3)));
        cells |= 1 << (cx + 3 * cy);
        err += Engine.length(projected[i], v.get(i));
      }
      double coverage = (maxx - minx) * (maxy - miny),
        fraction = n / (double) good.length;
      boolean distributed =
        maxx - minx >= .42 &&
        maxy - miny >= .45 &&
        coverage >= .22 &&
        Integer.bitCount(cells) >= 5;
      // A short handwritten entry may contain features at the top only.
      // Such a match cannot extrapolate a crop, but can corroborate a
      // separately detected full page with a tight detector alignment.
      boolean sparse =
        n >= 60 &&
        fraction >= .72 &&
        maxx - minx >= .40 &&
        maxy - miny >= .12 &&
        Integer.bitCount(cells) >= 3 &&
        err / n <= 1.6;
      if (
        n < 18 || fraction < .56 || (!distributed && !sparse) || err / n > 2.5
      ) return null;
      MatOfPoint2f dstPage = p.add(new MatOfPoint2f());
      Core.perspectiveTransform(page, dstPage, H);
      Point[] q = dstPage.toArray();
      double[] norm = new double[8];
      for (int i = 0; i < 4; i++) {
        norm[2 * i] = q[i].x / b.cols();
        norm[2 * i + 1] = q[i].y / b.rows();
        if (
          !Double.isFinite(norm[2 * i]) ||
          !Double.isFinite(norm[2 * i + 1]) ||
          norm[2 * i] < -.03 ||
          norm[2 * i] > 1.03 ||
          norm[2 * i + 1] < -.03 ||
          norm[2 * i + 1] > 1.03
        ) return null;
      }
      if (
        !isContourConvex(polygon(norm, b.cols(), b.rows(), p)) ||
        Math.abs(contourArea(polygon(norm, b.cols(), b.rows(), p), true)) <
        .14 * b.total()
      ) return null;
      // Preserve upright corner winding; forbid flips/reflections.
      if (
        contourArea(polygon(norm, b.cols(), b.rows(), p), true) *
          contourArea(polygon(snap.page, a.cols(), a.rows(), p), true) <=
        0
      ) return null;
      return new Match(norm, n, fraction, coverage, err / n, distributed);
    } finally {
      matcher.clear();
      orb.clear();
    }
  }
}
