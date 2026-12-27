package app.notesbuddy;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class NotebookTest extends Sandbox {

  static final String BOOK = "Полевые заметки";

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void finish() throws Exception {
    end();
  }

  void editor() {
    click(BOOK);
    tap("action-edit");
    find("trash-book");
  }

  void remove() {
    tap("trash-book");
    find("android:id/button1").click();
    find("action-settings");
    assertTrue(phone.wait(Until.gone(By.desc(BOOK)), 4000));
  }

  void bin() {
    tap("action-settings");
    tap("open-trash");
    find("restore-b-notes");
  }

  void cover(String page) {
    tap("pick-cover");
    tap("cover-p-" + page);
    click("Сохранить");
    find("action-cover");
  }

  @Test
  public void lifecycle() throws Exception {
    archive(5, 4, true, true);
    open(true);
    flip(-1);
    editor();
    photo("editor");
    tap("pick-cover");
    find("cover-p-2");
    assertFalse(phone.hasObject(By.res("cover-p-1")));
    photo("picker");
    tap("cover-p-2");
    back();
    find("action-edit");
    assertFalse(phone.hasObject(By.res("action-cover")));
    tap("action-edit");
    cover("2");
    photo("cover");
    tap("action-edit");
    cover("3");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    tap("action-edit");
    tap("trash-book");
    photo("confirm");
    find("android:id/button2").click();
    pause(400);
    remove();
    bin();
    photo("bin");
    assertFalse(phone.hasObject(By.res("deck-top")));
    assertEquals(4, count("SELECT count(*) FROM targets WHERE trashed>0 AND active=0"));
    tap("restore-b-notes");
    assertTrue(phone.wait(Until.hasObject(By.text("Корзина пуста")), 4000));
    back();
    back();
    photo("restored");
    click(BOOK);
    tap("action-cover");
    assertTrue(find("viewer-image").getContentDescription().startsWith("Лист 3,"));
    back();
    tap("action-edit");
    tap("pick-cover");
    tap("reset-cover");
    click("Сохранить");
    find("action-edit");
    assertFalse(phone.hasObject(By.res("action-cover")));
    assertEquals(5, count("SELECT count(*) FROM targets WHERE active=1"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void removeWithQueue() throws Exception {
    archive(3, 3, false, true);
    var release = new java.util.concurrent.CountDownLatch(1);
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(1);
      try {
        if (!release.await(40, java.util.concurrent.TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Held book response");
    };
    open(true);
    try {
      click(BOOK);
      hold("deck-top");
      tap("selection-all");
      tap("action-send");
      waitUntil(
        "waiting siblings",
        () -> calls.size() == 1 && count("SELECT count(*) FROM queue WHERE state='waiting'") == 2,
        6000
      );
      tap("selection-close");
      tap("action-edit");
      remove();
      assertEquals(0, count("SELECT count(*) FROM queue WHERE state='waiting'"));
      assertEquals(0, count("SELECT count(*) FROM targets WHERE active=1"));
      release.countDown();
      waitUntil("kept response", () -> store.read().contains("Held book response"), 8000);
      bin();
      tap("restore-b-notes");
      waitUntil(
        "only one answer",
        () -> count("SELECT count(*) FROM targets WHERE active=1 AND ready=1") == 1,
        5000
      );
      assertEquals(2, count("SELECT count(*) FROM targets WHERE active=1 AND ready=0"));
      assertEquals(0, new Requests(store).pending());
      assertEquals(1, calls.size());
    } finally {
      release.countDown();
    }
  }

  @Test
  public void independent() throws Exception {
    archive(3, 3, false, true);
    open(true);
    click(BOOK);
    drag("deck-top", -.64f, 0);
    waitUntil("sheet trashed", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 5000);
    long start = count("SELECT trashed FROM targets WHERE page='p-1'");
    tap("action-edit");
    remove();
    assertEquals(start, count("SELECT trashed FROM targets WHERE page='p-1'"));
    bin();
    photo("mixed");
    tap("deck-top");
    tap("action-restore");
    find("restore-b-notes");
    assertEquals(2, count("SELECT count(*) FROM targets WHERE trashed>0"));
    tap("restore-b-notes");
    back();
    back();
    find("card-b-notes");
    flip(1);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
    back();
    flip(-1);
    click(BOOK);
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    assertEquals(3, count("SELECT count(*) FROM targets WHERE active=1"));
  }

  @Test
  public void seedRestart() throws Exception {
    archive(3, 3, true, true);
    open(true);
    editor();
    cover("2");
    tap("action-edit");
    remove();
    bin();
    var file = new java.io.File(context.getFilesDir(), "deleted.zip");
    store.exportSnapshot(android.net.Uri.fromFile(file));
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    assertFalse(phone.hasObject(By.desc(BOOK)));
    bin();
    var archive = new org.json.JSONObject(
      store.restore(android.net.Uri.fromFile(new java.io.File(context.getFilesDir(), "deleted.zip")))
    );
    assertEquals(3, archive.getJSONObject("library").getInt("version"));
    assertEquals(
      new org.json.JSONObject(store.read()).toString(),
      archive.getJSONObject("library").toString()
    );
    tap("restore-b-notes");
    back();
    back();
    click(BOOK);
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
    tap("action-cover");
    assertTrue(find("viewer-image").getContentDescription().startsWith("Лист 2,"));
    assertTrue(store.read().contains("## Test 1"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void emptyBook() throws Exception {
    archive(0, 1, false);
    open(true);
    editor();
    assertFalse(find("pick-cover").isEnabled());
    remove();
    bin();
    assertTrue(Expiry.nextExpiryStart(store) > 0);
    tap("trash-clear");
    find("android:id/button1").click();
    assertTrue(phone.wait(Until.hasObject(By.text("Корзина пуста")), 5000));
    assertEquals(0, Expiry.nextExpiryStart(store));
    assertFalse(store.read().contains(BOOK));
    assertTrue(store.read().contains("b-notes"));
  }
}
