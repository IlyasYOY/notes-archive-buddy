package app.notesbuddy;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.test.uiautomator.*;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ExportTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
    RecognitionService.testNetwork = () -> false;
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  private void viewer() throws Exception {
    open(false);
    tap("card-stack");
    tap("deck-top");
    find("viewer-image");
    SystemClock.sleep(450);
  }

  private UiObject2 confirm() {
    var button = phone.wait(Until.findObject(By.text(Pattern.compile("(?iu)save|сохранить"))), 6000);
    assertNotNull(button);
    return button;
  }

  private Rect action(String label, boolean enabled) {
    var selector = By.res("viewer-export").desc(label).enabled(enabled);
    var button = phone.wait(Until.findObject(selector), 4000);
    assertNotNull(label, button);
    assertEquals(1, phone.findObjects(By.res("viewer-export")).size());
    assertFalse(phone.hasObject(By.res("action-copy")));
    return button.getVisibleBounds();
  }

  private String pick(String prefix, String extension) {
    tap("viewer-export");
    confirm();
    var title = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 4000);
    assertNotNull(title);
    String name = title.getText();
    assertTrue(name, name.matches("Notes-" + prefix + "-[0-9]+[.]" + extension));
    return name;
  }

  private void checkDownload(String name, File source) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source.toPath()));
    var expected = new StringBuilder();
    for (byte b : digest) expected.append(String.format("%02x", b));
    confirm().click();
    waitUntil(
      "saved bytes",
      () -> {
        try {
          return phone
            .executeShellCommand("sha256sum /sdcard/Download/" + name)
            .startsWith(expected.toString());
        } catch (IOException e) {
          throw new AssertionError(e);
        }
      },
      5000
    );
  }

  @Test
  public void saveAndCopy() throws Exception {
    archive(2, 0, false, true);
    String text = "## Планы на май\n\nУтром пройтись по парку\n\n27.11\nПередать книги в библиотеку";
    String original = names.getString(1);
    // Give the original a separate display preview. A scan can also have a legacy .jpg name.
    String preview = image("spread.jpg");
    Bitmap spread = BitmapFactory.decodeFile(store.file(original).getPath());
    try (var out = new FileOutputStream(store.file(preview))) {
      assertTrue(spread.compress(Bitmap.CompressFormat.JPEG, 80, out));
    }
    spread.recycle();
    edit("f-1.preview", preview);
    String scan = images.get(0);
    Bitmap page = BitmapFactory.decodeFile(store.file(scan).getPath());
    try (var out = new FileOutputStream(store.file(scan))) {
      assertTrue(page.compress(Bitmap.CompressFormat.PNG, 100, out));
    }
    page.recycle();
    String data = new JSONObject().put("version", 1).put("edits", edits).toString();
    store.save(data, names);
    assertEquals("image/png", ImageExport.inspect(store, scan).request(false).getType());
    assertEquals("image/jpeg", ImageExport.inspect(store, original).request(true).getType());
    for (String permission : new String[] {
      "READ_EXTERNAL_STORAGE",
      "WRITE_EXTERNAL_STORAGE",
      "MANAGE_EXTERNAL_STORAGE",
      "READ_MEDIA_IMAGES",
    }) {
      assertEquals(
        PackageManager.PERMISSION_DENIED,
        context.checkSelfPermission("android.permission." + permission)
      );
    }
    viewer();
    // Route a synthetic response including the service header through the real inbox.
    assertEquals(1, DiagnosticTest.queue(store, 1));
    var queue = new Requests(store);
    String reply = QueueTest.answer(text.substring(3).replace("\n", "\\n"));
    queue.finish(queue.take(), new Vault.Reply(200, reply), null);
    RecognitionService.changed();
    waitUntil("answer applied", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1, 6000);
    Rect slot = action("Сохранить скан", true);
    photo("scan");
    String canceled = pick("Scan", "png");
    photo("save-scan");
    back();
    action("Сохранить скан", true);
    assertFalse(phone.executeShellCommand("ls /sdcard/Download").contains(canceled));
    tap("mode-original");
    assertEquals(slot, action("Сохранить оригинал", true));
    photo("original");
    String file = pick("Original", "jpg");
    photo("save-original");
    phone.setOrientationLeft();
    waitUntil("landscape", () -> phone.getDisplayWidth() > phone.getDisplayHeight(), 5000);
    SystemClock.sleep(650);
    checkDownload(file, store.file(original));
    Rect wide = action("Сохранить оригинал", true);
    photo("original-wide");
    tap("mode-scan");
    assertEquals(wide, action("Сохранить скан", true));
    photo("scan-wide");
    tap("mode-text");
    assertEquals(wide, action("Копировать распознанный текст", true));
    photo("text-wide");
    phone.setOrientationNatural();
    waitUntil("portrait", () -> phone.getDisplayWidth() < phone.getDisplayHeight(), 5000);
    SystemClock.sleep(600);
    assertEquals(slot, action("Копировать распознанный текст", true));
    photo("text");
    tap("mode-scan");
    assertEquals(slot, action("Сохранить скан", true));
    String copy = pick("Scan", "png");
    assertNotEquals(canceled, copy);
    checkDownload(copy, store.file(scan));
    tap("mode-text");
    assertTrue(phone.wait(Until.hasObject(By.text(text)), 4000));
    assertEquals(slot, action("Копировать распознанный текст", true));
    tap("viewer-export");
    var clipboard = context.getSystemService(ClipboardManager.class);
    waitUntil(
      "visible text only",
      () -> {
        var clip = clipboard.getPrimaryClip();
        return clip != null && clip.getItemCount() == 1 && text.contentEquals(clip.getItemAt(0).getText());
      },
      4000
    );
    photo("clipboard");
    back();
    find("deck-top");
    assertTrue(calls.isEmpty());
  }

  private MainActivity foreground() {
    var before = new AtomicReference<MainActivity>();
    instr.runOnMainSync(() -> {
      for (var activity : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(
        Stage.RESUMED
      )) {
        if (activity instanceof MainActivity main) before.set(main);
      }
    });
    assertNotNull(before.get());
    return before.get();
  }

  @Test
  public void recreateDuringSave() throws Exception {
    archive(2, 0, false, true);
    // All four source files must differ, even when the viewer returns to the shelf.
    try (
      var in = instr.getContext().getAssets().open("spread2.jpg");
      var out = new FileOutputStream(store.file(names.getString(3)))
    ) {
      Store.copy(in, out, 32000000);
    }
    viewer();
    for (boolean original : new boolean[] { true, false }) {
      if (original) tap("mode-original");
      else tap("mode-scan");
      action(original ? "Сохранить оригинал" : "Сохранить скан", true);
      MainActivity before = foreground();
      String name = pick(original ? "Original" : "Scan", "jpg");
      instr.runOnMainSync(before::recreate);
      waitUntil("old activity destroyed behind picker", before::isDestroyed, 6000);
      checkDownload(name, store.file(original ? names.getString(1) : images.get(0)));
      find("card-stack");
      assertNotSame(before, foreground());
      tap("card-stack");
      tap("deck-top");
      find("viewer-image");
    }
    // Simulate delivery after the pending source has gone away.
    MainActivity active = foreground();
    instr.runOnMainSync(() ->
      active.onActivityResult(ArchiveModule.SAVE_IMAGE, Activity.RESULT_OK, new Intent())
    );
    assertTrue(phone.wait(Until.hasObject(By.textContains("Сохранение прервано")), 4000));
    tap("android:id/button1");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void unavailable() throws Exception {
    RecognitionService.testLocales = android.os.LocaleList.forLanguageTags("de-DE,en-GB");
    archive(1, 0, false);
    viewer();
    Rect slot = action("Save scan", true);
    tap("mode-text");
    assertEquals(slot, action("Copy recognized text", false));
    photo("empty-text");
    tap("mode-original");
    assertEquals(slot, action("Save original", true));
    pick("Original", "jpg");
    assertTrue(store.file(names.getString(1)).delete());
    confirm().click();
    assertTrue(phone.wait(Until.hasObject(By.text("Could not finish")), 5000));
    assertTrue(phone.hasObject(By.textContains("An incomplete file")));
    tap("android:id/button1");
    action("Save original", false);
    tap("mode-scan");
    action("Save scan", true);
    tap("mode-text");
    assertTrue(store.file(images.get(0)).delete());
    tap("mode-scan");
    SystemClock.sleep(400);
    action("Save scan", false);
    back();
    find("deck-top");
    assertTrue(calls.isEmpty());
  }
}
