package app.notesbuddy;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import java.io.*;
import java.nio.file.Files;
import java.util.regex.Pattern;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SettingsTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void scrollTo(String id) {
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

  @Test
  public void optionalInstructions() throws Exception {
    archive(1, 0, false);
    open(true);
    for (String value : new String[] { "Keep dates", "" }) {
      tap("action-settings");
      scrollTo("general-instructions");
      var field = find("general-instructions");
      if (value.isEmpty()) assertEquals("Keep dates", field.getText());
      else assertTrue(field.getText() == null || field.getText().isEmpty() || field.getText().equals(field.getContentDescription()));
      field.setText(value);
      pause(300);
      scrollTo("save-settings");
      tap("save-settings");
      find("action-settings");
    }
    tap("action-settings");
    scrollTo("general-instructions");
    var cleared = find("general-instructions");
    assertTrue(cleared.getText() == null || cleared.getText().isEmpty() || cleared.getText().equals(cleared.getContentDescription()));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void seedRestart() throws Exception {
    archive(1, 0, false);
    open(true);
    tap("action-settings");
    assertTrue(find("choose-model").getContentDescription().contains("Luna"));
    photo("settings");
    tap("choose-effort");
    photo("efforts");
    tap("effort-none");
    tap("choose-model");
    photo("models");
    tap("model-gpt-6.2-sol");
    tap("choose-effort");
    assertTrue(find("effort-medium").isSelected());
    assertFalse(phone.hasObject(By.res("effort-none")));
    back();
    back();
    tap("action-settings");
    assertTrue(find("choose-model").getContentDescription().contains("Luna"));
    tap("choose-model");
    tap("model-gpt-6.3-astra");
    tap("choose-effort");
    tap("effort-high");
    tap("fast-mode");
    assertTrue(find("fast-mode").isChecked());
    photo("changed");
    scrollTo("save-settings");
    tap("save-settings");
    find("action-settings");
    assertTrue(store.read().contains("gpt-6.3-astra"));
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    tap("action-settings");
    assertTrue(find("choose-model").getContentDescription().contains("Astra"));
    tap("choose-effort");
    assertTrue(find("effort-high").isSelected());
    back();
    assertTrue(find("fast-mode").isChecked());
    back();
    ArchiveModule.testApi = (file, opts) -> {
      calls.add(1);
      assertTrue(opts.contains("gpt-6.3-astra"));
      assertTrue(opts.contains("high"));
      assertTrue(opts.contains("fast"));
      throw new RecognitionIssue(RecognitionIssue.Kind.TIMEOUT);
    };
    tap("card-stack");
    drag("deck-top", .61f, 0);
    waitUntil("timeout", () -> count("SELECT count(*) FROM queue WHERE state='error'") == 1, 6000);
    String saved = Logbook.snapshot(System.currentTimeMillis()).toString();
    assertTrue(saved.contains("TIMEOUT"));
    assertTrue(saved.contains("gpt-6.3-astra"));
    assertTrue(saved.contains("high"));
    assertTrue(saved.contains("\"fast\":true"));
    assertEquals(1, calls.size());
  }

  @Test
  public void rotateMenu() throws Exception {
    open(true);
    tap("action-settings");
    tap("choose-effort");
    int oldWidth = find("effort-low").getVisibleBounds().width();
    phone.setOrientationLeft();
    waitUntil("portrait to landscape", () -> phone.getDisplayWidth() > phone.getDisplayHeight(), 5000);
    assertTrue(phone.wait(Until.hasObject(By.res("effort-low")), 4000));
    waitUntil(
      "open menu relaid out",
      () -> {
        var row = phone.findObject(By.res("effort-low"));
        return row != null && row.getVisibleBounds().width() > oldWidth;
      },
      4500
    );
    photo("wide");
    tap("effort-low");
    phone.setOrientationNatural();
    waitUntil("portrait", () -> phone.getDisplayWidth() < phone.getDisplayHeight(), 5000);
    tap("choose-effort");
    assertTrue(find("effort-low").isSelected());
    back();
    back();
    assertTrue(calls.isEmpty());
  }

  @Test
  public void retention() throws Exception {
    for (int i = 0; i < Logbook.LIMIT + 10; i++) {
      if (i % 64 == 0) Logbook.snapshot(System.currentTimeMillis());
      Logbook.record(Logbook.Event.COMMIT, Logbook.Result.OK);
    }
    var events = Logbook.snapshot(System.currentTimeMillis()).getJSONArray("events");
    assertEquals(Logbook.LIMIT, events.length());
    long t = events.getJSONObject(events.length() - 1).getLong("timeMs");
    assertTrue(Logbook.snapshot(t + Logbook.AGE - 1).getJSONArray("events").length() > 0);
    assertEquals(0, Logbook.snapshot(t + Logbook.AGE).getJSONArray("events").length());
    try {
      Logbook.export(Uri.fromFile(context.getFilesDir()));
      fail("Directory accepted as destination");
    } catch (IOException expected) {}
    Logbook.record(Logbook.Event.START, Logbook.Result.OK);
    assertEquals(1, Logbook.snapshot(System.currentTimeMillis()).getJSONArray("events").length());
  }

  @Test
  public void export() throws Exception {
    new Vault(context).save("PRIVATE_KEY_EXAMPLE");
    edit("settings.prompt", "PRIVATE_PROMPT");
    archive(2, 2, true);
    String raw = store.read().replace("Полевые заметки", "PRIVATE_BOOK").replace("Test 1", "PRIVATE_TEXT");
    store.save(raw, names);
    open(true);
    Logbook.screen("PRIVATE_LABEL");
    Logbook.request(
      "{\"model\":\"PRIVATE_MODEL\",\"reasoning\":{\"effort\":\"PRIVATE_EFFORT\"},\"instructions\":\"PRIVATE_INSTRUCTIONS\"}",
      111,
      RecognitionIssue.service(
        429,
        new JSONObject().put("code", "PRIVATE_CODE").put("message", "PRIVATE_SERVER")
      ),
      429
    );
    Logbook.request(
      "{\"model\":\"gpt-6-luna\",\"instructions\":\"PRIVATE_PROMPT\"}",
      121,
      new RecognitionIssue(RecognitionIssue.Kind.CONNECT),
      0
    );
    var scan = new Logbook.Scan();
    scan.stage(ScanGate.Stage.DARK);
    scan.stage(ScanGate.Stage.EDGES);
    scan.stage(ScanGate.Stage.SHOT_ERROR);
    tap("action-settings");
    scrollTo("export-logs");
    photo("location");
    tap("export-logs");
    BySelector save = By.text(Pattern.compile("(?iu)save|сохранить"));
    assertTrue(phone.wait(Until.hasObject(save), 6000));
    back();
    find("export-logs");
    tap("export-logs");
    var confirm = phone.wait(Until.findObject(save), 6000);
    assertNotNull(confirm);
    photo("picker");
    confirm.click();
    find("export-logs");
    waitUntil("saved", () -> logContains("LOG_EXPORT", "OK"), 5000);
    assertTrue(logContains("LOG_EXPORT", "CANCEL"));
    File file = new File(context.getCacheDir(), "check.json");
    Logbook.export(Uri.fromFile(file));
    String json = new String(Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
    assertFalse(json.contains("PRIVATE"));
    assertFalse(json.contains(images.get(0)));
    assertFalse(json.contains(context.getFilesDir().getPath()));
    assertTrue(json.contains("CONNECT"));
    assertTrue(json.contains("SHOT_ERROR"));
    assertTrue(json.contains("429"));
    assertTrue(json.contains("gpt-6-luna"));
    assertTrue(new JSONObject(json).getJSONArray("events").length() > 0);
    assertTrue(calls.isEmpty());
  }

  boolean logContains(String event, String result) {
    try {
      var events = Logbook.snapshot(System.currentTimeMillis()).getJSONArray("events");
      for (int i = 0; i < events.length(); i++) {
        var e = events.getJSONObject(i);
        if (event.equals(e.getString("event")) && result.equals(e.getString("result"))) return true;
      }
      return false;
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }
}
