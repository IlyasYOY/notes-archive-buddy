package app.notesbuddy;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.SystemClock;
import android.widget.FrameLayout;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.exifinterface.media.ExifInterface;
import androidx.lifecycle.LifecycleOwner;
import app.notesbuddy.ScanGate.Stage;
import com.facebook.react.bridge.*;
import com.facebook.react.modules.core.DeviceEventManagerModule;
import com.facebook.react.uimanager.*;
import com.facebook.react.uimanager.annotations.ReactProp;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;

final class Scanner extends FrameLayout {

  public static final class Manager extends SimpleViewManager<Scanner> {

    public String getName() {
      return "BuddyScanner";
    }

    protected Scanner createViewInstance(ThemedReactContext c) {
      return new Scanner(c);
    }

    @ReactProp(name = "front")
    public void front(Scanner view, boolean front) {
      view.requestedFront = front;
    }

    @Override
    public void receiveCommand(Scanner view, String name, ReadableArray args) {
      if (!"torch".equals(name)) {
        super.receiveCommand(view, name, args);
        return;
      }
      // A tap belongs only to the button state that was on screen.
      if (
        args.getInt(0) == view.torchVersion &&
        view.torch != null &&
        !view.exposing &&
        view.pause.isEmpty() &&
        view.front == view.requestedFront
      ) view.torch.toggle();
    }

    @ReactProp(name = "pause")
    public void pause(Scanner view, String reason) {
      view.pause = reason == null ? "" : reason;
    }

    @ReactProp(name = "discarded")
    public void discarded(Scanner view, String file) {
      if (file != null && file.equals(view.lastSaved)) {
        view.lastSaved = null;
        view.worker.execute(view.gate::allowRetake);
      }
    }

    @Override
    protected void onAfterUpdateTransaction(Scanner view) {
      super.onAfterUpdateTransaction(view);
      view.reconcile();
    }

    @ReactProp(name = "receipt")
    public void receipt(Scanner view, String receipt) {
      if (view.pending == null || view.stopped) return;
      if (("ok:" + view.pending).equals(receipt)) {
        view.lastSaved = view.pending;
        view.gate.saved(SystemClock.elapsedRealtime());
        view.say(Stage.SAVED);
      } else if (("error:" + view.pending).equals(receipt)) {
        view.stats.finish(Logbook.Result.FAILED);
        view.hint = null;
        view.retryAfter = SystemClock.elapsedRealtime() + 1500;
      } else return;
      view.pending = null;
      view.exposing = false;
      view.busy = false;
    }

    public void onDropViewInstance(Scanner v) {
      v.stop();
      super.onDropViewInstance(v);
    }
  }

  private final ThemedReactContext ctx;
  private final PreviewView preview;
  private final ScanGuide guide;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private ProcessCameraProvider provider;
  private ImageCapture shutter;
  private Preview feed;
  private ImageAnalysis analyzer;
  private ScanTorch torch;
  private int torchVersion;
  static volatile ScanTorch.Lamp testLamp;
  private volatile boolean stopped, busy;
  // Camera ownership, the exposure and the archive receipt change only
  // on the UI thread. The analyser can propose, but never start, a shot.
  private boolean front, requestedFront, exposing;
  private volatile boolean bound;
  private String pause = "",
    acknowledged = "",
    lastSaved;
  private volatile String pending;
  private final ScanGate gate = new ScanGate();
  private long tick;
  private volatile long retryAfter;
  private Stage hint;
  private final Logbook.Scan stats = new Logbook.Scan();

  Scanner(ThemedReactContext c) {
    super(c);
    ctx = c;
    OpenCVLoader.initLocal();
    preview = new PreviewView(c);
    preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    addView(preview, new LayoutParams(-1, -1));
    guide = new ScanGuide(c, preview);
    addView(guide, new LayoutParams(-1, -1));
  }

  private void emit(String name, Object text) {
    if (!stopped) ctx
      .getReactApplicationContext()
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
      .emit(name, text);
  }

  private void say(Stage stage) {
    if (hint != stage) {
      stats.stage(stage);
      hint = stage;
      emit("buddyHint", stage.name());
    }
  }

  // React Native owns the outer bounds. CameraX adds its TextureView
  // asynchronously, after RN has already completed the first layout.
  private boolean scheduled;

  @Override
  public void requestLayout() {
    super.requestLayout();
    if (scheduled) return;
    scheduled = true;
    post(() -> {
      scheduled = false;
      if (stopped || getWidth() == 0 || getHeight() == 0) return;
      measure(
        MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.EXACTLY)
      );
      layout(getLeft(), getTop(), getRight(), getBottom());
    });
  }

  private final DisplayManager.DisplayListener rotations = new DisplayManager.DisplayListener() {
    public void onDisplayAdded(int id) {}

    public void onDisplayRemoved(int id) {}

    public void onDisplayChanged(int id) {
      if (!stopped && getDisplay() != null && id == getDisplay().getDisplayId()) updateRotation();
    }
  };
  private int rotation = -1;
  private volatile int generation;

  private void updateRotation() {
    int next = getDisplay().getRotation();
    if (next == rotation) return;
    rotation = next;
    generation++;
    guide.clear();
    if (!busy) say(Stage.SEARCH);
    worker.execute(gate::reset);
    feed.setTargetRotation(next);
    analyzer.setTargetRotation(next);
    shutter.setTargetRotation(next);
  }

  // Legacy ranchu virtual cameras fail to deliver a still JPEG (the API 29
  // provider crashes, API 33 times out). Encode the full-size analysis frame
  // on that HAL only. Keep the dedicated high-resolution stream on phones.
  private static final boolean singleStream =
    Build.VERSION.SDK_INT <= 33 && Build.HARDWARE.startsWith("ranchu");

  public void onAttachedToWindow() {
    super.onAttachedToWindow();
    var future = ProcessCameraProvider.getInstance(ctx);
    future.addListener(
      () -> {
        if (stopped) return;
        try {
          provider = future.get();
          feed = new Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build();
          feed.setSurfaceProvider(preview.getSurfaceProvider());
          var analysis = new ImageAnalysis.Builder().setBackpressureStrategy(
            ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
          );
          if (singleStream) analysis.setTargetResolution(new android.util.Size(1200, 1600));
          else analysis.setTargetAspectRatio(AspectRatio.RATIO_4_3);
          analyzer = analysis.build();
          analyzer.setAnalyzer(worker, this::analyze);
          shutter = new ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build();
          updateRotation();
          ctx.getSystemService(DisplayManager.class).registerDisplayListener(rotations, null);
          reconcile();
        } catch (Exception e) {
          say(Stage.CAMERA_ERROR);
        }
      },
      ctx.getMainExecutor()
    );
  }

  private void releaseCamera() {
    if (!bound) return;
    bound = false;
    if (torch != null) {
      torch.close();
      torch = null;
    }
    generation++;
    guide.clear();
    provider.unbind(feed, analyzer, shutter);
    worker.execute(gate::reset);
  }

  private void reconcile() {
    if (stopped || exposing) return;
    if (!pause.isEmpty()) {
      releaseCamera();
      if (!pause.equals(acknowledged)) {
        acknowledged = pause;
        if (!pause.equals("hidden")) emit("buddyPaused", pause);
      }
      return;
    }
    acknowledged = "";
    if (shutter == null || !isAttachedToWindow() || (front == requestedFront && bound)) return;
    releaseCamera();
    front = requestedFront;
    try {
      var owner = (LifecycleOwner) ctx.getCurrentActivity();
      Camera camera = provider.bindToLifecycle(
        owner,
        front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA,
        singleStream ? new UseCase[] { feed, analyzer } : new UseCase[] { feed, analyzer, shutter }
      );
      bound = true;
      say(Stage.SEARCH);
      attachTorch(owner, camera);
    } catch (Exception e) {
      say(Stage.CAMERA_ERROR);
    }
  }

  private void attachTorch(LifecycleOwner owner, Camera camera) {
    try {
      var info = camera.getCameraInfo();
      var lamp = front ? null : testLamp;
      if (lamp == null) {
        if (!info.hasFlashUnit()) return;
        lamp = new ScanTorch.Lamp(info.getTorchState(), camera.getCameraControl()::enableTorch);
      }
      torch = new ScanTorch(owner, info.getCameraState(), lamp, state -> {
        WritableMap value = Arguments.createMap();
        value.putString("state", state.name());
        value.putInt("version", ++torchVersion);
        emit("buddyTorch", value);
      });
    } catch (RuntimeException unavailable) {
      // Flash metadata is optional. Keep scanning with this camera.
    }
  }

  private void stop() {
    if (stopped) return;
    releaseCamera();
    stopped = true;
    stats.finish(Logbook.Result.STOPPED);
    removeCallbacks(exposureTimeout);
    ctx.getSystemService(DisplayManager.class).unregisterDisplayListener(rotations);
    guide.clear();
    worker.shutdown();
  }

  public void onDetachedFromWindow() {
    stop();
    super.onDetachedFromWindow();
  }

  static Stage displayEdge(Stage edge, int degrees, boolean mirror) {
    Stage[] sides = { Stage.TOP, Stage.RIGHT, Stage.BOTTOM, Stage.LEFT };
    for (int i = 0; i < 4; i++) if (sides[i] == edge) {
      int side = (i + degrees / 90) % 4;
      return sides[mirror ? (4 - side) % 4 : side];
    }
    return edge;
  }

  private void analyze(ImageProxy image) {
    long now = SystemClock.elapsedRealtime();
    try (Vision.Pool p = new Vision.Pool()) {
      if (stopped || !bound || busy || now < retryAfter || now - tick < 160) return;
      long interval = tick == 0 ? 0 : now - tick;
      tick = now;
      int current = generation;
      int degrees = image.getImageInfo().getRotationDegrees();
      ImageProxy.PlaneProxy plane = image.getPlanes()[0];
      Mat gray = p.keep(
        new Mat(image.getHeight(), image.getWidth(), CvType.CV_8UC1, plane.getBuffer(), plane.getRowStride())
      );
      ScanGate.Reading reading = gate.inspect(gray, now);
      if (android.util.Log.isLoggable("BuddyHold", android.util.Log.DEBUG)) {
        android.util.Log.d(
          "BuddyHold",
          "intervalMs=" +
            interval +
            " analysisMs=" +
            (SystemClock.elapsedRealtime() - now) +
            " stage=" +
            reading.stage() +
            " heldMs=" +
            reading.heldMs() +
            " restart=" +
            reading.restart()
        );
      }
      Matrix sensorToBuffer = new Matrix(image.getImageInfo().getSensorToBufferTransformMatrix());
      double[] expected = reading.stage() == Stage.PROCESSING
        ? Vision.normalized(reading.corners(), gray.cols(), gray.rows(), degrees)
        : null;
      Bitmap snapshot = expected != null && singleStream ? image.toBitmap() : null;
      if (expected != null) busy = true;
      post(() -> {
        if (stopped || !bound || current != generation) {
          if (snapshot != null) snapshot.recycle();
          if (reading.stage() == Stage.PROCESSING) busy = false;
          return;
        }
        guide.show(reading, sensorToBuffer, now);
        say(displayEdge(reading.stage(), degrees, front));
        if (expected != null) {
          exposing = true;
          shoot(expected, snapshot, degrees);
        }
      });
    } catch (Exception e) {
      gate.reset();
      post(() -> {
        if (stopped || !bound || exposing) return;
        guide.clear();
        say(Stage.CAMERA_ERROR);
      });
    } finally {
      image.close();
    }
  }

  private File taking;
  private final Runnable exposureTimeout = () -> {
    if (stopped || taking == null) return;
    // A dead provider may never dispatch an ImageCapture callback. A late
    // result must not complete a different exposure, or enter the archive.
    failed(taking);
    releaseCamera();
    if (pause.isEmpty()) reconcile();
  };

  private void shoot(double[] expected, Bitmap snapshot, int degrees) {
    if (stopped) return;
    File path = new File(ctx.getFilesDir(), "scans/" + UUID.randomUUID() + ".jpg");
    // CameraX fixes the file orientation at exposure. A display rotation
    // after this point must not discard a shot already announced to JS.
    taking = path;
    postDelayed(exposureTimeout, 12000);
    if (snapshot != null) {
      worker.execute(() -> {
        try {
          try (FileOutputStream stream = new FileOutputStream(path)) {
            if (!snapshot.compress(Bitmap.CompressFormat.JPEG, 100, stream)) throw new IOException();
          }
          ExifInterface exif = new ExifInterface(path);
          exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
          exif.rotate(degrees);
          exif.saveAttributes();
          ctx.getMainExecutor().execute(() -> captured(path, expected));
        } catch (Exception e) {
          ctx.getMainExecutor().execute(() -> failed(path));
        } finally {
          snapshot.recycle();
        }
      });
      return;
    }
    try {
      shutter.takePicture(
        new ImageCapture.OutputFileOptions.Builder(path).build(),
        ctx.getMainExecutor(),
        new ImageCapture.OnImageSavedCallback() {
          public void onImageSaved(ImageCapture.OutputFileResults result) {
            captured(path, expected);
          }

          public void onError(ImageCaptureException e) {
            failed(path);
          }
        }
      );
    } catch (RuntimeException failure) {
      failed(path);
    }
  }

  private void captured(File path, double[] expected) {
    if (stopped || taking != path) {
      path.delete();
      return;
    }
    removeCallbacks(exposureTimeout);
    taking = null;
    pending = path.getName();
    WritableMap capture = Arguments.createMap();
    capture.putString("name", pending);
    WritableArray outline = Arguments.createArray();
    for (double value : expected) outline.pushDouble(value);
    capture.putArray("outline", outline);
    emit("buddyShot", capture);
  }

  private void failed(File path) {
    path.delete();
    if (stopped || taking != path) return;
    removeCallbacks(exposureTimeout);
    taking = null;
    retryAfter = SystemClock.elapsedRealtime() + 1500;
    exposing = false;
    busy = false;
    say(Stage.SHOT_ERROR);
    // JS cancels any pending transition on error. Don't confirm a
    // preview or exit for an exposure that didn't reach the archive.
    if (pause.equals("hidden")) reconcile();
  }
}
