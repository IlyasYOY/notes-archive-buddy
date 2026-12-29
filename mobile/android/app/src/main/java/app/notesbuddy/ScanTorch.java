package app.notesbuddy;

import android.os.Handler;
import android.os.Looper;
import androidx.camera.core.*;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/** One binding, on the UI thread. Never restore a torch request on resume. */
final class ScanTorch implements DefaultLifecycleObserver {

  enum State {
    HIDDEN,
    OFF,
    PENDING,
    ON,
    ERROR,
  }

  record Lamp(LiveData<Integer> state, Function<Boolean, ListenableFuture<Void>> enable) {}

  private final LifecycleOwner owner;
  private final LiveData<CameraState> camera;
  private final Lamp lamp;
  private final Consumer<State> display;
  private final Handler main = new Handler(Looper.getMainLooper());
  private State state = State.HIDDEN;
  private boolean resumed;
  private int request;

  private final Observer<CameraState> connection = ignored -> refresh();
  private final Observer<Integer> light = value -> {
    if (state == State.ON && value != TorchState.ON) show(State.OFF);
  };

  ScanTorch(LifecycleOwner owner, LiveData<CameraState> camera, Lamp lamp, Consumer<State> display) {
    this.owner = owner;
    this.camera = camera;
    this.lamp = lamp;
    this.display = display;
    camera.observe(owner, connection);
    lamp.state.observe(owner, light);
    owner.getLifecycle().addObserver(this);
  }

  private void show(State next) {
    state = next;
    display.accept(next);
  }

  public void onResume(LifecycleOwner owner) {
    resumed = true;
    refresh();
  }

  public void onPause(LifecycleOwner owner) {
    resumed = false;
    refresh();
  }

  private void refresh() {
    CameraState current = camera.getValue();
    if (
      !resumed || current == null || current.getType() != CameraState.Type.OPEN || current.getError() != null
    ) {
      hide();
    } else if (state == State.HIDDEN) {
      if (Integer.valueOf(TorchState.ON).equals(lamp.state.getValue())) change(false);
      else show(State.OFF);
    }
  }

  void close() {
    owner.getLifecycle().removeObserver(this);
    camera.removeObserver(connection);
    lamp.state.removeObserver(light);
    hide();
  }

  private void hide() {
    if (state == State.HIDDEN) return;
    boolean needsOff = state != State.OFF;
    request++;
    main.removeCallbacksAndMessages(null);
    show(State.HIDDEN);
    if (needsOff) {
      try {
        lamp.enable.apply(false);
      } catch (RuntimeException ignored) {
        // A disconnected camera may reject commands. Scanner still unbinds it.
      }
    }
  }

  void toggle() {
    if (state == State.HIDDEN || state == State.PENDING) return;
    // After a failed switch-off, a tap retries OFF.
    change(state == State.OFF);
  }

  private void change(boolean on) {
    int id = ++request;
    show(State.PENDING);
    main.postDelayed(() -> failed(id, on), 3000);
    try {
      // CameraX publishes optimistic LiveData before the capture result arrives.
      // Require both a successful future and matching state before showing ON.
      var result = lamp.enable.apply(on);
      result.addListener(
        () -> {
          if (id != request) return;
          try {
            result.get();
            if (Integer.valueOf(on ? TorchState.ON : TorchState.OFF).equals(lamp.state.getValue())) {
              request++;
              main.removeCallbacksAndMessages(null);
              show(on ? State.ON : State.OFF);
              return;
            }
          } catch (Exception ignored) {
            // Canceled or rejected by the camera.
          }
          failed(id, on);
        },
        main::post
      );
    } catch (RuntimeException failure) {
      failed(id, on);
    }
  }

  private void failed(int id, boolean on) {
    if (id != request) return;
    request++;
    main.removeCallbacksAndMessages(null);
    if (on) change(false);
    else show(State.ERROR);
  }
}
