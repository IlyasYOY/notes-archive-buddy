package app.notesbuddy;

import static org.junit.Assert.*;

import android.os.*;
import androidx.camera.core.TorchState;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.lifecycle.MutableLiveData;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class CameraTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("camera")));
    begin();
    instr.getUiAutomation().grantRuntimePermission(context.getPackageName(), "android.permission.CAMERA");
  }

  @After
  public void cleanup() throws Exception {
    Scanner.testLamp = null;
    if (store != null) end();
  }

  void scans(int n) {
    waitUntil("expected " + n + " stored sheets", () -> count("SELECT count(*) FROM targets") == n, 24000);
  }

  void hint(String stage) {
    assertTrue("camera " + stage, phone.wait(Until.hasObject(By.res("hint-" + stage)), 20000));
  }

  void log(String msg) {
    Bundle log = new Bundle();
    log.putString("stream", msg + "\n");
    instr.sendStatus(0, log);
  }

  private void torchButton(String action) {
    assertTrue(action, phone.wait(Until.hasObject(By.res("scan-torch").desc(action).enabled(true)), 6000));
  }

  @Test
  public void torch() throws Exception {
    var light = new MutableLiveData<>(TorchState.OFF);
    // Only the rear LED is simulated. CameraX still owns preview, capture and binding.
    Scanner.testLamp = new ScanTorch.Lamp(light, on ->
      CallbackToFutureAdapter.getFuture(done -> {
        light.setValue(on ? TorchState.ON : TorchState.OFF);
        done.set(null);
        return "test torch";
      })
    );
    open(true);
    tap("nav-scan");
    scans(2);
    hint("DUPLICATE");
    String enable = "Включить подсветку",
      disable = "Выключить подсветку";
    torchButton(enable);
    photo("torch-off");
    tap("scan-torch");
    torchButton(disable);
    photo("torch-on");
    assertEquals(TorchState.ON, (int) light.getValue());
    phone.setOrientationLeft();
    torchButton(disable);
    photo("torch-wide");
    phone.setOrientationNatural();
    tap("scan-torch");
    torchButton(enable);
    tap("scan-torch");
    torchButton(disable);
    phone.pressHome();
    waitUntil("background turns off light", () -> light.getValue() == TorchState.OFF, 4000);
    openAppAgain();
    torchButton(enable);
    hint("DUPLICATE");
    tap("scan-torch");
    torchButton(disable);
    tap("scan-preview");
    find("deck-top");
    assertEquals(TorchState.OFF, (int) light.getValue());
    back();
    torchButton(enable);
    hint("DUPLICATE");
    scans(2);
    tap("scan-torch");
    torchButton(disable);
    if ("true".equals(InstrumentationRegistry.getArguments().getString("secondCamera"))) {
      tap("scan-switch");
      scans(4);
      hint("DUPLICATE");
      assertEquals(TorchState.OFF, (int) light.getValue());
      if (!phone.hasObject(By.res("scan-torch"))) photo("torch-unsupported");
      tap("scan-switch");
      torchButton(enable);
      // Switch on while CameraX is delivering the new spread.
      find("scan-torch").click();
      scans(6);
      hint("DUPLICATE");
      torchButton(disable);
    }
    tap("scan-close");
    find("nav-scan");
    assertEquals(TorchState.OFF, (int) light.getValue());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void reviewWhileSending() throws Exception {
    CountDownLatch ready = new CountDownLatch(1);
    ArchiveModule.testApi = (file, options) -> {
      calls.add(1);
      if (file.length() < 1000 || !options.contains("gpt-6-luna") || !options.contains("NAB|")) return "{}";
      try {
        if (!ready.await(50, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Review");
    };
    open(true);
    try {
      tap("nav-scan");
      scans(2);
      photo("saved");
      hint("DUPLICATE");
      photo("contour");
      tap("scan-preview");
      find("deck-top");
      photo("quick");
      assertTrue(calls.isEmpty());
      drag("deck-top", -.67f, 0);
      waitUntil("trash one half", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 6000);
      drag("deck-top", .68f, 0);
      waitUntil("one swipe", () -> calls.size() == 1, 6000);
      photo("review-sending");
      back();
      hint("DUPLICATE");
      photo("resumed");
      scans(2);
      ready.countDown();
      waitUntil(
        "reply while camera open",
        () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1,
        9000
      );
      hint("DUPLICATE");
      tap("scan-close");
      find("card-stack");
      assertEquals(2, count("SELECT count(*) FROM targets"));
      assertEquals(1, calls.size());
      assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=1 AND active=1"));
      log("Two sheets, one trashed, one completed in camera, one API request, zero duplicate scans.");
    } finally {
      ready.countDown();
    }
  }

  @Test
  public void blockedWriteAndRetry() throws Exception {
    open(true);
    // The first commit must fail even though the exposure has succeeded.
    // Closing the camera must wait and must then be cancelled on error.
    store.db.execSQL(
      "CREATE TRIGGER fail_scan BEFORE INSERT ON library BEGIN SELECT RAISE(ABORT, 'test'); END"
    );
    try {
      store.db.beginTransaction();
      try {
        tap("nav-scan");
        hint("PROCESSING");
        tap("scan-close");
        back();
        find("scan-preview");
      } finally {
        store.db.endTransaction();
      }
      hint("SAVE_ERROR");
      photo("failed");
      assertEquals(0, count("SELECT count(*) FROM targets"));
      assertFalse(phone.hasObject(By.res("hint-SAVED")));
    } finally {
      store.db.execSQL("DROP TRIGGER fail_scan");
    }
    scans(2);
    hint("DUPLICATE");
    tap("scan-close");
    find("nav-scan");
    assertTrue(calls.isEmpty());
    for (String button : new String[] { "scan-preview", "scan-close" }) {
      store.db.beginTransaction();
      try {
        tap("nav-scan");
        hint("PROCESSING");
        tap(button);
        back();
        assertTrue(phone.hasObject(By.res("hint-PROCESSING")));
      } finally {
        store.db.endTransaction();
      }
      if (button.equals("scan-preview")) {
        find("deck-top");
        scans(4);
        back();
        hint("DUPLICATE");
        back();
      } else scans(6);
      find("nav-scan");
    }
    assertTrue(calls.isEmpty());
    log(
      "First transaction rolled back. Retry + preview + close yielded 3 whole spreads, 6 sheets, zero requests."
    );
  }

  @Test
  public void quickSelectionAndRetake() throws Exception {
    archive(6, 2, true);
    open(true);
    tap("card-stack");
    tap("filter-pending");
    assertTrue(find("deck-top").getContentDescription().contains("Неполный"));
    drag("deck-top", 0, .59f);
    back();
    tap("nav-scan");
    scans(8);
    hint("DUPLICATE");
    tap("scan-preview");
    drag("deck-top", 0, .62f);
    hold("deck-top");
    var checks = phone.findObjects(By.res(java.util.regex.Pattern.compile("choice-.*")));
    assertEquals(5, checks.size()); // 2 new + 2 older blanks + one incomplete
    assertFalse(phone.hasObject(By.res("choice-p-1")));
    assertFalse(phone.hasObject(By.res("choice-p-5")));
    find("choice-p-2");
    find("choice-p-3");
    find("choice-p-4");
    assertTrue(checks.get(1).isChecked());
    checks.get(0).click();
    pause(600);
    photo("quick-selected");
    tap("action-trash");
    waitUntil("both removed", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 2, 5000);
    assertTrue(find("deck-top").getContentDescription().contains("Неполный"));
    back();
    scans(10);
    hint("DUPLICATE");
    SystemClock.sleep(1800);
    assertEquals(10, count("SELECT count(*) FROM targets"));
    assertEquals(2, count("SELECT count(*) FROM targets WHERE trashed>0"));
    phone.pressHome();
    SystemClock.sleep(1000);
    openAppAgain();
    hint("DUPLICATE");
    assertEquals(10, count("SELECT count(*) FROM targets"));
    back();
    tap("card-stack");
    assertTrue(find("filter-pending").isSelected());
    hold("deck-top");
    assertTrue(find("choice-p-3").isChecked());
    assertTrue(calls.isEmpty());
    log(
      "Review contained 5 eligible sheets. Removing both halves allowed one retake. Background and exit preserved the filter and sheet."
    );
  }

  void openAppAgain() {
    context.startActivity(
      context
        .getPackageManager()
        .getLaunchIntentForPackage(context.getPackageName())
        .addFlags(
          android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
    );
  }

  void text(String value) {
    assertTrue(value, phone.wait(Until.hasObject(By.text(value)), 9000));
  }

  void field(String value) {
    var box = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 9000);
    assertNotNull("field", box);
    box.setText(value);
    pause(350);
  }

  @Test
  public void importDuringSave() throws Exception {
    archive(1, 1, false);
    open(true);
    find("card-b-notes");
    store.db.beginTransaction();
    try {
      tap("nav-scan");
      hint("PROCESSING");
      tap("action-import");
      assertTrue(phone.hasObject(By.res("hint-PROCESSING")));
    } finally {
      store.db.endTransaction();
    }
    assertTrue(phone.wait(Until.hasObject(By.pkg(java.util.regex.Pattern.compile(".*documentsui"))), 12000));
    scans(3);
    back();
    hint("DUPLICATE");
    scans(3);
    tap("scan-close");
    find("card-stack");
    tap("card-stack");
    hold("deck-top");
    assertEquals(2, phone.findObjects(By.res(java.util.regex.Pattern.compile("choice-.*"))).size());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void archiveFlow() throws Exception {
    open(true);
    tap("nav-scan");
    scans(2);
    hint("DUPLICATE");
    photo("camera");
    tap("scan-close");
    find("card-stack");
    photo("newstack");
    tap("card-stack");
    assertTrue(calls.isEmpty());
    tap("deck-top");
    tap("action-send");
    waitUntil("manual single", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1, 8000);
    tap("mode-text");
    text("## Notebook 0");
    back();
    hold("deck-top");
    tap("selection-all");
    tap("action-send");
    waitUntil("skip completed", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 2, 8000);
    assertEquals(2, calls.size());
    tap("action-move");
    click("Создать тетрадь");
    field("Field notes");
    click("Сохранить");
    find("nav-scan");
    click("Field notes");
    tap("deck-top");
    tap("action-rotate");
    waitUntil("scan rotated", () -> store.read().contains(".turns"), 5000);
    tap("mode-text");
    text("## Notebook 0");
    tap("action-number");
    field("87");
    tap("action-check");
    tap("mode-scan");
    assertTrue(phone.wait(Until.hasObject(By.res("viewer-image").descContains("87")), 6000));
    tap("action-cover");
    click("Открыть обложку");
    assertTrue(label("Вернуть в тетрадь").isSelected());
    click("Вернуть в тетрадь");
    assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descContains("87")), 6000));
    hold("deck-top");
    tap("selection-all");
    tap("action-move");
    click("Стопка");
    text("Пока нет листов");
    back();
    flip(1);
    tap("card-stack");
    tap("deck-top");
    assertFalse(phone.hasObject(By.res("action-adjust")));
    assertFalse(phone.hasObject(By.res("action-split")));
    tap("action-rotate");
    assertTrue(find("viewer-image").getContentDescription().contains("87"));
    tap("mode-text");
    text("## Notebook 0");
    assertEquals(2, calls.size());
    assertEquals(2, count("SELECT count(*) FROM targets WHERE active=1 AND ready=1"));
    assertEquals(0, count("SELECT count(*) FROM targets WHERE active=0"));
  }

  /** Both camera inputs show independently generated spreads. No real network or camera. */
  @Test
  public void twoSpreads() throws Exception {
    Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("secondCamera")));
    archive(1, 1, false);
    CountDownLatch release = new CountDownLatch(1);
    var sent = new java.util.concurrent.atomic.AtomicReference<String>();
    ArchiveModule.testApi = (file, options) -> {
      calls.add(1);
      sent.set(file.getName());
      try {
        if (!release.await(100, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Earlier revision");
    };
    open(true);
    try {
      tap("nav-scan");
      scans(3);
      hint("DUPLICATE");
      tap("scan-preview");
      find("deck-top");
      assertTrue(calls.isEmpty());
      drag("deck-top", -.67f, 0);
      waitUntil("left in trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 6000);
      drag("deck-top", .68f, 0);
      waitUntil("right sent", () -> sent.get() != null, 7000);
      photo("first-request");
      back();
      hint("DUPLICATE");
      scans(3);
      tap("scan-switch");
      scans(5);
      hint("DUPLICATE");
      assertEquals(1, count("SELECT count(*) FROM queue WHERE state='sending'"));
      photo("second-spread");
      tap("scan-close");
      tap("card-stack");
      hold("deck-top");
      tap("action-move");
      click("Полевые заметки");
      find("deck-top");
      // Verify the transfer in the resulting library, not just in the moving sheet's view.
      var entries = new org.json.JSONObject(store.read()).getJSONArray("edits");
      Set<String> inBook = new HashSet<>();
      for (int index = 0; index < entries.length(); index++) {
        var entry = entries.getJSONObject(index);
        if (
          entry.getString("key").endsWith(".book") && "b-notes".equals(entry.optString("value"))
        ) inBook.add(entry.getString("key"));
      }
      assertEquals(2, inBook.size());
      drag("deck-top", 0, .66f);
      assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descContains("Распознаётся")), 7000));
      tap("deck-top");
      tap("action-rotate");
      waitUntil("right rotated", () -> store.read().contains(".turns"), 6000);
      assertEquals(1, new Requests(store).count("SELECT count(*) FROM targets WHERE image=?", sent.get()));
      find("viewer-image");
      back();
      hold("deck-top");
      var choices = By.res(java.util.regex.Pattern.compile("choice-.*"));
      var cells = phone.findObjects(choices);
      assertEquals(2, cells.size());
      assertTrue(cells.get(1).isChecked());
      String selected = cells.get(1).getResourceName();
      release.countDown();
      waitUntil("retained on same scan", () -> store.read().contains("Earlier revision"), 8000);
      find("selection-grid");
      assertTrue(find(selected).isChecked());
      photo("unchanged-selection");
      tap("selection-close");
      tap("deck-top");
      assertTrue(find("viewer-image").getContentDescription().contains("Распознано"));
      tap("mode-text");
      text("## Earlier revision");
      photo("retained-text");
      assertEquals(1, calls.size());
      assertEquals(5, count("SELECT count(*) FROM targets"));
      assertEquals(1, count("SELECT count(*) FROM targets WHERE trashed>0"));
      assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=1"));
      assertEquals(0, new Requests(store).pending());
      assertEquals(0, count("SELECT count(*) FROM answers"));
      log(
        "Two spreads, four new sheets, one moved, one trashed, one API call, answer preserved after rotation. Selection kept."
      );
    } finally {
      release.countDown();
    }
  }

  @Test
  public void quickExplanation() throws Exception {
    open(true);
    tap("nav-scan");
    scans(2);
    hint("DUPLICATE");
    tap("scan-preview");
    find("deck-top");
    ArchiveModule.testApi = (f, opts) -> {
      calls.add(1);
      throw DiagnosticTest.http(503, "server_error");
    };
    drag("deck-top", .65f, 0);
    assertTrue(phone.wait(Until.hasObject(By.descContains("Показать причину")), 8000));
    phone.findObject(By.descContains("Показать причину")).click();
    assertEquals("Сбой сервиса", find("issue-title").getText());
    photo("quick-issue");
    back();
    find("deck-top");
    back();
    find("scan-close");
    assertEquals(1, calls.size());
  }
}
