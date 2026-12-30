package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.view.*;
import android.view.inspector.WindowInspector;
import androidx.camera.view.PreviewView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

/** Runs only via make test-sync-android against the ephemeral host fixture. */
@RunWith(AndroidJUnit4.class)
public class WifiTest extends Sandbox {

  final String mode = InstrumentationRegistry.getArguments().getString("qr", "fixture");
  final boolean physical = mode.equals("device");

  @Before
  public void setup() throws Exception {
    if (!physical) {
      begin();
      return;
    }
    // A real phone must already be unlocked. Never dismiss its keyguard,
    // change orientation, capture the screen or use the preview package.
    assertEquals("app.notesbuddy.uitest", context.getPackageName());
    assertFalse(context.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked());
    androidx.test.uiautomator.Configurator.getInstance().setWaitForIdleTimeout(250);
    store = new Store(context);
    assertTrue(store.read().isEmpty());
  }

  @Override
  void open(boolean allowNotifications) throws Exception {
    super.open(allowNotifications);
    if (physical) {
      // Keep only the foreground test activity awake. Do not change the phone's timeout.
      instr.runOnMainSync(() -> {
        for (View root : WindowInspector.getGlobalWindowViews()) root.setKeepScreenOn(true);
      });
    }
  }

  @Override
  androidx.test.uiautomator.UiObject2 find(String id) {
    var node = phone.wait(androidx.test.uiautomator.Until.findObject(By.res(id)), 10000);
    if (node == null && context.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) {
      fail("LOCKED");
    }
    assertNotNull("view " + id, node);
    return node;
  }

  private PairCamera camera(View parent) {
    if (parent instanceof PairCamera camera) return camera;
    if (parent instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) {
        var found = camera(group.getChildAt(i));
        if (found != null) return found;
      }
    }
    return null;
  }

  private boolean streaming(String fixture) {
    AtomicBoolean ready = new AtomicBoolean();
    instr.runOnMainSync(() -> {
      for (View root : WindowInspector.getGlobalWindowViews()) {
        var preview = camera(root);
        if (preview == null || !preview.isShown() || preview.getWidth() < 100) continue;
        if (preview.surface.getPreviewStreamState().getValue() == PreviewView.StreamState.STREAMING) {
          ready.set(true);
          if (fixture != null) preview.accept(fixture);
        }
      }
    });
    return ready.get();
  }

  private void checkSystemBars(String headerButton) {
    if (!physical) checkSystemBars(find(headerButton).getVisibleCenter().y, false);
  }

  // Both English titles start with S. Compare the rendered glyph, not the text container.
  private Rect initialS(String title) {
    Rect bounds = phone.findObject(By.text(title)).getVisibleBounds();
    Bitmap screen = instr.getUiAutomation().takeScreenshot();
    try {
      Rect letter = new Rect();
      for (int x = bounds.left; x < bounds.right; x++) {
        boolean ink = false;
        for (int y = bounds.top; y < bounds.bottom; y++) {
          if (Color.red(screen.getPixel(x, y)) >= 128) continue;
          letter.union(x, y, x + 1, y + 1);
          ink = true;
        }
        if (!ink && !letter.isEmpty()) break;
      }
      assertFalse(letter.isEmpty());
      return letter;
    } finally {
      screen.recycle();
    }
  }

  @After
  public void teardown() throws Exception {
    if (!physical) end();
    else if (store != null) store.close();
  }

  private String decode(String name) throws Exception {
    File invitation = new File(context.getFilesDir(), name);
    Bitmap pixels = BitmapFactory.decodeFile(invitation.getPath());
    assertNotNull(pixels);
    assertTrue(invitation.delete());
    int width = pixels.getWidth();
    int[] rgb = new int[width * width];
    pixels.getPixels(rgb, 0, width, 0, 0, width, width);
    return PairCamera.decode(new QRCodeReader(), new RGBLuminanceSource(width, width, rgb));
  }

  @Test
  public void exchange() throws Exception {
    assertThrows(Exception.class, () -> WifiLink.address("127.0.0.1", 9999));
    assertThrows(Exception.class, () -> WifiLink.address("example.com", 9999));
    assertThrows(Exception.class, () -> new WifiLink.Invitation("https://example.com"));
    String qr = decode("invite.png");
    archive(2, 2, true, true);
    // An automatic number belongs to the OCR answer, not a manual override.
    for (int i = 0; i < edits.length(); i++) {
      var entry = edits.getJSONObject(i);
      if ("p-1.manual".equals(entry.getString("key"))) entry.put("value", JSONObject.NULL);
      if ("p-1.answer".equals(entry.getString("key"))) entry.getJSONObject("value").put("number", "38");
    }
    edit("settings.prompt", "PHONE_ONLY");
    store.save(new JSONObject().put("version", 1).put("edits", edits).toString(), names);
    if (physical) instr
      .getUiAutomation()
      .grantRuntimePermission(context.getPackageName(), "android.permission.CAMERA");
    open(false);
    tap("action-settings");
    assertFalse(phone.hasObject(By.res("wifi-settings")));
    Rect settingsTitle = null;
    if (!physical) {
      String before = store.read();
      scrollToSetting("choose-language");
      tap("choose-language");
      tap("language-en");
      waitUntil("English interface", () -> phone.hasObject(By.desc("Language, English")), 5000);
      checkSystemBars("action-back");
      settingsTitle = initialS("Settings");
      assertEquals(before, store.read());
    }
    back();
    if (!physical) {
      tap("wifi-badge");
      var deny = By.res(
        java.util.regex.Pattern.compile(".*permissioncontroller:id/permission_deny.*_button")
      );
      var settings = By.res("wifi-app-settings");
      waitUntil("camera permission", () -> phone.hasObject(deny) || phone.hasObject(settings), 10000);
      if (phone.hasObject(deny)) {
        phone.waitForIdle(1500);
        phone.findObject(deny).click();
      }
      waitUntil("permission fallback", () -> phone.hasObject(settings), 6000);
      assertFalse(streaming(null));
      checkSystemBars("action-back");
      assertEquals(settingsTitle, initialS("Sync"));
      back();
      checkSystemBars("wifi-badge");
      instr.getUiAutomation().grantRuntimePermission(context.getPackageName(), "android.permission.CAMERA");
    }
    tap("wifi-badge");
    if (!mode.equals("imagefile")) {
      waitUntil("inline camera streaming", () -> streaming(null), 10000);
      checkSystemBars("action-back");
      back();
      waitUntil("camera released", () -> !streaming(null), 5000);
      tap("wifi-badge");
      waitUntil("second preview", () -> streaming(qr), 10000);
    }
    var prefs = context.getSharedPreferences("nab-wifi", 0);
    waitUntil("paired", () -> prefs.contains("pin"), 20000);
    try {
      waitUntil("first receipt", () -> prefs.getLong("last", 0) > 0, 18000);
    } catch (AssertionError timeout) {
      // Fail with the underlying TLS exception, without persisting connection details.
      WifiLink link = new WifiLink(context);
      link.resume();
      var invite = new WifiLink.Invitation(qr);
      try (
        var raw = link.connect(link.start(), invite.address);
        var tls = WifiIdentity.tls(raw, invite.pin, new WifiIdentity(false))
      ) {
        assertTrue(tls.isConnected());
      } finally {
        link.pause();
      }
      throw timeout;
    }
    assertTrue(store.manualTrash());
    assertEquals(6, Expiry.files(new JSONObject(store.read())).size());
    assertTrue(store.read().contains("PHONE_ONLY"));
    assertFalse(store.read().contains("MAC_ONLY"));
    assertTrue(store.read().contains("Mac fixture"));
    assertFalse(Expiry.purge(store, System.currentTimeMillis() + 60L * 86400000, false));
    long rev = store.revision();
    long last = prefs.getLong("last", 0);
    waitUntil("archive up to date", () -> phone.hasObject(By.res("wifi-phase-ok")), 8000);
    checkSystemBars("action-back");
    tap("wifi-refresh");
    waitUntil("second receipt", () -> prefs.getLong("last", 0) > last, 20000);
    assertEquals(rev, store.revision());
    assertTrue(calls.isEmpty());
    back();
    find("wifi-badge");
    checkSystemBars("wifi-badge");
    phone.pressHome();
    android.os.SystemClock.sleep(900);
    long receipt = prefs.getLong("last", 0);
    new Requests(store).transaction(() -> {
      JSONObject data = new JSONObject(store.read());
      JSONArray edits = data.getJSONArray("edits");
      String parent = "";
      for (int i = 0; i < edits.length(); i++) {
        JSONObject e = edits.getJSONObject(i);
        if (e.getString("key").equals("p-1.manual")) parent = e.getString("id");
      }
      assertFalse(parent.isEmpty());
      edits.put(
        new JSONObject()
          .put("key", "p-1.manual")
          .put("id", "phone-number")
          .put("value", "12")
          .put("stamp", 1600000001000L)
          .put("parents", new JSONArray().put(parent))
      );
      edits.put(
        new JSONObject()
          .put("key", "p-1.turns")
          .put("id", "phone-angle")
          .put("value", 1)
          .put("stamp", 1600000001001L)
          .put("parents", new JSONArray())
      );
      store.write(data.toString());
      return null;
    });
    assertTrue(new File(context.getFilesDir(), "offline").createNewFile());
    waitUntil("Mac edited", () -> new File(context.getFilesDir(), "changed").exists(), 12000);
    android.os.SystemClock.sleep(6900);
    assertEquals(receipt, prefs.getLong("last", 0));
    assertFalse(store.read().contains("OFFLINE_MAC"));
    open(false);
    waitUntil("automatic resume", () -> store.read().contains("OFFLINE_MAC"), 18000);
    assertTrue(store.read().contains("phone-angle"));
    String number = "";
    JSONArray merged = new JSONObject(store.read()).getJSONArray("edits");
    for (int i = 0; i < merged.length(); i++) {
      JSONObject e = merged.getJSONObject(i);
      if (e.getString("key").equals("p-1.manual")) number = e.getString("value");
    }
    assertEquals("14", number);
    // Mac bins the merged notebook, Android restores it through the UI.
    assertTrue(new File(context.getFilesDir(), "check-trash").createNewFile());
    waitUntil("shared trash", () -> count("SELECT count(*) FROM trashed_books") == 1, 18000);
    assertEquals(2, count("SELECT count(*) FROM targets WHERE trashed > 0"));
    assertFalse(Expiry.purge(store, System.currentTimeMillis() + 60L * 86400000, false));
    tap("action-settings");
    tap("open-trash");
    var restore = By.res(java.util.regex.Pattern.compile("restore-b-.*"));
    assertTrue(phone.wait(androidx.test.uiautomator.Until.hasObject(restore), 5000));
    phone.findObject(restore).click();
    waitUntil("Mac restored", () -> new File(context.getFilesDir(), "restored").exists(), 18000);
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed > 0"));
    back();
    back();
    assertTrue(calls.isEmpty());
    tap("wifi-badge");
    tap("wifi-unlink");
    var yes = phone.wait(androidx.test.uiautomator.Until.findObject(By.res("android:id/button1")), 5000);
    assertNotNull(yes);
    yes.click();
    if (!physical) {
      waitUntil("offline unlink pending", () -> prefs.getBoolean("unlinking", false), 7000);
      find("wifi-forget");
      assertFalse(streaming(null));
      assertTrue(new File(context.getFilesDir(), "revoked").createNewFile());
    }
    waitUntil("pair removed", () -> !prefs.contains("pin"), 18000);
    assertFalse(prefs.contains("unlinking"));
    find("wifi-badge");
    assertFalse(streaming(null));
    // The imagefile AVD still shows the expired first QR. Feed the second,
    // newly decoded invitation directly to the same native handler.
    var dir = context.getFilesDir();
    assertTrue(new File(dir, "first-unlink").createNewFile());
    waitUntil("second QR", () -> new File(dir, "next-ready").exists(), 10000);
    String next = decode("next.png");
    assertNotEquals(qr, next);
    var module = ((Buddy) context.getApplicationContext()).getReactNativeHost()
      .getReactInstanceManager()
      .getCurrentReactContext()
      .getNativeModule(WifiModule.class);
    if (mode.equals("imagefile")) {
      instr.runOnMainSync(() -> module.submit(next));
    } else {
      tap("wifi-badge");
      waitUntil("reconnect preview", () -> streaming(next), 10000);
    }
    waitUntil("second pair", () -> prefs.getLong("last", 0) > 0, 20000);
    assertTrue(new File(dir, "mac-unlink").createNewFile());
    waitUntil("Mac unlink received", () -> !prefs.contains("pin"), 18000);
    assertFalse(prefs.contains("unlinking"));
    assertFalse(streaming(null));
    assertTrue(store.manualTrash());
    assertTrue(calls.isEmpty());
    assertEquals(6, Expiry.files(new JSONObject(store.read())).size());
  }
}
