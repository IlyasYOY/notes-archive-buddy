package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.*;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import java.io.*;
import java.util.*;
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
  public void explicitSpread() throws Exception {
    Store store = new Store(context);
    try {
      Vision vision = new Vision(context);
      File spread = store.file(UUID.randomUUID() + ".jpg");
      File single = store.file(UUID.randomUUID() + ".jpg");
      for (File file : List.of(spread, single)) {
        try (var in = instr.getContext().getAssets().open(file == spread ? "spread.jpg" : "page0.jpg");
          var out = new FileOutputStream(file)) {
          Store.copy(in, out, 32000000);
        }
      }
      byte[] original = java.nio.file.Files.readAllBytes(spread.toPath());
      var expected = vision.prepare(spread, false, null);
      var pages = vision.prepareSpread(spread);
      assertEquals(2, pages.size());
      assertNotEquals(pages.get(0), pages.get(1));
      for (int side = 0; side < 2; side++) {
        assertEquals(Vision.spreadName(spread.getName(), side), pages.get(side));
        assertArrayEquals(java.nio.file.Files.readAllBytes(store.file(expected.get(side)).toPath()),
          java.nio.file.Files.readAllBytes(store.file(pages.get(side)).toPath()));
      }
      assertArrayEquals(original, java.nio.file.Files.readAllBytes(spread.toPath()));
      try {
        vision.prepareSpread(single);
        fail("single page must not be split");
      } catch (IOException expectedFailure) {
        for (int side = 0; side < 2; side++)
          assertFalse(store.file(Vision.spreadName(single.getName(), side)).exists());
      }
      assertEquals("", store.read());
    } finally {
      store.close();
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
    List<String> sheets = vision.prepare(source, false, null);
    assertEquals(2, sheets.size());
    assertFalse(sheets.get(0).equals(sheets.get(1)));
    // Rotate the actual camera frame, including its background. A turn
    // must not reverse reading order or change the number of outputs.
    try (Vision.Pool p = new Vision.Pool()) {
      var original = p.keep(org.opencv.imgcodecs.Imgcodecs.imread(source.getPath()));
      File rotated = store.file(UUID.randomUUID() + ".png");
      for (int k = 1; k <= 3; k++) {
        assertTrue(org.opencv.imgcodecs.Imgcodecs.imwrite(rotated.getPath(), Vision.turn(original, k, p)));
        var result = vision.prepare(rotated, false, null);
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
      var sides = vision.prepare(source, false, null);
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
    assertEquals(1, vision.prepare(store.file(sheets.get(0)), true, null).size());
    assertEquals(2, vision.prepare(source, false, null).size());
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
    // The original Russian-only APK predates stable navigation IDs.
    BySelector scan = By.pkg(pkg).res("nav-scan");
    boolean modern = phone.wait(Until.hasObject(scan), 16000);
    if (!modern) waitFor(By.pkg(pkg).desc("Скан"));
    if ("seed".equals(mode)) {
      if (modern) waitFor(scan.enabled(true)).click();
      else click("Скан");
      UiObject2 permission = phone.wait(
        Until.findObject(
          By.res(
            "com.android.permissioncontroller",
            android.os.Build.VERSION.SDK_INT < 30
              ? "permission_allow_button"
              : "permission_allow_foreground_only_button"
          )
        ),
        4500
      );
      if (permission != null) {
        phone.waitForIdle(1500);
        permission.click();
      }
      if (modern) {
        waitFor(By.res("hint-DUPLICATE"));
        waitFor(By.res("scan-close")).click();
      } else {
        waitFor(By.textContains("Можно листать"));
        click("В стопку");
      }
    }
    if (modern) {
      // 0.1.17 and earlier use the bottom navigation. Newer versions
      // put unassigned scans on the first card of the carousel.
      waitFor(By.res(phone.hasObject(By.res("nav-stack")) ? "nav-stack" : "card-stack")).click();
      waitFor(By.res("deck-top"));
      phone.waitForIdle(750);
      waitFor(By.res("deck-top")).click();
      waitFor(By.res("mode-original")).click();
      waitFor(By.res("viewer-image"));
      waitFor(By.res("mode-scan")).click();
      waitFor(By.res("viewer-image"));
      waitFor(By.res("action-back")).click();
    } else {
      if (!"seed".equals(mode)) click("Стопка 2");
      waitFor(By.desc("Стопка 2"));
      click("Лист, Без текста");
      click("Оригинал");
      waitFor(By.desc("Увеличить"));
      click("Скан");
      waitFor(By.desc("Распознать"));
    }
    assertFalse(phone.hasObject(By.text(java.util.regex.Pattern.compile("Ошибка|Error"))));
  }
}
