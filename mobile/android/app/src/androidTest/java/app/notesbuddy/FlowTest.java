package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.*;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class FlowTest {

  final android.app.Instrumentation instr = InstrumentationRegistry.getInstrumentation();
  final Context context = instr.getTargetContext();
  final UiDevice phone = UiDevice.getInstance(instr);

  UiObject2 waitFor(BySelector selector) {
    UiObject2 node = phone.wait(Until.findObject(selector), 16000);
    if (node == null) phone.takeScreenshot(new File(context.getFilesDir(), "failure.png"));
    assertNotNull(selector.toString(), node);
    return node;
  }

  void click(String label) {
    // RN can replace the view while the preview or navigation is settling.
    // Look up the button again after the busy overlay and layout are gone.
    waitFor(By.desc(label));
    phone.waitForIdle(1200);
    assertTrue(phone.wait(Until.gone(By.clazz("android.widget.ProgressBar")), 8000));
    waitFor(By.desc(label).enabled(true)).click();
  }

  private byte[] signature(File file) {
    try (Vision.Pool p = new Vision.Pool()) {
      var gray = p.keep(org.opencv.imgcodecs.Imgcodecs.imread(file.getPath(), 0));
      return ScanGate.signature(Vision.warp(gray, Vision.outline(gray), p), p);
    }
  }

  @Test
  public void nativeArchive() throws Exception {
    org.junit.Assume.assumeTrue(context.getPackageName().endsWith(".uitest"));
    Vault vault = new Vault(context);
    vault.save("synthetic-local-test");
    assertTrue(vault.has());
    vault.save("second-synthetic-key");
    vault.save("");
    assertFalse(vault.has());
    Store store = new Store(context);
    File source = store.file(UUID.randomUUID() + ".jpg");
    try (var in = instr.getContext().getAssets().open("spread.jpg"); var out = new FileOutputStream(source)) {
      Store.copy(in, out, 32000000);
    }
    Vision vision = new Vision(context);
    List<String> sheets = vision.prepare(source, false, -1, -1, false);
    assertEquals(2, sheets.size());
    assertFalse(sheets.get(0).equals(sheets.get(1)));
    // Rotate the actual camera frame, including its background. A turn
    // must not reverse reading order or change the number of outputs.
    try (Vision.Pool p = new Vision.Pool()) {
      var original = p.keep(org.opencv.imgcodecs.Imgcodecs.imread(source.getPath()));
      File rotated = store.file(UUID.randomUUID() + ".png");
      for (int k = 1; k <= 3; k++) {
        assertTrue(org.opencv.imgcodecs.Imgcodecs.imwrite(rotated.getPath(), Vision.turn(original, k, p)));
        var result = vision.prepare(rotated, false, -1, -1, false);
        assertEquals("rotation " + k, 2, result.size());
        for (int side = 0; side < 2; side++) {
          var expected = p.keep(
            org.opencv.imgcodecs.Imgcodecs.imread(store.file(sheets.get(side)).getPath(), 0)
          );
          var actual = p.keep(
            org.opencv.imgcodecs.Imgcodecs.imread(store.file(result.get(side)).getPath(), 0)
          );
          assertTrue(
            "reading order " + k + " side " + side,
            ScanGate.similar(ScanGate.signature(expected, p), ScanGate.signature(actual, p))
          );
        }
      }
    }
    byte[] prior = signature(source);
    assertTrue(ScanGate.similar(prior, prior));
    for (int n = 1; n <= 4; n++) {
      try (
        var input = instr.getContext().getAssets().open("spread" + n + ".jpg");
        var dest = new FileOutputStream(source)
      ) {
        Store.copy(input, dest, 32000000);
      }
      byte[] next = signature(source);
      assertFalse("duplicate " + n, ScanGate.similar(prior, next));
      prior = next;
      var sides = vision.prepare(source, false, -1, -1, false);
      assertEquals("spread " + n, 2, sides.size());
      if (n == 3) {
        // Upside-down fixture has a printed heading near the top once corrected.
        try (Vision.Pool pool = new Vision.Pool()) {
          var sheet = pool.keep(org.opencv.imgcodecs.Imgcodecs.imread(store.file(sides.get(0)).getPath(), 0));
          var top = pool.keep(sheet.rowRange(sheet.rows() / 10, sheet.rows() / 3));
          var bottom = pool.keep(sheet.rowRange((sheet.rows() * 2) / 3, (sheet.rows() * 9) / 10));
          assertTrue(
            "header should be above center",
            Vision.deviation(top, pool) > Vision.deviation(bottom, pool)
          );
        }
      }
    }
    assertEquals(1, vision.prepare(store.file(sheets.get(0)), true, 1, 0, true).size());
    assertEquals(1, vision.prepare(source, false, 0, 0, false).size());
    assertEquals(2, vision.prepare(source, false, 0, 46, false).size());
    assertEquals("", store.read());
    sheets.add(source.getName());
    JSONArray names = new JSONArray(sheets);
    store.save("{\"version\":1,\"edits\":[]}", names);
    Uri zip = Uri.fromFile(new File(context.getCacheDir(), "copy.zip"));
    store.exportTo(zip, names);
    assertEquals(3, new JSONObject(store.restore(zip)).getJSONObject("hashes").length());
    try {
      store.file("../test");
      fail();
    } catch (IOException expected) {}
    try {
      store.save("broken", new JSONArray().put(UUID.randomUUID() + ".png"));
      fail();
    } catch (IOException expected) {}
    assertTrue(store.read().contains("edits"));
    try (var out = new FileOutputStream(zip.getPath())) {
      out.write(42);
    }
    try {
      store.restore(zip);
      fail();
    } catch (IOException expected) {}
    assertTrue(store.read().contains("edits"));
  }

  @Test
  public void previewUpdate() throws Exception {
    String mode = InstrumentationRegistry.getArguments().getString("preview");
    org.junit.Assume.assumeTrue(mode != null);
    assertTrue(context.getPackageName().endsWith(".uitest"));
    String pkg = "true".equals(InstrumentationRegistry.getArguments().getString("release"))
      ? "app.notesbuddy"
      : "app.notesbuddy.preview";
    phone.executeShellCommand("am start -W -n " + pkg + "/app.notesbuddy.MainActivity");
    waitFor(By.pkg(pkg).desc("Скан"));
    if ("seed".equals(mode)) {
      click("Скан");
      UiObject2 permission = phone.wait(
        Until.findObject(
          By.res("com.android.permissioncontroller", "permission_allow_foreground_only_button")
        ),
        4500
      );
      if (permission != null) permission.click();
      waitFor(By.textContains("Можно листать")); // Also matches the shorter prompt in 0.1.4.
      click("В стопку");
    } else click("Стопка 2");
    waitFor(By.desc("Стопка 2"));
    click("Лист, Без текста");
    click("Оригинал");
    waitFor(By.desc("Увеличить"));
    click("Скан");
    waitFor(By.desc("Распознать"));
    assertEquals(0, phone.findObjects(By.text("Ошибка")).size());
  }

  @Test
  public void cameraAndMock() throws Exception {
    org.junit.Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("camera")));
    assertTrue(context.getPackageName().endsWith(".uitest"));
    AtomicInteger calls = new AtomicInteger();
    ArchiveModule.testApi = (file, options) -> {
      if (file.length() < 1000 || !options.contains("gpt-6-luna") || !options.contains("NAB|")) return "{}";
      calls.incrementAndGet();
      return "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"NAB|42|page\\n## Test Markdown\"}]}]}";
    };
    instr.getUiAutomation().grantRuntimePermission(context.getPackageName(), "android.permission.CAMERA");
    context.startActivity(
      context
        .getPackageManager()
        .getLaunchIntentForPackage(context.getPackageName())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    );
    // Fail the first archive transaction in the disposable test package. The
    // same sheet must remain eligible after the error, with no false success.
    waitFor(By.pkg(context.getPackageName()).desc("Скан"));
    try (var db = context.openOrCreateDatabase("archive.db", 0, null)) {
      db.execSQL("CREATE TRIGGER fail_scan BEFORE INSERT ON library BEGIN SELECT RAISE(ABORT, 'test'); END");
      try {
        db.beginTransaction();
        try {
          waitFor(By.pkg(context.getPackageName()).desc("Скан")).click();
          waitFor(By.text("Обрабатываю…"));
          waitFor(By.desc("Готово")).click();
        } finally {
          db.endTransaction();
        }
        waitFor(By.text("Не удалось сохранить снимок"));
        assertFalse(phone.hasObject(By.textContains("Можно листать")));
      } finally {
        db.execSQL("DROP TRIGGER fail_scan");
      }
    }
    waitFor(By.text("Готово. Можно листать дальше"));
    waitFor(By.text("Уже снято. Можно листать дальше"));
    click("В стопку");
    waitFor(By.desc("Стопка 2"));
    assertEquals(0, calls.get());
    click("Лист, Без текста");
    click("Распознать");
    waitFor(By.text("## Test Markdown"));
    waitFor(By.text("Лист 42"));
    assertEquals(1, calls.get());
    click("Назад");
    click("Выбрать");
    click("Выбрать все");
    click("Распознать · 1");
    waitFor(By.desc("Выбрать"));
    assertEquals(2, calls.get());
    click("Выбрать");
    click("Выбрать все");
    click("Перенести");
    click("Создать тетрадь");
    waitFor(By.clazz("android.widget.EditText")).setText("Book");
    click("Сохранить");
    click("Book");
    waitFor(By.text("Стопка разобрана"));
    click("Открыть");
    waitFor(By.text("Book"));
    click("Лист 42, Распознано");
    click("Коррекция");
    click("Вправо ↷");
    phone.waitForIdle(2000);
    click("Отмена");
    click("Текст");
    waitFor(By.text("## Test Markdown"));
    click("Изменить номер");
    waitFor(By.clazz("android.widget.EditText")).setText("87");
    click("Сохранить номер");
    waitFor(By.text("Лист 87"));
    click("Сделать обложкой");
    click("Открыть обложку");
    click("Вернуть в тетрадь");
    waitFor(By.desc("Лист 87, Распознано"));
    click("Выбрать");
    click("Выбрать все");
    click("Перенести");
    click("Стопка");
    click("Стопка 2");
    click("Лист 87, Распознано");
    click("Текст");
    // Both tabs expose the same action at different screen coordinates.
    waitFor(By.text("## Test Markdown"));
    click("Разделить заново");
    waitFor(By.text("Коррекция"));
    click("Сохранить");
    waitFor(By.desc("Лист, Без текста"));
    click("Лист, Без текста");
    click("Текст");
    click("История разделения");
    waitFor(By.text("## Test Markdown"));
    assertEquals(2, calls.get());

    click("Назад");
    click("Назад");
    waitFor(By.desc("Стопка 2"));
    // Hold the second scan in the archive transaction until navigation has
    // been requested. Neither tap nor Android Back may discard the exposure.
    try (var db = context.openOrCreateDatabase("archive.db", 0, null)) {
      db.beginTransaction();
      try {
        click("Скан");
        waitFor(By.text("Обрабатываю…"));
        waitFor(By.desc("В стопку")).click();
        phone.pressBack();
        assertTrue(phone.hasObject(By.text("Обрабатываю…")));
      } finally {
        db.endTransaction();
      }
    }
    waitFor(By.desc("Стопка 4"));
    waitFor(By.desc("Лист, Без текста"));
    assertEquals(2, calls.get());
  }
}
