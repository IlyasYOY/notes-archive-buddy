package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class CarouselTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void shelf() throws Exception {
    String[] colors = { "#335d53", "#985844", "#776484", "#a67336" };
    String[] titles = { "BuJo", "Испанский", "Работа", "Идеи" };
    for (int i = 0; i < titles.length; i++) {
      String prefix = "b-" + i + ".";
      edit(prefix + "name", titles[i]);
      edit(prefix + "color", colors[i]);
      edit(prefix + "prompt", "");
      edit(prefix + "cover", "");
    }
    archive(3, 0, true, true);
    open(true);
    find("card-stack");
    flip(-1);
    find("card-b-0");
  }

  void organize(String k) {
    Point p = find("card-b-" + k).getVisibleCenter();
    swipe(p.x, p.y, p.x, p.y, 690);
    find("organizer");
    pause(500);
  }

  void touch(long down, int action, int x, int y) {
    var e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    instr.getUiAutomation().injectInputEvent(e, true);
    e.recycle();
  }

  // Hold a full stride before lifting. The far neighbour must already be
  // visible here, even if the gesture is subsequently cancelled.
  void checkEdge(Rect b, int direction, int color, boolean cancel) {
    int d = direction * Math.round(.42f * b.width());
    int x = b.centerX() - d,
      y = b.centerY();
    long down = SystemClock.uptimeMillis();
    touch(down, MotionEvent.ACTION_DOWN, x, y);
    try {
      for (int i = 1; i <= 8; i++) {
        touch(down, MotionEvent.ACTION_MOVE, x + (d * i) / 4, y);
        SystemClock.sleep(20);
      }
      SystemClock.sleep(160);
      Bitmap screen = instr.getUiAutomation().takeScreenshot();
      try {
        int inset = Math.round(.01f * b.width());
        int pixel = screen.getPixel(direction < 0 ? b.right - inset : b.left + inset, y);
        assertEquals(Color.red(color), Color.red(pixel), 12);
        assertEquals(Color.green(color), Color.green(pixel), 12);
        assertEquals(Color.blue(color), Color.blue(pixel), 12);
      } finally {
        screen.recycle();
      }
    } finally {
      touch(down, cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, x + 2 * d, y);
    }
    SystemClock.sleep(400);
  }

  @Test
  public void neighbours() throws Exception {
    shelf();
    Rect b = find("carousel").getVisibleBounds();
    checkEdge(b, -1, 0xff776484, true);
    find("card-b-0");
    checkEdge(b, -1, 0xff776484, false);
    find("card-b-1");
    int x = b.centerX(),
      y = b.centerY(),
      d = b.width() / 5;
    // Press the departing cover during the snap and release after focus moves.
    long down = SystemClock.uptimeMillis();
    touch(down, MotionEvent.ACTION_DOWN, x + d, y);
    SystemClock.sleep(22);
    touch(down, MotionEvent.ACTION_MOVE, x, y);
    SystemClock.sleep(22);
    touch(down, MotionEvent.ACTION_MOVE, x - d, y);
    SystemClock.sleep(22);
    touch(down, MotionEvent.ACTION_UP, x - d, y);
    down = SystemClock.uptimeMillis();
    int edge = b.left + b.width() / 10;
    touch(down, MotionEvent.ACTION_DOWN, edge, y);
    SystemClock.sleep(400);
    touch(down, MotionEvent.ACTION_UP, edge, y);
    SystemClock.sleep(200);
    find("card-b-2");
    checkEdge(b, 1, 0xff335d53, true);
    find("card-b-2");
    checkEdge(b, 1, 0xff335d53, false);
    find("card-b-1");
    swipe(x - d, y, x + d, y, 70);
    find("card-b-0");
    // By default UiAutomator includes views hidden from accessibility.
    phone.setCompressedLayoutHeirarchy(true);
    try {
      label("BuJo");
      assertFalse(phone.hasObject(By.desc("Испанский")));
    } finally {
      phone.setCompressedLayoutHeirarchy(false);
    }
    assertTrue(calls.isEmpty());
  }

  View openShelf() throws Exception {
    var monitor = instr.addMonitor(MainActivity.class.getName(), null, false);
    try {
      open(true);
      return monitor.getLastActivity().getWindow().getDecorView();
    } finally {
      instr.removeMonitor(monitor);
    }
  }

  View widget(View root, String id) {
    var result = new AtomicReference<View>();
    instr.runOnMainSync(() -> result.set(root.findViewWithTag(id)));
    assertNotNull(id, result.get());
    return result.get();
  }

  @Test
  public void interruptedOpen() throws Exception {
    archive(3, 0, true, true);
    // An undecodable fixture keeps the screen waiting until its fallback.
    try (var out = new java.io.FileOutputStream(store.file(images.get(0)))) {
      out.write(0);
    }
    View root = openShelf();
    Point p = find("card-stack").getVisibleCenter();
    phone.click(p.x, p.y);
    SystemClock.sleep(400);
    String[] controls = { "deck-top", "action-back", "filter-pending", "filter-done" };
    for (String id : controls) assertFalse(id, widget(root, id).isFocusable());
    phone.pressBack();
    SystemClock.sleep(120);
    phone.click(p.x, p.y);
    SystemClock.sleep(550);
    assertFalse("first visit revealed the second deck", phone.hasObject(By.res("deck-top")));
    find("deck-top");
    for (String id : controls) assertTrue(id, widget(root, id).isFocusable());
    back();
    find("card-stack");
  }

  @Test
  public void wideCollections() throws Exception {
    archive(3, 0, false, true);
    View root = openShelf();
    tap("card-stack");
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated", () -> store.read().contains("p-1.turns"), 5000);
    back();
    find("deck-top");
    back();
    find("card-stack");
    // Only the first page is landscape. Catch even one visible frame
    // with a portrait placeholder or the wrong sheet on top.
    var wrongShape = new AtomicBoolean();
    var sawDeck = new AtomicBoolean();
    ViewTreeObserver.OnPreDrawListener watch = () -> {
      ViewGroup deck = root.findViewWithTag("deck-top");
      if (deck == null) return true;
      for (View v = deck; v != null; v = v.getParent() instanceof View p ? p : null) {
        if (v.getAlpha() == 0) return true;
      }
      View front = deck.getChildAt(0);
      sawDeck.set(true);
      if (front == null || front.getWidth() <= front.getHeight()) wrongShape.set(true);
      return true;
    };
    instr.runOnMainSync(() -> root.getViewTreeObserver().addOnPreDrawListener(watch));
    try {
      View stack = widget(root, "card-stack");
      for (String id : new String[] { "card-stack", "card-recent" }) {
        sawDeck.set(false);
        View cover = widget(root, id);
        tap(id);
        assertTrue(find("deck-top").getContentDescription().startsWith("Лист 1,"));
        assertTrue("no visible frame for " + id, sawDeck.get());
        assertFalse(phone.hasObject(By.res("nav-scan")));
        assertFalse(cover.isFocusable());
        assertFalse(widget(root, "nav-scan").isFocusable());
        assertFalse(widget(root, "action-settings").isFocusable());
        assertFalse(widget(root, "wifi-badge").isFocusable());
        if (id.equals("card-stack")) back();
        else tap("action-back");
        find(id);
        assertSame(cover, widget(root, id));
        assertTrue(cover.isFocusable());
        flip(id.equals("card-stack") ? -1 : 1);
        assertFalse(cover.isFocusable());
      }
      find("card-stack");
      assertSame("swiping remounted the stack", stack, widget(root, "card-stack"));
      assertFalse("visible deck before the rotated scan was ready", wrongShape.get());
    } finally {
      instr.runOnMainSync(() -> root.getViewTreeObserver().removeOnPreDrawListener(watch));
    }
  }

  void reorder(String a, String b) {
    Point p = find("drag-b-" + a).getVisibleCenter(),
      q = find("drag-b-" + b).getVisibleCenter();
    swipe(p.x, p.y, q.x, q.y, filming ? 950 : 480);
    pause(650);
    assertTrue(find("drag-b-" + a).getVisibleCenter().x > find("drag-b-" + b).getVisibleCenter().x);
  }

  @Test
  public void empty() throws Exception {
    open(true);
    find("card-add-end");
    photo("empty");
    click("Создать тетрадь");
    var field = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000);
    assertNotNull(field);
    field.setText("Journal");
    click("Сохранить");
    label("Journal");
    photo("single");
    flip(1);
    tap("card-add-start");
    tap("action-back");
    find("card-add-start");
    flip(-1);
    click("Journal");
    find("action-edit");
    back();
    flip(-1);
    find("card-add-end");
    assertFalse(phone.hasObject(By.desc("Последние сканы")));
  }

  @Test
  public void edges() throws Exception {
    shelf();
    photo("first");
    drag("carousel", .08f, 0);
    SystemClock.sleep(300);
    find("card-b-0");
    flip(1);
    find("card-stack");
    flip(1);
    photo("create");
    tap("card-add-start");
    tap("action-back");
    find("card-add-start");
    flip(-1);
    find("card-stack");
    for (int i = 0; i < 4; i++) {
      flip(-1);
      find("card-b-" + i);
    }
    flip(-1);
    find("card-recent");
    photo("recent");
    flip(-1);
    tap("card-add-end");
    tap("action-back");
    find("card-add-end");
    flip(1);
    tap("card-recent");
    find("deck-top");
    back();
    find("card-recent");
  }

  @Test
  public void seedRestart() throws Exception {
    shelf();
    organize("0");
    photo("grid");
    tap("favorite-b-0");
    tap("favorite-b-1");
    photo("stars");
    reorder("0", "1");
    reorder("2", "3");
    photo("order");
    back();
    find("card-b-0");
    flip(1);
    find("card-b-1");
    photo("favorite");
    flip(-1);
    find("card-b-0");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    find("card-stack");
    flip(-1);
    find("card-b-1");
    photo("relaunch");
    for (int i : new int[] { 0, 3, 2 }) {
      flip(-1);
      find("card-b-" + i);
    }
    organize("2");
    assertTrue(find("favorite-b-0").isSelected());
    tap("favorite-b-0");
    // On a two-column display the last ordinary book is now below the fold.
    if (!phone.hasObject(By.res("favorite-b-0"))) {
      var bounds = find("organizer").getVisibleBounds();
      int x = bounds.centerX();
      swipe(x, bounds.bottom - 80, x, bounds.centerY(), 400);
      pause(420);
    }
    assertFalse(find("favorite-b-0").isSelected());
    back();
    find("card-b-2");
    flip(-1);
    find("card-b-0");
  }

  @Test
  public void renamedAndRestored() throws Exception {
    shelf();
    organize("0");
    tap("favorite-b-1");
    back();
    flip(1);
    tap("card-b-1");
    tap("action-edit");
    var field = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000);
    assertNotNull(field);
    field.setText("Viajes");
    click("Сохранить");
    back();
    label("Viajes");
    tap("card-b-1");
    tap("action-edit");
    tap("trash-book");
    tap("android:id/button1");
    find("card-b-0");
    tap("action-settings");
    tap("open-trash");
    tap("restore-b-1");
    back();
    back();
    label("Viajes");
    organize("1");
    assertTrue(find("favorite-b-1").isSelected());
    back();
    phone.setOrientationLeft();
    waitUntil("rotated", () -> phone.getDisplayWidth() > phone.getDisplayHeight(), 5000);
    SystemClock.sleep(700);
    label("Viajes");
    photo("landscape");
    flip(-1);
    find("card-b-0");
    phone.setOrientationNatural();
    waitUntil("portrait", () -> phone.getDisplayWidth() < phone.getDisplayHeight(), 5000);
    find("card-b-0");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void recent() throws Exception {
    archive(2, 1, false, true);
    open(true);
    flip(-1);
    flip(-1);
    photo("blue");
    tap("card-recent");
    expectNoFilters();
    photo("sheets");
    hold("deck-top");
    photo("select");
    tap("action-move");
    photo("move");
    assertFalse(phone.hasObject(By.desc("Последние сканы")));
    click("Полевые заметки");
    find("deck-top");
    back();
    find("card-recent");
    flip(1);
    find("card-b-notes");
    flip(1);
    find("card-add-start");
    photo("sorted");
    flip(-1);
    flip(-1);
    tap("card-recent");
    expectNoFilters();
    hold("deck-top");
    find("choice-p-1");
    find("choice-p-2");
    tap("selection-close");
    drag("deck-top", -.61f, 0);
    waitUntil("one left", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 5000);
    drag("deck-top", -.61f, 0);
    find("card-b-notes");
    flip(-1);
    find("card-add-end");
    tap("action-settings");
    tap("open-trash");
    tap("deck-top");
    tap("action-restore");
    back();
    find("open-trash");
    back();
    flip(1);
    find("card-recent");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void paperLayers() throws Exception {
    archive(3, 0, false, true);
    open(true);
    for (int i = 1; i <= 3; ++i) {
      find("card-stack");
      label("Стопка");
      photo("stack" + (4 - i));
      flip(-1);
      find("card-recent");
      label("Последние сканы");
      photo("recent" + (4 - i));
      flip(1);
      tap("card-stack");
      assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист " + i + ",")), 4000));
      drag("deck-top", -.66f, 0);
      waitForTrash(i);
      if (i < 3) back();
    }
    find("card-add-end");
    assertFalse(phone.hasObject(By.res("card-stack")));
    assertFalse(phone.hasObject(By.res("card-recent")));
    photo("empty");
    assertTrue(calls.isEmpty());
  }

  void waitForTrash(int expected) {
    waitUntil("trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == expected, 5000);
  }

  @Test
  public void paperReturn() throws Exception {
    archive(10, 0, false, true);
    open(true);
    photo("start");
    tap("card-stack");
    drag("deck-top", 0, .58f);
    assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист 2,")), 4000));
    back();
    find("card-stack");
    photo("second");
    flip(-1);
    find("card-recent");
    photo("first");
    flip(1);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    photo("opened");
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated", () -> store.read().contains("p-2.turns"), 5000);
    back();
    find("deck-top");
    back();
    find("card-stack");
    photo("wide");
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    photo("openedWide");
    assertTrue(calls.isEmpty());
  }
}
