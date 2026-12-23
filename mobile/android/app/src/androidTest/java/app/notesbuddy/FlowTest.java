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
    UiObject2 target = waitFor(By.desc(label));
    phone.wait(Until.gone(By.clazz("android.widget.ProgressBar")), 8000);
    target.click();
  }

  private byte[] signature(File file) {
    try (Vision.Pool p = new Vision.Pool()) {
      var gray = p.keep(org.opencv.imgcodecs.Imgcodecs.imread(file.getPath(), 0));
      return Scanner.signature(Vision.warp(gray, Vision.outline(gray), p), p);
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
    byte[] prior = signature(source);
    assertTrue(Scanner.similar(prior, prior));
    for (int n = 1; n <= 4; n++) {
      try (
        var input = instr.getContext().getAssets().open("spread" + n + ".jpg");
        var dest = new FileOutputStream(source)
      ) {
        Store.copy(input, dest, 32000000);
      }
      byte[] next = signature(source);
      assertFalse("duplicate " + n, Scanner.similar(prior, next));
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
    String pkg = "app.notesbuddy.preview";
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
      waitFor(By.text("Можно листать"));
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
    waitFor(By.pkg(context.getPackageName()).desc("Скан")).click();
    waitFor(By.text("Можно листать"));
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
    click("Разделить заново");
    click("Сохранить");
    waitFor(By.desc("Лист, Без текста"));
    click("Лист, Без текста");
    click("Текст");
    click("История разделения");
    waitFor(By.text("## Test Markdown"));
    assertEquals(2, calls.get());
  }
}
