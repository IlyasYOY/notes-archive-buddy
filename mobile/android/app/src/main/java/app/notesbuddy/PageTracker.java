package app.notesbuddy;

import java.util.*;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import org.opencv.video.Video;

/** Bridge short detector dropouts from the last measured page. Predictions
 * are display-only and never become the reference for another prediction. */
final class PageTracker {

  private static final int LIMIT_MS = 420;
  private byte[] previous;
  private int width, height;
  private Point[] outline;
  private long measured;

  void clear() {
    outline = null;
  }

  void remember(Mat gray, Point[] corners, long now, Vision.Pool p) {
    width = gray.cols();
    height = gray.rows();
    Mat small = sample(gray, p);
    if (previous == null || previous.length != small.total()) previous = new byte[(int) small.total()];
    small.get(0, 0, previous);
    outline = corners;
    measured = now;
  }

  private Mat sample(Mat gray, Vision.Pool p) {
    Mat resized = p.mat();
    Imgproc.resize(gray, resized, new Size(width / 2, height / 2), 0, 0, Imgproc.INTER_AREA);
    return resized;
  }

  Point[] follow(Mat gray, long now, Vision.Pool p) {
    if (
      outline == null || now - measured > LIMIT_MS || width != gray.cols() || height != gray.rows()
    ) return null;
    Mat current = sample(gray, p),
      source = p.keep(new Mat(current.size(), CvType.CV_8U));
    source.put(0, 0, previous);
    Point[] corners = Arrays.stream(outline)
      .map(q -> new Point(q.x * .5, q.y * .5))
      .toArray(Point[]::new);
    Mat mask = p.keep(Mat.zeros(source.size(), CvType.CV_8U));
    Imgproc.fillConvexPoly(mask, p.keep(new MatOfPoint(corners)), Scalar.all(255));
    // Compensate camera auto-exposure inside the last measured outline.
    // Keep the original contrast test for correspondence errors.
    double before = Core.mean(source, mask).val[0];
    double after = Core.mean(current, mask).val[0];
    if (after < 8 || after < before * .55 || after > before * 1.8) return null;
    if (Math.abs(before - after) > 3) current.convertTo(current, -1, before / after);
    MatOfPoint features = p.keep(new MatOfPoint());
    Imgproc.goodFeaturesToTrack(source, features, 72, .018, 8, mask);
    if (features.rows() < 8) return null;
    MatOfPoint2f a = p.keep(new MatOfPoint2f(features.toArray())),
      b = p.keep(new MatOfPoint2f()),
      back = p.keep(new MatOfPoint2f());
    MatOfByte ok = p.keep(new MatOfByte()),
      reverse = p.keep(new MatOfByte());
    MatOfFloat error = p.keep(new MatOfFloat());
    Video.calcOpticalFlowPyrLK(source, current, a, b, ok, error, new Size(15, 15), 1);
    Video.calcOpticalFlowPyrLK(
      current,
      source,
      b,
      back,
      reverse,
      p.keep(new MatOfFloat()),
      new Size(15, 15),
      1
    );
    Point[] start = a.toArray(),
      end = b.toArray(),
      check = back.toArray();
    byte[] valid = ok.toArray(),
      returned = reverse.toArray();
    float[] loss = error.toArray();
    List<Point> from = new ArrayList<>(),
      to = new ArrayList<>();
    for (int i = 0; i < start.length; i++) {
      if (
        valid[i] == 0 || returned[i] == 0 || loss[i] > 20 || Vision.dist(start[i], check[i]) > 1.5
      ) continue;
      from.add(start[i]);
      to.add(end[i]);
    }
    if (from.size() < Math.max(7, start.length * .45)) return null;
    a.fromList(from);
    b.fromList(to);
    Mat inliers = p.mat();
    Mat transform = p.keep(Calib3d.estimateAffinePartial2D(a, b, inliers));
    if (transform.empty() || Core.countNonZero(inliers) < Math.max(6, from.size() * .75)) return null;
    MatOfPoint2f result = p.keep(new MatOfPoint2f());
    Core.transform(p.keep(new MatOfPoint2f(corners)), result, transform);
    Point[] prediction = result.toArray();
    for (int i = 0; i < 4; i++) {
      Point q = prediction[i];
      q.x *= 2;
      q.y *= 2;
      if (
        q.x < 2 ||
        q.y < 2 ||
        q.x > width - 3 ||
        q.y > height - 3 ||
        Vision.dist(q, outline[i]) > .12 * Math.max(width, height)
      ) return null;
    }
    return prediction;
  }
}
