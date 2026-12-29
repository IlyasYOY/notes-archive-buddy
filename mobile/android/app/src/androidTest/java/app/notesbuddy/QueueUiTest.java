package app.notesbuddy;

import static org.junit.Assert.*;

import android.app.NotificationManager;
import android.os.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class QueueUiTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void startAll() {
    tap("card-stack");
    hold("deck-top");
    tap("selection-all");
    tap("action-send");
  }

  @Test
  public void gesturesWhileSending() throws Exception {
    archive(20, 0, false);
    var online = new AtomicBoolean(true);
    var allowResponse = new CountDownLatch(1);
    var first = new CountDownLatch(1);
    RecognitionService.testNetwork = online::get;
    ArchiveModule.testApi = (file, options) -> {
      int n = images.indexOf(file.getName()) + 1;
      calls.add(n);
      if (n == 1) {
        first.countDown();
        try {
          if (!allowResponse.await(70, TimeUnit.SECONDS)) throw new AssertionError("UI actions timed out");
        } catch (InterruptedException e) {
          return null;
        }
      }
      if (n == 8) {
        online.set(false);
        throw new IllegalStateException("no response");
      }
      SystemClock.sleep(filming ? 270 : 90);
      return QueueTest.answer("Test " + n);
    };
    open(true);
    try {
      startAll();
      assertTrue(first.await(6, TimeUnit.SECONDS));
      assertTrue(find("choice-p-1").isChecked());
      photo("processing");
      phone.openNotification();
      SystemClock.sleep(900);
      assertTrue(phone.wait(Until.hasObject(By.textContains("Распознавание")), 4000));
      if (filming) {
        var title = phone.findObject(By.textContains("Распознавание"));
        if (title != null) {
          var box = title.getVisibleBounds();
          phone.click((int) (phone.getDisplayWidth() * .92), box.centerY());
          SystemClock.sleep(450);
        }
      }
      photo("notification");
      phone.executeShellCommand("cmd statusbar collapse");
      SystemClock.sleep(850);
      tap("selection-close");
      drag("deck-top", 0, .60f);
      tap("deck-top");
      photo("waiting");
      back();
      back();
      tap("action-settings");
      find("queue-progress");
      photo("in-settings");
      allowResponse.countDown();
      waitUntil("no error at 8", () -> count("SELECT count(*) FROM queue WHERE state='error'") == 1, 12000);
      assertEquals(8, calls.size());
      waitUntil("seven ready", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 7, 12000);
      assertEquals(12, count("SELECT count(*) FROM queue WHERE state='waiting'"));
      pause(850);
      online.set(true);
      back();
      tap("card-stack");
      hold("deck-top");
      if (filming) {
        int x = phone.getDisplayWidth() / 2,
          y = phone.getDisplayHeight();
        swipe(x, (y * 7) / 10, x, (y * 3) / 10, 420);
        photo("error-8");
        swipe(x, (y * 3) / 10, x, (y * 8) / 10, 380);
      }
      waitUntil(
        "network worker did not resume",
        () -> count("SELECT count(*) FROM targets WHERE ready=1") == 19,
        60000
      );
      assertEquals(20, calls.size());
      for (int n = 1; n <= 20; n++) assertEquals(n, (int) calls.get(n - 1));
      assertTrue(find("choice-p-2").isChecked());
      assertEquals(1, count("SELECT count(*) FROM queue WHERE page='p-8' AND state='error'"));
      assertEquals(0, count("SELECT count(*) FROM answers"));
      photo("finished");
      Bundle log = new Bundle();
      log.putString("stream", "Requests by sheet " + calls + ". Complete 19. Error 8.\n");
      instr.sendStatus(0, log);
    } finally {
      allowResponse.countDown();
    }
  }

  private void stopped(String text) throws Exception {
    waitUntil("stop current lost", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1, 8000);
    assertEquals(1, calls.size());
    assertEquals(0, count("SELECT count(*) FROM queue"));
    assertEquals(1, count("SELECT total FROM progress"));
    assertEquals(1, count("SELECT done FROM progress"));
    var saved = new JSONObject(store.read()).getJSONArray("edits");
    for (int i = 0; i < saved.length(); i++) {
      var e = saved.getJSONObject(i);
      if (!e.getString("key").equals("p-1.answer") || e.isNull("value")) continue;
      var answer = e.getJSONObject("value");
      assertEquals("## " + text, answer.getString("text"));
      assertEquals("", answer.getString("number"));
      return;
    }
    fail("missing in-flight response");
  }

  @Test
  public void stopInSettingsWithoutNotifications() throws Exception {
    archive(4, 0, false);
    open(false);
    CountDownLatch hold = new CountDownLatch(1);
    ArchiveModule.testApi = (f, options) -> {
      calls.add(1);
      try {
        hold.await(15, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Stop");
    };
    try {
      startAll();
      waitUntil("not started", () -> calls.size() == 1, 4000);
      tap("selection-close");
      back();
      tap("action-settings");
      tap("action-stop");
      waitUntil("stop pending", () -> new Requests(store).pending() == 1, 4000);
      hold.countDown();
      stopped("Stop");
    } finally {
      hold.countDown();
    }
  }

  @Test
  public void stopFromNotice() throws Exception {
    archive(3, 0, false);
    open(true);
    CountDownLatch hold = new CountDownLatch(1);
    ArchiveModule.testApi = (f, options) -> {
      calls.add(1);
      try {
        hold.await(15, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Notification");
    };
    try {
      startAll();
      waitUntil("not started", () -> calls.size() == 1, 5000);
      var notifications = context.getSystemService(NotificationManager.class).getActiveNotifications();
      assertEquals(1, notifications.length);
      notifications[0].getNotification().actions[0].actionIntent.send();
      waitUntil("stop pending", () -> new Requests(store).pending() == 1, 5000);
      hold.countDown();
      stopped("Notification");
    } finally {
      hold.countDown();
    }
  }

  @Test
  public void changedDuringRequest() throws Exception {
    archive(2, 0, false);
    var hold = new CountDownLatch(1);
    ArchiveModule.testApi = (f, options) -> {
      calls.add(1);
      try {
        if (!hold.await(30, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return QueueTest.answer("Earlier revision");
    };
    open(true);
    try {
      tap("card-stack");
      drag("deck-top", .64f, 0);
      waitUntil("one swipe", () -> calls.size() == 1, 5000);
      drag("deck-top", .64f, 0);
      tap("deck-top");
      tap("action-rotate");
      waitUntil("same scan rotated", () -> store.read().contains("p-1.turns"), 5000);
      assertEquals(
        1,
        new Requests(store).count("SELECT count(*) FROM targets WHERE page='p-1' AND image=?", images.get(0))
      );
      hold.countDown();
      waitUntil("same response", () -> store.read().contains("Earlier revision"), 8000);
      assertEquals(1, calls.size());
      assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=1"));
      assertEquals(0, count("SELECT count(*) FROM answers"));
      tap("mode-text");
      assertTrue(phone.wait(Until.hasObject(By.textContains("Earlier revision")), 4000));
      photo("retained");
    } finally {
      hold.countDown();
    }
  }

  private static final String SAVED_OPTIONS =
    "{\"model\":\"synthetic\",\"instructions\":\"Captured before upgrade\",\"service_tier\":\"default\"}";

  // These two tests run in different Android processes, without clearing the
  // package in between. Seed the previous two-step queue on disk.
  @Test
  public void seedRestart() throws Exception {
    archive(4, 0, false);
    open(true);
    RecognitionService.listener = null;
    Requests q = new Requests(store);
    JSONArray items = new JSONArray();
    try (var c = store.db.rawQuery("SELECT page,version,image FROM targets ORDER BY page", null)) {
      while (c.moveToNext()) items.put(
        new JSONObject()
          .put("page", c.getString(0))
          .put("version", c.getString(1))
          .put("image", c.getString(2))
          .put("findNumber", true)
          .put("options", new JSONObject(SAVED_OPTIONS))
      );
    }
    assertEquals(4, q.enqueue(items, store.revision()));
    var first = q.take();
    assertNotNull(first);
    q.finish(first, new Vault.Reply(200, QueueTest.answer("Before restart")), null);
    assertNotNull(q.take());
    // One completed lookup and one interrupted after the OCR body was durable.
    store.db.execSQL("UPDATE queue SET find_number=1,detected='0038' WHERE page='p-1'");
    store.db.execSQL(
      "INSERT INTO answers SELECT attempt,? FROM queue WHERE page='p-4'",
      new Object[] { QueueTest.answer("Interrupted lookup") }
    );
    store.db.execSQL("UPDATE queue SET state='numbering',options='',find_number=1 WHERE page='p-4'");
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='received'"));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='sending'"));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='waiting'"));
    assertTrue(
      context.getSharedPreferences("test", 0).edit()
        .putInt("before", android.os.Process.myPid())
        .putLong("revision", store.revision())
        .commit()
    );
  }

  @Test
  public void afterRestart() throws Exception {
    int oldPid = context.getSharedPreferences("test", 0).getInt("before", -1);
    assertTrue(oldPid > 0);
    assertNotEquals(oldPid, android.os.Process.myPid());
    var q = new Requests(store);
    var network = new AtomicBoolean(false);
    RecognitionService.testNetwork = network::get;
    ArchiveModule.testApi = (file, options) -> {
      calls.add(1);
      assertEquals(
        1,
        new Requests(store).count("SELECT count(*) FROM targets WHERE page='p-3' AND image=?", file.getName())
      );
      assertEquals(SAVED_OPTIONS, options);
      return QueueTest.answer("After restart");
    };
    open(true);
    waitUntil("apply durable replies", () -> store.read().contains("Interrupted lookup"), 8000);
    assertTrue(store.read().contains("Before restart"));
    long before = context.getSharedPreferences("test", 0).getLong("revision", -1);
    assertEquals(before + 2, store.revision());
    assertEquals(3, q.progress().getInt("done"));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE page='p-2' AND state='error'"));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE page='p-3' AND state='waiting'"));
    assertTrue(calls.isEmpty());
    network.set(true);
    if ("user".equals(q.paused())) {
      tap("action-settings");
      tap("action-play");
    } else {
      RecognitionService.launch(context);
    }
    waitUntil("finish only the waiting request", () -> store.read().contains("After restart"), 15000);
    assertEquals(1, calls.size());
    assertEquals(0, q.pending());
    assertEquals(0, q.count("SELECT count(*) FROM answers"));
    assertEquals(3, q.count("SELECT count(*) FROM targets WHERE ready=1"));
    assertEquals(4, q.progress().getInt("done"));
    assertEquals(4, q.progress().getInt("total"));
    assertEquals(before + 3, store.revision());
    var saved = new JSONObject(store.read()).getJSONArray("edits");
    var numbers = new java.util.HashMap<String, String>();
    for (int i = 0; i < saved.length(); i++) {
      var e = saved.getJSONObject(i);
      if (e.getString("key").endsWith(".answer") && !e.isNull("value"))
        assertNull(numbers.put(e.getString("key"), e.getJSONObject("value").getString("number")));
    }
    assertEquals(java.util.Map.of("p-1.answer", "0038", "p-3.answer", "", "p-4.answer", ""), numbers);
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE page='p-2' AND state='error'"));
  }
}
