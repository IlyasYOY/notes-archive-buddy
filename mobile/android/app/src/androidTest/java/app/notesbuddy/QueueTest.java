package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.*;
import android.os.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class QueueTest {

  final android.app.Instrumentation instr = InstrumentationRegistry.getInstrumentation();
  final Context context = instr.getTargetContext();
  final UiDevice phone = UiDevice.getInstance(instr);
  Store store;
  Requests q;
  final JSONArray items = new JSONArray();

  static String answer(String text) {
    return (
      "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"NAB|42|page\\n## " +
      text +
      "\"}]}]}"
    );
  }

  @Before
  public void start() throws Exception {
    assertTrue(context.getPackageName().endsWith(".uitest"));
    store = new Store(context);
    q = new Requests(store);
    RecognitionService.recover(context, q);
    RecognitionService.testNetwork = () -> true;
    clear();
  }

  void clear() throws Exception {
    q.transaction(() -> {
      for (String table : List.of("queue", "targets", "answers", "diagnostics"))
        store.db.delete(table, null, null);
      store.db.execSQL("UPDATE progress SET done=0,total=0,paused=''");
      return null;
    });
  }

  void seed(int n) throws Exception {
    JSONArray projection = new JSONArray();
    for (int i = 1; i <= n; i++) {
      String page = "p-" + i,
        version = "version-" + i,
        image = UUID.randomUUID() + ".png";
      try (
        var src = instr.getContext().getAssets().open("spread.jpg");
        var out = new FileOutputStream(store.file(image))
      ) {
        Store.copy(src, out, 32000000);
      }
      projection.put(new JSONArray().put(page).put(version).put(image).put(1).put(0).put(0));
      items.put(
        new JSONObject()
          .put("page", page)
          .put("version", version)
          .put("image", image)
          .put("options", new JSONObject().put("model", "synthetic").put("order", i))
      );
    }
    q.transaction(() -> {
      q.publish(projection);
      return null;
    });
    assertEquals(n, q.enqueue(items, q.count("SELECT revision FROM metadata")));
  }

  @After
  public void finish() throws Exception {
    ArchiveModule.testApi = null;
    ArchiveModule.testDecision = null;
    RecognitionService.testNetwork = null;
    if (store != null) {
      clear();
      for (int i = 0; i < items.length(); i++) store.file(items.getJSONObject(i).getString("image")).delete();
      store.close();
    }
  }

  void open() throws Exception {
    if (Build.VERSION.SDK_INT >= 33) instr
      .getUiAutomation()
      .grantRuntimePermission(context.getPackageName(), "android.permission.POST_NOTIFICATIONS");
    phone.wakeUp();
    phone.executeShellCommand("wm dismiss-keyguard");
    context.startActivity(
      context
        .getPackageManager()
        .getLaunchIntentForPackage(context.getPackageName())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    );
    assertTrue(phone.wait(Until.hasObject(By.pkg(context.getPackageName()).res("nav-scan")), 15000));
  }

  @Test
  public void screenOff() throws Exception {
    open();
    // Model a detached React host. Nothing should acknowledge the inbox here.
    RecognitionService.listener = null;
    seed(1);
    CountDownLatch sent = new CountDownLatch(1),
      reply = new CountDownLatch(1);
    AtomicInteger count = new AtomicInteger();
    ArchiveModule.testApi = (f, opts) -> {
      count.incrementAndGet();
      sent.countDown();
      try {
        if (!reply.await(15, TimeUnit.SECONDS)) return null;
      } catch (InterruptedException e) {
        return null;
      }
      return answer("Lock");
    };
    try {
      RecognitionService.launch(context);
      assertTrue(sent.await(10, TimeUnit.SECONDS));
      phone.pressHome();
      phone.sleep();
      assertFalse(phone.isScreenOn());
      reply.countDown();
      for (int i = 0; i < 100 && q.pending() > 0; i++) SystemClock.sleep(80);
      assertEquals(0, q.pending());
      assertEquals(1, count.get());
      assertEquals(answer("Lock"), new JSONObject(q.snapshot()).getJSONObject("inbox").getString("body"));
      assertFalse(phone.isScreenOn());
    } finally {
      reply.countDown();
      phone.wakeUp();
      phone.executeShellCommand("wm dismiss-keyguard");
    }
  }

  @Test
  public void twentyWithInterruptedEighth() throws Exception {
    seed(20);
    List<Integer> dispatched = new ArrayList<>();
    AtomicBoolean connected = new AtomicBoolean(true);
    RecognitionService.testNetwork = connected::get;
    ArchiveModule.testApi = (file, options) -> {
      int order;
      try {
        order = new JSONObject(options).getInt("order");
      } catch (JSONException e) {
        throw new AssertionError(e);
      }
      dispatched.add(order);
      if (order == 8) {
        connected.set(false);
        throw new IllegalStateException("simulated disconnect");
      }
      return answer("Sheet " + order);
    };
    assertFalse(RecognitionService.drain(context, () -> false, false));
    assertEquals(8, dispatched.size());
    assertEquals(7, q.count("SELECT count(*) FROM answers"));
    assertEquals(12, q.pending());
    assertEquals(0, q.enqueue(items, store.revision()));
    assertFalse(RecognitionService.drain(context, () -> false, false));
    connected.set(true);
    assertTrue(RecognitionService.drain(context, () -> false, false));
    assertEquals(20, dispatched.size());
    for (int k = 1; k <= 20; k++) assertEquals(k, (int) dispatched.get(k - 1));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='error' AND page='p-8'"));
    assertEquals(19, q.count("SELECT count(*) FROM answers"));
    assertEquals(0, q.pending());
    System.out.println("Dispatched once in order " + dispatched + "; 19 replies, sheet 8 needs manual retry");
    var manual = items.getJSONObject(7);
    try (var error = store.db.rawQuery("SELECT attempt FROM queue WHERE page='p-8'", null)) {
      assertTrue(error.moveToFirst());
      manual.put("expectedAttempt", error.getString(0));
    }
    assertEquals(1, q.enqueue(new JSONArray().put(manual), store.revision()));
    assertEquals(0, q.enqueue(new JSONArray().put(manual), store.revision()));
  }

  @Test
  public void numberWriteFailureDoesNotRepeatOrBlockOcr() throws Exception {
    seed(3);
    store.db.execSQL("UPDATE queue SET find_number=1");
    var a = q.take();
    assertTrue(q.finish(a, new Vault.Reply(200, answer("saved")), null));
    store.db.execSQL(
      "CREATE TEMP TRIGGER reject_number BEFORE UPDATE OF detected ON queue WHEN NEW.detected IS NOT NULL BEGIN SELECT RAISE(ABORT,'rejected'); END"
    );
    q.numberResult(a, "38");
    var inbox = new JSONObject(q.snapshot()).getJSONObject("inbox");
    assertEquals(answer("saved"), inbox.getString("body"));
    assertFalse(inbox.has("detected"));
    q.ack(a.id, true, "OK", "");
    var b = q.take();
    assertTrue(q.finish(b, new Vault.Reply(200, answer("second")), null));
    // Simulate a failed release transaction in the same process.
    var calls = new AtomicInteger();
    ArchiveModule.testApi = (file, opts) -> {
      calls.incrementAndGet();
      return answer("third");
    };
    RecognitionService.testNetwork = () -> false;
    assertFalse(RecognitionService.drain(context, () -> false, false));
    assertEquals(answer("second"), new JSONObject(q.snapshot()).getJSONObject("inbox").getString("body"));
    assertEquals(0, calls.get());
    RecognitionService.testNetwork = () -> true;
    assertTrue(RecognitionService.drain(context, () -> false, false));
    assertEquals(1, calls.get());
    assertEquals(3, q.progress().getInt("done"));
  }

  @Test
  public void cancelOrChangeKeyBeforeDecision() throws Exception {
    seed(2);
    store.db.execSQL("UPDATE queue SET find_number=1");
    var decisions = new AtomicInteger();
    var stopped = new AtomicBoolean();
    var vault = new Vault(context);
    ArchiveModule.testDecision = (file, opts) -> {
      decisions.incrementAndGet();
      return null;
    };
    ArchiveModule.testApi = (file, opts) -> {
      try {
        // Only the empty vault of app.notesbuddy.uitest. No credential is needed.
        if (new JSONObject(opts).getInt("order") == 1) vault.save("");
        else stopped.set(true);
        return answer("saved");
      } catch (Exception bad) {
        throw new AssertionError(bad);
      }
    };
    assertTrue(RecognitionService.drain(context, stopped::get, false));
    assertEquals(2, q.count("SELECT count(*) FROM answers"));
    assertNull(
      vault.number(store.file(items.getJSONObject(0).getString("image")), ArchiveModule.testDecision, () ->
        false
      )
    );
    assertEquals(0, decisions.get());
  }

  @Test
  public void decisionsStopAndRecoveryKeepExactlyOneReceipt() throws Exception {
    seed(3);
    store.db.execSQL("UPDATE queue SET find_number=1");
    var a = q.take();
    assertTrue(q.finish(a, new Vault.Reply(200, answer("ready")), null));
    assertFalse(new JSONObject(q.snapshot()).has("inbox"));
    assertNull(q.take());
    q.recover(0);
    q.numberResult(a, "38");
    var inbox = new JSONObject(q.snapshot()).getJSONObject("inbox");
    assertTrue(inbox.getBoolean("separate"));
    assertFalse(inbox.has("detected"));
    assertEquals(answer("ready"), inbox.getString("body"));
    q.ack(a.id, true, "OK", "");
    var b = q.take();
    assertTrue(q.finish(b, new Vault.Reply(200, answer("next")), null));
    q.stop();
    q.numberResult(b, "39");
    assertFalse(new JSONObject(q.snapshot()).getJSONObject("inbox").has("detected"));
    assertEquals(0, q.pending());
    assertEquals(2, q.progress().getInt("done"));
    assertEquals(2, q.progress().getInt("total"));
  }

  @Test
  public void stopBeforeNumberAndLegacyQueue() throws Exception {
    seed(2);
    store.db.beginTransaction();
    try {
      // Rebuild just the test queue with the pre-Decisions columns.
      store.db.execSQL(
        "CREATE TABLE legacy AS SELECT seq,attempt,page,version,image,model,options,state,message,turns FROM queue"
      );
      store.db.execSQL("DROP TABLE queue");
      store.db.execSQL("ALTER TABLE legacy RENAME TO queue");
      Requests.init(store.db);
      Requests.init(store.db);
      var a = q.take();
      assertFalse(q.finish(a, new Vault.Reply(200, answer("old")), null));
      assertFalse(new JSONObject(q.snapshot()).getJSONObject("inbox").getBoolean("separate"));
      q.ack(a.id, true, "OK", "");
      store.db.execSQL("UPDATE queue SET find_number=1");
      var b = q.take();
      q.stop();
      assertFalse(q.finish(b, new Vault.Reply(200, answer("cancelled")), null));
      assertTrue(new JSONObject(q.snapshot()).getJSONObject("inbox").getBoolean("separate"));
      assertEquals(0, q.pending());
    } finally {
      // Roll back the synthetic schema too, preserving the real indexes for other tests.
      store.db.endTransaction();
    }
  }

  @Test
  public void recoveryDoesNotRepeatPaidAttempt() throws Exception {
    seed(3);
    Requests.Attempt a = q.take();
    q.finish(a, new Vault.Reply(200, answer("ready")), null);
    assertNotNull(q.take());
    q.recover(System.currentTimeMillis() + 10);
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='error' AND page='p-2'"));
    assertEquals(1, q.count("SELECT count(*) FROM answers"));
    assertNull(q.take());
    assertEquals("user", q.paused());
    q.resume();
    assertEquals(items.getJSONObject(2).getString("image"), q.take().image);
    q.recover(0);
    assertEquals(0, q.pending());
    assertEquals(2, q.count("SELECT count(*) FROM queue WHERE state='error'"));
  }

  @Test
  public void stopAndVersionChange() throws Exception {
    seed(4);
    Requests.Attempt a = q.take();
    assertNotNull(a);
    store.db.execSQL("UPDATE targets SET version='corrected' WHERE page='p-2'");
    store.db.execSQL("UPDATE targets SET active=0,trashed=123 WHERE page='p-3'");
    q.reconcile();
    assertEquals(2, q.pending());
    q.stop();
    assertEquals(1, q.pending());
    q.finish(a, new Vault.Reply(200, answer("kept")), null);
    assertNull(q.take());
    assertEquals(1, q.count("SELECT count(*) FROM answers"));
    assertEquals(1, q.progress().getInt("total"));
    q.discard("p-1");
    assertEquals(0, q.count("SELECT count(*) FROM answers"));
    q.finish(a, new Vault.Reply(200, answer("ignored")), null);
    assertEquals(0, q.count("SELECT count(*) FROM answers"));
  }

  @Test
  public void badKeyPausesOtherItems() throws Exception {
    seed(3);
    AtomicInteger calls = new AtomicInteger();
    ArchiveModule.testApi = (f, opts) -> {
      if (calls.incrementAndGet() == 1) throw RecognitionIssue.service(401, null);
      return answer("after key");
    };
    assertTrue(RecognitionService.drain(context, () -> false, false));
    assertEquals(1, calls.get());
    assertEquals("key", q.paused());
    // A complete answer imported from a backup wins over an old local error.
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='error'"));
    store.db.execSQL("UPDATE targets SET ready=1 WHERE page='p-1'");
    q.reconcile();
    assertEquals(0, q.count("SELECT count(*) FROM queue WHERE state='error'"));
    assertEquals(2, q.pending());
    q.resume();
    assertTrue(RecognitionService.drain(context, () -> false, false));
    assertEquals(3, calls.get());
    assertEquals(2, q.count("SELECT count(*) FROM answers"));
  }

  @Test
  public void secondFailureAndOldCommand() throws Exception {
    seed(1);
    var first = q.take();
    q.finish(first, null, RecognitionIssue.service(503, null));
    var item = items.getJSONObject(0);
    assertEquals(0, q.enqueue(items, store.revision()));
    item.put("expectedAttempt", first.id);
    assertEquals(-1, q.enqueue(items, store.revision() + 1));
    assertEquals(1, q.enqueue(items, store.revision()));
    var second = q.take();
    assertNotEquals(first.id, second.id);
    q.finish(second, null, RecognitionIssue.service(429, null));
    assertEquals(0, q.enqueue(items, store.revision()));
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE attempt=? AND state='error'", second.id));
    q.discard(item.getString("page"));
    assertEquals(0, q.count("SELECT count(*) FROM diagnostics WHERE attempt IN (?,?)", first.id, second.id));
  }

  @Test
  public void offlineBeforeSendIsStillWaiting() throws Exception {
    seed(1);
    var before = q.take();
    q.offline(before);
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE state='waiting'"));
    assertEquals(0, q.count("SELECT count(*) FROM diagnostics WHERE attempt=?", before.id));
    var again = q.take();
    assertEquals(before.id, again.id);
    q.finish(again, null, new RecognitionIssue(RecognitionIssue.Kind.TIMEOUT));
    q.recover(0);
    assertNull(q.take());
    assertEquals(1, q.count("SELECT count(*) FROM queue WHERE attempt=? AND state='error'", before.id));
  }
}
