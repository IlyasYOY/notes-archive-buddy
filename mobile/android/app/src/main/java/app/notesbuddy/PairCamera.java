package app.notesbuddy;

import android.app.KeyguardManager;
import android.os.PowerManager;
import android.widget.FrameLayout;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.LifecycleOwner;
import com.facebook.react.bridge.LifecycleEventListener;
import com.facebook.react.modules.core.DeviceEventManagerModule;
import com.facebook.react.uimanager.SimpleViewManager;
import com.facebook.react.uimanager.ThemedReactContext;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.ByteBuffer;
import java.util.concurrent.*;

/** Inline, foreground-only QR preview. No photo capture or file output. */
final class PairCamera extends FrameLayout implements LifecycleEventListener {

  static final class Manager extends SimpleViewManager<PairCamera> {

    public String getName() {
      return "BuddyPairCamera";
    }

    protected PairCamera createViewInstance(ThemedReactContext context) {
      return new PairCamera(context);
    }

    @Override
    public void onDropViewInstance(PairCamera view) {
      view.stop();
      super.onDropViewInstance(view);
    }
  }

  private final ThemedReactContext ctx;
  final PreviewView surface;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final QRCodeReader reader = new QRCodeReader();
  private volatile boolean done;
  private byte[] pixels = new byte[0];
  private ProcessCameraProvider provider;
  private Preview feed;
  private ImageAnalysis analysis;

  PairCamera(ThemedReactContext context) {
    super(context);
    ctx = context;
    surface = new PreviewView(context);
    surface.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    surface.setScaleType(PreviewView.ScaleType.FILL_CENTER);
    addView(surface, new LayoutParams(-1, -1));
    ctx.addLifecycleEventListener(this);
  }

  private boolean active() {
    return (
      !done &&
      isAttachedToWindow() &&
      !ctx.getSystemService(KeyguardManager.class).isKeyguardLocked() &&
      ctx.getSystemService(PowerManager.class).isInteractive()
    );
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    var camera = ProcessCameraProvider.getInstance(ctx);
    camera.addListener(
      () -> {
        if (!active()) return;
        try {
          var owner = (LifecycleOwner) ctx.getCurrentActivity();
          feed = new Preview.Builder().build();
          feed.setSurfaceProvider(surface.getSurfaceProvider());
          analysis = new ImageAnalysis.Builder()
            .setTargetResolution(new android.util.Size(1280, 720))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build();
          analysis.setAnalyzer(worker, this::read);
          provider = camera.get();
          provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, feed, analysis);
        } catch (Exception error) {
          stop();
          ctx
            .getReactApplicationContext()
            .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
            .emit("buddyPairCameraError", null);
        }
      },
      ctx.getMainExecutor()
    );
  }

  // CameraX attaches its TextureView after React Native lays out the parent.
  @Override
  public void requestLayout() {
    super.requestLayout();
    post(() -> {
      if (done || getWidth() == 0 || getHeight() == 0) return;
      measure(
        MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.EXACTLY)
      );
      layout(getLeft(), getTop(), getRight(), getBottom());
    });
  }

  void accept(String invitation) {
    if (!active()) return;
    stop();
    ctx.getReactApplicationContext().getNativeModule(WifiModule.class).submit(invitation);
  }

  private void stop() {
    if (done) return;
    done = true;
    ctx.removeLifecycleEventListener(this);
    if (analysis != null) analysis.clearAnalyzer();
    if (provider != null) provider.unbind(feed, analysis);
    worker.shutdown();
  }

  @Override
  protected void onDetachedFromWindow() {
    stop();
    super.onDetachedFromWindow();
  }

  public void onHostResume() {}

  public void onHostPause() {
    stop();
  }

  public void onHostDestroy() {
    stop();
  }

  static String decode(QRCodeReader reader, LuminanceSource source) throws Exception {
    String qr = reader.decode(new BinaryBitmap(new HybridBinarizer(source))).getText();
    new WifiLink.Invitation(qr);
    return qr;
  }

  private void read(ImageProxy frame) {
    try {
      if (done) return;
      int w = frame.getWidth(),
        h = frame.getHeight();
      ImageProxy.PlaneProxy y = frame.getPlanes()[0];
      ByteBuffer raw = y.getBuffer().duplicate();
      int start = raw.position();
      if (pixels.length < w * h) pixels = new byte[w * h];
      for (int row = 0; row < h; row++) {
        raw.position(start + row * y.getRowStride());
        raw.get(pixels, row * w, w);
      }
      LuminanceSource source = new PlanarYUVLuminanceSource(pixels, w, h, 0, 0, w, h, false);
      String qr = decode(reader, source);
      post(() -> accept(qr));
    } catch (Exception ignored) {
      // Unrelated QR codes and non-matching frames are discarded.
    } finally {
      reader.reset();
      frame.close();
    }
  }
}
