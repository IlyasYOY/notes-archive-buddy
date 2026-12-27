package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.os.*;
import android.view.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class DeckTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void visible(String id, String state) {
    assertTrue(
      "expected " + id + " " + state,
      phone.wait(Until.hasObject(By.res(id).descContains(state)), 5000)
    );
  }

  void rotate(boolean left) throws Exception {
    if (left) phone.setOrientationLeft();
    else phone.setOrientationNatural();
    waitUntil("screen direction", () -> (phone.getDisplayWidth() > phone.getDisplayHeight()) == left, 6000);
    SystemClock.sleep(850);
  }

  void available(String... ids) {
    for (String id : ids) {
      var b = find(id).getVisibleBounds();
      float d = context.getResources().getDisplayMetrics().density;
      assertTrue(id + " " + b, b.width() >= 47 * d && b.height() >= 47 * d);
    }
  }

  @Test
  public void allStates() throws Exception {
    archive(6, 0, true);
    var hold = new CountDownLatch(1);
    ArchiveModule.testApi = (file, options) -> {
      int i = images.indexOf(file.getName()) + 1;
      calls.add(i);
      if (i == 3 && calls.size() == 1) throw new IllegalStateException("connection interrupted");
      if (i == 4) try {
        if (!hold.await(40, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Page " + i);
    };
    open(true);
    try {
      tap("card-stack");
      drag("deck-top", .60f, 0);
      find("raw-markdown");
      back();
      drag("deck-top", 0, .59f);
      visible("deck-top", "Неполный");
      drag("deck-top", .6f, 0);
      find("raw-markdown");
      back();
      assertTrue(calls.isEmpty());
      drag("deck-top", 0, .58f);
      hold("deck-top");
      assertTrue(find("choice-p-3").isChecked());
      tap("choice-p-4");
      tap("choice-p-5");
      tap("action-send");
      visible("choice-p-1", "Распознано");
      visible("choice-p-2", "Неполный");
      visible("choice-p-3", "Ошибка");
      visible("choice-p-4", "Распознаётся");
      visible("choice-p-5", "В очереди");
      visible("choice-p-6", "Без текста");
      photo("states");
      assertEquals(2, calls.size());
      tap("selection-close");
      drag("deck-top", .75f, 0);
      visible("deck-top", "Ошибка");
      assertEquals(2, calls.size());
      hold.countDown();
      waitUntil("queue complete", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 3, 12000);
      tap("deck-top");
      tap("action-send");
      waitUntil("manual retry", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 4, 10000);
      assertEquals(java.util.Arrays.asList(3, 4, 5, 3), calls);
      back();
      tap("filter-pending");
      visible("deck-top", "Неполный");
      tap("filter-done");
      visible("deck-top", "Распознано");
      tap("filter-done");
      find("deck-top");
      assertEquals(4, calls.size());
    } finally {
      hold.countDown();
    }
  }

  void returnToStart(String id, int lastMode) {
    Rect b = find(id).getVisibleBounds();
    long start = SystemClock.uptimeMillis();
    // Cross the paid threshold, then either reverse to the centre or cancel.
    for (int i = 0; i <= 26; i++) {
      float part =
        (lastMode == MotionEvent.ACTION_CANCEL ? i : Math.min(i, 26 - i)) /
        (lastMode == MotionEvent.ACTION_CANCEL ? 26f : 13f);
      int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 26 ? lastMode : MotionEvent.ACTION_MOVE;
      var e = MotionEvent.obtain(
        start,
        SystemClock.uptimeMillis(),
        action,
        b.left + b.width() * (.18f + .58f * part),
        b.centerY(),
        0
      );
      e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      instr.getUiAutomation().injectInputEvent(e, true);
      e.recycle();
      SystemClock.sleep(filming ? 16 : 6);
    }
    pause(550);
  }

  @Test
  public void gestures() throws Exception {
    archive(5, 0, false);
    open(true);
    tap("card-stack");
    photo("deck");
    drag("deck-top", .24f, 0);
    returnToStart("deck-top", MotionEvent.ACTION_UP);
    returnToStart("deck-top", MotionEvent.ACTION_CANCEL);
    drag("deck-top", 0, .62f);
    hold("deck-top");
    assertTrue(find("choice-p-2").isChecked());
    tap("choice-p-3");
    drag("selection-grid", .56f, 0);
    assertTrue(find("choice-p-3").isChecked());
    photo("selected");
    tap("selection-close");
    drag("deck-top", 0, -.6f);
    tap("deck-top");
    photo("viewer");
    available(
      "action-rotate",
      "action-number",
      "action-trash",
      "action-move",
      "action-send",
      "mode-text",
      "mode-original"
    );
    var leaf = find("viewer-image");
    leaf.pinchOpen(.78f, 520);
    pause(550);
    photo("zoom");
    drag("viewer-image", .60f, 0);
    drag("viewer-image", -.60f, 0);
    drag("viewer-image", 0, -.6f);
    drag("viewer-image", 0, .6f);
    assertTrue(find("mode-scan").isSelected());
    assertFalse(phone.hasObject(By.res("action-close")));
    assertTrue(calls.isEmpty());
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed>0"));
    find("viewer-image").pinchClose(.98f, 560);
    pause(440);
    back();
    drag("deck-top", -.62f, 0);
    waitUntil(
      "moved first to trash",
      () -> count("SELECT count(*) FROM targets WHERE page='p-1' AND trashed>0") == 1,
      5000
    );
    assertTrue(calls.isEmpty());
    drag("deck-top", .62f, 0);
    visible("deck-top", "Распознано");
    assertEquals(java.util.Arrays.asList(2), calls);
    drag("deck-top", .60f, 0);
    find("raw-markdown");
    assertEquals(1, calls.size());
  }

  @Test
  public void rotation() throws Exception {
    archive(4, 2, false);
    open(true);
    photo("shelf");
    tap("card-stack");
    tap("deck-top");
    // Rotation cancels touches. Wait for navigation to commit before
    // rotating the display, even if the emulator is under heavy load.
    find("viewer-image");
    rotate(true);
    available(
      "action-back",
      "action-rotate",
      "action-number",
      "action-trash",
      "action-move",
      "action-send",
      "mode-text",
      "mode-original"
    );
    photo("landscape");
    tap("mode-original");
    find("viewer-image").pinchOpen(.72f, 520);
    drag("viewer-image", .6f, 0);
    rotate(false);
    assertTrue(calls.isEmpty());
    tap("mode-scan");
    drag("viewer-image", 0, .59f);
    tap("action-close");
    drag("viewer-image", .56f, 0);
    visible("viewer-image", "Распознано");
    assertEquals(java.util.Arrays.asList(1), calls);
    back();
    visible("deck-top", "Распознано");
    tap("action-back");
    flip(-1);
    click("Полевые заметки");
    tap("deck-top");
    // Rotation cancels touches. Wait for navigation to commit before
    // rotating the display, even if the emulator is under heavy load.
    find("viewer-image");
    rotate(true);
    available(
      "action-back",
      "action-cover",
      "action-number",
      "action-send",
      "action-rotate",
      "action-move",
      "action-trash"
    );
    rotate(false);
  }

  // Selection and actions must behave the same on the shelf, in a book
  // and in the inbox. The camera exercises the fourth collection.
  void verifyCollection(int first) throws Exception {
    drag("deck-top", 0, .68f);
    hold("deck-top");
    assertTrue(find("choice-p-" + (first + 1)).isChecked());
    tap("choice-p-" + first);
    assertTrue(find("choice-p-" + first).isChecked());
    tap("selection-close");
    drag("deck-top", 0, -.64f);
    drag("deck-top", .64f, 0);
    visible("deck-top", "Распознано");
    assertEquals(first, (int) calls.get(calls.size() - 1));
    drag("deck-top", -.64f, 0);
    waitUntil(
      "trash " + first,
      () -> count("SELECT count(*) FROM targets WHERE page='p-" + first + "' AND trashed>0") == 1,
      5000
    );
  }

  @Test
  public void shelfAndBook() throws Exception {
    archive(7, 4, false);
    open(true);
    flip(-1);
    flip(-1);
    tap("card-recent");
    verifyCollection(1);
    back();
    find("card-recent");
    flip(1);
    click("Полевые заметки");
    verifyCollection(4);
    assertEquals(java.util.Arrays.asList(1, 4), calls);
    assertEquals(2, count("SELECT count(*) FROM targets WHERE trashed>0"));
    tap("action-back");
    tap("action-settings");
    tap("open-trash");
    hold("deck-top");
    tap("selection-all");
    tap("action-restore");
    waitUntil("restore all", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 0, 5000);
    back();
    back();
    click("Полевые заметки");
    tap("filter-done");
    visible("deck-top", "Распознано");
    assertEquals(2, calls.size());
  }

  @Test
  public void largeCollection() throws Exception {
    archive(106, 0, false);
    open(true);
    tap("card-stack");
    for (int i = 0; i < 8; i++) drag("deck-top", 0, .61f);
    hold("deck-top");
    assertTrue(find("choice-p-9").isChecked());
    tap("selection-all");
    assertTrue(find("choice-p-10").isChecked());
    rotate(true);
    assertTrue(find("choice-p-9").isChecked());
    tap("action-trash");
    waitUntil("large transfer", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 106, 12000);
    assertTrue(calls.isEmpty());
  }

  @Test
  public void confirmTrash() throws Exception {
    archive(3, 0, false);
    open(true);
    tap("card-stack");
    drag("deck-top", -.67f, 0);
    waitUntil("first in trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 5000);
    drag("deck-top", -.67f, 0);
    waitUntil("second in trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 2, 5000);
    back();
    tap("action-settings");
    tap("open-trash");
    tap("trash-clear");
    photo("trash-confirm");
    find("android:id/button2").click();
    pause(500);
    find("deck-top");
    assertEquals(2, count("SELECT count(*) FROM targets WHERE trashed>0"));
    tap("trash-clear");
    find("android:id/button1").click();
    assertTrue(phone.wait(Until.hasObject(By.text("Корзина пуста")), 6000));
    assertEquals(1, count("SELECT count(*) FROM targets"));
    assertEquals(1, count("SELECT count(*) FROM targets WHERE page='p-3'"));
    assertFalse(store.file(images.get(0)).exists());
    assertTrue(store.file(images.get(2)).isFile());
    assertTrue(calls.isEmpty());
  }
}
