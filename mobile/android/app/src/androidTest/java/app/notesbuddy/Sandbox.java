package app.notesbuddy;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.inspector.WindowInspector;
import androidx.core.graphics.ColorUtils;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Fixture builder and UI driver. Compiled into androidTest only. */
class Sandbox {

  final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
  final Context context = instr.getTargetContext();
  final UiDevice phone = UiDevice.getInstance(instr);
  Store store;
  final JSONArray edits = new JSONArray(),
    names = new JSONArray();
  final ArrayList<String> images = new ArrayList<>();
  final List<Integer> calls = Collections.synchronizedList(new ArrayList<>());
  final boolean filming = "true".equals(InstrumentationRegistry.getArguments().getString("film"));

  void begin() throws Exception {
    assertEquals("app.notesbuddy.uitest", context.getPackageName());
    // A continuously animating status is not an idle-screen predicate.
    Configurator.getInstance().setWaitForIdleTimeout(250);
    store = new Store(context);
    // Keep existing UI fixtures deterministic on hosts with different locale lists.
    RecognitionService.testLocales = android.os.LocaleList.forLanguageTags("ru-RU");
    phone.wakeUp();
    phone.executeShellCommand("wm dismiss-keyguard");
    phone.setOrientationNatural();
    RecognitionService.testNetwork = () -> true;
    ArchiveModule.testApi = (f, opts) -> {
      int i = images.indexOf(f.getName()) + 1;
      calls.add(i);
      return QueueTest.answer("Notebook " + i);
    };
  }

  void end() throws Exception {
    RecognitionService.testLocales = null;
    RecognitionService.testNetwork = null;
    ArchiveModule.testApi = null;
    phone.setOrientationNatural();
    phone.unfreezeRotation();
    if (store != null) store.close();
  }

  void edit(String key, Object value) throws Exception {
    edits.put(
      new JSONObject()
        .put("key", key)
        .put("value", value == null ? JSONObject.NULL : value)
        .put("id", "edit-" + edits.length())
        .put("parents", new JSONArray())
    );
  }

  String image(String asset) throws Exception {
    String name = UUID.randomUUID() + ".jpg";
    try (
      var in = instr.getContext().getAssets().open(asset);
      var out = new FileOutputStream(store.file(name))
    ) {
      Store.copy(in, out, 32000000);
    }
    names.put(name);
    return name;
  }

  void archive(int count, int inBook, boolean statuses) throws Exception {
    archive(count, inBook, statuses, false);
  }

  void archive(int count, int inBook, boolean statuses, boolean numbered) throws Exception {
    archive(count, inBook, statuses, numbered, 0);
  }

  // Add a completed sheet after the blank pages used for gesture/queue tests.
  void mixedStack(int pending) throws Exception {
    archive(pending + 1, 0, false, true, pending + 1);
  }

  private void archive(int count, int inBook, boolean statuses, boolean numbered, int done)
    throws Exception {
    if (inBook > 0) {
      edit("b-notes.name", "Полевые заметки");
      edit("b-notes.color", "#345c53");
      edit("b-notes.cover", "");
      edit("b-notes.prompt", "Review dates");
    }
    for (int i = 1; i <= count; i++) {
      String p = "p-" + i,
        f = "f-" + i;
      String name = image("page" + ((i - 1) % 12) + ".jpg");
      images.add(name);
      edit(f + ".active", new JSONArray().put(p));
      edit(f + ".original", image("spread.jpg"));
      edit(f + ".created", 1600000000000L - i);
      edit(f + ".full", false);
      edit(p + ".frame", f);
      edit(p + ".image", name);
      edit(p + ".book", i > count - inBook ? "b-notes" : "");
      edit(p + ".trash", false);
      edit(p + ".manual", numbered ? Integer.toString(i) : null);
      boolean has = i == done || (statuses && (i == 1 || i == 2));
      edit(
        p + ".answer",
        has
          ? new JSONObject()
            .put("text", "## Test " + i)
            .put("model", "synthetic")
            .put("number", "")
            .put("cover", false)
            .put("partial", statuses && i == 2)
          : null
      );
    }
    store.save(new JSONObject().put("version", 1).put("edits", edits).toString(), names);
  }

  void expectNoFilters() {
    find("deck-top");
    assertFalse(phone.hasObject(By.res("filter-pending")));
    assertFalse(phone.hasObject(By.res("filter-done")));
  }

  void open(boolean allowNotifications) throws Exception {
    if (Build.VERSION.SDK_INT >= 33 && allowNotifications) instr
      .getUiAutomation()
      .grantRuntimePermission(context.getPackageName(), "android.permission.POST_NOTIFICATIONS");
    context.getSharedPreferences("system", 0).edit().putBoolean("asked", true).commit();
    context.startActivity(
      context
        .getPackageManager()
        .getLaunchIntentForPackage(context.getPackageName())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    );
    find("nav-scan");
    // Activity launch may expose the navigation nodes before its window
    // can receive touches. Wait for the first layout and window transition.
    phone.waitForIdle(1200);
    SystemClock.sleep(550);
  }

  void waitUntil(String label, BooleanSupplier condition, int timeout) {
    long end = SystemClock.uptimeMillis() + timeout;
    while (!condition.getAsBoolean()) {
      if (SystemClock.uptimeMillis() > end) fail(label);
      SystemClock.sleep(60);
    }
  }

  void pause(int d) {
    SystemClock.sleep(filming ? d : 170);
  }

  UiObject2 find(String id) {
    var node = phone.wait(Until.findObject(By.res(id)), 10000);
    if (node == null) phone.takeScreenshot(new File(context.getFilesDir(), "failure.png"));
    assertNotNull("view " + id, node);
    return node;
  }

  UiObject2 label(String name) {
    var n = phone.wait(Until.findObject(By.desc(name)), 10000);
    assertNotNull(name, n);
    return n;
  }

  void tap(String id) {
    find(id).click();
    pause(700);
  }

  void checkSystemBars(int headerY, boolean menu) {
    int paper = context.getColor(R.color.paper);
    int expected = menu ? ColorUtils.compositeColors(context.getColor(R.color.menu_scrim), paper) : paper;
    // Sample away from the clock, cutout and gesture handle, after any dialog fade.
    waitUntil(
      "system bars match the screen",
      () -> {
        Bitmap screen = instr.getUiAutomation().takeScreenshot();
        try {
          int w = screen.getWidth(), h = screen.getHeight();
          int surface = screen.getPixel(w / 50, headerY);
          // Compositor rounding may differ by a channel step from ColorUtils.
          return Math.abs(Color.luminance(surface) - Color.luminance(expected)) < 0.01 &&
            screen.getPixel(w / 3, h / 120) == surface &&
            screen.getPixel(w / 3, h - 1 - h / 120) == surface;
        } finally {
          screen.recycle();
        }
      },
      3000
    );
    if (Build.VERSION.SDK_INT >= 30) {
      int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
      AtomicBoolean darkIcons = new AtomicBoolean();
      instr.runOnMainSync(() -> {
        for (View root : WindowInspector.getGlobalWindowViews()) {
          if (!root.hasWindowFocus()) continue;
          int appearance = root.getWindowInsetsController().getSystemBarsAppearance();
          darkIcons.set((appearance & lightBars) == lightBars);
        }
      });
      assertTrue("dark status and navigation icons on paper", darkIcons.get());
    }
  }

  void scrollToSetting(String id) {
    int x = phone.getDisplayWidth() / 2,
      h = phone.getDisplayHeight();
    for (int i = 0; i < 5; i++) {
      UiObject2 v = phone.findObject(By.res(id));
      if (
        v != null && v.getVisibleBounds().height() > h * .035 && v.getVisibleBounds().centerY() < h * .94
      ) return;
      phone.swipe(x, (int) (h * .79), x, (int) (h * .28), 32);
      SystemClock.sleep(480);
    }
    find(id);
  }

  void click(String name) {
    label(name).click();
    pause(600);
  }

  void back() {
    phone.pressBack();
    pause(650);
  }

  void photo(String name) {
    if (filming) {
      SystemClock.sleep(450);
      assertTrue(phone.takeScreenshot(new File(context.getFilesDir(), name + ".png")));
    }
  }

  void drag(String id, float x, float y) {
    Rect b = find(id).getVisibleBounds();
    int sx = b.centerX() - (int) ((b.width() * x) / 2),
      sy = b.centerY() - (int) ((b.height() * y) / 2);
    swipe(sx, sy, b.centerX() * 2 - sx, b.centerY() * 2 - sy, filming ? 515 : 280);
    if (y != 0) SystemClock.sleep(500);
    else pause(500);
  }

  void swipe(int sx, int sy, int ex, int ey, int duration) {
    try {
      phone.executeShellCommand("input swipe " + sx + " " + sy + " " + ex + " " + ey + " " + duration);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  void flip(int direction) {
    drag("carousel", .61f * direction, 0);
    SystemClock.sleep(350);
  }

  void hold(String id) {
    var b = find(id).getVisibleCenter();
    swipe(b.x, b.y, b.x, b.y, 705);
    find("selection-grid");
    pause(650);
  }

  long count(String sql) {
    return new Requests(store).count(sql);
  }
}
