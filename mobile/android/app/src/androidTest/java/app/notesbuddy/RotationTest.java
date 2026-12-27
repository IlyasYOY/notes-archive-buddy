package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RotationTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void finish() throws Exception {
    end();
  }

  String hashes() throws Exception {
    Map<String, String> files = new TreeMap<>();
    for (File f : Objects.requireNonNull(store.media.listFiles())) {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f.toPath()));
      files.put(f.getName(), Base64.getEncoder().encodeToString(digest));
    }
    return files.toString();
  }

  int turns(String page) {
    try {
      JSONArray edits = new JSONObject(store.read()).getJSONArray("edits");
      for (int i = edits.length() - 1; i >= 0; i--) {
        JSONObject e = edits.getJSONObject(i);
        if (e.getString("key").equals(page + ".turns")) return e.getInt("value");
      }
      return -1;
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
  }

  void rotate(String id, int expected) {
    tap("action-rotate");
    waitUntil("quarter-turn " + expected, () -> turns(id) == expected, 5000);
  }

  @Test
  public void seedRestart() throws Exception {
    archive(2, 2, true, true);
    String before = hashes();
    open(true);
    click(NotebookTest.BOOK);
    tap("deck-top");
    find("viewer-image");
    photo("upright");
    for (int i = 1; i <= 4; i++) {
      rotate("p-1", i % 4);
      assertTrue(find("viewer-image").getContentDescription().startsWith("Лист 1,"));
      if (i == 1) photo("rotated");
    }
    photo("back");
    rotate("p-1", 1);
    tap("mode-original");
    assertFalse(find("action-rotate").isEnabled());
    photo("original");
    tap("mode-text");
    assertTrue(phone.wait(Until.hasObject(By.text("## Test 1")), 3000));
    photo("text");
    tap("mode-scan");
    tap("action-cover");
    label("Открыть обложку");
    back();
    label(NotebookTest.BOOK);
    photo("cover");
    assertEquals(before, hashes());
    context.getSharedPreferences("fixture", 0).edit().putString("hashes", before).commit();
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    assertEquals(1, turns("p-1"));
    assertEquals(context.getSharedPreferences("fixture", 0).getString("hashes", ""), hashes());
    click(NotebookTest.BOOK);
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    click("Открыть обложку");
    assertTrue(find("viewer-image").getContentDescription().startsWith("Лист 1,"));
    tap("mode-text");
    assertTrue(phone.wait(Until.hasObject(By.text("## Test 1")), 3000));
    assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=1"));
    assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=2"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void frozen() throws Exception {
    archive(2, 0, false, true);
    var first = new CountDownLatch(1);
    var failure = new AtomicReference<Throwable>();
    var temp = new AtomicReference<File>();
    ArchiveModule.testApi = (f, options) -> {
      calls.add(1);
      try {
        if (calls.size() == 1) {
          assertTrue(first.await(35, TimeUnit.SECONDS));
        } else {
          assertFalse(options.contains("turns"));
          assertEquals(2, turns("p-2"));
          temp.set(f);
          var src = BitmapFactory.decodeFile(store.file(images.get(1)).getPath());
          var rotated = BitmapFactory.decodeFile(f.getPath());
          // The job was queued after one turn, then the display changed again.
          assertEquals(src.getWidth(), rotated.getHeight());
          assertEquals(src.getHeight(), rotated.getWidth());
          for (int x = 0; x < src.getWidth(); x += 5) for (
            int y = 0;
            y < src.getHeight();
            y += 7
          ) assertEquals(src.getPixel(x, y), rotated.getPixel(y, src.getWidth() - 1 - x));
          src.recycle();
          rotated.recycle();
        }
      } catch (Throwable t) {
        failure.set(t);
      }
      return QueueTest.answer("Kept " + calls.size());
    };
    open(true);
    try {
      tap("card-stack");
      tap("deck-top");
      tap("action-send");
      waitUntil("request one", () -> calls.size() == 1, 7000);
      back();
      drag("deck-top", 0, .65f);
      tap("deck-top");
      rotate("p-2", 1);
      tap("action-send");
      waitUntil(
        "frozen orientation",
        () -> count("SELECT count(*) FROM queue WHERE state='waiting' AND turns=1") == 1,
        5000
      );
      rotate("p-2", 2);
      first.countDown();
      waitUntil("two results", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 2, 10000);
      if (failure.get() != null) throw new AssertionError(failure.get());
      assertEquals(2, calls.size());
      assertFalse(temp.get().exists());
    } finally {
      first.countDown();
    }
  }

  void listMode() {
    var modes = By.res(java.util.regex.Pattern.compile(".*documentsui:id/(option|sub)_menu_(list|grid)"));
    assertTrue("document picker loaded", phone.wait(Until.hasObject(modes), 20000));
    phone.waitForIdle(1200);
    var list = phone.findObject(
      By.res(java.util.regex.Pattern.compile(".*documentsui:id/(option|sub)_menu_list"))
    );
    if (list != null) {
      list.click();
      phone.waitForIdle(1200);
    }
  }

  // Use the system document picker and remove only the generated test image.
  void pick(String asset, int expected, boolean save) throws Exception {
    var resolver = context.getContentResolver();
    String title = "Buddy-" + UUID.randomUUID().toString().substring(0, 5) + ".jpg";
    var values = new ContentValues();
    values.put(MediaStore.Images.Media.DISPLAY_NAME, title);
    values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
    values.put(MediaStore.Images.Media.IS_PENDING, 1);
    Uri uri = Objects.requireNonNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values));
    try {
      try (var out = resolver.openOutputStream(uri); var in = instr.getContext().getAssets().open(asset)) {
        Store.copy(in, out, 32000000);
      }
      values.clear();
      values.put(MediaStore.Images.Media.IS_PENDING, 0);
      resolver.update(uri, values, null, null);
      tap("action-import");
      // On cold start DocumentsUI can load several seconds after our app
      // loses focus. Its grid exposes a separate preview target, so switch
      // to list mode and select the exact temporary filename.
      listMode();
      var file = phone.wait(Until.findObject(By.text(title)), 5000);
      if (file == null) {
        // The selected folder persists per client even after a data reset.
        var drawer = phone.findObject(By.desc("Show roots"));
        if (drawer != null) {
          drawer.click();
          if (phone.wait(Until.hasObject(By.text("Downloads")), 5000)) {
            // The drawer rebuilds the list while providers are loading.
            phone.waitForIdle(1500);
            phone.findObject(By.text("Downloads")).click();
            phone.waitForIdle(1500);
            listMode();
          }
        }
        file = phone.wait(Until.findObject(By.text(title)), 5000);
      }
      if (file == null) {
        photo("picker-failed");
        phone.pressBack();
      }
      assertNotNull("recent photo in system picker", file);
      file.click();
      // Decoding and on-device page detection can outlast a UI transition.
      assertTrue("prepared photo preview", phone.wait(Until.hasObject(By.res("import-preview")), 30000));
      find("import-page-0");
      assertEquals(expected == 2, phone.hasObject(By.res("import-page-1")));
      assertFalse(phone.hasObject(By.res("action-split")));
      assertFalse(phone.hasObject(By.res("action-adjust")));
      photo(asset.split("[.]")[0]);
      if (save) tap("save-edit");
      else click("Отмена");
      find(save ? "deck-top" : "action-import");
    } finally {
      resolver.delete(uri, null, null);
    }
  }

  void denyCamera() {
    // Android uses a separate "deny and don't ask again" id on the second visit.
    var deny = By.res(java.util.regex.Pattern.compile(".*permissioncontroller:id/permission_deny.*_button"));
    assertTrue(
      "camera denied or permission dialog visible",
      phone.wait(d -> d.hasObject(deny) || d.hasObject(By.res("hint-PERMISSION")), 10000)
    );
    if (phone.hasObject(deny)) {
      phone.waitForIdle(1500);
      phone.findObject(deny).click();
      if (!phone.wait(Until.gone(deny), 2000)) phone.findObject(deny).click();
    }
    find("hint-PERMISSION");
    find("action-import");
    assertFalse(find("scan-switch").isEnabled());
  }

  @Test
  public void closeWithoutCapture() throws Exception {
    archive(3, 1, true, true);
    open(true);
    tap("card-stack");
    tap("filter-done");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
    back();
    flip(-1);
    tap("card-b-notes");
    assertFalse(find("filter-done").isSelected());
    assertFalse(phone.hasObject(By.res("nav-scan")));
    back();
    tap("nav-scan");
    denyCamera();
    back();
    find("card-b-notes");
    flip(-1);
    tap("card-recent");
    assertFalse(find("filter-done").isSelected());
    assertFalse(phone.hasObject(By.res("nav-scan")));
    tap("action-back");
    find("card-recent");
    flip(1);
    flip(1);
    tap("card-stack");
    assertTrue(find("filter-done").isSelected());
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
    assertEquals(3, count("SELECT count(*) FROM targets"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void importPhoto() throws Exception {
    open(true);
    find("card-add-end");
    tap("nav-scan");
    denyCamera();
    photo("camera-denied");
    pick("page0.jpg", 1, false);
    assertEquals(0, count("SELECT count(*) FROM targets"));
    pick("spread.jpg", 2, true);
    photo("imported");
    waitUntil("two sides", () -> count("SELECT count(*) FROM targets WHERE active=1") == 2, 5000);
    String before = hashes();
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated half", () -> store.read().contains(".turns"), 5000);
    assertEquals(before, hashes());
    back();
    find("filter-pending");
    tap("action-back");
    find("card-stack");
    tap("nav-scan");
    denyCamera();
    pick("page0.jpg", 1, true);
    waitUntil("third scan", () -> count("SELECT count(*) FROM targets WHERE active=1") == 3, 5000);
    assertTrue(calls.isEmpty());
  }
}
