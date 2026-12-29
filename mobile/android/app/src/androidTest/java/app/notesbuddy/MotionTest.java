package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class MotionTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  Rect stack(int size) throws Exception {
    archive(size, 0, false, true);
    open(true);
    tap("card-stack");
    expectNoFilters();
    Rect b = find("deck-top").getVisibleBounds();
    SystemClock.sleep(420);
    return b;
  }

  void stroke(Rect b, float portion, int ms) {
    int d = Math.round((b.height() * portion) / 2);
    swipe(b.centerX(), b.centerY() - d, b.centerX(), b.centerY() + d, ms);
  }

  void expect(String view, int number) {
    assertTrue(
      "Expected " + number + " on " + view + ", got " + find(view).getContentDescription(),
      phone.wait(Until.hasObject(By.res(view).descStartsWith("Лист " + number + ",")), 4500)
    );
  }

  @Test
  public void comparison() throws Exception {
    Rect b = stack(3);
    photo("start");
    float[] moves = { .13f, .13f, .48f, -.48f, -.48f, -.48f };
    int[] times = { 405, 77, 420, 420, 420, 420 };
    int[] expected = { 1, 2, 3, 2, 1, 3 };
    for (int i = 0; i < moves.length; i++) {
      stroke(b, moves[i], times[i]);
      SystemClock.sleep(filming ? 820 : 480);
      expect("deck-top", expected[i]);
    }
    photo("end");
    assertTrue(calls.isEmpty());
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed>0"));
  }

  @Test
  public void viewer() throws Exception {
    stack(3);
    tap("deck-top");
    SystemClock.sleep(400);
    photo("open");
    Rect b = find("viewer-image").getVisibleBounds();
    stroke(b, -.43f, 365);
    find("mode-original");
    SystemClock.sleep(430);
    stroke(b, -.12f, 425);
    SystemClock.sleep(500);
    expect("viewer-image", 1);
    assertTrue(find("mode-original").isSelected());
    photo("original");
    stroke(b, -.4f, 365);
    expect("viewer-image", 1);
    // The page label stays the same while React updates the selected tab after release.
    assertTrue(phone.wait(Until.hasObject(By.res("mode-scan").selected(true)), 1000));
    photo("scan");
    stroke(b, .42f, 345);
    find("action-close");
    photo("move");
    back();
    expect("viewer-image", 1);
    tap("action-back");
    expect("deck-top", 1);
    tap("deck-top");
    SystemClock.sleep(340);
    drag("viewer-image", 0, -.45f);
    assertTrue(find("mode-original").isSelected());
    back();
    expect("deck-top", 1);
    assertTrue(calls.isEmpty());
  }

  @Test
  public void transfer() throws Exception {
    archive(3, 1, false, true);
    open(true);
    tap("card-stack");
    expectNoFilters();
    tap("deck-top");
    SystemClock.sleep(400);
    drag("viewer-image", 0, -.41f);
    assertTrue(find("mode-original").isSelected());
    drag("viewer-image", 0, .43f);
    photo("destination");
    click("Полевые заметки");
    expect("deck-top", 2);
    expectNoFilters();
    photo("remaining");
    tap("deck-top");
    SystemClock.sleep(400);
    drag("viewer-image", 0, .46f);
    click("Создать тетрадь");
    var edit = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 4000);
    assertNotNull(edit);
    edit.setText("Journal");
    pause(600);
    photo("creating");
    click("Сохранить");
    find("nav-scan");
    assertTrue(phone.wait(Until.gone(By.res("deck-top")), 3000));
    label("Journal");
    photo("destination-cover");
    click("Journal");
    expect("deck-top", 2);
    tap("deck-top");
    SystemClock.sleep(400);
    drag("viewer-image", 0, .46f);
    var number = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 4000);
    assertNotNull(number);
    number.setText("24");
    pause(700);
    photo("number");
    tap("action-check");
    expect("viewer-image", 24);
    back();
    expect("deck-top", 24);
    assertTrue(calls.isEmpty());
  }

  @Test
  public void singleViewerAndTrash() throws Exception {
    stack(1);
    tap("deck-top");
    SystemClock.sleep(350);
    drag("viewer-image", 0, -.4f);
    assertTrue(find("mode-original").isSelected());
    drag("viewer-image", 0, .39f);
    tap("action-close");
    assertTrue(find("mode-original").isSelected());
    drag("viewer-image", 0, -.34f);
    assertTrue(find("mode-scan").isSelected());
    drag("viewer-image", -.65f, 0);
    find("card-add-end");
    tap("action-settings");
    tap("open-trash");
    tap("deck-top");
    SystemClock.sleep(450);
    drag("viewer-image", 0, .4f);
    assertFalse(phone.hasObject(By.res("action-close")));
    assertFalse(phone.hasObject(By.res("action-check")));
    drag("viewer-image", 0, -.4f);
    assertTrue(find("mode-original").isSelected());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void shelfAndText() throws Exception {
    archive(5, 2, true, true);
    store.save(
      store
        .read()
        .replace(
          "## Test 1",
          "## Test 1" + String.join("", java.util.Collections.nCopies(260, " Long text sample."))
        ),
      names
    );
    open(true);
    flip(-1);
    flip(-1);
    tap("card-recent");
    find("filter-pending");
    Rect source = find("deck-top").getVisibleBounds();
    tap("deck-top");
    SystemClock.sleep(430);
    drag("viewer-image", .63f, 0);
    drag("raw-markdown", 0, -.58f);
    drag("raw-markdown", 0, .55f);
    find("raw-markdown");
    assertFalse(phone.hasObject(By.res("action-close")));
    assertFalse(phone.hasObject(By.res("action-check")));
    tap("mode-scan");
    back();
    expect("deck-top", 1);
    assertEquals(source, find("deck-top").getVisibleBounds());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void pendingRemoved() throws Exception {
    mixedStack(2);
    open(true);
    tap("card-stack");
    tap("filter-pending");
    tap("deck-top");
    SystemClock.sleep(400);
    drag("viewer-image", .62f, 0);
    waitUntil("saved", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 2, 6000);
    find("viewer");
    back();
    expect("deck-top", 1);
    assertTrue(find("filter-pending").isSelected());
    assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descContains("Распознано")), 4000));
    back();
    tap("card-stack");
    expect("deck-top", 2);
    assertTrue(find("filter-pending").isSelected());
    assertEquals(1, calls.size());
  }

  @Test
  public void pair() throws Exception {
    Rect b = stack(2);
    for (int i = 0; i < 4; i++) {
      stroke(b, i < 2 ? .4f : -.4f, 330);
      expect("deck-top", i % 2 == 0 ? 2 : 1);
    }
    expectNoFilters();
    expect("deck-top", 1);
  }

  @Test
  public void single() throws Exception {
    Rect b = stack(1);
    stroke(b, .5f, 215);
    stroke(b, -.5f, 215);
    expect("deck-top", 1);
    assertTrue(calls.isEmpty());
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed>0"));
  }

  @Test
  public void rapid() throws Exception {
    Rect b = stack(5);
    // No UIAutomator idle waits between releases.
    stroke(b, .36f, 105);
    stroke(b, .36f, 105);
    stroke(b, .36f, 105);
    expect("deck-top", 4);
    stroke(b, -.32f, 95);
    stroke(b, .32f, 95);
    SystemClock.sleep(1100);
    expect("deck-top", 4);
    stroke(b, -.38f, 320);
    expect("deck-top", 3);
    // Screen recording exposed a flick with the intermediate MOVE coalesced.
    long start = SystemClock.uptimeMillis();
    touch(b, start, MotionEvent.ACTION_DOWN, -.18f);
    SystemClock.sleep(80);
    touch(b, start, MotionEvent.ACTION_UP, .18f);
    expect("deck-top", 4);
    assertTrue(calls.isEmpty());
  }

  private void touch(Rect b, long start, int action, float dy) {
    touch(b, start, action, 0, dy);
  }

  private void touch(Rect b, long start, int action, float dx, float dy) {
    var e = MotionEvent.obtain(
      start,
      SystemClock.uptimeMillis(),
      action,
      b.centerX() + dx * b.width(),
      b.centerY() + dy * b.height(),
      0
    );
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    instr.getUiAutomation().injectInputEvent(e, true);
    e.recycle();
  }

  // Inspect the composited screen while the finger is still down. A view
  // hierarchy check cannot tell whether the backing sheets hid the icon.
  private void hint(Rect b, int xSide, int ySide, boolean visible) {
    SystemClock.sleep(120);
    float d = context.getResources().getDisplayMetrics().density;
    int x = b.centerX() + xSide * Math.round(b.width() / 2f - 40 * d);
    int y = b.centerY() + ySide * Math.round(b.height() / 2f - 40 * d);
    int radius = Math.round(14 * d);
    Bitmap screen = instr.getUiAutomation().takeScreenshot();
    int fill = 0,
      white = 0;
    try {
      for (int i = x - radius; i < x + radius; i++) {
        for (int j = y - radius; j < y + radius; j++) {
          int pixel = screen.getPixel(i, j);
          int tint = Color.red(pixel) - Color.green(pixel);
          if (xSide > 0 ? tint > 45 : tint < -45) fill++;
          if (Color.red(pixel) > 245 && Color.green(pixel) > 245 && Color.blue(pixel) > 245) white++;
        }
      }
    } finally {
      screen.recycle();
    }
    assertEquals("action circle at " + x + "," + y, visible, fill > 2 * radius * radius);
    if (visible) assertTrue("white action glyph", white > 20 * d * d);
  }

  @Test
  public void swipeHints() throws Exception {
    Rect b = stack(4);
    long start = SystemClock.uptimeMillis();
    touch(b, start, MotionEvent.ACTION_DOWN, 0);
    try {
      touch(b, start, MotionEvent.ACTION_MOVE, -.39f, 0);
      hint(b, 1, 0, true);
      touch(b, start, MotionEvent.ACTION_MOVE, .39f, 0);
      hint(b, 1, 0, false);
      hint(b, -1, 0, true);
    } finally {
      touch(b, start, MotionEvent.ACTION_CANCEL, .39f, 0);
    }
    hint(b, -1, 0, false);

    verticalHints(b, false);
    SystemClock.sleep(500);
    expect("deck-top", 1);
    tap("deck-top");
    SystemClock.sleep(400);
    verticalHints(find("viewer-image").getVisibleBounds(), true);
    assertTrue(find("mode-scan").isSelected());
    assertFalse(phone.hasObject(By.res("action-close")));
    assertTrue(calls.isEmpty());
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed>0"));
  }

  private void verticalHints(Rect b, boolean visible) {
    long start = SystemClock.uptimeMillis();
    touch(b, start, MotionEvent.ACTION_DOWN, 0);
    try {
      // Both distances pass their thresholds, but the diagonal locks vertically.
      touch(b, start, MotionEvent.ACTION_MOVE, .35f, -.35f);
      hint(b, 0, 1, visible);
      hint(b, -1, 0, false);
      touch(b, start, MotionEvent.ACTION_MOVE, .35f);
      hint(b, 0, 1, false);
      hint(b, 0, -1, visible);
      touch(b, start, MotionEvent.ACTION_MOVE, 0);
      hint(b, 0, -1, false);
    } finally {
      touch(b, start, MotionEvent.ACTION_UP, 0);
    }
  }

  @Test
  public void reversal() throws Exception {
    Rect b = stack(3);
    for (int end : new int[] { MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL }) {
      long start = SystemClock.uptimeMillis();
      touch(b, start, MotionEvent.ACTION_DOWN, 0);
      for (int i = 1; i <= 20; i++) {
        touch(b, start, MotionEvent.ACTION_MOVE, .04f * Math.min(i, 20 - i));
        SystemClock.sleep(filming ? 23 : 8);
      }
      touch(b, start, end, 0);
      SystemClock.sleep(520);
      expect("deck-top", 1);
    }
    assertTrue(calls.isEmpty());
  }

  void responseDuringTurn(boolean filtered) throws Exception {
    var gate = new CountDownLatch(1);
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(1);
      try {
        if (!gate.await(20, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Test");
    };
    Rect b;
    if (filtered) {
      mixedStack(3);
      open(true);
      tap("card-stack");
      tap("filter-pending");
      b = find("deck-top").getVisibleBounds();
    } else b = stack(3);
    drag("deck-top", .6f, 0);
    assertTrue(phone.wait(Until.hasObject(By.descContains("Распознаётся")), 5000));
    long start = SystemClock.uptimeMillis();
    touch(b, start, MotionEvent.ACTION_DOWN, 0);
    touch(b, start, MotionEvent.ACTION_MOVE, -.35f);
    gate.countDown();
    waitUntil(
      "stored response",
      () -> count("SELECT count(*) FROM targets WHERE ready=1") == (filtered ? 2 : 1),
      6000
    );
    SystemClock.sleep(720);
    touch(b, start, MotionEvent.ACTION_UP, -.35f);
    SystemClock.sleep(650);
    expect("deck-top", 3);
    assertEquals(1, calls.size());
  }

  @Test
  public void status() throws Exception {
    responseDuringTurn(false);
  }

  @Test
  public void filter() throws Exception {
    responseDuringTurn(true);
  }
}
