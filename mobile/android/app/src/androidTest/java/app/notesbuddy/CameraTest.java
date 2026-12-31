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
    Assume.assumeTrue(
      "true".equals(InstrumentationRegistry.getArguments().getString("camera"))
    );
    begin();
    instr
      .getUiAutomation()
      .grantRuntimePermission(
        context.getPackageName(),
        "android.permission.CAMERA"
      );
  }

  @After
  public void cleanup() throws Exception {
    Scanner.testLamp = null;
    Scanner.testCaptureFeedback = null;
    Scanner.testBeforeCrop = null;
    if (store != null) end();
  }

  void scans(int n) {
    waitUntil(
      "expected " + n + " stored sheets",
      () -> count("SELECT count(*) FROM targets") == n,
      24000
    );
  }

  void hint(String stage) {
    assertTrue(
      "camera " + stage,
      phone.wait(
        Until.hasObject(
          stage.equals("PROCESSING")
            ? By.res(
              java.util.regex.Pattern.compile("hint-(PROCESSING|CAPTURED)")
            )
            : By.res("hint-" + stage)
        ),
        20000
      )
    );
  }

  void log(String msg) {
    Bundle log = new Bundle();
    log.putString("stream", msg + "\n");
    instr.sendStatus(0, log);
  }

  private void torchButton(String action) {
    assertTrue(
      action,
      phone.wait(
        Until.hasObject(By.res("scan-torch").desc(action).enabled(true)),
        6000
      )
    );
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
    scans(1);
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
    waitUntil(
      "background turns off light",
      () -> light.getValue() == TorchState.OFF,
      4000
    );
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
    scans(1);
    tap("scan-torch");
    torchButton(disable);
    if (
      "true".equals(
        InstrumentationRegistry.getArguments().getString("secondCamera")
      )
    ) {
      tap("scan-switch");
      scans(2);
      hint("DUPLICATE");
      assertEquals(TorchState.OFF, (int) light.getValue());
      if (!phone.hasObject(By.res("scan-torch"))) photo("torch-unsupported");
      tap("scan-switch");
      torchButton(enable);
      // Switch on while CameraX is delivering the new page.
      find("scan-torch").click();
      scans(3);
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
      if (
        file.length() < 1000 ||
        !options.contains("gpt-6-luna") ||
        !options.contains("NAB|")
      ) return "{}";
      try {
        if (!ready.await(50, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Review");
    };
    archive(1, 0, false);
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
      drag("deck-top", 0, .59f);
      drag("deck-top", -.67f, 0);
      waitUntil(
        "trash an older sheet",
        () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1,
        6000
      );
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
      assertEquals(
        1,
        count("SELECT count(*) FROM targets WHERE ready=1 AND active=1")
      );
      log(
        "Two sheets, one trashed, one completed in camera, one API request, zero duplicate scans."
      );
    } finally {
      ready.countDown();
    }
  }

  /** Real CameraX two-page smoke, with no artificial crop/DB latency. */
  @Test
  public void feedbackTwoCaptures() throws Exception {
    Assume.assumeTrue(
      "true".equals(
        InstrumentationRegistry.getArguments().getString("secondCamera")
      )
    );
    var delivered = new java.util.concurrent.atomic.AtomicInteger();
    Scanner.testCaptureFeedback = file -> delivered.incrementAndGet();
    open(true);
    tap("nav-scan");
    scans(1);
    hint("DUPLICATE");
    assertEquals(1, delivered.get());
    photo("feedback-first");
    SystemClock.sleep(800);
    // Two static fictional virtual-camera inputs stand in for changing pages.
    tap("scan-switch");
    scans(2);
    hint("DUPLICATE");
    assertEquals(2, delivered.get());
    assertFalse(phone.hasObject(By.res("scan-pending-save")));
    assertTrue(calls.isEmpty());
    SystemClock.sleep(800);
    photo("feedback-second");
  }

  /** Dedicated non-looping interval of the synthetic A→B virtual camera video. */
  @Test
  public void turnWhileCapturePending() throws Exception {
    Assume.assumeTrue(
      "true".equals(
        InstrumentationRegistry.getArguments().getString("turnVideo")
      )
    );
    var names = new CopyOnWriteArrayList<String>();
    var times = new CopyOnWriteArrayList<Long>();
    var hashes = new CopyOnWriteArrayList<String>();
    CountDownLatch accepted = new CountDownLatch(1),
      release = new CountDownLatch(1);
    var first = new java.util.concurrent.atomic.AtomicBoolean(true);
    Scanner.testCaptureFeedback = name -> {
      names.add(name);
      times.add(SystemClock.elapsedRealtime());
      try {
        hashes.add(WifiProtocol.digest(store.file(name)));
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
      accepted.countDown();
    };
    Scanner.testBeforeCrop = () -> {
      if (first.compareAndSet(true, false)) try {
        if (
          !release.await(18, TimeUnit.SECONDS)
        ) throw new IllegalStateException("test capture gate");
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    };
    open(true);
    long opened = SystemClock.elapsedRealtime();
    tap("nav-scan");
    try {
      assertTrue(accepted.await(12, TimeUnit.SECONDS));
      log("First capture ms after camera entry: " + (times.get(0) - opened));
      assertEquals(1, names.size());
      assertEquals(0, count("SELECT count(*) FROM targets"));
      assertTrue(CaptureJournal.has(context, names.get(0)));
      // Synthetic stream changes to its second image without a camera switch;
      // keep processing the first still paused while the live scene changes.
      SystemClock.sleep(7000);
      photo("turn-before-crop");
      assertEquals(
        hashes.get(0),
        WifiProtocol.digest(store.file(names.get(0)))
      );
      assertEquals(0, count("SELECT count(*) FROM targets"));
    } finally {
      release.countDown();
    }
    scans(2);
    hint("DUPLICATE");
    assertEquals(2, names.size());
    assertEquals(2, hashes.size());
    assertNotEquals(hashes.get(0), hashes.get(1));
    for (int i = 0; i < 2; i++) {
      assertEquals(
        hashes.get(i),
        WifiProtocol.digest(store.file(names.get(i)))
      );
      assertFalse(CaptureJournal.has(context, names.get(i)));
      log(
        "Original " + (i + 1) + " " + names.get(i) + " SHA256 " + hashes.get(i)
      );
    }
    assertEquals(2, count("SELECT count(*) FROM targets"));
    assertTrue(calls.isEmpty());
    photo("turn-two-saved");
  }

  @Test
  public void feedbackBeforeCropAndCommit() throws Exception {
    var readyAt = new java.util.concurrent.atomic.AtomicLong();
    var name = new java.util.concurrent.atomic.AtomicReference<String>();
    var delivered = new java.util.concurrent.atomic.AtomicInteger();
    CountDownLatch accepted = new CountDownLatch(1),
      release = new CountDownLatch(1);
    Scanner.testCaptureFeedback = file -> {
      name.set(file);
      readyAt.set(SystemClock.elapsedRealtime());
      delivered.incrementAndGet();
      accepted.countDown();
    };
    Scanner.testBeforeCrop = () -> {
      try {
        if (
          !release.await(15, TimeUnit.SECONDS)
        ) throw new IllegalStateException("test crop gate");
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    };
    try {
      open(true);
      tap("nav-scan");
      assertTrue(
        "haptic invoked before crop is released",
        accepted.await(15, TimeUnit.SECONDS)
      );
      hint("CAPTURED");
      find("scan-pending-save");
      assertTrue(new File(store.media, name.get()).length() > 0);
      assertEquals(0, count("SELECT count(*) FROM targets"));
      assertFalse(phone.hasObject(By.res("hint-SAVED")));
      assertFalse(find("scan-shutter").isEnabled());
      assertEquals(1, delivered.get());
      photo("capture-pending");
      // Simulate slow local crop; the user has already been told to turn.
      SystemClock.sleep(1000);
      assertEquals(0, count("SELECT count(*) FROM targets"));
    } finally {
      release.countDown();
    }
    scans(1);
    assertTrue(
      "haptic at least 1s before durable save",
      SystemClock.elapsedRealtime() - readyAt.get() >= 1000
    );
    hint("DUPLICATE");
    assertEquals(1, delivered.get());
    assertFalse(phone.hasObject(By.res("scan-pending-save")));
    assertTrue(calls.isEmpty());
    photo("capture-saved");
  }

  /** Seed an acknowledged image and deliberately stop before PNG creation.
   * The runner must force-stop the disposable package before the next method. */
  @Test
  public void seedInterruptedFeedback() throws Exception {
    var name = new java.util.concurrent.atomic.AtomicReference<String>();
    CountDownLatch accepted = new CountDownLatch(1);
    Scanner.testCaptureFeedback = file -> {
      name.set(file);
      accepted.countDown();
    };
    Scanner.testBeforeCrop = () -> SystemClock.sleep(30000);
    open(true);
    tap("nav-scan");
    assertTrue(accepted.await(15, TimeUnit.SECONDS));
    hint("CAPTURED");
    String source = name.get();
    assertTrue(CaptureJournal.has(context, source));
    assertEquals(0, count("SELECT count(*) FROM targets"));
    String hash = WifiProtocol.digest(store.file(source));
    context
      .getSharedPreferences("feedback-recovery-test", 0)
      .edit()
      .putString("source", source)
      .putString("hash", hash)
      .commit();
    assertTrue(calls.isEmpty());
  }

  @Test
  public void recoverBesideDamagedJournal() throws Exception {
    var prefs = context.getSharedPreferences("feedback-recovery-test", 0);
    String source = prefs.getString("source", "");
    assertFalse(source.isEmpty());
    String damaged = UUID.randomUUID() + ".jpg";
    java.nio.file.Files.copy(
      store.file(source).toPath(),
      store.file(damaged).toPath()
    );
    File journal = new File(
      context.getFilesDir(),
      "capture-recovery/" + damaged + ".json"
    );
    java.nio.file.Files.write(
      journal.toPath(),
      "malformed".getBytes(java.nio.charset.StandardCharsets.UTF_8)
    );
    open(true);
    scans(1);
    assertTrue(store.file(damaged).isFile());
    assertTrue(journal.isFile());
    assertTrue(store.read().contains(source));
    assertFalse(CaptureJournal.has(context, source));
    tap("card-stack");
    tap("deck-top");
    find("viewer-image");
  }

  @Test
  public void afterInterruptedFeedback() throws Exception {
    var prefs = context.getSharedPreferences("feedback-recovery-test", 0);
    String source = prefs.getString("source", "");
    assertFalse(source.isEmpty());
    open(true);
    scans(1);
    assertTrue(store.file(source).isFile());
    assertEquals(
      prefs.getString("hash", ""),
      WifiProtocol.digest(store.file(source))
    );
    assertTrue(store.read().contains(source));
    assertFalse(CaptureJournal.has(context, source));
    assertTrue(calls.isEmpty());
    find("card-stack");
    tap("card-stack");
    tap("deck-top");
    find("viewer-image");
  }

  @Test
  public void feedbackThenCropFailureKeepsOriginal() throws Exception {
    var delivered = new java.util.concurrent.atomic.AtomicInteger();
    var original = new java.util.concurrent.atomic.AtomicReference<String>();
    Scanner.testCaptureFeedback = file -> {
      delivered.incrementAndGet();
      original.set(file);
    };
    Scanner.testBeforeCrop = () -> {
      throw new IllegalStateException("test crop failure");
    };
    open(true);
    tap("nav-scan");
    find("scan-review");
    assertEquals(1, delivered.get());
    assertTrue(new File(store.media, original.get()).length() > 0);
    assertEquals(0, count("SELECT count(*) FROM targets"));
    assertFalse(phone.hasObject(By.res("hint-SAVED")));
    assertFalse(phone.hasObject(By.res("scan-pending-save")));
    assertFalse(phone.hasObject(By.res("scan-review-page")));
    Scanner.testBeforeCrop = null;
    tap("scan-review-save");
    scans(1);
    assertFalse(find("scan-auto").isChecked());
    assertEquals(1, delivered.get());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void feedbackDiscardIsDurable() throws Exception {
    var original = new java.util.concurrent.atomic.AtomicReference<String>();
    Scanner.testCaptureFeedback = original::set;
    Scanner.testBeforeCrop = () -> {
      throw new IllegalStateException("test crop failure");
    };
    open(true);
    tap("nav-scan");
    find("scan-review");
    assertTrue(CaptureJournal.has(context, original.get()));
    assertEquals(0, count("SELECT count(*) FROM targets"));
    tap("scan-review-retry");
    assertTrue(phone.wait(Until.gone(By.res("scan-review")), 9000));
    assertFalse(CaptureJournal.has(context, original.get()));
    assertEquals(0, count("SELECT count(*) FROM targets"));
    assertTrue(calls.isEmpty());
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
      find("scan-review");
      text("Не удалось сохранить снимок");
      photo("failed");
      assertEquals(0, count("SELECT count(*) FROM targets"));
      assertFalse(phone.hasObject(By.res("hint-SAVED")));
    } finally {
      store.db.execSQL("DROP TRIGGER fail_scan");
    }
    tap("scan-review-save");
    scans(1);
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
        assertTrue(
          phone.hasObject(
            By.res(
              java.util.regex.Pattern.compile("hint-(PROCESSING|CAPTURED)")
            )
          )
        );
      } finally {
        store.db.endTransaction();
      }
      if (button.equals("scan-preview")) {
        find("deck-top");
        scans(2);
        back();
        hint("DUPLICATE");
        back();
      } else scans(3);
      find("nav-scan");
    }
    assertTrue(calls.isEmpty());
    log(
      "First transaction rolled back. Retry + preview + close yielded 3 complete single pages, 3 sheets, zero requests."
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
    scans(7);
    hint("DUPLICATE");
    tap("scan-preview");
    hold("deck-top");
    var checks = phone.findObjects(
      By.res(java.util.regex.Pattern.compile("choice-.*"))
    );
    assertEquals(4, checks.size()); // one new + two older blanks + one incomplete
    assertFalse(phone.hasObject(By.res("choice-p-1")));
    assertFalse(phone.hasObject(By.res("choice-p-5")));
    find("choice-p-2");
    find("choice-p-3");
    find("choice-p-4");
    assertTrue(checks.get(0).isChecked());
    pause(600);
    photo("quick-selected");
    tap("action-trash");
    waitUntil(
      "one removed",
      () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1,
      5000
    );
    assertTrue(find("deck-top").getContentDescription().contains("Неполный"));
    back();
    scans(8);
    hint("DUPLICATE");
    SystemClock.sleep(1800);
    assertEquals(8, count("SELECT count(*) FROM targets"));
    assertEquals(1, count("SELECT count(*) FROM targets WHERE trashed>0"));
    phone.pressHome();
    SystemClock.sleep(1000);
    openAppAgain();
    hint("DUPLICATE");
    assertEquals(8, count("SELECT count(*) FROM targets"));
    back();
    tap("card-stack");
    assertTrue(find("filter-pending").isSelected());
    hold("deck-top");
    assertTrue(find("choice-p-3").isChecked());
    assertTrue(calls.isEmpty());
    log(
      "Review contained 4 eligible sheets. Removing the captured page allowed one retake. Background and exit preserved the filter and sheet."
    );
  }

  void openAppAgain() {
    context.startActivity(
      context
        .getPackageManager()
        .getLaunchIntentForPackage(context.getPackageName())
        .addFlags(
          android.content.Intent.FLAG_ACTIVITY_NEW_TASK |
            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
    );
  }

  void text(String value) {
    assertTrue(value, phone.wait(Until.hasObject(By.text(value)), 9000));
  }

  void field(String value) {
    var box = phone.wait(
      Until.findObject(By.clazz("android.widget.EditText")),
      9000
    );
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
      assertTrue(
        phone.hasObject(
          By.res(java.util.regex.Pattern.compile("hint-(PROCESSING|CAPTURED)"))
        )
      );
    } finally {
      store.db.endTransaction();
    }
    assertTrue(
      phone.wait(
        Until.hasObject(
          By.pkg(java.util.regex.Pattern.compile(".*documentsui"))
        ),
        12000
      )
    );
    scans(2);
    back();
    hint("DUPLICATE");
    scans(2);
    tap("scan-close");
    find("card-stack");
    tap("card-stack");
    hold("deck-top");
    assertEquals(
      1,
      phone
        .findObjects(By.res(java.util.regex.Pattern.compile("choice-.*")))
        .size()
    );
    assertTrue(calls.isEmpty());
  }

  @Test
  public void archiveFlow() throws Exception {
    archive(1, 0, false);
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
    waitUntil(
      "manual single",
      () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1,
      8000
    );
    tap("mode-text");
    text("## Notebook 0");
    back();
    hold("deck-top");
    tap("selection-all");
    tap("action-send");
    waitUntil(
      "skip completed",
      () -> count("SELECT count(*) FROM targets WHERE ready=1") == 2,
      8000
    );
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
    assertTrue(
      phone.wait(
        Until.hasObject(By.res("viewer-image").descContains("87")),
        6000
      )
    );
    tap("action-cover");
    click("Открыть обложку");
    assertTrue(label("Вернуть в тетрадь").isSelected());
    click("Вернуть в тетрадь");
    assertTrue(
      phone.wait(Until.hasObject(By.res("deck-top").descContains("87")), 6000)
    );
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
    assertEquals(
      2,
      count("SELECT count(*) FROM targets WHERE active=1 AND ready=1")
    );
    assertEquals(0, count("SELECT count(*) FROM targets WHERE active=0"));
  }

  /** Both camera inputs show independently generated single pages. No real network or camera. */
  @Test
  public void twoPages() throws Exception {
    Assume.assumeTrue(
      "true".equals(
        InstrumentationRegistry.getArguments().getString("secondCamera")
      )
    );
    archive(3, 1, false);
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
      scans(4);
      hint("DUPLICATE");
      tap("scan-preview");
      find("deck-top");
      assertTrue(calls.isEmpty());
      drag("deck-top", 0, .59f);
      drag("deck-top", -.67f, 0);
      waitUntil(
        "left in trash",
        () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1,
        6000
      );
      drag("deck-top", .68f, 0);
      waitUntil("right sent", () -> sent.get() != null, 7000);
      photo("first-request");
      back();
      hint("DUPLICATE");
      scans(4);
      tap("scan-switch");
      scans(5);
      hint("DUPLICATE");
      assertEquals(
        1,
        count("SELECT count(*) FROM queue WHERE state='sending'")
      );
      photo("second-page");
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
          entry.getString("key").endsWith(".book") &&
          "b-notes".equals(entry.optString("value"))
        ) inBook.add(entry.getString("key"));
      }
      assertEquals(2, inBook.size());
      drag("deck-top", 0, .66f);
      assertTrue(
        phone.wait(
          Until.hasObject(By.res("deck-top").descContains("Распознаётся")),
          7000
        )
      );
      tap("deck-top");
      tap("action-rotate");
      waitUntil("right rotated", () -> store.read().contains(".turns"), 6000);
      assertEquals(
        1,
        new Requests(store).count(
          "SELECT count(*) FROM targets WHERE image=?",
          sent.get()
        )
      );
      find("viewer-image");
      back();
      hold("deck-top");
      var choices = By.res(java.util.regex.Pattern.compile("choice-.*"));
      var cells = phone.findObjects(choices);
      assertEquals(2, cells.size());
      assertTrue(cells.get(1).isChecked());
      String selected = cells.get(1).getResourceName();
      release.countDown();
      waitUntil(
        "retained on same scan",
        () -> store.read().contains("Earlier revision"),
        8000
      );
      find("selection-grid");
      assertTrue(find(selected).isChecked());
      photo("unchanged-selection");
      tap("selection-close");
      tap("deck-top");
      assertTrue(
        find("viewer-image").getContentDescription().contains("Распознано")
      );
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
        "Two single pages, two new sheets, one moved, one trashed, one API call, answer preserved after rotation. Selection kept."
      );
    } finally {
      release.countDown();
    }
  }

  @Test
  public void manualReviewAndRetry() throws Exception {
    open(true);
    tap("nav-scan");
    scans(1);
    hint("DUPLICATE");
    tap("scan-auto");
    find("scan-shutter");
    tap("scan-shutter");
    find("scan-review");
    find("scan-review-page");
    tap("scan-review-original");
    photo("manual-original");
    tap("scan-review-page");
    photo("manual-crop");
    assertEquals(1, count("SELECT count(*) FROM targets"));
    tap("scan-review-retry");
    assertTrue(phone.wait(Until.gone(By.res("scan-review")), 9000));
    waitUntil(
      "camera recovers after discard",
      () -> phone.hasObject(By.res("scan-shutter").enabled(true)),
      20000
    );
    tap("scan-shutter");
    find("scan-review");
    tap("scan-review-save");
    scans(2);
    assertTrue(phone.wait(Until.gone(By.res("scan-review")), 9000));
    assertTrue(calls.isEmpty());
    tap("scan-close");
    find("card-stack");
  }

  /** An auto exposure and a simultaneous manual tap must yield one commit. */
  @Test
  public void manualAndAutoRace() throws Exception {
    open(true);
    tap("nav-scan");
    waitUntil(
      "auto is evaluating the page",
      () ->
        phone.hasObject(
          By.res(
            java.util.regex.Pattern.compile(
              "hint-(HOLD|TRACKING|CONFIRMING|PROCESSING|CAPTURED)"
            )
          )
        ) ||
        count("SELECT count(*) FROM targets") == 1,
      14000
    );
    var shutter = phone.findObject(By.res("scan-shutter"));
    if (shutter != null && shutter.isEnabled()) {
      var bounds = shutter.getVisibleBounds();
      phone.click(bounds.centerX(), bounds.centerY());
    }
    waitUntil(
      "one shot or review",
      () ->
        phone.hasObject(By.res("scan-review")) ||
        count("SELECT count(*) FROM targets") == 1,
      18000
    );
    if (phone.hasObject(By.res("scan-review"))) {
      find("scan-review-page");
      assertEquals(0, count("SELECT count(*) FROM targets"));
      tap("scan-review-save");
    }
    scans(1);
    hint("DUPLICATE");
    SystemClock.sleep(2500);
    assertEquals(1, count("SELECT count(*) FROM targets"));
    assertFalse(phone.hasObject(By.res("scan-review")));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void landscapeCapture() throws Exception {
    open(true);
    phone.setOrientationLeft();
    waitUntil(
      "landscape viewport",
      () -> phone.getDisplayWidth() > phone.getDisplayHeight(),
      7000
    );
    tap("nav-scan");
    scans(1);
    hint("DUPLICATE");
    photo("landscape-auto");
    tap("scan-auto");
    tap("scan-shutter");
    find("scan-review-page");
    photo("landscape-manual");
    assertEquals(1, count("SELECT count(*) FROM targets"));
    tap("scan-review-save");
    scans(2);
    assertTrue(calls.isEmpty());
  }

  /** Run separately with camera-spread.jpg as the virtual camera input. */
  @Test
  public void manualSpread() throws Exception {
    open(true);
    tap("nav-scan");
    waitUntil(
      "camera bound on spread fixture",
      () -> phone.hasObject(By.res("scan-shutter").enabled(true)),
      20000
    );
    // Neither a full spread nor an empty scene is a single-page auto candidate.
    assertTrue(find("scan-auto").isChecked());
    SystemClock.sleep(2000);
    assertEquals(0, count("SELECT count(*) FROM targets"));
    assertFalse(phone.hasObject(By.res("scan-review")));
    tap("scan-shutter");
    find("scan-review");
    assertEquals(0, count("SELECT count(*) FROM targets"));
    assertFalse(phone.hasObject(By.res("scan-review-page")));
    tap("scan-review-spread");
    find("scan-review-spread-0");
    find("scan-review-spread-1");
    photo("manual-spread");
    tap("scan-review-original");
    assertFalse(phone.hasObject(By.res("scan-review-spread-pages")));
    tap("scan-review-page");
    find("scan-review-spread-pages");
    assertEquals(0, count("SELECT count(*) FROM targets"));
    tap("scan-review-save");
    scans(2);
    assertFalse(find("scan-auto").isChecked());
    assertTrue(calls.isEmpty());
  }

  /** Run separately with camera-blank.jpg as the virtual camera input. */
  @Test
  public void manualNoPage() throws Exception {
    open(true);
    tap("nav-scan");
    waitUntil(
      "camera bound on blank fixture",
      () -> phone.hasObject(By.res("scan-shutter").enabled(true)),
      20000
    );
    // Neither a full spread nor an empty scene is a single-page auto candidate.
    assertTrue(find("scan-auto").isChecked());
    SystemClock.sleep(2000);
    assertEquals(0, count("SELECT count(*) FROM targets"));
    assertFalse(phone.hasObject(By.res("scan-review")));
    tap("scan-shutter");
    find("scan-review");
    assertFalse(phone.hasObject(By.res("scan-review-page")));
    assertEquals(0, count("SELECT count(*) FROM targets"));
    text(
      "Границы страницы не определены. Можно переснять или сохранить фото целиком."
    );
    photo("manual-no-page");
    tap("scan-review-save");
    scans(1);
    assertFalse(find("scan-auto").isChecked());
    var entries = new org.json.JSONObject(store.read()).getJSONArray("edits");
    boolean full = false;
    for (int i = 0; i < entries.length(); i++) {
      var edit = entries.getJSONObject(i);
      if (
        edit.getString("key").endsWith(".full") && edit.optBoolean("value")
      ) full = true;
    }
    assertTrue("explicit original fallback has full frame metadata", full);
    assertTrue(calls.isEmpty());
  }

  @Test
  public void quickExplanation() throws Exception {
    open(true);
    tap("nav-scan");
    scans(1);
    hint("DUPLICATE");
    tap("scan-preview");
    find("deck-top");
    ArchiveModule.testApi = (f, opts) -> {
      calls.add(1);
      throw DiagnosticTest.http(503, "server_error");
    };
    drag("deck-top", .65f, 0);
    assertTrue(
      phone.wait(Until.hasObject(By.descContains("Показать причину")), 8000)
    );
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
