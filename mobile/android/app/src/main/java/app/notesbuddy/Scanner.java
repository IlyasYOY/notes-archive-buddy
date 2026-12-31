package app.notesbuddy;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.SystemClock;
import android.widget.FrameLayout;
import androidx.camera.core.*;
import androidx.camera.core.resolutionselector.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.exifinterface.media.ExifInterface;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.notesbuddy.ScanGate.Stage;
import app.notesbuddy.singlepage.SinglePage;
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
      if ("capture".equals(name)) {
        view.manualCapture();
        return;
      }
      if (!"torch".equals(name)) {
        super.receiveCommand(view, name, args);
        return;
      }
      if (
        args != null &&
        args.size() == 1 &&
        args.getInt(0) == view.torchVersion &&
        view.torch != null &&
        !view.exposing &&
        view.pause.isEmpty() &&
        view.front == view.requestedFront
      ) view.torch.toggle();
    }

    @ReactProp(name = "automatic", defaultBoolean = true)
    public void automatic(Scanner view, boolean enabled) {
      if (view.automatic == enabled) return;
      view.automatic = enabled;
      view.generation++;
      view.armAfter = SystemClock.elapsedRealtime() + 350;
      view.guide.clear();
      view.worker.execute(() -> view.resetSingle(false));
    }

    @ReactProp(name = "pause")
    public void pause(Scanner view, String reason) {
      view.pause = reason == null ? "" : reason;
    }

    @ReactProp(name = "discarded")
    public void discarded(Scanner view, String file) {
      if (file != null && file.equals(view.lastSaved)) {
        view.lastSaved = null;
        view.worker.execute(() -> view.resetSingle(true));
      }
    }

    @Override
    protected void onAfterUpdateTransaction(Scanner view) {
      super.onAfterUpdateTransaction(view);
      view.reconcile();
    }

    @ReactProp(name = "receipt")
    public void receipt(Scanner view, String receipt) {
      view.finishReceipt(receipt);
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
  static volatile java.util.function.Consumer<String> testCaptureFeedback;
  static volatile Runnable testBeforeCrop;
  private volatile boolean stopped, busy;
  // Camera ownership, the exposure and the archive receipt change only
  // on the UI thread. The analyser can propose, but never start, a shot.
  private boolean front, requestedFront, exposing;
  private volatile boolean bound;
  private String pause = "",
    acknowledged = "",
    lastSaved;
  private volatile String pending;
  private SinglePage single;
  private volatile boolean automatic = true;
  private volatile boolean manualRequested;
  private volatile long armAfter;
  private List<String> pendingPages = List.of();
  private byte[] pendingSignature;
  private long tick;
  private volatile long retryAfter;
  // UI-thread time of the accepted frame, not completion of archive I/O.
  private long acceptedAt;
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

  private final DisplayManager.DisplayListener rotations =
    new DisplayManager.DisplayListener() {
      public void onDisplayAdded(int id) {}

      public void onDisplayRemoved(int id) {}

      public void onDisplayChanged(int id) {
        if (
          !stopped && getDisplay() != null && id == getDisplay().getDisplayId()
        ) updateRotation();
      }
    };
  private int rotation = -1;
  private volatile int generation;

  private void updateRotation() {
    int next = getDisplay().getRotation();
    if (next == rotation) return;
    rotation = next;
    generation++;
    armAfter = SystemClock.elapsedRealtime() + 350;
    guide.clear();
    if (!busy) say(Stage.SEARCH);
    worker.execute(() -> resetSingle(false));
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
          feed = new Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build();
          feed.setSurfaceProvider(preview.getSurfaceProvider());
          var analysis = new ImageAnalysis.Builder().setBackpressureStrategy(
            ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
          );
          if (singleStream) analysis.setTargetResolution(
            new android.util.Size(1200, 1600)
          );
          else analysis.setResolutionSelector(
            new ResolutionSelector.Builder()
              .setAspectRatioStrategy(
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
              )
              .setResolutionStrategy(
                new ResolutionStrategy(
                  new android.util.Size(960, 720),
                  ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
              )
              .build()
          );
          analyzer = analysis.build();
          analyzer.setAnalyzer(worker, this::analyze);
          shutter = new ImageCapture.Builder()
            .setResolutionSelector(
              new ResolutionSelector.Builder()
                .setAspectRatioStrategy(
                  AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                )
                .setResolutionStrategy(
                  new ResolutionStrategy(
                    new android.util.Size(4080, 3060),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                  )
                )
                .build()
            )
            .setJpegQuality(100)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build();
          updateRotation();
          ctx
            .getSystemService(DisplayManager.class)
            .registerDisplayListener(rotations, null);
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
    manualRequested = false;
    guide.clear();
    provider.unbind(feed, analyzer, shutter);
    worker.execute(() -> resetSingle(false));
  }

  private void reconcile() {
    if (stopped) return;
    // A review waits for the archive receipt, but must turn off torch/camera.
    if (exposing) {
      if (pending != null && !pause.isEmpty()) releaseCamera();
      return;
    }
    if (!pause.isEmpty()) {
      releaseCamera();
      if (!pause.equals(acknowledged)) {
        acknowledged = pause;
        if (!pause.equals("hidden")) emit("buddyPaused", pause);
      }
      return;
    }
    acknowledged = "";
    if (
      shutter == null ||
      !isAttachedToWindow() ||
      (front == requestedFront && bound)
    ) return;
    releaseCamera();
    front = requestedFront;
    try {
      var owner = (LifecycleOwner) ctx.getCurrentActivity();
      CameraSelector selector = front
        ? CameraSelector.DEFAULT_FRONT_CAMERA
        : CameraSelector.DEFAULT_BACK_CAMERA;
      Camera camera;
      ViewPort viewport = preview.getViewPort();
      if (viewport != null && !singleStream) {
        UseCaseGroup group = new UseCaseGroup.Builder()
          .setViewPort(viewport)
          .addUseCase(feed)
          .addUseCase(analyzer)
          .addUseCase(shutter)
          .build();
        camera = provider.bindToLifecycle(owner, selector, group);
      } else camera = provider.bindToLifecycle(
        owner,
        selector,
        singleStream
          ? new UseCase[] { feed, analyzer }
          : new UseCase[] { feed, analyzer, shutter }
      );
      bound = true;
      armAfter = SystemClock.elapsedRealtime() + 950;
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
        lamp = new ScanTorch.Lamp(
          info.getTorchState(),
          camera.getCameraControl()::enableTorch
        );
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
    ctx
      .getSystemService(DisplayManager.class)
      .unregisterDisplayListener(rotations);
    guide.clear();
    worker.execute(() -> {
      if (single != null) try {
        single.close();
      } catch (Exception ignored) {}
      single = null;
    });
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

  private void resetSingle(boolean forget) {
    if (single != null) single.reset(forget);
  }

  private SinglePage detector() throws Exception {
    if (single == null) single = new SinglePage(ctx);
    return single;
  }

  private boolean resumed() {
    return (
      ctx.getCurrentActivity() instanceof LifecycleOwner owner &&
      owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
    );
  }

  private void manualCapture() {
    if (
      stopped ||
      !bound ||
      busy ||
      exposing ||
      !pause.isEmpty() ||
      !resumed() ||
      front != requestedFront
    ) return;
    if (singleStream) {
      // Only old emulator HALs lack a dedicated still stream.
      manualRequested = true;
      return;
    }
    generation++;
    busy = true;
    exposing = true;
    say(Stage.PROCESSING);
    worker.execute(() -> resetSingle(false));
    shoot(null, null, 0, true);
  }

  private void analyze(ImageProxy image) {
    long now = SystemClock.elapsedRealtime();
    int current = generation;
    try {
      if (stopped || !bound || busy) return;
      boolean manual = manualRequested;
      int degrees = image.getImageInfo().getRotationDegrees();
      if (manual && singleStream) {
        manualRequested = false;
        Bitmap snapshot = image.toBitmap();
        post(() -> {
          if (
            stopped ||
            !bound ||
            busy ||
            exposing ||
            current != generation ||
            !pause.isEmpty() ||
            !resumed()
          ) {
            snapshot.recycle();
            return;
          }
          manualRequested = false;
          busy = true;
          exposing = true;
          say(Stage.PROCESSING);
          shoot(null, snapshot, degrees, true);
        });
        return;
      }
      if (
        now < retryAfter ||
        (now - tick < 160 && (single == null || !single.awaiting()))
      ) return;
      tick = now;
      SinglePage.Reading reading = detector().analyze(
        image,
        now,
        current,
        automatic,
        armAfter
      );
      Bitmap snapshot = reading.confirmed() != null && singleStream
        ? image.toBitmap()
        : null;
      post(() -> {
        if (
          stopped ||
          !bound ||
          busy ||
          exposing ||
          current != generation ||
          !pause.isEmpty() ||
          !resumed()
        ) {
          if (snapshot != null) snapshot.recycle();
          return;
        }
        Stage stage = Stage.valueOf(reading.stage());
        var observation = reading.observation();
        if (observation != null) {
          guide.showSingle(
            new ScanGate.Reading(
              stage,
              observation.rawCorners(),
              reading.heldMs()
            ),
            observation.sensorToBuffer(),
            observation.normalized(),
            observation.width / (float) observation.height,
            front
          );
        } else guide.clear();
        say(stage);
        if (reading.confirmed() != null) {
          if (
            !automatic ||
            !SinglePage.canFire(reading, SystemClock.elapsedRealtime())
          ) {
            if (snapshot != null) snapshot.recycle();
            say(Stage.HOLD);
            return;
          }
          // Actual ownership is claimed only on the UI thread. A manual tap
          // may arrive between preview analysis and this runnable. Whichever
          // owns the shot clears the pending request and wins exactly once.
          boolean useManual = singleStream && manualRequested;
          manualRequested = false;
          busy = true;
          exposing = true;
          shoot(
            useManual ? null : reading.confirmed(),
            snapshot,
            degrees,
            useManual
          );
        }
      });
    } catch (Exception | OutOfMemoryError e) {
      resetSingle(false);
      post(() -> {
        if (
          stopped || !bound || exposing || busy || current != generation
        ) return;
        guide.clear();
        say(Stage.CAMERA_ERROR);
      });
    } finally {
      image.close();
    }
  }

  // Only the arrival of a camera frame has a deadline. After arrival the
  // worker owns the intact JPEG and may take longer for a large local crop.
  static final class ExposureDeadline {

    private final java.util.concurrent.atomic.AtomicBoolean awaiting =
      new java.util.concurrent.atomic.AtomicBoolean(true);

    boolean arrive() {
      return awaiting.compareAndSet(true, false);
    }

    boolean expire() {
      return awaiting.compareAndSet(true, false);
    }
  }

  private volatile File taking;
  private ExposureDeadline exposure;
  private final Runnable exposureTimeout = () -> {
    if (
      stopped || taking == null || exposure == null || !exposure.expire()
    ) return;
    failed(taking);
    releaseCamera();
    if (pause.isEmpty()) reconcile();
  };

  private void shoot(
    SinglePage.Observation expected,
    Bitmap snapshot,
    int degrees,
    boolean manual
  ) {
    if (stopped) {
      if (snapshot != null) snapshot.recycle();
      return;
    }
    File path = new File(
      ctx.getFilesDir(),
      "scans/" + UUID.randomUUID() + ".jpg"
    );
    taking = path;
    acceptedAt = 0;
    ExposureDeadline deadline = new ExposureDeadline();
    exposure = deadline;
    if (snapshot != null) {
      // The older virtual camera already delivered its frame.
      deadline.arrive();
      worker.execute(() -> {
        try {
          try (FileOutputStream stream = new FileOutputStream(path)) {
            if (
              !snapshot.compress(Bitmap.CompressFormat.JPEG, 100, stream)
            ) throw new IOException();
            stream.getFD().sync();
          }
          ExifInterface exif = new ExifInterface(path);
          exif.setAttribute(
            ExifInterface.TAG_ORIENTATION,
            String.valueOf(ExifInterface.ORIENTATION_NORMAL)
          );
          exif.rotate(degrees);
          exif.saveAttributes();
          prepare(path, expected, null, manual);
        } catch (Exception | OutOfMemoryError e) {
          post(() -> failed(path));
        } finally {
          snapshot.recycle();
        }
      });
      return;
    }
    postDelayed(exposureTimeout, 12000);
    try {
      shutter.takePicture(
        worker,
        new ImageCapture.OnImageCapturedCallback() {
          @Override
          public void onCaptureSuccess(ImageProxy frame) {
            Object geometry = null;
            try {
              if (taking != path || stopped || !deadline.arrive()) return;
              post(() -> {
                if (taking == path) removeCallbacks(exposureTimeout);
              });
              geometry = SinglePage.writeStill(frame, path);
            } catch (Exception | OutOfMemoryError e) {
              if (!path.isFile()) {
                post(() -> failed(path));
                return;
              }
            } finally {
              frame.close();
            }
            prepare(path, expected, geometry, manual);
          }

          @Override
          public void onError(ImageCaptureException e) {
            if (deadline.expire()) post(() -> failed(path));
          }
        }
      );
    } catch (RuntimeException failure) {
      if (deadline.expire()) failed(path);
    }
  }

  private void prepare(
    File path,
    SinglePage.Observation expected,
    Object geometry,
    boolean manual
  ) {
    if (stopped || taking != path) {
      if (!CaptureJournal.has(ctx, path.getName())) path.delete();
      return;
    }
    File scan = new File(path.getParentFile(), UUID.randomUUID() + ".png");
    SinglePage.Prepared prepared = null;
    java.util.concurrent.atomic.AtomicBoolean accepted =
      new java.util.concurrent.atomic.AtomicBoolean();
    try {
      // We may tell the user to turn the page only after the whole still
      // identity/quality decision has succeeded. Manual review is separate.
      prepared = detector().prepare(
        path,
        scan,
        expected,
        geometry,
        !manual && expected != null
          ? plan -> {
            try {
              // Write and verify the exact recoverable crop receipt before
              // telling the user to move. If storage fails, keep the legacy
              // late-save feedback rather than promise an unrecoverable shot.
              CaptureJournal.mark(ctx, path, scan, plan);
            } catch (Exception journalFailure) {
              return;
            }
            if (accepted.compareAndSet(false, true)) {
              long at = SystemClock.elapsedRealtime();
              post(() -> frameCaptured(path, at));
              Runnable hook = testBeforeCrop;
              if (
                hook != null && ctx.getPackageName().endsWith(".uitest")
              ) hook.run();
            }
          }
          : null
      );
    } catch (Exception | OutOfMemoryError ignored) {
      scan.delete();
    }
    if (prepared == null || !prepared.accepted()) scan.delete();
    SinglePage.Prepared result = prepared;
    // Only remember the actual still. An old preview might show a
    // different leaf if the user explicitly keeps an uncertain original.
    byte[] remembered = prepared == null ? null : prepared.signature();
    boolean earlyFeedback = accepted.get();
    post(() -> captured(path, result, remembered, manual, earlyFeedback));
  }

  private void frameCaptured(File path, long at) {
    if (stopped || taking != path || acceptedAt != 0) return;
    acceptedAt = at;
    if (!resumed() || !pause.isEmpty()) return;
    guide.clear();
    say(Stage.CAPTURED);
    // Native haptic avoids waiting for RN, PNG encoding or a DB receipt.
    // This is the only vibration for an auto-validated shot, even if the
    // subsequent save fails and requires explicit review/retry.
    java.util.function.Consumer<String> hook = testCaptureFeedback;
    if (hook != null && ctx.getPackageName().endsWith(".uitest")) hook.accept(
      path.getName()
    );
    try {
      android.os.Vibrator vibrator = ctx.getSystemService(
        android.os.Vibrator.class
      );
      if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(
        android.os.VibrationEffect.createOneShot(
          65,
          android.os.VibrationEffect.DEFAULT_AMPLITUDE
        )
      );
    } catch (RuntimeException ignored) {}
    WritableMap event = Arguments.createMap();
    event.putString("name", path.getName());
    emit("buddyFrameCaptured", event);
  }

  private void captured(
    File path,
    SinglePage.Prepared result,
    byte[] remembered,
    boolean manual,
    boolean earlyFeedback
  ) {
    List<String> pages = result != null && result.accepted()
      ? List.of(result.name())
      : List.of();
    if (stopped || taking != path) {
      // Acknowledged stills survive a disposed native view. Startup recovery
      // knows the exact crop and will finish the archive transaction.
      if (!CaptureJournal.has(ctx, path.getName())) {
        path.delete();
        for (String name : pages) new File(path.getParentFile(), name).delete();
      }
      return;
    }
    removeCallbacks(exposureTimeout);
    taking = null;
    exposure = null;
    pending = path.getName();
    pendingPages = pages;
    pendingSignature = remembered;
    Logbook.record(
      Logbook.Event.CAPTURE,
      pages.isEmpty() ? Logbook.Result.FAILED : Logbook.Result.OK
    );
    // A manual scan or uncertain result must be reviewed, without leaving a
    // live camera/torch behind the review image. The original always exists.
    if (manual || pages.isEmpty()) releaseCamera();
    WritableMap capture = Arguments.createMap();
    capture.putString("name", pending);
    capture.putBoolean("manual", manual);
    capture.putBoolean("earlyFeedback", earlyFeedback);
    WritableArray names = Arguments.createArray();
    for (String name : pages) names.pushString(name);
    capture.putArray("pages", names);
    emit("buddyShot", capture);
  }

  private void finishReceipt(String receipt) {
    if (pending == null || stopped) return;
    String name = pending;
    boolean ok = ("ok:" + name).equals(receipt),
      discard = ("discard:" + name).equals(receipt),
      error = ("error:" + name).equals(receipt);
    if (!ok && !discard && !error) return;
    List<String> files = pendingPages;
    byte[] signature = pendingSignature;
    pending = null;
    pendingPages = List.of();
    pendingSignature = null;
    if (ok) {
      lastSaved = name;
      // Keep the existing post-receipt duplicate/settling window. The user
      // can turn the physical page earlier, but another exposure still waits
      // for the receipt and the established camera settling interval.
      retryAfter = SystemClock.elapsedRealtime() + ScanGate.PAGE_TURN_MS;
      worker.execute(() -> {
        if (single != null) single.remember(signature);
        try (Store store = new Store(ctx)) {
          CaptureJournal.finishIfArchived(ctx, store, name);
        } catch (Exception ignored) {
          /* startup recovery is idempotent */
        }
      });
      say(Stage.SAVED);
    } else {
      retryAfter = SystemClock.elapsedRealtime() + 400;
      worker.execute(() -> {
        resetSingle(false);
        if (discard) cleanupDiscard(name, files);
      });
      stats.finish(error ? Logbook.Result.FAILED : Logbook.Result.CANCEL);
      say(error ? Stage.SHOT_ERROR : Stage.SEARCH);
    }
    acceptedAt = 0;
    exposing = false;
    busy = false;
    reconcile();
  }

  private void cleanupDiscard(String name, List<String> pages) {
    // The user explicitly discarded this pending shot. A save may have
    // committed before an interrupted response, so never reclaim referenced
    // or staged media; on uncertainty leave it for normal startup pruning.
    try {
      Store store = new Store(ctx);
      try {
        synchronized (Store.transfers) {
          new Requests(store).transaction(() -> {
            String archive = store.read();
            var retained = archive.isEmpty()
              ? new HashSet<String>()
              : Expiry.files(new org.json.JSONObject(archive));
            retained.addAll(store.staged());
            var candidates = new HashSet<String>(pages);
            candidates.add(name);
            candidates.add(name.substring(0, name.length() - 4) + ".png");
            for (int side = 0; side < 2; side++) candidates.add(
              Vision.spreadName(name, side)
            );
            // Explicit retake/discard also removes the recovery receipt.
            // If removing it fails, retain the source instead of dropping it.
            CaptureJournal.discard(ctx, name);
            for (String candidate : candidates)
              if (!retained.contains(candidate)) store.file(candidate).delete();
            return null;
          });
        }
      } finally {
        store.db.close();
      }
    } catch (Exception ignored) {}
  }

  private void failed(File path) {
    // A delayed failure callback must never unlink a committed original.
    if (stopped || taking != path) return;
    path.delete();
    removeCallbacks(exposureTimeout);
    taking = null;
    exposure = null;
    acceptedAt = 0;
    retryAfter = SystemClock.elapsedRealtime() + 1500;
    exposing = false;
    busy = false;
    worker.execute(() -> resetSingle(false));
    say(Stage.SHOT_ERROR);
    if (pause.equals("hidden")) reconcile();
  }
}
