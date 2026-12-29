package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import okhttp3.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PageNumberTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
    ArchiveModule.testDecision = (file, body) -> {
      calls.add(2);
      return null;
    };
  }

  @After
  public void finish() throws Exception {
    ArchiveModule.testDecision = null;
    end();
  }

  static JSONObject response(String digits) throws Exception {
    var answers = new JSONArray();
    for (int i = 0; i <= 6; i++) {
      String choice = digits.isEmpty() || i > digits.length()
        ? "none"
        : i == 0
          ? Integer.toString(digits.length())
          : digits.substring(i - 1, i);
      var probabilities = new JSONArray();
      for (String v : (i == 0 ? "none 1 2 3 4 5 6" : "none 0 1 2 3 4 5 6 7 8 9").split(" "))
        probabilities.put(new JSONObject().put("value", v).put("probability", choice.equals(v) ? 1 : 0));
      answers.put(
        new JSONObject()
          .put("type", "choice")
          .put("choice", choice)
          .put("confidence", 0.99)
          .put("name", i == 0 ? "length" : "digit_" + i)
          .put("probabilities", probabilities)
      );
    }
    return new JSONObject().put("model", "gpt-6-luna").put("answers", answers);
  }

  @Test
  public void contract() throws Exception {
    for (String n : List.of("1", "007", "123456")) assertEquals(n, PageNumber.parse(response(n).toString()));
    assertNull(PageNumber.parse(response("").toString()));
    assertNull(PageNumber.parse("bad"));
    String nested =
      "{\"answers\":" +
      String.join("", Collections.nCopies(10000, "[")) +
      "0" +
      String.join("", Collections.nCopies(10000, "]")) +
      "}";
    try (
      var reply = new Response.Builder()
        .request(new Request.Builder().url("https://example.invalid/").build())
        .code(200)
        .protocol(Protocol.HTTP_1_1)
        .message("OK")
        .body(ResponseBody.create(MediaType.get("application/json"), nested))
        .build()
    ) {
      assertNull(PageNumber.parse(Vault.readDecision(reply).body));
    }
    assertNull(PageNumber.parse(response("42").toString().replace("\"model\"", "\"model\":null,\"model\"")));
    assertNull(PageNumber.parse(response("42").toString().replace("\"choice\":", "choice:")));
    assertNull(PageNumber.parse(response("42") + " {}"));
    for (var change : Map.of(
      "name",
      "digit_2",
      "type",
      "refusal",
      "choice",
      4,
      "confidence",
      0.94,
      "probabilities",
      new JSONArray()
    ).entrySet()) {
      var r = response("42");
      r.getJSONArray("answers").getJSONObject(1).put(change.getKey(), change.getValue());
      assertNull(PageNumber.parse(r.toString()));
    }
    var r = response("42");
    r.getJSONArray("answers").put(0, response("4").getJSONArray("answers").get(0));
    assertNull(PageNumber.parse(r.toString()));
    r = response("42");
    r
      .getJSONArray("answers")
      .getJSONObject(1)
      .getJSONArray("probabilities")
      .getJSONObject(5)
      .put("probability", .7);
    assertNull(PageNumber.parse(r.toString()));
    var prompt = PageNumber.request(new JSONObject()).getJSONArray("input").getJSONObject(0);
    assertEquals("system", prompt.getString("role"));
    var rules = prompt.getJSONArray("content").getJSONObject(0).getString("text");
    for (String phrase : List.of("печатный", "от руки", "полях", "даты", "пункты", "none"))
      assertTrue(rules.contains(phrase));
    String ocr = QueueTest.answer("Text");
    assertTrue(PageNumber.isPage(ocr.replace("42", "?")));
    assertTrue(PageNumber.isPage(ocr.replace("## Text", "<empty>")));
    assertTrue(PageNumber.isPage(ocr.replace("page\\n", "page\\r\\n")));
    assertFalse(PageNumber.isPage(ocr.replace("page\\n", "page \\n")));
    for (String spaces : List.of("\u00a0", "\u202f", "\ufeff", "\u2028 \u2029"))
      assertFalse(PageNumber.isPage(ocr.replace("## Text", spaces)));
    assertFalse(PageNumber.isPage(ocr.replace("|page", "|cover")));
    assertFalse(PageNumber.isPage(ocr.replace("completed", "incomplete")));
    assertFalse(PageNumber.isPage(ocr.replace("output_text", "refusal")));
    assertFalse(PageNumber.isPage("invalid"));
    assertFalse(PageNumber.isPage(ocr.replace("\"status\"", "status")));
    var mixed = new JSONObject(ocr);
    mixed
      .getJSONArray("output")
      .getJSONObject(0)
      .getJSONArray("content")
      .put(new JSONObject().put("type", "output_text").put("text", 42));
    assertFalse(PageNumber.isPage(mixed.toString()));
  }

  void mock(java.util.function.BiFunction<File, String, String> api) {
    ArchiveModule.testApi = api;
    ArchiveModule.testDecision = api;
  }

  void ready() {
    waitUntil("OCR not committed", () -> count("SELECT count(*) FROM targets WHERE ready=1") == 1, 8000);
    SystemClock.sleep(350);
    assertEquals(0, new Requests(store).pending());
    assertEquals("", new Requests(store).paused());
  }

  void expect(String n) {
    waitUntil(
      "missing badge " + n,
      () -> find("viewer-image").getContentDescription().startsWith("Лист" + n + ","),
      5000
    );
  }

  void change() {
    tap("action-number");
    var edit = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 4000);
    assertNotNull(edit);
    edit.setText("39");
    pause(400);
    tap("action-check");
    expect(" 39");
    assertFalse(phone.hasObject(By.textContains("авто")));
  }

  @Test
  public void seedRestart() throws Exception {
    archive(1, 1, false);
    var result = response("38").toString();
    var captured = new AtomicReference<String>();
    mock((file, opts) -> {
      calls.add(1);
      if (!opts.contains("\"questions\"")) {
        assertTrue(opts.contains("Номер страницы не определяй"));
        return QueueTest.answer("Планы на май").replace("|42|", "|?|");
      }
      captured.set(opts);
      return result;
    });
    open(true);
    click(NotebookTest.BOOK);
    tap("action-edit");
    find("pick-cover");
    assertFalse(phone.hasObject(By.res("choose-numbering")));
    photo("book");
    assertTrue(calls.isEmpty());
    click("Сохранить");
    tap("deck-top");
    tap("action-send");
    ready();
    assertEquals(2, calls.size());
    var request = new JSONObject(captured.get());
    assertEquals(7, request.getJSONArray("questions").length());
    assertTrue(captured.get().contains("печатный или написанный от руки"));
    assertFalse(captured.get().contains("Review dates"));
    assertFalse(captured.get().contains("Планы на май"));
    expect(" 38");
    photo("auto");
    assertTrue(store.read().contains("Планы на май"));
    assertFalse(store.read().contains("numbering"));
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    click(NotebookTest.BOOK);
    tap("deck-top");
    expect(" 38");
    assertTrue(find("viewer-image").getContentDescription().contains("автоматически"));
    change();
    photo("manual");
    assertTrue(calls.isEmpty());
  }

  private void scrollTo(String id) {
    int x = phone.getDisplayWidth() / 2,
      h = phone.getDisplayHeight();
    for (int i = 0; i < 4; i++) {
      var node = phone.findObject(By.res(id));
      if (node != null && node.getVisibleBounds().bottom < h * .94) return;
      phone.swipe(x, (int) (h * .79), x, (int) (h * .38), 32);
      SystemClock.sleep(450);
    }
    find(id);
  }

  @Test
  public void blank() throws Exception {
    archive(1, 0, false);
    var blank = Bitmap.createBitmap(730, 1000, Bitmap.Config.ARGB_8888);
    blank.eraseColor(0xfff2f0e7);
    try (var out = new FileOutputStream(store.file(images.get(0)))) {
      assertTrue(blank.compress(Bitmap.CompressFormat.JPEG, 98, out));
    }
    blank.recycle();
    var answer = response("").toString();
    mock((f, opts) -> {
      calls.add(1);
      return opts.contains("\"questions\"")
        ? answer
        : QueueTest.answer("empty").replace("|42|", "|?|").replace("## empty", "<empty>");
    });
    open(true);
    tap("action-settings");
    find("choose-model");
    assertFalse(phone.hasObject(By.res("choose-numbering")));
    photo("settings");
    scrollTo("save-settings");
    assertFalse(phone.hasObject(By.res("choose-numbering")));
    photo("settingslower");
    back();
    assertTrue(calls.isEmpty());
    tap("card-stack");
    tap("deck-top");
    tap("action-send");
    ready();
    expect("");
    assertEquals(2, calls.size());
    photo("blank");
    tap("mode-text");
    assertTrue(phone.wait(Until.hasObject(By.text("Текста нет")), 4000));
  }

  @Test
  public void manualDuringDecision() throws Exception {
    archive(1, 0, false);
    var hold = new CountDownLatch(1);
    var result = response("38").toString();
    var request = new AtomicReference<String>();
    var bytes = new AtomicReference<byte[]>();
    mock((f, opts) -> {
      calls.add(1);
      try {
        if (!opts.contains("\"questions\"")) {
          bytes.set(Files.readAllBytes(f.toPath()));
          return QueueTest.answer("Rotated");
        }
        request.set(opts);
        hold.await(30, TimeUnit.SECONDS);
        return result;
      } catch (Exception bad) {
        throw new AssertionError(bad);
      }
    });
    open(true);
    tap("card-stack");
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated", () -> store.read().contains("p-1.turns"), 4000);
    tap("action-send");
    try {
      waitUntil("decision", () -> request.get() != null, 6000);
      assertTrue(request.get().contains("от руки"));
      var url = new JSONObject(request.get())
        .getJSONArray("input")
        .getJSONObject(1)
        .getJSONArray("content")
        .getJSONObject(0)
        .getString("image_url");
      assertArrayEquals(bytes.get(), Base64.getDecoder().decode(url.split(",")[1]));
      var bitmap = BitmapFactory.decodeByteArray(bytes.get(), 0, bytes.get().length);
      assertEquals(1000, bitmap.getWidth());
      bitmap.recycle();
      change();
    } finally {
      hold.countDown();
    }
    ready();
    expect(" 39");
    assertEquals(2, calls.size());
    assertTrue(store.read().contains("Rotated"));
  }

  @Test
  public void existingNumber() throws Exception {
    archive(1, 1, true);
    for (int i = 0; i < edits.length(); i++) {
      var e = edits.getJSONObject(i);
      if ("p-1.answer".equals(e.getString("key"))) e.getJSONObject("value").put("number", "38");
    }
    store.save(new JSONObject().put("version", 1).put("edits", edits).toString(), names);
    open(true);
    click(NotebookTest.BOOK);
    tap("deck-top");
    expect(" 38");
    assertTrue(find("viewer-image").getContentDescription().contains("автоматически"));
    change();
    assertTrue(calls.isEmpty());
  }

  @Test
  public void clearedBeforeOcr() throws Exception {
    archive(1, 0, false);
    open(true);
    tap("card-stack");
    tap("deck-top");
    change();
    tap("action-number");
    var edit = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 4000);
    assertNotNull(edit);
    edit.setText("");
    pause(400);
    tap("action-check");
    expect("");
    tap("action-send");
    ready();
    expect("");
    assertEquals(List.of(1), calls);
    assertTrue(store.read().contains("Notebook 1"));
  }

  @Test
  public void offlineAndFailure() throws Exception {
    archive(1, 0, false);
    var online = new AtomicBoolean(false);
    RecognitionService.testNetwork = online::get;
    mock((file, opts) -> {
      calls.add(1);
      if (opts.contains("\"questions\"")) throw new RecognitionIssue(RecognitionIssue.Kind.ACCESS, 403);
      return QueueTest.answer("Success");
    });
    open(true);
    tap("card-stack");
    tap("deck-top");
    tap("action-send");
    waitUntil("queued", () -> new Requests(store).pending() == 1, 5000);
    assertTrue(calls.isEmpty());
    online.set(true);
    RecognitionService.launch(context);
    ready();
    expect("");
    assertTrue(store.read().contains("Success"));
    assertEquals(2, calls.size());
  }
}
