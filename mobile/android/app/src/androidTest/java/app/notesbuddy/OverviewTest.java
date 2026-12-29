package app.notesbuddy;

import static android.view.MotionEvent.*;
import static org.junit.Assert.*;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class OverviewTest extends Sandbox {

  private View root;
  private final AtomicInteger frames = new AtomicInteger();

  private void launch() throws Exception {
    var monitor = instr.addMonitor(MainActivity.class.getName(), null, false);
    try {
      open(false);
      root = monitor.getLastActivity().getWindow().getDecorView();
    } finally {
      instr.removeMonitor(monitor);
    }
    // During a flight the compositor draws the deck faces itself. Count
    // frames with the untransformed surface suppressed, including reversals.
    instr.runOnMainSync(() ->
      root
        .getViewTreeObserver()
        .addOnPreDrawListener(() -> {
          View sheet = root.findViewWithTag("deck-top");
          if (sheet != null && sheet.getAlpha() == 0) frames.incrementAndGet();
          return true;
        })
    );
  }

  private SheetTable table() {
    View view = root.findViewWithTag("deck-top");
    while (!(view instanceof SheetTable)) view = (View) view.getParent();
    return (SheetTable) view;
  }

  private void animated() {
    instr.runOnMainSync(() -> {
      if (table().motionEnabled()) assertTrue("missing spread", frames.get() > 1);
    });
    frames.set(0);
  }

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  private void touch(long start, int action, Rect b, float span, float drift) {
    touch(start, action, b, span, drift, 0);
  }

  private void touch(long start, int action, Rect b, float span, float drift, int flags) {
    int n = action == ACTION_DOWN || action == ACTION_UP ? 1 : 2;
    var props = new PointerProperties[n];
    var coords = new PointerCoords[n];
    for (int i = 0; i < n; i++) {
      props[i] = new PointerProperties();
      props[i].id = i;
      props[i].toolType = TOOL_TYPE_FINGER;
      coords[i] = new PointerCoords();
      coords[i].x = b.centerX() + b.width() * (drift + (i == 0 ? -span : span) * .5f);
      coords[i].y = b.centerY() + b.height() * (drift + (i == 0 ? -.22f : .22f) * span);
      coords[i].pressure = 1;
      coords[i].size = .1f;
    }
    var e = MotionEvent.obtain(
      start,
      SystemClock.uptimeMillis(),
      action,
      n,
      props,
      coords,
      0,
      0,
      1,
      1,
      0,
      0,
      InputDevice.SOURCE_TOUCHSCREEN,
      flags
    );
    assertTrue(instr.getUiAutomation().injectInputEvent(e, true));
    e.recycle();
  }

  private void pinch(float end, float pan, boolean cancel, boolean reverse) {
    Rect b = find("deck-top").getVisibleBounds();
    long start = SystemClock.uptimeMillis();
    float span = .68f;
    touch(start, ACTION_DOWN, b, span, 0);
    touch(start, ACTION_POINTER_DOWN | (1 << ACTION_POINTER_INDEX_SHIFT), b, span, 0);
    int steps = filming ? 50 : 19;
    for (int i = 1; i <= steps; i++) {
      float t = i / (float) steps;
      if (reverse) t = 1 - Math.abs(2 * t - 1);
      span = .68f + (end - .68f) * t;
      touch(start, ACTION_MOVE, b, span, pan * t);
      SystemClock.sleep(filming ? 16 : 10);
    }
    if (cancel) touch(start, ACTION_CANCEL, b, span, pan);
    else {
      touch(start, ACTION_POINTER_UP | (1 << ACTION_POINTER_INDEX_SHIFT), b, span, pan);
      touch(start, ACTION_UP, b, span, pan);
    }
    SystemClock.sleep(590);
  }

  private void secondFingerAfterSwipe(boolean horizontal) {
    Rect b = find("deck-top").getVisibleBounds();
    long start = SystemClock.uptimeMillis();
    touch(start, ACTION_DOWN, b, .68f, 0);
    var move = MotionEvent.obtain(
      start,
      SystemClock.uptimeMillis(),
      ACTION_MOVE,
      b.centerX() + b.width() * (horizontal ? .08f : -.34f),
      b.centerY() + b.height() * (horizontal ? -.15f : .2f),
      0
    );
    move.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    assertTrue(instr.getUiAutomation().injectInputEvent(move, true));
    move.recycle();
    touch(start, ACTION_POINTER_DOWN | (1 << ACTION_POINTER_INDEX_SHIFT), b, .68f, 0);
    touch(start, ACTION_MOVE, b, .25f, 0);
    touch(start, ACTION_POINTER_UP | (1 << ACTION_POINTER_INDEX_SHIFT), b, .25f, 0);
    touch(start, ACTION_UP, b, .25f, 0);
    SystemClock.sleep(580);
    top(1);
  }

  private void overview() {
    pinch(.23f, 0, false, false);
    find("overview-grid");
    assertFalse(phone.hasObject(By.res("selection-all")));
    assertFalse(phone.hasObject(By.res("action-send")));
    assertFalse(phone.hasObject(By.res("viewer-image")));
  }

  private void top(int id) {
    assertTrue(
      "top " + id,
      phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист " + id + ",")), 4000)
    );
    assertFalse(phone.hasObject(By.res("overview-grid")));
    assertFalse(phone.hasObject(By.res("selection-grid")));
    assertFalse(phone.hasObject(By.res("viewer-image")));
  }

  private String scroll() {
    drag("overview-grid", 0, -.56f);
    SystemClock.sleep(650);
    Rect grid = find("overview-grid").getVisibleBounds();
    for (var node : phone.findObjects(By.res(Pattern.compile("choice-p-[0-9]+")))) {
      var b = node.getVisibleBounds();
      if (
        b.top > grid.top && b.bottom < grid.bottom && b.centerX() > grid.centerX()
      ) return node.getResourceName();
    }
    throw new AssertionError("no complete row after scrolling");
  }

  private void unchanged(long revision) {
    assertEquals(revision, store.revision());
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed>0"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void stack() throws Exception {
    archive(20, 0, false, true);
    launch();
    tap("card-stack");
    long revision = store.revision();
    drag("deck-top", 0, .61f);
    top(2);
    overview();
    animated();
    photo("overview");
    String target = scroll();
    int id = Integer.parseInt(target.substring("choice-p-".length()));
    assertTrue(id > 4);
    tap(target);
    top(id);
    animated();
    photo("focused");
    hold("deck-top");
    animated();
    assertTrue(find(target).isChecked());
    photo("selected");
    tap("selection-close");
    top(id);
    unchanged(revision);
  }

  @Test
  public void notebook() throws Exception {
    archive(100, 100, false, true);
    launch();
    click("Полевые заметки");
    long revision = store.revision();
    overview();
    String target = scroll();
    assertFalse(find(target).isCheckable());
    Rect before = find(target).getVisibleBounds();
    photo("before-hold");
    animated();
    hold(target);
    assertEquals("second spread", 0, frames.get());
    assertEquals(before, find(target).getVisibleBounds());
    assertTrue(find(target).isChecked());
    assertFalse(phone.hasObject(By.res("overview-grid")));
    photo("after-hold");
    tap(target);
    assertFalse(find(target).isChecked());
    back();
    top(1);
    unchanged(revision);
  }

  @Test
  public void cancellations() throws Exception {
    archive(20, 0, false, true);
    launch();
    tap("card-stack");
    long revision = store.revision();
    secondFingerAfterSwipe(true);
    secondFingerAfterSwipe(false);
    pinch(.68f, 0, false, false);
    top(1);
    pinch(.94f, 0, false, false);
    top(1);
    pinch(.68f, .13f, false, false);
    top(1);
    pinch(.61f, 0, false, false);
    top(1);
    if (android.os.Build.VERSION.SDK_INT >= 33) {
      Rect b = find("deck-top").getVisibleBounds();
      long start = SystemClock.uptimeMillis();
      touch(start, ACTION_DOWN, b, .68f, 0);
      touch(start, ACTION_POINTER_DOWN | (1 << ACTION_POINTER_INDEX_SHIFT), b, .68f, 0);
      touch(start, ACTION_MOVE, b, .23f, 0);
      SystemClock.sleep(340);
      touch(start, ACTION_POINTER_UP | (1 << ACTION_POINTER_INDEX_SHIFT), b, .23f, 0, FLAG_CANCELED);
      touch(start, ACTION_UP, b, .23f, 0);
      SystemClock.sleep(550);
      top(1);
    }
    pinch(.23f, 0, true, false);
    top(1);
    pinch(.23f, 0, false, true);
    top(1);
    overview();
    back();
    top(1);
    unchanged(revision);
  }

  @Test
  public void filter() throws Exception {
    archive(20, 0, true, true);
    launch();
    tap("card-stack");
    tap("filter-pending");
    long revision = store.revision();
    overview();
    assertFalse(phone.hasObject(By.res("choice-p-1")));
    tap("choice-p-3");
    top(3);
    assertTrue(find("filter-pending").isSelected());
    tap("filter-done");
    top(1);
    overview();
    back();
    top(1);
    tap("filter-pending");
    top(3);
    unchanged(revision);
  }

  @Test
  public void accessibility() throws Exception {
    archive(20, 0, false, true);
    launch();
    tap("card-stack");
    long revision = store.revision();
    top(1);
    // Exercise the same prop as reduceMotionChanged without changing device settings.
    instr.runOnMainSync(() -> {
      new SheetTable.Manager().reduced(table(), true);
      View sheet = root.findViewWithTag("deck-top");
      var actions = sheet.createAccessibilityNodeInfo().getActionList();
      var overview = actions
        .stream()
        .filter(a -> "Обзор листов".contentEquals(String.valueOf(a.getLabel())))
        .findFirst()
        .orElseThrow();
      assertTrue(sheet.performAccessibilityAction(overview.getId(), null));
    });
    find("overview-grid");
    SystemClock.sleep(350);
    tap("choice-p-2");
    top(2);
    overview();
    back();
    top(2);
    hold("deck-top");
    assertTrue(find("choice-p-2").isChecked());
    back();
    top(2);
    assertEquals("reduced motion", 0, frames.get());
    unchanged(revision);
  }

  @Test
  public void resize() throws Exception {
    archive(20, 0, false, true);
    launch();
    tap("card-stack");
    long revision = store.revision();
    Rect b = find("deck-top").getVisibleBounds();
    // Change the activity's available width mid-pinch, then restore it with
    // the grid scrolled. This never writes display or animation settings.
    View content = root.findViewById(android.R.id.content);
    int right = content.getPaddingRight();
    long start = SystemClock.uptimeMillis();
    touch(start, ACTION_DOWN, b, .68f, 0);
    touch(start, ACTION_POINTER_DOWN | (1 << ACTION_POINTER_INDEX_SHIFT), b, .68f, 0);
    touch(start, ACTION_MOVE, b, .50f, 0);
    SystemClock.sleep(400);
    instr.runOnMainSync(() ->
      content.setPadding(
        content.getPaddingLeft(),
        content.getPaddingTop(),
        right + b.width() / 4,
        content.getPaddingBottom()
      )
    );
    SystemClock.sleep(480);
    touch(start, ACTION_POINTER_UP | (1 << ACTION_POINTER_INDEX_SHIFT), b, .20f, 0);
    touch(start, ACTION_UP, b, .20f, 0);
    SystemClock.sleep(400);
    top(1);
    assertTrue(find("deck-top").getVisibleBounds().width() < b.width());
    overview();
    String target = scroll();
    instr.runOnMainSync(() ->
      content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), right, content.getPaddingBottom())
    );
    SystemClock.sleep(700);
    tap(target);
    top(Integer.parseInt(target.substring("choice-p-".length())));
    unchanged(revision);
  }

  @Test
  public void singleton() throws Exception {
    archive(1, 0, false, true);
    launch();
    tap("card-stack");
    long revision = store.revision();
    overview();
    phone.setOrientationLeft();
    SystemClock.sleep(850);
    tap("choice-p-1");
    top(1);
    unchanged(revision);
  }
}
