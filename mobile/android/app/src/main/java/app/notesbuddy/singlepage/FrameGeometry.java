package app.notesbuddy.singlepage;

import android.graphics.Matrix;
import androidx.camera.core.ImageProxy;

/** Common camera sensor coordinate space; detection points use upright buffers. */
final class FrameGeometry {

  final int width, height, rotation;
  final Matrix sensorToRaw, rawToSensor;

  FrameGeometry(int width, int height, int rotation, Matrix sensorToRaw) {
    this.width = width;
    this.height = height;
    this.rotation = rotation;
    Matrix inverse = new Matrix();
    this.sensorToRaw = sensorToRaw == null || !sensorToRaw.invert(inverse)
      ? null
      : new Matrix(sensorToRaw);
    this.rawToSensor = this.sensorToRaw == null ? null : inverse;
  }

  static FrameGeometry of(ImageProxy frame) {
    return new FrameGeometry(
      frame.getWidth(),
      frame.getHeight(),
      frame.getImageInfo().getRotationDegrees(),
      frame.getImageInfo().getSensorToBufferTransformMatrix()
    );
  }

  int uprightWidth() {
    return rotation == 90 || rotation == 270 ? height : width;
  }

  int uprightHeight() {
    return rotation == 90 || rotation == 270 ? width : height;
  }

  // Continuous coordinates match Engine's normalization by w/h, not w-1/h-1.
  double[] toRaw(double x, double y) {
    switch (rotation) {
      case 90:
        return new double[] { y, height - x };
      case 180:
        return new double[] { width - x, height - y };
      case 270:
        return new double[] { width - y, x };
      default:
        return new double[] { x, y };
    }
  }

  double[] toUpright(double x, double y) {
    switch (rotation) {
      case 90:
        return new double[] { height - y, x };
      case 180:
        return new double[] { width - x, height - y };
      case 270:
        return new double[] { y, width - x };
      default:
        return new double[] { x, y };
    }
  }

  float[] sensorPoints(double[] normalized, int actualW, int actualH) {
    if (
      normalized == null ||
      normalized.length != 8 ||
      rawToSensor == null ||
      actualW != uprightWidth() ||
      actualH != uprightHeight()
    ) return null;
    // CameraX ImageInfo may return identity as a default when it cannot
    // provide calibrated geometry. Do not invent a cross-stream mapping.
    if (sensorToRaw.isIdentity()) return null;
    float[] pts = new float[8];
    for (int i = 0; i < 8; i += 2) {
      double[] raw = toRaw(
        normalized[i] * actualW,
        normalized[i + 1] * actualH
      );
      pts[i] = (float) raw[0];
      pts[i + 1] = (float) raw[1];
    }
    rawToSensor.mapPoints(pts);
    for (float v : pts) if (!Float.isFinite(v)) return null;
    return pts;
  }

  double[] stillNorm(float[] sensor, int actualW, int actualH) {
    if (
      sensor == null ||
      sensor.length != 8 ||
      sensorToRaw == null ||
      sensorToRaw.isIdentity() ||
      actualW != uprightWidth() ||
      actualH != uprightHeight()
    ) return null;
    float[] pts = sensor.clone();
    sensorToRaw.mapPoints(pts);
    double[] norm = new double[8];
    for (int i = 0; i < 8; i += 2) {
      double[] upright = toUpright(pts[i], pts[i + 1]);
      norm[i] = upright[0] / actualW;
      norm[i + 1] = upright[1] / actualH;
      if (
        !Double.isFinite(norm[i]) || !Double.isFinite(norm[i + 1])
      ) return null;
    }
    return norm;
  }
}
