package app.notesbuddy;

import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.SystemClock;
import android.widget.FrameLayout;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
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
      view.front = front;
    }

    @ReactProp(name = "receipt")
    public void receipt(Scanner view, String receipt) {
      if (view.pending == null || view.stopped) return;
      if (("ok:" + view.pending).equals(receipt)) {
        view.gate.saved(SystemClock.elapsedRealtime());
        view.say(Stage.SAVED);
      } else if (("error:" + view.pending).equals(receipt)) {
        view.hint = null;
        view.retryAfter = SystemClock.elapsedRealtime() + 1500;
      } else return;
      view.pending = null;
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
  private volatile boolean stopped, busy;
  private boolean front;
  private volatile String pending;
  private final ScanGate gate = new ScanGate();
  private long tick;
  private volatile long retryAfter;
  private Stage hint;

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
          analyzer = new ImageAnalysis.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build();
          analyzer.setAnalyzer(worker, this::analyze);
          shutter = new ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build();
          updateRotation();
          ctx.getSystemService(DisplayManager.class).registerDisplayListener(rotations, null);
          provider.bindToLifecycle(
            (LifecycleOwner) ctx.getCurrentActivity(),
            front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA,
            feed,
            analyzer,
            shutter
          );
          say(Stage.SEARCH);
        } catch (Exception e) {
          say(Stage.CAMERA_ERROR);
        }
      },
      ctx.getMainExecutor()
    );
  }

  private void stop() {
    if (stopped) return;
    stopped = true;
    ctx.getSystemService(DisplayManager.class).unregisterDisplayListener(rotations);
    guide.clear();
    if (provider != null && shutter != null) provider.unbind(feed, analyzer, shutter);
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
      if (stopped || busy || now < retryAfter || now - tick < 160) return;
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
      if (expected != null) busy = true;
      post(() -> {
        if (stopped) return;
        if (current != generation) {
          if (reading.stage() == Stage.PROCESSING) busy = false;
          return;
        }
        guide.show(reading, sensorToBuffer, now);
        say(displayEdge(reading.stage(), degrees, front));
        if (expected != null) shoot(expected);
      });
    } catch (Exception e) {
      gate.reset();
      post(() -> {
        if (stopped) return;
        guide.clear();
        say(Stage.CAMERA_ERROR);
      });
    } finally {
      image.close();
    }
  }

  private void shoot(double[] expected) {
    if (stopped) return;
    File path = new File(ctx.getFilesDir(), "scans/" + UUID.randomUUID() + ".jpg");
    // CameraX fixes the file orientation at exposure. A display rotation
    // after this point must not discard a shot already announced to JS.
    shutter.takePicture(
      new ImageCapture.OutputFileOptions.Builder(path).build(),
      ctx.getMainExecutor(),
      new ImageCapture.OnImageSavedCallback() {
        public void onImageSaved(ImageCapture.OutputFileResults result) {
          if (stopped) {
            path.delete();
            busy = false;
            return;
          }
          pending = path.getName();
          WritableMap capture = Arguments.createMap();
          capture.putString("name", pending);
          WritableArray outline = Arguments.createArray();
          for (double value : expected) outline.pushDouble(value);
          capture.putArray("outline", outline);
          emit("buddyShot", capture);
        }

        public void onError(ImageCaptureException e) {
          path.delete();
          retryAfter = SystemClock.elapsedRealtime() + 1500;
          busy = false;
          say(Stage.SHOT_ERROR);
        }
      }
    );
  }
}
