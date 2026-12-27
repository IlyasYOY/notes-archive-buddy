package app.notesbuddy;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.*;
import java.util.*;
import okhttp3.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class DiagnosticTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  static RecognitionIssue http(int status, String code) {
    try (
      Response response = new Response.Builder()
        .request(new Request.Builder().url("https://example.invalid/").build())
        .code(status)
        .protocol(Protocol.HTTP_1_1)
        .message("PRIVATE_MESSAGE")
        .header("X-Test", "PRIVATE_HEADER")
        .body(
          ResponseBody.create(
            MediaType.get("application/json"),
            "{\"status\":\"failed\",\"error\":{\"message\":\"PRIVATE_BODY\",\"code\":\"" + code + "\"}}"
          )
        )
        .build()
    ) {
      Vault.read(response);
    } catch (RecognitionIssue e) {
      return e;
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    throw new AssertionError("Expected failure");
  }

  static String incomplete(String text, String detail) {
    return QueueTest.answer(text).replace(
      "\"completed\"",
      "\"incomplete\",\"incomplete_details\":{\"reason\":\"" + detail + "\"}"
    );
  }

  static int queue(Store store, int... ids) throws Exception {
    JSONArray items = new JSONArray();
    for (int id : ids) {
      try (
        var row = store.db.rawQuery(
          "SELECT page,version,image FROM targets WHERE page=?",
          new String[] { "p-" + id }
        )
      ) {
        assertTrue(row.moveToFirst());
        items.put(
          new JSONObject()
            .put("page", row.getString(0))
            .put("version", row.getString(1))
            .put("image", row.getString(2))
            .put("options", new JSONObject().put("model", "gpt-6-luna").put("instructions", "PRIVATE_PROMPT"))
        );
      }
    }
    return new Requests(store).enqueue(items, store.revision());
  }

  private static final String[] kinds = {
    "RATE",
    "QUOTA",
    "LIMIT",
    "SERVICE",
    "MODEL",
    "UNCONFIRMED",
    "TIMEOUT",
    "IMAGE",
    "CONNECT",
    "REFUSAL",
    "EMPTY",
    "FORMAT",
    "LENGTH",
    "FILTERED",
    "PARTIAL",
    "SAVE",
    "KEY",
    "ACCESS",
  };

  private void checkMatrix() throws Exception {
    var snap = new JSONObject(new Requests(store).snapshot());
    assertFalse(snap.toString().contains("PRIVATE_"));
    assertFalse(store.read().contains("PRIVATE_"));
    var rows = snap.getJSONArray("diagnostics");
    assertEquals(kinds.length, rows.length());
    var seen = new HashSet<String>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject d = rows.getJSONObject(i);
      int n = Integer.parseInt(d.getString("page").substring(2));
      assertTrue(seen.add(d.getString("page")));
      assertTrue(d.getLong("started") > 0);
      assertEquals("gpt-6-luna", d.getString("model"));
      assertEquals(kinds[n - 1], d.getString("kind"));
      if (n <= 3) assertEquals(429, d.getInt("http"));
      if (n == 3) assertEquals("", d.getString("code"));
      if (n == 13) assertEquals("max_output_tokens", d.getString("code"));
      if (n >= 13 && n <= 15) {
        assertTrue(store.read().contains(d.getString("reply")));
        assertEquals(200, d.getInt("http"));
      }
    }
    assertEquals(3, count("SELECT count(*) FROM targets WHERE ready=2"));
    assertEquals(15, count("SELECT count(*) FROM queue WHERE state='error'"));
    assertEquals(0, count("SELECT count(*) FROM answers"));
    assertEquals(0, count("SELECT count(*) FROM queue WHERE options<>''"));
  }

  @Test
  public void causes() throws Exception {
    archive(kinds.length, 0, false);
    open(true);
    Requests q = new Requests(store);
    ArchiveModule.testApi = (file, opts) -> {
      int n = images.indexOf(file.getName()) + 1;
      calls.add(n);
      switch (n) {
        case 1:
          throw http(429, "rate_limit_exceeded");
        case 2:
          throw http(429, "insufficient_quota");
        case 3:
          throw http(429, "PRIVATE_KEY");
        case 4:
          throw http(503, "server_error");
        case 5:
          throw http(404, "model_not_found");
        case 6:
          throw new IllegalStateException("Ошибка OpenAI (401) PRIVATE_EXCEPTION");
        case 7:
          throw new RecognitionIssue(RecognitionIssue.Kind.TIMEOUT);
        case 8:
          throw new RecognitionIssue(RecognitionIssue.Kind.IMAGE);
        case 9:
          throw new RecognitionIssue(RecognitionIssue.Kind.CONNECT);
        case 10:
          return QueueTest.answer("PRIVATE_RESPONSE").replace("output_text", "refusal");
        case 11:
          return "{\"status\":\"completed\",\"output\":[]}";
        case 12:
          return "PRIVATE_INVALID";
        case 13:
          return incomplete("Read me", "max_output_tokens");
        case 14:
          return "{\"status\":\"incomplete\",\"incomplete_details\":{\"reason\":\"content_filter\"},\"output\":[]}";
        case 15:
          return incomplete("Unknown", "PRIVATE_REASON");
        case 16:
          return QueueTest.answer("PRIVATE_SAVE");
        case 17:
          throw http(401, "invalid_api_key");
        case 18:
          throw http(403, "insufficient_permissions");
        default:
          throw new AssertionError();
      }
    };
    store.db.execSQL(
      "CREATE TRIGGER fail_save BEFORE INSERT ON answers WHEN NEW.body LIKE '%PRIVATE_SAVE%' BEGIN SELECT RAISE(ABORT,'PRIVATE_STORAGE'); END"
    );
    try {
      assertEquals(18, queue(store, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18));
      RecognitionService.testNetwork = () -> false;
      assertFalse(RecognitionService.drain(context, () -> false, false));
      assertTrue(calls.isEmpty());
      assertEquals(18, q.pending());
      assertEquals(0, count("SELECT count(*) FROM diagnostics"));
      RecognitionService.testNetwork = () -> true;
      assertTrue(RecognitionService.drain(context, () -> false, false));
      assertEquals(17, calls.size());
      assertEquals("key", q.paused());
      q.resume();
      assertTrue(RecognitionService.drain(context, () -> false, false));
      assertEquals(18, calls.size());
      assertEquals("key", q.paused());
      waitUntil("acknowledge receipts", () -> count("SELECT count(*) FROM answers") == 0, 12000);
      checkMatrix();
      assertTrue(
        context
          .getSharedPreferences("test", 0)
          .edit()
          .putInt("pid", android.os.Process.myPid())
          .putString("diagnostics", new JSONObject(q.snapshot()).getJSONArray("diagnostics").toString())
          .commit()
      );
    } finally {
      store.db.execSQL("DROP TRIGGER fail_save");
    }
  }

  @Test
  public void afterRestart() throws Exception {
    var prefs = context.getSharedPreferences("test", 0);
    assertNotEquals(android.os.Process.myPid(), prefs.getInt("pid", 0));
    open(false);
    checkMatrix();
    assertEquals(
      prefs.getString("diagnostics", ""),
      new JSONObject(new Requests(store).snapshot()).getJSONArray("diagnostics").toString()
    );
    assertTrue(calls.isEmpty());
    store.db.execSQL("UPDATE targets SET trashed=1,active=0 WHERE page IN ('p-1','p-13')");
    assertTrue(Expiry.purge(store, System.currentTimeMillis(), true));
    assertEquals(0, count("SELECT count(*) FROM diagnostics WHERE page IN ('p-1','p-13')"));
    assertEquals(16, count("SELECT count(*) FROM diagnostics"));
  }
}
