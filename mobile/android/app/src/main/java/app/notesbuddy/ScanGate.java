package app.notesbuddy;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

/** Decides when a measured sheet is stable, new and ready for a single exposure. */
final class ScanGate {

  enum Stage {
    SEARCH,
    DARK,
    CONTRAST,
    EDGES,
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
    BLOCKED,
    BLUR,
    HOLD,
    TRACKING,
    CONFIRMING,
    MANUAL_READY,
    PROCESSING,
    CAPTURED,
    SAVED,
    DUPLICATE,
    CAMERA_ERROR,
    SHOT_ERROR,
  }

  // Compare local ink, not average paper brightness. A changed paragraph
  // should count even when the rest of both sheets is blank.
  static byte[] signature(Mat page, Vision.Pool p) {
    Mat small = p.mat(),
      base = p.mat();
    Imgproc.resize(page, small, new Size(96, 96), 0, 0, Imgproc.INTER_AREA);
    Imgproc.GaussianBlur(small, base, new Size(9, 9), 2);
    Core.subtract(base, small, small);
    Imgproc.threshold(small, small, 6, 255, Imgproc.THRESH_TOZERO);
    byte[] result = new byte[96 * 96];
    small.get(0, 0, result);
    return result;
  }

  static boolean similar(byte[] a, byte[] b) {
    if (a == null || b == null) return false;
    try (Vision.Pool p = new Vision.Pool()) {
      return similar(a, b, strokes(b, p), p);
    }
  }

  private static int rotatedIndex(int turn, int x, int y) {
    return switch (turn) {
      case 0 -> y * 96 + x;
      case 1 -> (95 - x) * 96 + y;
      case 2 -> (95 - y) * 96 + 95 - x;
      default -> x * 96 + 95 - y;
    };
  }

  private static double blockAgreement(byte[] a, byte[] b, int turn, int dx, int dy, int left, int top) {
    int aa = 0,
      bb = 0,
      ab = 0;
    for (int y = top; y < top + 11; y++) for (int x = left; x < left + 11; x++) {
      if (Math.abs(x - 48) < 3) continue;
      int u = Math.min(55, a[y * 96 + x] & 255);
      int v = Math.min(55, b[rotatedIndex(turn, x + dx, y + dy)] & 255);
      aa += u * u;
      bb += v * v;
      ab += u * v;
    }
    // Blank or faint blocks give no evidence either way.
    return aa + bb < 16000 ? Double.NaN : (2.0 * ab) / (aa + bb);
  }

  // A shared journal template can dominate the page score. Require several
  // well-aligned blocks and changes that persist under slight local shifts.
  private static boolean changedEntries(byte[] a, byte[] b, int turn, int dx, int dy) {
    int changes = 0,
      aligned = 0;
    for (int top = 4; top < 92; top += 11) for (int left = 4; left < 92; left += 11) {
      double agreement = blockAgreement(a, b, turn, dx, dy, left, top);
      if (agreement > .92) aligned++;
      if (agreement < .65) {
        boolean different = true;
        for (int i = -1; i <= 1 && different; i++) for (int j = -1; j <= 1; j++) {
          if (blockAgreement(a, b, turn, dx + i, dy + j, left, top) >= .65) {
            different = false;
            break;
          }
        }
        if (different) changes++;
      }
    }
    return aligned >= 4 && changes >= 2 && aligned >= changes;
  }

  private static boolean similar(byte[] a, byte[] b, Mat ink, Vision.Pool p) {
    for (int turn = 0; turn < 4; turn++) {
      double best = 0;
      int shiftX = 0,
        shiftY = 0;
      for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) {
        int ab = 0,
          aa = 0,
          bb = 0;
        for (int y = 4; y < 92; y++) for (int x = 4; x < 92; x++) {
          if (Math.abs(x - 48) < 3) continue;
          int u = Math.min(55, a[96 * y + x] & 255);
          int v = Math.min(55, b[rotatedIndex(turn, x + dx, y + dy)] & 255);
          aa += u * u;
          bb += v * v;
          ab += u * v;
        }
        if (aa + bb < 3500) return true;
        double score = (2.0 * ab) / (aa + bb);
        if (score > best) {
          best = score;
          shiftX = dx;
          shiftY = dy;
        }
      }
      if (best > .66) return !changedEntries(a, b, turn, shiftX, shiftY);
    }
    return matches(a, ink, .80, false, p);
  }

  static final int HOLD_MS = 320,
    MAX_GAP_MS = 600,
    PAGE_TURN_MS = 1500;

  // Time here is confirmed by measurements. No time passes while tracking.
  record Reading(Stage stage, Point[] corners, long heldMs, Restart restart) {
    Reading(Stage stage, Point[] corners, long heldMs) {
      this(stage, corners, heldMs, null);
    }

    Reading(Stage stage) {
      this(stage, null, 0);
    }
  }

  private byte[] last, candidate;
  private long resumeAt;
  private byte[] anchor;
  private Point[] target;
  private long heldMs, prior;
  private int count;
  private final PageTracker tracker = new PageTracker();
  private boolean paused;

  // The archive confirms a whole capture, including both leaves of a spread.
  // Keep the deadline and duplicate check across rotation and tracking resets.
  void saved(long now) {
    last = candidate;
    resumeAt = now + PAGE_TURN_MS;
  }

  void allowRetake() {
    last = null;
    reset();
  }

  void reset() {
    tracker.clear();
    paused = false;
    anchor = null;
    heldMs = 0;
    count = 0;
  }

  // Match the layout of strokes on the rectified sheet, allowing for a
  // small shift in the detected margin. Normalized correlation compensates
  // for exposure. Compare to the first frame to avoid drifting across pages.
  private static Mat strokes(byte[] ink, Vision.Pool p) {
    Mat image = p.keep(new Mat(96, 96, CvType.CV_8U));
    image.put(0, 0, ink);
    Mat inside = p.keep(image.submat(4, 92, 4, 92));
    Mat smooth = p.mat();
    Imgproc.threshold(inside, smooth, 55, 55, Imgproc.THRESH_TRUNC);
    Imgproc.GaussianBlur(smooth, smooth, new Size(7, 7), 1.25);
    return smooth;
  }

  private static boolean matches(
    byte[] reference,
    Mat current,
    double threshold,
    boolean allowBlank,
    Vision.Pool p
  ) {
    Mat original = strokes(reference, p);
    Mat template = p.keep(original.submat(4, 84, 4, 84));
    // TM_CCOEFF_NORMED returns 1 for a constant template. A blank
    // centre cannot establish identity across an interruption.
    if (Vision.deviation(template, p) < .1) {
      return allowBlank && Core.norm(original, current, Core.NORM_INF) <= 3;
    }
    Mat scores = p.mat();
    Imgproc.matchTemplate(current, template, scores, Imgproc.TM_CCOEFF_NORMED);
    return Core.minMaxLoc(scores).maxVal >= threshold;
  }

  enum Restart {
    START,
    GAP,
    MOTION,
    CONTENT,
  }

  private Restart restart(Point[] corners, Mat ink, long now, double limit, Vision.Pool p) {
    if (anchor == null) return Restart.START;
    if (now <= prior || now - prior > MAX_GAP_MS) return Restart.GAP;
    for (int i = 0; i < 4; i++) if (Vision.dist(target[i], corners[i]) > limit) return Restart.MOTION;
    return matches(anchor, ink, paused ? .8 : .67, !paused, p) ? null : Restart.CONTENT;
  }

  // Use the same scale for the fixed-size morphology kernels as on the full photo.
  private Point[] outline(Mat gray, int range, Vision.Pool pool) {
    double scale = (double) Vision.OUTLINE_SIZE / Math.max(gray.cols(), gray.rows());
    if (scale == 1) return Vision.outline(gray, range);
    Mat normalized = pool.mat();
    Imgproc.resize(
      gray,
      normalized,
      new Size(),
      scale,
      scale,
      scale < 1 ? Imgproc.INTER_AREA : Imgproc.INTER_LINEAR
    );
    Point[] points = Vision.outline(normalized, range);
    if (points != null) for (Point point : points) {
      point.x /= scale;
      point.y /= scale;
    }
    return points;
  }

  // Only name an edge when one large, bright paper region crosses that
  // boundary alone. A wall touching several edges tells us very little.
  private Stage missingEdge(Mat gray, int range, Vision.Pool p) {
    if (Core.mean(gray).val[0] < 45) return Stage.DARK;
    if (range < 32) return Stage.CONTRAST;
    Mat mask = p.mat();
    Imgproc.resize(gray, mask, new Size(80, 60), 0, 0, Imgproc.INTER_AREA);
    Imgproc.threshold(mask, mask, 0, 255, Imgproc.THRESH_OTSU);
    List<MatOfPoint> regions = new ArrayList<>();
    Imgproc.findContours(mask, regions, p.mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
    for (MatOfPoint c : regions) p.keep(c);
    for (MatOfPoint c : regions) {
      double area = Imgproc.contourArea(c);
      if (area < mask.total() * .24) continue;
      Rect box = Imgproc.boundingRect(c);
      if (area < box.area() * .72) continue;
      boolean left = box.x == 0,
        top = box.y == 0,
        right = box.x + box.width == 80,
        bottom = box.y + box.height == 60;
      if ((left ? 1 : 0) + (top ? 1 : 0) + (right ? 1 : 0) + (bottom ? 1 : 0) == 1) return left
        ? Stage.LEFT
        : right
          ? Stage.RIGHT
          : top
            ? Stage.TOP
            : Stage.BOTTOM;
      if (area > mask.total() * .75) return Stage.CONTRAST;
    }
    return Stage.EDGES;
  }

  Reading inspect(Mat gray, long now) {
    if (now < resumeAt) return new Reading(Stage.SAVED);
    try (Vision.Pool p = new Vision.Pool()) {
      int range = Vision.range(gray, p);
      Point[] corners = outline(gray, range, p);
      if (corners == null) {
        Point[] estimate = anchor == null ? null : tracker.follow(gray, now, p);
        if (estimate != null) {
          paused = true;
          return new Reading(Stage.TRACKING, estimate, heldMs);
        }
        reset();
        return new Reading(missingEdge(gray, range, p));
      }
      Mat page = Vision.warp(gray, corners, p),
        lap = p.mat();
      if (Vision.obstructed(page, p)) {
        reset();
        return new Reading(Stage.BLOCKED);
      }
      double gain = Math.max(1, Math.min(7, 180. / range));
      Imgproc.Laplacian(page, lap, CvType.CV_32F);
      if (Vision.deviation(lap, p) * gain < 4) {
        reset();
        return new Reading(Stage.BLUR, corners, 0);
      }
      if (gain > 1) page.convertTo(page, -1, gain, 165 - Core.mean(page).val[0] * gain);
      byte[] next = signature(page, p);
      Mat ink = strokes(next, p);
      if (last != null && similar(last, next, ink, p)) {
        reset();
        return new Reading(Stage.DUPLICATE, corners, 0);
      }
      Restart reason = restart(corners, ink, now, .075 * Math.max(gray.cols(), gray.rows()), p);
      if (reason != null) {
        anchor = next;
        heldMs = 0;
        count = 1;
      } else if (paused) {
        // First fresh measurement confirms identity. Require another
        // stable measurement before firing, even if the bar was full.
        count = 2;
      } else {
        heldMs += now - prior;
        count++;
      }
      paused = false;
      target = corners;
      prior = now;
      candidate = next;
      if (count < 3 || heldMs < HOLD_MS) {
        tracker.remember(gray, corners, now, p);
        return new Reading(Stage.HOLD, corners, heldMs, reason);
      }
      reset();
      return new Reading(Stage.PROCESSING, corners, HOLD_MS);
    }
  }
}
