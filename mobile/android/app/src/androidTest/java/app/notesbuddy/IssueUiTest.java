package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class IssueUiTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void prepare(boolean book) throws Exception {
    archive(6, book ? 6 : 0, false);
    open(false);
    RecognitionService.testNetwork = () -> false;
    Requests q = new Requests(store);
    assertEquals(5, DiagnosticTest.queue(store, 1, 2, 6, 3, 4));
    q.finish(q.take(), null, DiagnosticTest.http(429, "rate_limit_exceeded"));
    q.finish(
      q.take(),
      new Vault.Reply(200, DiagnosticTest.incomplete("Планы на май", "max_output_tokens")),
      null
    );
    q.finish(q.take(), new Vault.Reply(200, QueueTest.answer("Планы на май")), null);
    assertNotNull(q.take());
    RecognitionService.changed();
    waitUntil("read receipts", () -> count("SELECT count(*) FROM answers") == 0, 7000);
    assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=2"));
    assertEquals(1, count("SELECT count(*) FROM targets WHERE ready=1"));
    assertEquals(1, count("SELECT count(*) FROM queue WHERE state='error'"));
    assertEquals(1, count("SELECT count(*) FROM queue WHERE state='sending'"));
    assertEquals(1, count("SELECT count(*) FROM queue WHERE state='waiting'"));
    if (book) click("Полевые заметки");
    else {
      flip(-1);
      tap("card-recent");
    }
    find("issue-p-1");
  }

  void verifyNoSend() {
    assertTrue(calls.isEmpty());
    assertEquals(3, count("SELECT count(*) FROM queue"));
    assertEquals(5, count("SELECT total FROM progress"));
    assertEquals(0, count("SELECT count(*) FROM targets WHERE trashed!=0"));
  }

  String clipboard() {
    var clipboard = context.getSystemService(ClipboardManager.class);
    var clip = clipboard.getPrimaryClip();
    return clip == null ? "" : clip.getItemAt(0).getText().toString();
  }

  void rateDetails() {
    assertEquals("Слишком много запросов", find("issue-title").getText());
    assertFalse(phone.hasObject(By.res("issue-fields")));
    photo("rate");
    tap("issue-details");
    String fields = find("issue-fields").getText();
    assertTrue(
      fields,
      fields.matches(
        "Причина · Слишком много запросов\\nВремя · [0-9.: ]+\\nМодель · gpt-6-luna\\nHTTP · 429\\nКод · rate_limit_exceeded"
      )
    );
    photo("details");
    tap("issue-copy");
    waitUntil("clipboard differs", () -> fields.equals(clipboard()), 5000);
    assertFalse(clipboard().contains("PRIVATE"));
    photo("copied");
    pause(1600);
    tap("issue-close");
    verifyNoSend();
  }

  @Test
  public void inspect() throws Exception {
    prepare(false);
    back();
    flip(1);
    tap("card-stack");
    tap("filter-pending");
    assertTrue(find("filter-pending").isSelected());
    photo("pending");
    tap("deck-top");
    find("viewer-image");
    assertEquals(
      "One actionable explanation for the open scan",
      1,
      phone.findObjects(By.res("issue-p-1")).size()
    );
    var hit = find("issue-p-1").getVisibleBounds();
    double min = 47.5 * context.getResources().getDisplayMetrics().density;
    assertTrue(hit.toString(), hit.width() >= min && hit.height() >= min);
    photo("warning");
    tap("issue-p-1");
    rateDetails();
    find("viewer-image");
    photo("back-to-sheet");
    tap("mode-text");
    assertEquals("Слишком много запросов", find("issue-title").getText());
    tap("mode-scan");
    find("viewer-image").pinchOpen(.7f, 520);
    pause(550);
    tap("issue-p-1");
    find("issue-title");
    back();
    find("viewer-image");
    photo("after-zoom");
    back();
    verifyNoSend();
  }

  void grid(int expected) {
    hold("deck-top");
    int n = phone.findObjects(By.res(java.util.regex.Pattern.compile("choice-p-[0-9]+"))).size();
    assertEquals(expected, n);
  }

  @Test
  public void filtersAndSelection() throws Exception {
    prepare(false);
    tap("issue-p-1");
    find("issue-title");
    back();
    back();
    flip(1);
    tap("card-stack");
    tap("filter-pending");
    assertEquals("Нераспознанное", find("filter-pending").getContentDescription());
    grid(5);
    assertTrue(find("choice-p-1").isChecked());
    assertFalse(find("choice-p-2").isChecked());
    photo("five");
    tap("issue-p-2");
    assertEquals("Лимит длины ответа", find("issue-title").getText());
    photo("partial");
    tap("issue-read");
    assertTrue(find("issue-markdown").getText().contains("Планы на май"));
    tap("action-copy");
    assertEquals("## Планы на май", clipboard());
    back();
    assertTrue(find("choice-p-1").isChecked());
    assertFalse(find("choice-p-2").isChecked());
    tap("issue-p-1");
    find("issue-title");
    back();
    assertTrue(find("choice-p-1").isChecked());
    tap("selection-close");
    tap("filter-done");
    assertTrue(find("filter-done").isSelected());
    photo("done");
    grid(1);
    find("choice-p-6");
    tap("selection-close");
    tap("filter-done");
    grid(6);
    photo("all-six");
    tap("selection-close");
    verifyNoSend();
  }

  @Test
  public void inNotebook() throws Exception {
    prepare(true);
    tap("filter-pending");
    grid(5);
    tap("selection-close");
    tap("filter-done");
    grid(1);
    tap("selection-close");
    tap("filter-done");
    grid(6);
    tap("selection-close");
    phone.setOrientationLeft();
    waitUntil("landscape", () -> phone.getDisplayWidth() > phone.getDisplayHeight(), 5000);
    SystemClock.sleep(800);
    tap("issue-p-1");
    find("issue-title");
    photo("landscape");
    tap("issue-details");
    find("issue-fields");
    back();
    find("issue-p-1");
    verifyNoSend();
  }

  @Test
  public void legacyAndKey() throws Exception {
    archive(3, 0, false);
    open(true);
    RecognitionService.testNetwork = () -> false;
    Requests q = new Requests(store);
    DiagnosticTest.queue(store, 1, 2, 3);
    q.finish(q.take(), null, DiagnosticTest.http(401, "invalid_api_key"));
    store.db.execSQL(
      "UPDATE queue SET state='error',message='Нет подтверждения ответа',options='' WHERE page='p-2'"
    );
    RecognitionService.changed();
    tap("card-stack");
    hold("deck-top");
    assertTrue(find("choice-p-1").isChecked());
    tap("issue-p-1");
    assertEquals("Не удалось использовать ключ", find("issue-title").getText());
    photo("bad-key");
    tap("issue-settings");
    find("open-trash");
    back();
    assertTrue(find("choice-p-1").isChecked());
    assertFalse(find("choice-p-2").isChecked());
    tap("issue-p-2");
    tap("issue-details");
    assertEquals("Причина · неизвестна\nМодель · gpt-6-luna", find("issue-fields").getText());
    photo("legacy");
    tap("issue-copy");
    assertEquals(find("issue-fields").getText(), clipboard());
    back();
    assertFalse(find("choice-p-2").isChecked());
    assertTrue(calls.isEmpty());
    assertEquals("key", q.paused());
    assertEquals(1, q.pending());
  }
}
