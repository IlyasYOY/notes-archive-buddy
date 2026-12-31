package app.notesbuddy.singlepage;

import static org.opencv.imgproc.Imgproc.*;

import java.util.*;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import org.opencv.video.Video;

/** The analysis result is not a shutter ticket: a newer camera frame must
 * corroborate stable page geometry/ink immediately before auto capture. */
final class FreshFrame {

  static final long MAX_ANALYSIS = 800,
    MAX_CANDIDATE = 1000,
    MAX_CONFIRM = 180,
    MAX_UI = 200,
    MAX_UI_TOTAL = 1100;

  static boolean candidate(long started, long completed, long armedAt) {
    return (
      started >= armedAt &&
      completed >= started &&
      completed - started <= MAX_ANALYSIS
    );
  }

  static boolean next(
    long analysedAt,
    long analysedTimestamp,
    long now,
    long newerTimestamp
  ) {
    long elapsed = now - analysedAt;
    if (
      elapsed < 0 ||
      elapsed > MAX_CANDIDATE ||
      analysedTimestamp <= 0 ||
      newerTimestamp <= analysedTimestamp
    ) return false;
    double frameDelta = (newerTimestamp - analysedTimestamp) / 1_000_000.;
    // Timestamps may use a different epoch: only monotonic deltas matter.
    // KEEP_ONLY_LATEST must supply a recent frame rather than queued history.
    return frameDelta <= MAX_CANDIDATE && Math.abs(elapsed - frameDelta) <= 180;
  }

  static boolean canFire(
    long analyzedAt,
    long confirmAt,
    long checkedAt,
    long uiAt
  ) {
    return (
      checkedAt >= confirmAt &&
      checkedAt - confirmAt <= MAX_CONFIRM &&
      uiAt >= checkedAt &&
      uiAt - checkedAt <= MAX_UI &&
      uiAt - analyzedAt <= MAX_UI_TOTAL
    );
  }

  static boolean scene(
    Registration.Snapshot snapshot,
    Mat current,
    byte[] oldIdentity
  ) {
    if (
      snapshot == null ||
      snapshot.gray == null ||
      snapshot.page == null ||
      current.empty()
    ) return false;
    // A camera rotation/crop change must wait for a new full analysis.
    double ar = snapshot.w / (double) snapshot.h,
      br = current.cols() / (double) current.rows();
    if (Math.abs(ar / br - 1) > .012) return false;
    try (Engine.Pool p = new Engine.Pool()) {
      Mat a = p.add(new Mat(snapshot.h, snapshot.w, CvType.CV_8UC1));
      a.put(0, 0, snapshot.gray);
      Mat b = p.newMat();
      cvtColor(current, b, COLOR_BGR2GRAY);
      Point[] first = new Point[4],
        second = new Point[4];
      double cx = 0,
        cy = 0;
      for (int i = 0; i < 4; i++) {
        cx += snapshot.page[i * 2] * .25;
        cy += snapshot.page[i * 2 + 1] * .25;
      }
      for (int i = 0; i < 4; i++) {
        // Exclude a narrow page rim; distinctive ink and ruled features
        // must corroborate, not just the static edge.
        double x = .96 * snapshot.page[i * 2] + .04 * cx,
          y = .96 * snapshot.page[i * 2 + 1] + .04 * cy;
        first[i] = new Point(x * a.cols(), y * a.rows());
        second[i] = new Point(x * b.cols(), y * b.rows());
      }
      Mat pg = Engine.warp(a, first, 240, 320, p),
        cg = Engine.warp(b, second, 240, 320, p);
      // Track on the page, not on static table/background that can hide a page turn.
      // A conservative displacement and strict, unaligned difference prevent firing
      // when the paper is sliding or the caller is still turning the page.
      MatOfPoint kp = p.add(new MatOfPoint());
      goodFeaturesToTrack(pg, kp, 96, .012, 7);
      if (kp.total() < 10) return false;
      MatOfPoint2f start = p.add(new MatOfPoint2f(kp.toArray())),
        end = p.add(new MatOfPoint2f());
      MatOfByte valid = p.add(new MatOfByte());
      MatOfFloat err = p.add(new MatOfFloat());
      Video.calcOpticalFlowPyrLK(
        pg,
        cg,
        start,
        end,
        valid,
        err,
        new Size(15, 15),
        2
      );
      Point[] u = start.toArray(),
        v = end.toArray();
      byte[] ok = valid.toArray();
      float[] errors = err.toArray();
      int kept = 0,
        stable = 0;
      double shift = 0;
      double[] dx = new double[u.length],
        dy = new double[u.length];
      for (int i = 0; i < u.length; i++) if (
        ok[i] != 0 && i < errors.length && errors[i] < 25
      ) {
        dx[kept] = v[i].x - u[i].x;
        dy[kept] = v[i].y - u[i].y;
        kept++;
        double d = Engine.length(u[i], v[i]);
        shift += d;
        if (d <= 4.0) stable++;
      }
      if (
        kept < Math.max(10, u.length * .74) ||
        stable < kept * .84 ||
        shift / kept > 3.5
      ) return false;
      // Correct only a sub-2-pixel residual translation after the strict
      // motion gate. Compare content in the same subpixel sampling grid;
      // this does not authorize moving or reorienting the page.
      Arrays.sort(dx, 0, kept);
      Arrays.sort(dy, 0, kept);
      double mx = dx[kept / 2],
        my = dy[kept / 2];
      if (Math.hypot(mx, my) > 2.0) return false;
      Mat aligned = p.newMat(),
        M = p.add(new Mat(2, 3, CvType.CV_64F));
      M.put(0, 0, 1, 0, -mx, 0, 1, -my);
      warpAffine(
        cg,
        aligned,
        M,
        cg.size(),
        INTER_LINEAR,
        Core.BORDER_REPLICATE
      );
      Mat diff = p.newMat();
      Core.absdiff(pg, aligned, diff);
      if (Core.mean(diff).val[0] > 8.0) return false;
      // Compare the selected leaf's distinctive ink, plus per-tile
      // difference so a partially turning page cannot hide in the average.
      Mat tiled = p.newMat();
      resize(diff, tiled, new Size(6, 8), 0, 0, INTER_AREA);
      byte[] values = new byte[48];
      tiled.get(0, 0, values);
      int changed = 0;
      for (byte val : values) if ((val & 255) > 15) changed++;
      if (changed > 3) return false;
      byte[] ref = Engine.identity(pg, p),
        id = Engine.identity(aligned, p);
      if (Engine.textured(ref) || Engine.textured(id)) {
        if (
          !Engine.textured(ref) ||
          !Engine.textured(id) ||
          Engine.alignedIdentity(ref, id) < .68
        ) return false;
      }
      return true;
    }
  }
}
