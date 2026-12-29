package app.notesbuddy;

import static app.notesbuddy.ScanTorch.State.*;
import static org.junit.Assert.*;

import android.app.Instrumentation;
import androidx.camera.core.CameraState;
import androidx.camera.core.TorchState;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.lifecycle.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;

/** Drive the controller independently of a camera or React Native. */
@RunWith(AndroidJUnit4.class)
public class ScanTorchTest implements LifecycleOwner {

  private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
  private final LifecycleRegistry lifecycle = new LifecycleRegistry(this);
  private final MutableLiveData<CameraState> camera = new MutableLiveData<>();
  private final MutableLiveData<Integer> light = new MutableLiveData<>(TorchState.OFF);
  private final List<Boolean> calls = new ArrayList<>();
  private final List<CallbackToFutureAdapter.Completer<Void>> results = new ArrayList<>();
  private volatile ScanTorch.State state = HIDDEN;
  private ScanTorch torch;

  public Lifecycle getLifecycle() {
    return lifecycle;
  }

  @Before
  public void start() {
    instr.runOnMainSync(() -> {
      var lamp = new ScanTorch.Lamp(light, on ->
        CallbackToFutureAdapter.getFuture(done -> {
          calls.add(on);
          results.add(done);
          light.setValue(on ? TorchState.ON : TorchState.OFF);
          return "test torch";
        })
      );
      torch = new ScanTorch(this, camera, lamp, next -> state = next);
      lifecycle.setCurrentState(Lifecycle.State.RESUMED);
      torch.toggle();
    });
    assertTrue(calls.isEmpty());
    instr.runOnMainSync(() -> camera.setValue(CameraState.create(CameraState.Type.OPEN)));
    assertEquals(OFF, state);
  }

  @After
  public void stop() {
    instr.runOnMainSync(torch::close);
  }

  @Test
  public void waitForConfirmationAndObserveExternalOff() {
    instr.runOnMainSync(() -> {
      torch.toggle();
      torch.toggle();
    });
    assertEquals(List.of(true), calls);
    assertEquals(PENDING, state);
    results.get(0).set(null);
    instr.waitForIdleSync();
    assertEquals(ON, state);
    instr.runOnMainSync(() -> light.setValue(TorchState.OFF));
    assertEquals(OFF, state);
  }

  @Test
  public void lateSuccessAfterDisconnectCannotRelight() {
    instr.runOnMainSync(() -> {
      torch.toggle();
      camera.setValue(CameraState.create(CameraState.Type.CLOSED));
      torch.toggle();
    });
    assertEquals(HIDDEN, state);
    assertEquals(List.of(true, false), calls);
    instr.runOnMainSync(() -> camera.setValue(CameraState.create(CameraState.Type.OPEN)));
    results.get(0).set(null);
    instr.waitForIdleSync();
    assertEquals(OFF, state);
  }

  @Test
  public void failureRequiresConfirmedOff() {
    instr.runOnMainSync(torch::toggle);
    results.get(0).setException(new IllegalStateException());
    instr.waitForIdleSync();
    assertEquals(List.of(true, false), calls);
    assertEquals(PENDING, state);
    results.get(1).setCancelled();
    instr.waitForIdleSync();
    assertEquals(ERROR, state);
    instr.runOnMainSync(torch::toggle);
    assertEquals(List.of(true, false, false), calls);
    results.get(2).set(null);
    instr.waitForIdleSync();
    assertEquals(OFF, state);
  }
}
