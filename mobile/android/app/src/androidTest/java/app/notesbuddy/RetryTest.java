package app.notesbuddy;

import static org.junit.Assert.*;

import android.os.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RetryTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void seed(int n) throws Exception {
    archive(n, 0, false);
    open(true);
    var q = new Requests(store);
    int[] ids = n == 1 ? new int[] { 1 } : new int[] { 1, 2, 3 };
    assertEquals(ids.length, DiagnosticTest.queue(store, ids));
    if (n > 1) {
      q.finish(q.take(), null, DiagnosticTest.http(503, "server_error"));
      q.finish(q.take(), null, DiagnosticTest.http(429, "rate_limit_exceeded"));
    }
    q.finish(
      q.take(),
      new Vault.Reply(200, DiagnosticTest.incomplete("Первый фрагмент", "max_output_tokens")),
      null
    );
    RecognitionService.changed();
    waitUntil("partial", () -> count("SELECT count(*) FROM targets WHERE ready=2") == 1, 6500);
    tap("card-stack");
    find("issue-p-1");
  }

  void block(CountDownLatch latch) {
    try {
      if (!latch.await(75, TimeUnit.SECONDS)) throw new AssertionError("actions timed out");
    } catch (InterruptedException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  public void mixed() throws Exception {
    seed(10);
    var hold = new CountDownLatch(1);
    ArchiveModule.testApi = (file, options) -> {
      int i = images.indexOf(file.getName()) + 1;
      calls.add(i);
      if (i == 9) block(hold);
      if (i <= 8) assertTrue(options.contains("gpt-6-luna") && options.contains("NAB|"));
      SystemClock.sleep(filming ? 470 : 90);
      return QueueTest.answer("Лист " + i);
    };
    try {
      assertEquals(2, DiagnosticTest.queue(store, 9, 10));
      RecognitionService.launch(context);
      waitUntil("in flight", () -> calls.size() == 1, 6000);
      tap("filter-pending");
      hold("deck-top");
      tap("selection-all");
      assertTrue(find("action-send").isEnabled());
      photo("mixed");
      var p = find("action-send").getVisibleCenter();
      phone.click(p.x, p.y);
      phone.click(p.x, p.y);
      waitUntil("8 new jobs", () -> new Requests(store).pending() == 10, 7000);
      assertEquals(10, count("SELECT total FROM progress"));
      assertEquals(
        8,
        count(
          "SELECT count(*) FROM queue WHERE page IN ('p-1','p-2','p-3','p-4','p-5','p-6','p-7','p-8') AND state='waiting'"
        )
      );
      assertEquals(1, count("SELECT count(*) FROM queue WHERE page='p-9' AND state='sending'"));
      assertEquals(1, count("SELECT count(*) FROM queue WHERE page='p-10' AND state='waiting'"));
      assertEquals(10, count("SELECT count(distinct attempt) FROM queue"));
      photo("mixed-waiting");
      waitUntil(
        "disabled during work",
        () -> {
          var button = phone.findObject(By.res("action-send"));
          return button != null && !button.isEnabled();
        },
        7000
      );
      assertFalse(find("action-send").isEnabled());
      hold.countDown();
      waitUntil("all completed", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 10, 23000);
      assertTrue(phone.wait(Until.hasObject(By.res("choice-p-1").descContains("Распознано")), 6000));
      assertTrue(find("choice-p-1").isChecked());
      assertTrue(find("choice-p-3").isChecked());
      assertFalse(find("action-send").isEnabled());
      assertEquals(Arrays.asList(9, 10, 1, 2, 3, 4, 5, 6, 7, 8), calls);
      var output = new Bundle();
      output.putString(
        "stream",
        "Before [9,10]. Added [1,2,3,4,5,6,7,8]. Mock calls " + calls + ". Each page called once.\n"
      );
      instr.sendStatus(0, output);
      photo("mixed-done");
      tap("selection-close");
      assertTrue(find("filter-pending").isSelected());
      assertTrue(phone.wait(Until.gone(By.res("deck-top")), 4000));
      tap("filter-pending");
      find("deck-top");
      photo("after-filter");
      context.getSharedPreferences("test", 0).edit().putInt("pid", android.os.Process.myPid()).commit();
    } finally {
      hold.countDown();
    }
  }

  @Test
  public void afterRestart() throws Exception {
    int pid = context.getSharedPreferences("test", 0).getInt("pid", 0);
    assertTrue(pid > 0 && pid != android.os.Process.myPid());
    open(false);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().contains("Распознано"));
    assertEquals(10, count("SELECT count(*) FROM targets WHERE ready=1"));
    assertEquals(0, count("SELECT count(*) FROM queue"));
    assertEquals(0, count("SELECT count(*) FROM answers"));
    assertEquals(10, count("SELECT done FROM progress"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void history() throws Exception {
    seed(1);
    var hold = new CountDownLatch(1);
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(1);
      if (calls.size() == 1) {
        block(hold);
        throw DiagnosticTest.http(503, "server_error");
      }
      if (calls.size() == 2) return DiagnosticTest.incomplete("Второй фрагмент", "max_output_tokens");
      return QueueTest.answer("Полный текст");
    };
    try {
      tap("issue-p-1");
      tap("issue-retry");
      waitUntil("retry", () -> calls.size() == 1, 5000);
      drag("deck-top", .65f, 0);
      find("raw-markdown");
      assertTrue(phone.wait(Until.hasObject(By.textContains("Первый фрагмент")), 4000));
      photo("previous");
      hold.countDown();
      assertEquals("Сбой сервиса", find("issue-title").getText());
      assertTrue(phone.hasObject(By.textContains("Первый фрагмент")));
      photo("failed-again");
      tap("action-copy");
      assertEquals(1, calls.size());
      tap("issue-retry");
      assertTrue(phone.wait(Until.hasObject(By.textContains("Второй фрагмент")), 6000));
      assertEquals("Лимит длины ответа", find("issue-title").getText());
      photo("second-partial");
      tap("issue-retry");
      assertTrue(phone.wait(Until.hasObject(By.textContains("Полный текст")), 7000));
      assertEquals(3, calls.size());
      photo("replaced");
      tap("action-history");
      assertTrue(phone.wait(Until.hasObject(By.textContains("Второй фрагмент")), 5000));
      photo("history");
      int x = phone.getDisplayWidth() / 2,
        h = phone.getDisplayHeight();
      swipe(x, (h * 8) / 10, x, h / 4, 420);
      assertTrue(phone.wait(Until.hasObject(By.textContains("Первый фрагмент")), 5000));
      photo("original-partial");
      assertEquals(3, calls.size());
      assertEquals(0, count("SELECT count(*) FROM queue"));
    } finally {
      hold.countDown();
    }
  }

  @Test
  public void trashDuringRetry() throws Exception {
    seed(1);
    var hold = new CountDownLatch(1);
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(1);
      block(hold);
      return QueueTest.answer("В корзине");
    };
    try {
      tap("issue-p-1");
      tap("issue-retry");
      waitUntil("retry", () -> calls.size() == 1, 5000);
      drag("deck-top", -.65f, 0);
      waitUntil("trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 5000);
      hold.countDown();
      waitUntil("late answer", () -> store.read().contains("В корзине"), 7000);
      assertEquals(1, count("SELECT count(*) FROM targets WHERE active=0 AND trashed>0 AND ready=1"));
      assertFalse(phone.hasObject(By.res("deck-top")));
      assertEquals(1, calls.size());
    } finally {
      hold.countDown();
    }
  }
}
