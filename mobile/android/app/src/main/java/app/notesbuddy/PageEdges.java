package app.notesbuddy;

import static org.opencv.imgproc.Imgproc.*;

import java.util.*;
import org.opencv.core.*;

/** Recover an open book on a light surface when the paper mask runs off screen.
 * In canonical coordinates the neighbour is on the left and the visible
 * page starts at a notch in the top edge. Reflect/transpose segments, not pixels.
 */
final class PageEdges {

  private record Line(double start, double end, double slope, double offset) {
    double at(double x) {
      return offset + slope * x;
    }

    double length() {
      return end - start;
    }

    double intersect(Line other) {
      return (other.offset + other.slope * offset) / (1 - other.slope * slope);
    }
  }

  private final List<Line> across = new ArrayList<>(),
    upright = new ArrayList<>();
  private final int w, h;
  private final boolean transpose, flipX, flipY;

  private PageEdges(float[] lines, int width, int height, int transform) {
    transpose = (transform & 1) != 0;
    flipX = (transform & 2) != 0;
    flipY = (transform & 4) != 0;
    w = transpose ? height : width;
    h = transpose ? width : height;
    for (int i = 0; i < lines.length; i += 4) {
      int x = i + (transpose ? 1 : 0),
        y = i + (transpose ? 0 : 1);
      double x1 = flipX ? w - 1 - lines[x] : lines[x],
        x2 = flipX ? w - 1 - lines[x + 2] : lines[x + 2];
      double y1 = flipY ? h - 1 - lines[y] : lines[y],
        y2 = flipY ? h - 1 - lines[y + 2] : lines[y + 2];
      add(across, x1, y1, x2, y2, w * .075);
      add(upright, y1, x1, y2, x2, h * .12);
    }
  }

  private static void add(List<Line> list, double x, double y, double u, double v, double min) {
    if (Math.abs(u - x) < min) return;
    double slope = (v - y) / (u - x);
    if (Math.abs(slope) < .56) list.add(new Line(Math.min(x, u), Math.max(x, u), slope, y - slope * x));
  }

  private Point original(double x, double y) {
    if (flipX) x = w - 1 - x;
    if (flipY) y = h - 1 - y;
    return transpose ? new Point(y, x) : new Point(x, y);
  }

  private record Match(double score, Point[] quad) {}

  private Match find(Match best) {
    for (Line neighbour : across) {
      double x = neighbour.end,
        y = neighbour.at(x);
      if (
        Math.abs(neighbour.slope) > .28 || neighbour.start > w * .045 || x > w * .44 || y < 6 || y > h * .47
      ) continue;
      for (Line top : across) {
        // Both segments must terminate at the notch. A straight edge, a
        // printed rule or a random intersection does not identify a spine.
        if (
          Math.abs(top.start - x) > w * .055 ||
          Math.abs(top.at(x) - y) > h * .025 ||
          top.slope > neighbour.slope - .085 ||
          top.length() < w * .085
        ) continue;
        for (Line side : upright) {
          double right = side.at(y);
          if (
            right < w * .60 ||
            Math.abs(side.slope) > .27 ||
            right < x + w * .36 ||
            top.end > right + 8 ||
            side.start > y + h * .22
          ) continue;
          // A rounded page can flatten out beyond the bend. Follow a second
          // segment there if present rather than projecting the bend to infinity.
          double far = top.end,
            topY = side.intersect(top);
          double tip = top.at(far);
          for (Line next : across) {
            if (
              next.start < x + .23 * (right - x) ||
              next.end <= far ||
              next.end > right + 8 ||
              Math.abs(next.at(next.start) - top.at(next.start)) > h * .06 ||
              next.slope < top.slope - .10 ||
              next.slope > .04 ||
              next.at(next.end) > y
            ) continue;
            far = next.end;
            tip = next.at(far);
            topY = side.intersect(next);
          }
          if (far < x + .35 * (right - x)) continue;
          if (topY < 3 && tip > 6 && far > right - w * .18) topY = tip;
          if (topY < 3 || topY > y + .15 * h || side.start < topY - 15) continue;
          for (Line bottom : across) {
            double bottomY = side.intersect(bottom),
              bottomX = side.at(bottomY);
            if (
              bottomY <= topY + .46 * h ||
              bottomY > h - 4 ||
              bottom.end < right - .23 * w ||
              bottom.end > bottomX + 10 ||
              bottom.length() < .13 * w ||
              Math.abs(bottom.slope - (topY - y) / (right - x)) > .30
            ) continue;
            // Extrapolate over fingers on the lower margin only if the far
            // edge is visible at both ends and the opposite edge reaches it.
            double height = bottomY - topY,
              width = side.at(topY) - x;
            if (width / height < .5 || width / height > .91 || width * height < w * h * .20) continue;
            double last = side.end;
            for (Line part : upright)
              if (
                Math.abs(part.at(part.end) - side.at(part.end)) < w * .025 &&
                Math.abs(part.slope - side.slope) < .09 &&
                part.end < bottomY + 14
              ) last = Math.max(last, part.end);
            if (last < bottomY - height * .18 || side.length() < .23 * height) continue;
            double tilt = side.slope * .82;
            Line spine = new Line(0, h, tilt, x - y * tilt);
            double leftX = bottom.intersect(spine),
              leftY = bottom.at(leftX);
            if (
              leftX < 3 ||
              leftY > h - 4 ||
              leftY - y < .7 * height ||
              Math.max(bottomX, side.at(topY)) > w - 4
            ) continue;
            double score =
              neighbour.length() * 1.55 +
              width * 1.35 +
              height +
              side.length() * .22 +
              far * .25 +
              bottom.end * .4 -
              Math.abs(bottomX - bottom.end) * .65 -
              Math.abs(width / height - .707) * w * .5;
            if (best == null || score > best.score) best = new Match(
              score,
              new Point[] {
                original(x, y),
                original(side.at(topY), topY),
                original(bottomX, bottomY),
                original(leftX, leftY),
              }
            );
          }
        }
      }
    }
    return best;
  }

  static Point[] recover(Mat smooth, Vision.Pool pool) {
    Point[] result = detect(smooth, pool, 22.5);
    // A shallow notch can be merged into one line at the default tolerance.
    return result != null ? result : detect(smooth, pool, 15);
  }

  private static Point[] detect(Mat smooth, Vision.Pool pool, double angle) {
    Mat lines = pool.mat();
    var detector = createLineSegmentDetector(LSD_REFINE_NONE, .8, .6, .65, angle);
    detector.detect(smooth, lines);
    if (lines.empty()) return null;
    float[] segments = new float[4 * lines.rows()];
    lines.get(0, 0, segments);
    Match best = null;
    for (int i = 0; i < 8; i++) best = new PageEdges(segments, smooth.cols(), smooth.rows(), i).find(best);
    if (best == null) return null;
    Point[] a = best.quad;
    Arrays.sort(a, Comparator.comparingDouble(q -> q.y));
    if (a[0].x > a[1].x) Collections.swap(Arrays.asList(a), 0, 1);
    if (a[2].x < a[3].x) Collections.swap(Arrays.asList(a), 2, 3);
    return a;
  }
}
