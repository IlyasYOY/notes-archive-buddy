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

  private View findFace(View view, String id) {
    Object tag = view.getTag(com.facebook.react.R.id.view_tag_native_id);
    if (
      tag instanceof String name && name.startsWith("face:" + id + ":")
    ) return view;
    if (view instanceof ViewGroup group) for (
      int i = 0;
      i < group.getChildCount();
      i++
    ) {
      var match = findFace(group.getChildAt(i), id);
      if (match != null) return match;
    }
    return null;
  }

  /** Identical mixed synthetic fixture for the before/after UI screenshots. */
  @Test
  public void naturalAspectOverview() throws Exception {
    float[] expected = new float[8];
    for (int i = 1; i <= 8; i++) {
      String id = "p-" + i,
        frame = "f-" + i;
      String name = image("page" + (i - 1) + ".jpg");
      images.add(name);
      int turns = i % 4 == 2 || i % 4 == 3 ? 1 : 0;
      var bounds = new android.graphics.BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      android.graphics.BitmapFactory.decodeFile(
        store.file(name).getPath(),
        bounds
      );
      float ratio = (float) bounds.outWidth / bounds.outHeight;
      expected[i - 1] = turns == 1 ? 1 / ratio : ratio;
      edit(frame + ".active", new org.json.JSONArray().put(id));
      edit(frame + ".original", image("spread.jpg"));
      edit(frame + ".created", 1600000000000L - i);
      edit(frame + ".full", false);
      edit(id + ".frame", frame);
      edit(id + ".image", name);
      edit(id + ".book", "");
      edit(id + ".trash", false);
      edit(id + ".manual", Integer.toString(i));
      edit(id + ".turns", turns);
      edit(
        id + ".answer",
        i == 1 || i == 2
          ? new org.json.JSONObject()
            .put("text", "Synthetic notes")
            .put("model", "synthetic")
            .put("number", "")
            .put("cover", false)
            .put("partial", i == 2)
          : null
      );
    }
    for (int i = 0; i < edits.length(); i++) edits
      .getJSONObject(i)
      .put("legacy", true);
    store.save(
      new org.json.JSONObject()
        .put("version", 3)
        .put("edits", edits)
        .put("removed", new org.json.JSONArray())
        .toString(),
      names
    );
    launch();
    tap("card-stack");
    long revision = store.revision();
    overview();
    animated();
    find("choice-p-1");
    find("choice-p-2");
    SystemClock.sleep(600);
    for (int i = 1; i <= 2; i++) {
      final String id = "p-" + i;
      final float ratio = expected[i - 1];
      instr.runOnMainSync(() -> {
        View face = findFace(root, id);
        assertNotNull("decoded actual sheet " + id, face);
        assertTrue(face.getWidth() > 0 && face.getHeight() > 0);
        assertEquals(
          "natural aspect for " + id,
          ratio,
          (float) face.getWidth() / face.getHeight(),
          .035f
        );
        assertEquals("no opaque outer background", null, face.getBackground());
      });
    }
    photo("natural-overview");
    Rect before = find("choice-p-2").getVisibleBounds();
    hold("choice-p-2");
    assertTrue(find("choice-p-2").isChecked());
    assertEquals(before, find("choice-p-2").getVisibleBounds());
    photo("natural-selection");
    tap("selection-close");
    top(1);
    overview();
    tap("choice-p-2");
    top(2);
    unchanged(revision);
  }

  @Test
  public void extremeAspectTouchTargets() throws Exception {
    for (int i = 1; i <= 2; i++) {
      String id = "p-" + i,
        frame = "f-" + i;
      String name = java.util.UUID.randomUUID() + ".png";
      android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
        i == 1 ? 150 : 1200,
        i == 1 ? 1200 : 150,
        android.graphics.Bitmap.Config.ARGB_8888
      );
      var canvas = new android.graphics.Canvas(bitmap);
      canvas.drawColor(0xffe2eee3);
      var paint = new android.graphics.Paint();
      paint.setColor(0xff116349);
      for (int x = 5; x < bitmap.getWidth(); x += 18) canvas.drawRect(
        x,
        5,
        x + 5,
        bitmap.getHeight() - 5,
        paint
      );
      try (var out = new java.io.FileOutputStream(store.file(name))) {
        assertTrue(
          bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        );
      }
      bitmap.recycle();
      names.put(name);
      images.add(name);
      edit(frame + ".active", new org.json.JSONArray().put(id));
      edit(frame + ".original", image("spread.jpg"));
      edit(frame + ".created", 1600000000000L - i);
      edit(frame + ".full", false);
      edit(id + ".frame", frame);
      edit(id + ".image", name);
      edit(id + ".book", "");
      edit(id + ".trash", false);
      edit(id + ".manual", Integer.toString(i));
      edit(id + ".answer", null);
    }
    store.save(
      new org.json.JSONObject()
        .put("version", 1)
        .put("edits", edits)
        .toString(),
      names
    );
    launch();
    tap("card-stack");
    long revision = store.revision();
    overview();
    SystemClock.sleep(600);
    float density = context.getResources().getDisplayMetrics().density;
    Rect tall = find("choice-p-1").getVisibleBounds(),
      wide = find("choice-p-2").getVisibleBounds();
    assertTrue(tall.width() >= 48 * density && tall.height() >= 48 * density);
    assertTrue(wide.width() >= 48 * density && wide.height() >= 48 * density);
    instr.runOnMainSync(() -> {
      View a = findFace(root, "p-1"),
        b = findFace(root, "p-2");
      assertNotNull(a);
      assertNotNull(b);
      assertEquals(.125f, (float) a.getWidth() / a.getHeight(), .012f);
      assertEquals(8f, (float) b.getWidth() / b.getHeight(), .17f);
    });
    hold("choice-p-1");
    assertTrue(find("choice-p-1").isChecked());
    assertEquals(tall, find("choice-p-1").getVisibleBounds());
    tap("choice-p-2");
    assertTrue(find("choice-p-2").isChecked());
    tap("selection-close");
    top(1);
    unchanged(revision);
  }

  /** Open on a later square sheet, expand from cover-width to wide columns, and retain the sheet identity. */
  @Test
  public void mixedLowerRowResize() throws Exception {
    for (int i = 1; i <= 16; i++) {
      String id = "p-" + i,
        frame = "f-" + i;
      String file = image("page" + ((i - 1) % 12) + ".jpg");
      String name = file;
      if (i == 7) {
        var source = android.graphics.BitmapFactory.decodeFile(
          store.file(file).getPath()
        );
        int side = Math.min(source.getWidth(), source.getHeight());
        var square = android.graphics.Bitmap.createBitmap(
          source,
          0,
          0,
          side,
          side
        );
        name = java.util.UUID.randomUUID() + ".png";
        try (var out = new java.io.FileOutputStream(store.file(name))) {
          assertTrue(
            square.compress(
              android.graphics.Bitmap.CompressFormat.PNG,
              100,
              out
            )
          );
        }
        if (square != source) square.recycle();
        source.recycle();
        names.put(name);
      }
      images.add(name);
      edit(frame + ".active", new org.json.JSONArray().put(id));
      edit(frame + ".original", file);
      edit(frame + ".created", 1600000000000L - i);
      edit(frame + ".full", false);
      edit(id + ".frame", frame);
      edit(id + ".image", name);
      edit(id + ".book", "");
      edit(id + ".trash", false);
      edit(id + ".manual", Integer.toString(i));
      edit(id + ".turns", i % 2 == 0 ? 1 : 0);
      edit(
        id + ".answer",
        i == 7 || i == 8
          ? new org.json.JSONObject()
            .put("text", "Synthetic notes")
            .put("model", "synthetic")
            .put("number", "")
            .put("cover", false)
            .put("partial", i == 7)
          : null
      );
    }
    for (int i = 0; i < edits.length(); i++) edits
      .getJSONObject(i)
      .put("legacy", true);
    store.save(
      new org.json.JSONObject()
        .put("version", 3)
        .put("edits", edits)
        .put("removed", new org.json.JSONArray())
        .toString(),
      names
    );
    // The dedicated AVD run can provide actual wide dimensions. For the normal
    // narrow test run use landscape, then simulate the cover by reducing layout width.
    phone.setOrientationLeft();
    launch();
    tap("card-stack");
    View content = root.findViewById(android.R.id.content);
    int left = content.getPaddingLeft(),
      right = content.getPaddingRight(),
      top = content.getPaddingTop(),
      bottom = content.getPaddingBottom();
    float density = context.getResources().getDisplayMetrics().density;
    int narrowed = Math.max(0, content.getWidth() - Math.round(360 * density));
    assertTrue("test must have wide content", narrowed > 0);
    try {
      instr.runOnMainSync(() ->
        content.setPadding(left, top, right + narrowed, bottom)
      );
      SystemClock.sleep(850);
      long revision = store.revision();
      for (int i = 2; i <= 7; i++) {
        drag("deck-top", 0, .61f);
        top(i);
      }
      overview();
      animated();
      find("choice-p-7");
      SystemClock.sleep(450);
      instr.runOnMainSync(() -> {
        View square = findFace(root, "p-7");
        assertNotNull(square);
        assertEquals(1f, (float) square.getWidth() / square.getHeight(), .03f);
      });
      instr.runOnMainSync(() -> content.setPadding(left, top, right, bottom));
      SystemClock.sleep(850);
      find("choice-p-7");
      find("choice-p-8");
      instr.runOnMainSync(() -> {
        View square = findFace(root, "p-7"),
          rotated = findFace(root, "p-8");
        assertNotNull(square);
        assertNotNull(rotated);
        assertEquals(1f, (float) square.getWidth() / square.getHeight(), .03f);
        assertTrue((float) rotated.getWidth() / rotated.getHeight() > 1.20f);
      });
      tap("choice-p-7");
      top(7);
      animated();
      overview();
      hold("choice-p-7");
      assertTrue(find("choice-p-7").isChecked());
      find("issue-p-7");
      tap("selection-close");
      top(7);
      unchanged(revision);
    } finally {
      instr.runOnMainSync(() -> content.setPadding(left, top, right, bottom));
      phone.setOrientationNatural();
    }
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
