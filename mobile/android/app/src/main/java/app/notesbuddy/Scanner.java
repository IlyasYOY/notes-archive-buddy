package app.notesbuddy;

import android.os.SystemClock;
import android.util.Size;
import android.widget.FrameLayout;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.LifecycleOwner;
import com.facebook.react.bridge.*;
import com.facebook.react.modules.core.DeviceEventManagerModule;
import com.facebook.react.uimanager.*;
import com.facebook.react.uimanager.annotations.ReactProp;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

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
      if (receipt == null || view.pending == null || !receipt.endsWith(view.pending)) return;
      if (receipt.startsWith("ok:")) view.last = view.candidate;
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
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private ProcessCameraProvider provider;
  private ImageCapture shutter;
  private Preview feed;
  private ImageAnalysis analyzer;
  private volatile boolean stopped, busy;
  private boolean front;
  private volatile String pending;
  private byte[] last, candidate;
  private int stable;
  private long tick;
  private String hint = "";

  Scanner(ThemedReactContext c) {
    super(c);
    ctx = c;
    OpenCVLoader.initLocal();
    preview = new PreviewView(c);
    preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    addView(preview, new LayoutParams(-1, -1));
  }

  private void emit(String name, String text) {
    if (!stopped) ctx
      .getReactApplicationContext()
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
      .emit(name, text);
  }

  private void say(String text) {
    if (!hint.equals(text)) {
      hint = text;
      emit("buddyHint", text);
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
            .setTargetResolution(new Size(720, 540))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build();
          analyzer.setAnalyzer(worker, this::analyze);
          shutter = new ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build();
          provider.bindToLifecycle(
            (LifecycleOwner) ctx.getCurrentActivity(),
            front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA,
            feed,
            analyzer,
            shutter
          );
          say("Покажи все края листа");
        } catch (Exception e) {
          say("Камера недоступна. Смени камеру");
        }
      },
      ctx.getMainExecutor()
    );
  }

  private void stop() {
    if (stopped) return;
    stopped = true;
    if (provider != null && shutter != null) provider.unbind(feed, analyzer, shutter);
    worker.shutdown();
  }

  public void onDetachedFromWindow() {
    stop();
    super.onDetachedFromWindow();
  }

  // Compare local ink, not average paper brightness. A changed paragraph
  // should count even when the rest of both sheets is blank.
  static byte[] signature(Mat page, Vision.Pool p) {
    Mat small = p.mat(),
      base = p.mat();
    Imgproc.resize(page, small, new org.opencv.core.Size(96, 96), 0, 0, Imgproc.INTER_AREA);
    Imgproc.GaussianBlur(small, base, new org.opencv.core.Size(9, 9), 2);
    Core.subtract(base, small, small);
    Imgproc.threshold(small, small, 6, 255, Imgproc.THRESH_TOZERO);
    byte[] result = new byte[96 * 96];
    small.get(0, 0, result);
    return result;
  }

  static boolean similar(byte[] a, byte[] b) {
    if (a == null || b == null) return false;
    double best = 1;
    for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) {
      double ab = 0,
        aa = 0,
        bb = 0;
      for (int y = 4; y < 92; y++) for (int x = 4; x < 92; x++) {
        if (Math.abs(x - 48) < 3) continue;
        int u = Math.min(55, a[96 * y + x] & 255);
        int v = Math.min(55, b[96 * (y + dy) + x + dx] & 255);
        aa += u * u;
        bb += v * v;
        ab += u * v;
      }
      if (aa + bb < 3500) return true;
      best = Math.min(best, 1 - (2 * ab) / (aa + bb));
    }
    return best < .34;
  }

  static double distance(byte[] a, byte[] b) {
    if (a == null || b == null) return 255;
    double sum = 0;
    for (int i = 0; i < a.length; i++) sum += Math.abs((a[i] & 255) - (b[i] & 255));
    return sum / a.length;
  }

  private void analyze(ImageProxy image) {
    long now = SystemClock.elapsedRealtime();
    try (Vision.Pool p = new Vision.Pool()) {
      if (stopped || busy || now - tick < 160) return;
      tick = now;
      ImageProxy.PlaneProxy plane = image.getPlanes()[0];
      Mat gray = p.keep(
        new Mat(image.getHeight(), image.getWidth(), CvType.CV_8UC1, plane.getBuffer(), plane.getRowStride())
      );
      Point[] corners = Vision.outline(gray);
      if (corners == null) {
        stable = 0;
        say("Покажи все края листа");
        return;
      }
      Mat page = Vision.warp(gray, corners, p),
        lap = p.mat();
      Imgproc.Laplacian(page, lap, CvType.CV_32F);
      if (Vision.deviation(lap, p) < 5) {
        stable = 0;
        say("Дождись резкости");
        return;
      }
      byte[] next = signature(page, p);
      stable = similar(candidate, next) && distance(candidate, next) < 4 ? stable + 1 : 0;
      candidate = next;
      if (similar(last, next)) {
        say("Можно листать");
        return;
      }
      if (stable < 3) {
        say("Держи ровно");
        return;
      }
      busy = true;
      stable = 0;
      say("Обрабатываю…");
      post(this::shoot);
    } catch (Exception e) {
      stable = 0;
      say("Попробуй изменить угол");
    } finally {
      image.close();
    }
  }

  private void shoot() {
    if (stopped) return;
    File path = new File(ctx.getFilesDir(), "scans/" + UUID.randomUUID() + ".jpg");
    shutter.takePicture(
      new ImageCapture.OutputFileOptions.Builder(path).build(),
      ctx.getMainExecutor(),
      new ImageCapture.OnImageSavedCallback() {
        public void onImageSaved(ImageCapture.OutputFileResults result) {
          if (stopped) {
            path.delete();
            return;
          }
          pending = path.getName();
          emit("buddyShot", pending);
        }

        public void onError(ImageCaptureException e) {
          busy = false;
          path.delete();
          say("Не удалось снять. Держи ровно");
        }
      }
    );
  }
}
