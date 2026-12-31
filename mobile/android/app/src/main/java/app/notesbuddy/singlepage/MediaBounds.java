package app.notesbuddy.singlepage;

import android.graphics.BitmapFactory;
import java.io.File;
import java.io.IOException;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

/** Keep the original JPEG, but bound generated media to the sync protocol. */
final class MediaBounds {
  static final long MAX_FILE_BYTES = 80L * 1024 * 1024;
  static final long MAX_PIXELS = 16_000_000L;
  static final int MAX_SIDE = 8192;

  static boolean within(int w, int h) {
    return w > 0 && h > 0 && w <= MAX_SIDE && h <= MAX_SIDE && (long) w * h <= MAX_PIXELS;
  }

  static int sample(int w, int h) {
    if (w <= 0 || h <= 0) return 0;
    int factor = 1;
    while (!within((w + factor - 1) / factor, (h + factor - 1) / factor)) {
      if (factor == 8) return 0;
      factor *= 2;
    }
    return factor;
  }

  static int[] fit(int w, int h) {
    if (within(w, h)) return new int[] {w, h};
    double scale = Math.min(Math.sqrt((double) MAX_PIXELS / ((long) w * h)),
      (double) MAX_SIDE / Math.max(w, h));
    return new int[] {Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale))};
  }

  static Mat decode(File original, int sample, boolean raw) throws IOException {
    int flag = switch (sample) {
      case 1 -> Imgcodecs.IMREAD_COLOR;
      case 2 -> Imgcodecs.IMREAD_REDUCED_COLOR_2;
      case 4 -> Imgcodecs.IMREAD_REDUCED_COLOR_4;
      case 8 -> Imgcodecs.IMREAD_REDUCED_COLOR_8;
      default -> throw new IOException("Image dimensions");
    };
    if (raw) flag |= Imgcodecs.IMREAD_IGNORE_ORIENTATION;
    Mat decoded = Imgcodecs.imread(original.getPath(), flag);
    if (!within(decoded.cols(), decoded.rows())) {
      decoded.release();
      throw new IOException("Image dimensions");
    }
    return decoded;
  }

  static int sample(File source) {
    var bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(source.getPath(), bounds);
    return sample(bounds.outWidth, bounds.outHeight);
  }

  static void verify(File file) throws IOException {
    if (!file.isFile() || file.length() <= 0 || file.length() > MAX_FILE_BYTES) {
      file.delete();
      throw new IOException("Media size");
    }
  }
}
