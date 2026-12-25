package app.notesbuddy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.View;
import androidx.camera.view.PreviewView;
import org.opencv.core.Point;

/** Draw in the same view bounds as CameraX, without sending image coordinates over the JS bridge. */
final class ScanGuide extends View {

  private final PreviewView preview;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();
  private final float dp = getResources().getDisplayMetrics().density;
  private final Runnable expire = this::clear;
  private ScanGate.Reading reading;
  private Matrix sensorToBuffer;
  private long transitionStart;
  private float from, to;

  // Animate up to measured progress only. A delayed frame cannot make
  // the bar run ahead of the scanner and then snap backwards.
  float progress(long now) {
    float fraction = Math.max(0, Math.min(1, (now - transitionStart) / 140f));
    return from + (to - from) * fraction;
  }

  ScanGuide(Context context, PreviewView preview) {
    super(context);
    this.preview = preview;
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setStrokeWidth(3 * dp);
  }

  void show(ScanGate.Reading next, Matrix transform, long timestamp) {
    long remaining = ScanGate.MAX_GAP_MS - (SystemClock.elapsedRealtime() - timestamp);
    boolean complete = next.stage() == ScanGate.Stage.PROCESSING;
    if ((!complete && next.corners() == null) || remaining <= 0) {
      clear();
      return;
    }
    long now = SystemClock.elapsedRealtime();
    float limit = complete ? 1f : Math.min(.95f, (float) next.heldMs() / ScanGate.HOLD_MS);
    from = Math.min(progress(now), limit);
    transitionStart = now;
    to = limit;
    reading = next;
    sensorToBuffer = transform;
    removeCallbacks(expire);
    postDelayed(expire, complete ? Math.min(remaining, 220) : remaining);
    invalidate();
  }

  void clear() {
    removeCallbacks(expire);
    reading = null;
    from = to = 0;
    invalidate();
  }

  // Going through sensor space accounts for different stream crops, rotation,
  // FIT_CENTER padding and front-camera mirroring, even after a layout change.
  static float[] project(Point[] corners, Matrix sensorToBuffer, Matrix sensorToView) {
    Matrix bufferToSensor = new Matrix();
    if (sensorToView == null || !sensorToBuffer.invert(bufferToSensor)) return null;
    float[] points = new float[8];
    for (int i = 0; i < 4; i++) {
      points[i * 2] = (float) corners[i].x;
      points[i * 2 + 1] = (float) corners[i].y;
    }
    bufferToSensor.mapPoints(points);
    sensorToView.mapPoints(points);
    return points;
  }

  @Override
  protected void onDraw(Canvas canvas) {
    if (reading == null) return;
    if (reading.stage() == ScanGate.Stage.PROCESSING) {
      drawProgress(canvas);
      return;
    }
    float[] points = project(reading.corners(), sensorToBuffer, preview.getSensorToViewTransform());
    if (points == null) return;
    path.rewind();
    path.moveTo(points[0], points[1]);
    for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
    path.close();
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0x09c6ffc6);
    canvas.drawPath(path, paint);
    paint.setStyle(Paint.Style.STROKE);
    boolean tracking = reading.stage() == ScanGate.Stage.TRACKING;
    paint.setColor(tracking ? 0x99ffdb99 : reading.stage() == ScanGate.Stage.BLUR ? 0xffffca82 : 0xffb8f7b9);
    canvas.drawPath(path, paint);

    if (reading.stage() == ScanGate.Stage.HOLD || tracking) drawProgress(canvas);
  }

  private void drawProgress(Canvas canvas) {
    float value = progress(SystemClock.elapsedRealtime());
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0xff8ee399);
    canvas.drawRect(0, getHeight() - 4 * dp, getWidth() * value, getHeight(), paint);
    if (value < to) postInvalidateOnAnimation();
  }
}
