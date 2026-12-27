package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.io.FileOutputStream;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;

/** End-to-end checks for the two synthetic covers. All data is local to .uitest. */
@RunWith(AndroidJUnit4.class)
public class StackTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void books(int loose) throws Exception {
    for (String k : new String[] { "b-bujo", "b-spanish" }) {
      boolean first = k.equals("b-bujo");
      edit(k + ".name", first ? "BuJo" : "Испанский");
      edit(k + ".color", first ? "#345c53" : "#655270");
      edit(k + ".cover", "");
      edit(k + ".prompt", "");
    }
    archive(loose, 0, true, true);
    context
      .getSharedPreferences("shelf", 0)
      .edit()
      .putString("order", "{\"favorites\":[\"b-bujo\"],\"others\":[\"b-spanish\"]}")
      .commit();
    open(true);
    find("card-stack");
    assertFalse(phone.hasObject(By.res("nav-books")));
    assertFalse(phone.hasObject(By.res("nav-stack")));
    assertFalse(phone.hasObject(By.res("action-import")));
  }

  void inside() {
    find("action-back");
    assertFalse(phone.hasObject(By.res("nav-scan")));
    assertFalse(phone.hasObject(By.res("action-import")));
  }

  @Test
  public void seedRestart() throws Exception {
    books(2);
    photo("home");
    flip(-1);
    find("card-b-bujo");
    photo("star");
    flip(1);
    tap("card-stack");
    inside();
    assertFalse(phone.hasObject(By.res("action-edit")));
    photo("stack");
    hold("deck-top");
    tap("selection-all");
    photo("group");
    tap("action-move");
    photo("choose");
    click("Испанский");
    find("card-b-spanish");
    find("nav-scan");
    photo("destination");
    tap("card-b-spanish");
    inside();
    hold("deck-top");
    find("choice-p-1");
    find("choice-p-2");
    tap("selection-close");
    back();
    find("card-b-spanish");
    flip(1);
    find("card-b-bujo");
    flip(1);
    find("card-add-start");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    find("card-b-bujo");
    flip(-1);
    tap("card-b-spanish");
    inside();
    assertTrue(find("deck-top").getContentDescription().contains("Распознано"));
    tap("deck-top");
    tap("mode-text");
    assertTrue(phone.wait(Until.hasObject(By.text("## Test 1")), 4000));
    back();
    hold("deck-top");
    tap("action-move");
    click("Стопка");
    find("deck-top");
    back();
    find("card-b-spanish");
    flip(1);
    find("card-b-bujo");
    flip(1);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void filtered() throws Exception {
    books(2);
    tap("card-stack");
    tap("filter-done");
    tap("deck-top");
    tap("action-move");
    click("BuJo");
    assertTrue(phone.wait(Until.hasObject(By.text("Здесь пока пусто")), 5000));
    inside();
    assertTrue(find("filter-done").isSelected());
    photo("emptyfilter");
    tap("filter-done");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    tap("deck-top");
    tap("action-move");
    click("Испанский");
    find("card-b-spanish");
    photo("last");
    flip(-1);
    tap("card-recent");
    inside();
    hold("deck-top");
    find("choice-p-1");
    find("choice-p-2");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void trashRestore() throws Exception {
    books(1);
    tap("card-stack");
    drag("deck-top", -.66f, 0);
    find("card-b-bujo");
    tap("action-settings");
    tap("open-trash");
    tap("deck-top");
    tap("action-restore");
    assertTrue(phone.wait(Until.hasObject(By.text("Корзина пуста")), 5000));
    back();
    back();
    find("card-b-bujo");
    flip(1);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().contains("Распознано"));
    tap("action-back");
    find("card-stack");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void failedMove() throws Exception {
    books(1);
    tap("card-stack");
    tap("deck-top");
    tap("action-move");
    String before = store.read();
    store.db.execSQL(
      "CREATE TRIGGER fail_move BEFORE INSERT ON library BEGIN SELECT RAISE(ABORT, 'test'); END"
    );
    try {
      click("Испанский");
      tap("android:id/button1");
      label("Испанский");
      assertEquals(before, store.read());
    } finally {
      store.db.execSQL("DROP TRIGGER fail_move");
    }
    click("Испанский");
    find("card-b-spanish");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void emptyFilterOnReturn() throws Exception {
    archive(2, 0, false, true);
    open(true);
    tap("card-stack");
    drag("deck-top", 0, .60f);
    expectSheet(2);
    tap("filter-done");
    assertTrue(phone.wait(Until.hasObject(By.text("Здесь пока пусто")), 4000));
    assertTrue(find("filter-done").isSelected());
    photo("empty");
    back();
    find("card-stack");
    photo("cover");
    tap("card-stack");
    expectSheet(2);
    assertFalse(find("filter-done").isSelected());
    photo("opened");
    assertTrue(calls.isEmpty());
  }

  void expectSheet(int i) {
    assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист " + i + ",")), 5000));
  }

  // Give each test scan a distinct centre colour. Read actual displayed pixels
  // rather than trusting a label or an id supplied by the component under test.
  void mark(int i, int color) throws Exception {
    var f = store.file(images.get(i - 1));
    Bitmap original = BitmapFactory.decodeFile(f.getPath());
    Bitmap bitmap = original.copy(Bitmap.Config.ARGB_8888, true);
    original.recycle();
    Paint ink = new Paint();
    ink.setColor(color);
    new Canvas(bitmap).drawCircle(bitmap.getWidth() / 2f, bitmap.getHeight() / 2f, 55, ink);
    try (var stream = new FileOutputStream(f)) {
      assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, stream));
    } finally {
      bitmap.recycle();
    }
  }

  void expectColor(String id, int color) {
    var center = find(id).getVisibleCenter();
    waitUntil(
      id + " expected " + Integer.toHexString(color),
      () -> {
        Bitmap screen = instr.getUiAutomation().takeScreenshot();
        if (screen == null) return false;
        try {
          int pixel = screen.getPixel(center.x, center.y);
          return (
            Math.abs(Color.red(color) - Color.red(pixel)) < 20 &&
            Math.abs(Color.green(color) - Color.green(pixel)) < 20 &&
            Math.abs(Color.blue(color) - Color.blue(pixel)) < 20
          );
        } finally {
          screen.recycle();
        }
      },
      5000
    );
  }

  @Test
  public void previewPixels() throws Exception {
    int first = 0xffbd5440,
      second = 0xff2368b5;
    archive(3, 0, true, true);
    mark(1, first);
    mark(2, second);
    open(true);
    expectColor("card-stack", first);
    tap("card-stack");
    tap("filter-pending");
    expectSheet(2);
    expectColor("deck-top", second);
    back();
    expectColor("card-stack", second);
    flip(-1);
    expectColor("card-recent", first);
    tap("card-recent");
    expectColor("deck-top", first);
    tap("filter-done");
    back();
    flip(1);
    tap("card-stack");
    assertTrue(find("filter-pending").isSelected());
    expectColor("deck-top", second);
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated", () -> store.read().contains("p-2.turns"), 5000);
    back();
    find("deck-top");
    back();
    expectColor("card-stack", second);
    flip(-1);
    expectColor("card-recent", first);
    assertTrue(calls.isEmpty());
  }

  @Test
  public void responseOnShelf() throws Exception {
    archive(2, 0, false, true);
    var send = new CountDownLatch(1);
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(images.indexOf(file.getName()) + 1);
      try {
        if (!send.await(55, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Simulated");
    };
    open(true);
    try {
      flip(-1);
      tap("card-recent");
      tap("filter-pending");
      back();
      flip(1);
      tap("card-stack");
      tap("filter-pending");
      hold("deck-top");
      tap("selection-all");
      tap("action-send");
      waitUntil("sending", () -> calls.size() == 1, 5000);
      tap("selection-close");
      back();
      find("card-stack");
      send.countDown();
      waitUntil("two answers", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 2, 12000);
      SystemClock.sleep(1150);
      tap("card-stack");
      expectSheet(1);
      assertFalse(find("filter-pending").isSelected());
      back();
      flip(-1);
      tap("card-recent");
      expectSheet(1);
      assertFalse(find("filter-pending").isSelected());
      assertEquals(2, calls.size());
    } finally {
      send.countDown();
    }
  }
}
