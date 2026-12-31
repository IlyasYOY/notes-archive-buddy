package app.notesbuddy.singlepage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.os.SystemClock;
import androidx.camera.core.ImageProxy;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.opencv.android.Utils;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/**
 * Local single-leaf scanner from the validated 0.6 prototype. One instance is
 * confined to Scanner's worker; camera and archive lifecycles stay outside.
 */
public final class SinglePage implements AutoCloseable {

  private final Engine engine;
  private Observation awaiting, lastGood;

  public SinglePage(Context ctx) throws Exception {
    try (InputStream input = ctx.getAssets().open("page.onnx")) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] buffer = new byte[65536];
      int n;
      while ((n = input.read(buffer)) != -1) bytes.write(buffer, 0, n);
      engine = new Engine(bytes.toByteArray());
    }
  }

  public static final class Observation {

    private final Engine.Result result;
    private final FrameGeometry geometry;
    private final float[] sensor;
    public final long at, timestamp;
    public final int generation, width, height;

    Observation(
      Engine.Result r,
      FrameGeometry g,
      long at,
      long ts,
      int gen,
      int w,
      int h
    ) {
      result = r;
      geometry = g;
      this.at = at;
      timestamp = ts;
      generation = gen;
      width = w;
      height = h;
      sensor = g.sensorPoints(r.norm, w, h);
    }

    public double[] normalized() {
      return result.norm == null ? null : result.norm.clone();
    }

    public Matrix sensorToBuffer() {
      return geometry.sensorToRaw == null
        ? null
        : new Matrix(geometry.sensorToRaw);
    }

    public Point[] rawCorners() {
      if (result.norm == null) return null;
      Point[] q = new Point[4];
      for (int i = 0; i < 4; i++) {
        double[] xy = geometry.toRaw(
          result.norm[2 * i] * width,
          result.norm[2 * i + 1] * height
        );
        q[i] = new Point(xy[0], xy[1]);
      }
      return q;
    }
  }

  public record Reading(
    String stage,
    Observation observation,
    Observation confirmed,
    long heldMs,
    long confirmAt,
    long checkedAt
  ) {}

  public record Prepared(String name, byte[] signature, boolean accepted) {}

  /** Immutable, already validated perspective crop in the exact decoded
   * original's coordinate space. The recovery path never guesses a page. */
  public record RecoveryPlan(
    int sample,
    boolean raw,
    int rotation,
    int frameWidth,
    int frameHeight,
    double[] corners,
    int width,
    int height
  ) {}

  public boolean awaiting() {
    return awaiting != null;
  }

  public void reset(boolean forget) {
    awaiting = null;
    lastGood = null;
    engine.reset(forget);
  }

  public void remember(byte[] signature) {
    awaiting = null;
    lastGood = null;
    if (signature == null) engine.reset(false);
    else engine.remember(signature);
  }

  public void close() throws Exception {
    awaiting = null;
    lastGood = null;
    engine.close();
  }

  private static String stage(Engine.Result r) {
    if (r.ok) return "HOLD";
    return switch (r.why) {
      case "Недостаточно резкости" -> "BLUR";
      case "Нужно больше света" -> "DARK";
      case "Слишком яркий свет" -> "CONTRAST";
      case "Проверьте края и пальцы" -> "BLOCKED";
      case "Уже снято · покажите следующий лист" -> "DUPLICATE";
      case
        "Наведите центр на одну страницу",
        "Оставьте запас вокруг листа",
        "Поднесите камеру ближе",
        "Держите камеру ровнее",
        "Проверьте сгиб и соседнюю страницу",
        "Проверьте границы одной страницы" -> "EDGES";
      default -> "SEARCH";
    };
  }

  public Reading analyze(
    ImageProxy image,
    long now,
    int generation,
    boolean automatic,
    long armedAt
  ) throws Exception {
    long ts = image.getImageInfo().getTimestamp();
    FrameGeometry g = FrameGeometry.of(image);
    Mat rgba = new Mat(),
      bgr = new Mat();
    Bitmap bmp = null;
    try {
      bmp = image.toBitmap();
      Utils.bitmapToMat(bmp, rgba);
      Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR);
      rotate(bgr, g.rotation);
      int w = bgr.cols(),
        h = bgr.rows();
      Observation prior = awaiting;
      awaiting = null;
      if (prior != null) {
        boolean timing =
          automatic &&
          prior.generation == generation &&
          w == prior.width &&
          h == prior.height &&
          now >= armedAt &&
          FreshFrame.next(prior.at, prior.timestamp, now, ts);
        boolean stable =
          timing &&
          FreshFrame.scene(prior.result.snapshot, bgr, prior.result.identity);
        long checked = SystemClock.elapsedRealtime();
        if (
          stable && FreshFrame.canFire(prior.at, now, checked, checked)
        ) return new Reading("PROCESSING", prior, prior, 320, now, checked);
        engine.reset(false);
        lastGood = null;
      }
      Engine.Result r = engine.run(bgr, now, true, null, null);
      Observation observation = r.norm == null
        ? null
        : new Observation(r, g, now, ts, generation, w, h);
      long completed = SystemClock.elapsedRealtime();
      if (r.ok) lastGood = observation;
      else if (
        observation == null &&
        lastGood != null &&
        lastGood.generation == generation &&
        now - lastGood.at <= 350
      ) return new Reading("TRACKING", lastGood, null, 0, 0, 0);
      else lastGood = null;
      if (
        r.fire &&
        automatic &&
        observation != null &&
        FreshFrame.candidate(now, completed, armedAt)
      ) {
        awaiting = observation;
        return new Reading("CONFIRMING", observation, null, 320, 0, 0);
      }
      return new Reading(
        r.ok && !automatic ? "MANUAL_READY" : stage(r),
        observation,
        null,
        r.heldMs,
        0,
        0
      );
    } finally {
      if (bmp != null) bmp.recycle();
      rgba.release();
      bgr.release();
    }
  }

  public static boolean canFire(Reading r, long now) {
    return (
      r.confirmed() != null &&
      FreshFrame.canFire(r.confirmed().at, r.confirmAt(), r.checkedAt(), now)
    );
  }

  private static void rotate(Mat im, int deg) {
    if (deg != 0) Core.rotate(
      im,
      im,
      deg == 90
        ? Core.ROTATE_90_CLOCKWISE
        : deg == 180
          ? Core.ROTATE_180
          : Core.ROTATE_90_COUNTERCLOCKWISE
    );
  }

  /** Preserve actual original JPEG. Geometry is captured before closing ImageProxy. */
  public static Object writeStill(ImageProxy frame, File file)
    throws IOException {
    FrameGeometry g = FrameGeometry.of(frame);
    if (
      frame.getFormat() != android.graphics.ImageFormat.JPEG
    ) throw new IOException("JPEG required");
    File temp = new File(file.getParentFile(), file.getName() + ".tmp");
    try {
      ByteBuffer data = frame.getPlanes()[0].getBuffer();
      if (data.remaining() > MediaBounds.MAX_FILE_BYTES) throw new IOException(
        "Media size"
      );
      try (FileOutputStream out = new FileOutputStream(temp)) {
        byte[] chunk = new byte[65536];
        while (data.hasRemaining()) {
          int n = Math.min(chunk.length, data.remaining());
          data.get(chunk, 0, n);
          out.write(chunk, 0, n);
        }
        out.getFD().sync();
      }
      // Publish the intact original before attempting optional EXIF
      // correction. Failure to edit metadata must never lose the photo.
      try {
        Files.move(
          temp.toPath(),
          file.toPath(),
          StandardCopyOption.ATOMIC_MOVE
        );
      } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
        Files.move(temp.toPath(), file.toPath());
      }
      try {
        ExifInterface exif = new ExifInterface(file);
        if (exif.getRotationDegrees() != g.rotation) {
          int orientation = g.rotation == 90
            ? ExifInterface.ORIENTATION_ROTATE_90
            : g.rotation == 180
              ? ExifInterface.ORIENTATION_ROTATE_180
              : g.rotation == 270
                ? ExifInterface.ORIENTATION_ROTATE_270
                : ExifInterface.ORIENTATION_NORMAL;
          exif.setAttribute(
            ExifInterface.TAG_ORIENTATION,
            Integer.toString(orientation)
          );
          exif.saveAttributes();
        }
      } catch (IOException ignored) {}
      return g;
    } finally {
      temp.delete();
    }
  }

  /** Re-detect in full still space; the preview is a prior, never a final crop. */
  public Prepared prepare(
    File original,
    File scan,
    Observation expected,
    Object metadata
  ) throws Exception {
    return prepare(original, scan, expected, metadata, null);
  }

  /** accepted is notified after the actual original is durable and the
   * still's identity/quality has been validated, before perspective PNG I/O. */
  public Prepared prepare(
    File original,
    File scan,
    Observation expected,
    Object metadata,
    java.util.function.Consumer<RecoveryPlan> accepted
  ) throws Exception {
    Mat im = null;
    try {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(original.getPath(), o);
      if (
        o.outWidth < 100 ||
        o.outHeight < 100 ||
        MediaBounds.sample(o.outWidth, o.outHeight) == 0
      ) return new Prepared(null, null, false);
      int sample = MediaBounds.sample(o.outWidth, o.outHeight);
      FrameGeometry g = metadata instanceof FrameGeometry
        ? (FrameGeometry) metadata
        : null;
      double[] norm = null;
      boolean raw = false;
      int rotation = 0;
      if (g != null) {
        im = MediaBounds.decode(original, sample, true);
        if (im.empty()) return new Prepared(null, null, false);
        if (o.outWidth == g.width && o.outHeight == g.height) {
          raw = true;
          rotation = g.rotation;
          rotate(im, rotation);
          if (expected != null) norm = g.stillNorm(
            expected.sensor,
            g.uprightWidth(),
            g.uprightHeight()
          );
        } else {
          im.release();
          im = MediaBounds.decode(original, sample, false);
        }
      } else im = MediaBounds.decode(original, sample, false);
      if (im.empty()) return new Prepared(null, null, false);
      Engine.Expectation expectation = expected == null
        ? null
        : new Engine.Expectation(
          norm,
          expected.result.identity,
          expected.result.snapshot
        );
      final boolean decodedRaw = raw;
      final int decodedRotation = rotation,
        frameWidth = im.cols(),
        frameHeight = im.rows();
      Engine.Result out = engine.run(
        im,
        0,
        false,
        expectation,
        scan.getPath(),
        accepted == null
          ? null
          : r -> {
            double[] points = new double[8];
            for (int i = 0; i < 4; i++) {
              points[i * 2] = r.q[i].x;
              points[i * 2 + 1] = r.q[i].y;
            }
            int[] size = MediaBounds.fit(r.width, r.height);
            accepted.accept(
              new RecoveryPlan(
                sample,
                decodedRaw,
                decodedRotation,
                frameWidth,
                frameHeight,
                points,
                size[0],
                size[1]
              )
            );
          }
      );
      if (!out.ok) {
        scan.delete();
        return new Prepared(null, out.signature, false);
      }
      MediaBounds.verify(scan);
      try (FileOutputStream saved = new FileOutputStream(scan, true)) {
        saved.getFD().sync();
      }
      return new Prepared(scan.getName(), out.signature, true);
    } finally {
      if (im != null) im.release();
    }
  }

  /** Re-create exactly the accepted crop from its durable JPEG. No model,
   * camera, guessed geometry or recognition call is needed after a crash. */
  public static void recreateCrop(File original, File scan, RecoveryPlan plan)
    throws IOException {
    if (
      !MediaBounds.within(plan.frameWidth(), plan.frameHeight()) ||
      !MediaBounds.within(plan.width(), plan.height()) ||
      plan.corners() == null ||
      plan.corners().length != 8 ||
      (!plan.raw() && plan.rotation() != 0) ||
      !(plan.rotation() == 0 ||
        plan.rotation() == 90 ||
        plan.rotation() == 180 ||
        plan.rotation() == 270)
    ) throw new IOException("Capture plan");
    Mat im = MediaBounds.decode(original, plan.sample(), plan.raw());
    try (Engine.Pool pool = new Engine.Pool()) {
      rotate(im, plan.rotation());
      if (
        im.cols() != plan.frameWidth() || im.rows() != plan.frameHeight()
      ) throw new IOException("Capture frame");
      Point[] quad = new Point[4];
      for (int i = 0; i < 4; i++) {
        double x = plan.corners()[i * 2],
          y = plan.corners()[i * 2 + 1];
        if (
          !Double.isFinite(x) ||
          !Double.isFinite(y) ||
          x < 0 ||
          y < 0 ||
          x > im.cols() ||
          y > im.rows()
        ) throw new IOException("Capture boundaries");
        quad[i] = new Point(x, y);
      }
      double sign = 0;
      for (int i = 0; i < 4; i++) {
        Point a = quad[i],
          b = quad[(i + 1) % 4],
          c = quad[(i + 2) % 4];
        double cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x);
        if (
          Math.abs(cross) < 1 || (sign != 0 && Math.signum(cross) != sign)
        ) throw new IOException("Capture geometry");
        sign = Math.signum(cross);
      }
      Mat page = Engine.warp(im, quad, plan.width(), plan.height(), pool);
      if (!Imgcodecs.imwrite(scan.getPath(), page)) throw new IOException(
        "PNG"
      );
      MediaBounds.verify(scan);
      try (FileOutputStream out = new FileOutputStream(scan, true)) {
        out.getFD().sync();
      }
    } finally {
      im.release();
    }
  }

  /** Explicit keep-photo fallback: preserve entire upright image as one PNG,
   * no split, edge inference or color manipulation. */
  public static void fullOriginal(File source, File target) throws IOException {
    Mat im = MediaBounds.decode(source, MediaBounds.sample(source), false);
    try {
      if (
        im.empty() || !Imgcodecs.imwrite(target.getPath(), im)
      ) throw new IOException("Не удалось сохранить скан");
      MediaBounds.verify(target);
      try (FileOutputStream out = new FileOutputStream(target, true)) {
        out.getFD().sync();
      }
    } finally {
      im.release();
    }
  }
}
