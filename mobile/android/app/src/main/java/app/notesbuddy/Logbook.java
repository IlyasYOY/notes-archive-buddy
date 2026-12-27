package app.notesbuddy;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Device-local diagnostics. The only producers accept closed codes and scalar metrics.
 * Never read logcat, the archive, or queue bodies when building a report. */
final class Logbook {

  enum Event {
    START,
    VIEW,
    SCAN,
    CAPTURE,
    IMPORT,
    COMMIT,
    PURGE,
    BACKUP,
    RESTORE,
    QUEUE,
    PAUSE,
    RESUME,
    OFFLINE,
    REQUEST,
    RESPONSE,
    LOG_EXPORT,
  }

  enum Screen {
    shelf,
    book,
    stack,
    recent,
    photoPicker,
    trash,
    quick,
    settings,
    create,
    edit,
    review,
    history,
    page,
    scan,
  }

  enum Result {
    OK,
    CANCEL,
    FAILED,
    STOPPED,
    SENT,
    UNAVAILABLE,
  }

  static final int LIMIT = 1024;
  static final long AGE = TimeUnit.DAYS.toMillis(7);
  private static final Set<String> MODELS = Set.of(
    "gpt-6-luna",
    "gpt-6.2-sol",
    "gpt-6.1-sol",
    "gpt-6.3-astra",
    "gpt-6.2-astra"
  );
  private static final Set<String> EFFORTS = Set.of("none", "low", "medium", "high", "xhigh", "max");
  private static final ThreadPoolExecutor writer = new ThreadPoolExecutor(
    1,
    1,
    0,
    TimeUnit.SECONDS,
    new ArrayBlockingQueue<>(256)
  );
  private static Application app;
  private static SQLiteDatabase database;

  private Logbook() {}

  static void start(Application application) {
    app = application;
    record(Event.START, Result.OK);
  }

  private static SQLiteDatabase db() {
    if (database == null) {
      var file = new File(app.getNoBackupFilesDir(), "buddy-diagnostics.db");
      SQLiteDatabase d = SQLiteDatabase.openOrCreateDatabase(file, null);
      try {
        d.execSQL("CREATE TABLE IF NOT EXISTS events(at INTEGER NOT NULL, entry TEXT NOT NULL)");
        try (var result = d.rawQuery("PRAGMA secure_delete=ON", null)) {
          result.moveToFirst();
        }
        database = d;
      } catch (RuntimeException e) {
        d.close();
        throw e;
      }
    }
    return database;
  }

  private static void trim(SQLiteDatabase d, long now) {
    d.execSQL("DELETE FROM events WHERE at<=? OR at>?", new Object[] { now - AGE, now });
    d.execSQL(
      "DELETE FROM events WHERE rowid IN (SELECT rowid FROM events ORDER BY at DESC,rowid DESC LIMIT -1 OFFSET " +
        LIMIT +
        ")"
    );
  }

  private interface Details {
    void fill(JSONObject entry) throws JSONException;
  }

  private static void add(Event event, Enum<?> result, Details details) {
    long time = System.currentTimeMillis();
    try {
      writer.execute(() -> {
        try {
          var item = new JSONObject()
            .put("timeMs", time)
            .put("event", event.name())
            .put("result", result.name());
          if (details != null) details.fill(item);
          String line = item.toString();
          if (line.length() > 768) return;
          SQLiteDatabase d = db();
          d.beginTransaction();
          try {
            d.execSQL("INSERT INTO events VALUES(?,?)", new Object[] { time, line });
            trim(d, System.currentTimeMillis());
            d.setTransactionSuccessful();
          } finally {
            d.endTransaction();
          }
        } catch (Exception ignored) {
          // Diagnostics must never prevent capturing, storing or opening a sheet.
        }
      });
    } catch (RejectedExecutionException ignored) {
      // Under sustained I/O pressure drop a diagnostic, never block the caller.
    }
  }

  static void record(Event event, Result result) {
    add(event, result, null);
  }

  static void screen(String name) {
    try {
      add(Event.VIEW, Screen.valueOf(name), null);
    } catch (IllegalArgumentException | NullPointerException ignored) {}
  }

  static void response(String outcome) {
    add(Event.RESPONSE, "OK".equals(outcome) ? Result.OK : RecognitionIssue.parsed(outcome).kind, null);
  }

  static void request(String options, long ms, RecognitionIssue problem, int status) {
    // Parse before submitting work so a queued event cannot retain a prompt.
    try {
      JSONObject input = new JSONObject(options),
        reasoning = input.optJSONObject("reasoning");
      String model = input.optString("model"),
        effort = reasoning == null ? "" : reasoning.optString("effort");
      boolean fast = "fast".equals(input.optString("service_tier"));
      add(Event.REQUEST, problem == null ? Result.SENT : problem.kind, item -> {
        if (MODELS.contains(model)) item.put("model", model);
        if (EFFORTS.contains(effort)) item.put("reasoning", effort);
        item.put("fast", fast).put("durationMs", Math.max(ms, 0));
        if (status >= 100 && status <= 599) item.put("http", status);
        if (problem != null && !problem.code.isEmpty()) item.put("code", problem.code);
      });
    } catch (JSONException | RuntimeException ignored) {}
  }

  // Count stage transitions in one capture, not every frame.
  static final class Scan {

    private final EnumMap<ScanGate.Stage, Integer> visits = new EnumMap<>(ScanGate.Stage.class);
    private long start;

    void stage(ScanGate.Stage s) {
      if (visits.isEmpty()) start = SystemClock.elapsedRealtime();
      visits.merge(s, 1, Integer::sum);
      if (s == ScanGate.Stage.SAVED) finish(Result.OK);
      if (s == ScanGate.Stage.CAMERA_ERROR || s == ScanGate.Stage.SHOT_ERROR) finish(Result.FAILED);
    }

    void finish(Result result) {
      if (visits.isEmpty()) return;
      var counts = new EnumMap<>(visits);
      visits.clear();
      long elapsed = SystemClock.elapsedRealtime() - start;
      add(Event.SCAN, result, item -> {
        var stages = new JSONObject();
        for (var pair : counts.entrySet()) stages.put(pair.getKey().name(), pair.getValue());
        item.put("durationMs", elapsed).put("stages", stages);
      });
    }
  }

  static JSONObject snapshot(long now) throws Exception {
    return writer
      .submit(() -> {
        SQLiteDatabase d = db();
        trim(d, now);
        var list = new JSONArray();
        try (var c = d.rawQuery("SELECT entry FROM events ORDER BY at,rowid", null)) {
          while (c.moveToNext()) list.put(new JSONObject(c.getString(0)));
        }
        return new JSONObject()
          .put("schema", 1)
          .put("exportedAtMs", now)
          .put("version", app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName)
          .put("android", Build.VERSION.RELEASE)
          .put("api", Build.VERSION.SDK_INT)
          .put("deviceModel", Build.MODEL)
          .put("events", list);
      })
      .get(10, TimeUnit.SECONDS);
  }

  static void export(Uri uri) throws Exception {
    String json = snapshot(System.currentTimeMillis()).toString(2);
    try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
      if (out == null) throw new IOException();
      out.write(json.getBytes(StandardCharsets.UTF_8));
    }
  }
}
