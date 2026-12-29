package app.notesbuddy;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Durable queue. Sent attempts are never converted back into waiting requests. */
final class Requests {

  final SQLiteDatabase db;

  Requests(Store store) {
    db = store.db;
  }

  static void init(SQLiteDatabase db) {
    db.beginTransaction();
    try {
      createTables(db);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  private static void createTables(SQLiteDatabase db) {
    // Publish the projection in the very same transaction as the change log.
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS targets (page TEXT PRIMARY KEY, version TEXT NOT NULL, image TEXT NOT NULL, active INTEGER, ready INTEGER, trashed INTEGER)"
    );
    db.execSQL("CREATE TABLE IF NOT EXISTS trashed_books (book TEXT PRIMARY KEY, trashed INTEGER NOT NULL)");
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS queue (seq INTEGER PRIMARY KEY AUTOINCREMENT, attempt TEXT UNIQUE NOT NULL, page TEXT NOT NULL, version TEXT NOT NULL, image TEXT NOT NULL, model TEXT NOT NULL, options TEXT NOT NULL, state TEXT NOT NULL, message TEXT NOT NULL DEFAULT '', UNIQUE(page,version))"
    );
    // A waiting job uses the orientation at the time of the user's request.
    // Existing jobs already point to their final pixels, so their default is 0.
    try (var schema = db.rawQuery("SELECT * FROM queue LIMIT 0", null)) {
      if (schema.getColumnIndex("turns") < 0) db.execSQL(
        "ALTER TABLE queue ADD COLUMN turns INTEGER NOT NULL DEFAULT 0 CHECK(turns BETWEEN 0 AND 3)"
      );
    }
    // NULL identifies pre-feature jobs. Never add a paid call to an old request.
    try (var schema = db.rawQuery("SELECT * FROM queue LIMIT 0", null)) {
      if (schema.getColumnIndex("find_number") < 0) {
        db.execSQL("ALTER TABLE queue ADD COLUMN find_number INTEGER CHECK(find_number IN (0,1))");
        if (schema.getColumnIndex("detected") < 0) {
          db.execSQL("ALTER TABLE queue ADD COLUMN number_book TEXT");
          db.execSQL("ALTER TABLE queue ADD COLUMN detected TEXT");
        } else {
          // Preserve receipts from the earlier prototype without dispatching any new requests.
          db.execSQL("UPDATE queue SET find_number=0 WHERE number_mode IS NOT NULL");
        }
      }
    }
    db.execSQL("CREATE TABLE IF NOT EXISTS answers (attempt TEXT PRIMARY KEY, body TEXT NOT NULL)");
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS progress (id INTEGER PRIMARY KEY, total INTEGER DEFAULT 0, done INTEGER DEFAULT 0, paused TEXT DEFAULT '', resumed INTEGER DEFAULT 0)"
    );
    db.execSQL("INSERT OR IGNORE INTO progress(id) VALUES(1)");
    // Additive migration. A 0.1.12 job has no reliable start time or status.
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS diagnostics (attempt TEXT PRIMARY KEY, page TEXT NOT NULL, version TEXT NOT NULL, started INTEGER, model TEXT NOT NULL, kind TEXT, http INTEGER, code TEXT, reply TEXT)"
    );
    db.execSQL("CREATE INDEX IF NOT EXISTS diagnostics_page ON diagnostics(page,version)");
  }

  private void beginDiagnostic(String id, Long started) {
    // Legacy and imported values need not be trusted model names.
    db.execSQL(
      "INSERT OR IGNORE INTO diagnostics(attempt,page,version,model,started) SELECT attempt,page,version," +
        "CASE WHEN model IN ('gpt-6-luna','gpt-6.2-sol','gpt-6.1-sol','gpt-6.3-astra','gpt-6.2-astra') THEN model ELSE '' END,? FROM queue WHERE attempt=?",
      new Object[] { started, id }
    );
  }

  private void record(String id, RecognitionIssue issue, String reply) {
    beginDiagnostic(id, null);
    db.execSQL(
      "UPDATE diagnostics SET kind=?,http=COALESCE(NULLIF(?,0),http),code=?,reply=? WHERE attempt=?",
      new Object[] { issue.kind.name(), issue.http, issue.code, reply, id }
    );
  }

  interface Task<T> {
    T run() throws Exception;
  }

  <T> T transaction(Task<T> task) throws Exception {
    db.beginTransaction();
    try {
      T out = task.run();
      db.setTransactionSuccessful();
      return out;
    } finally {
      db.endTransaction();
    }
  }

  long count(String sql, String... args) {
    return DatabaseUtils.longForQuery(db, sql, args);
  }

  int pending() {
    return (int) count("SELECT count(*) FROM queue WHERE state IN ('waiting','sending','numbering')");
  }

  String paused() {
    return DatabaseUtils.stringForQuery(db, "SELECT paused FROM progress WHERE id=1", null);
  }

  void pause(String reason) {
    db.execSQL("UPDATE progress SET paused=? WHERE id=1", new Object[] { reason });
  }

  void resume() {
    db.execSQL(
      "UPDATE progress SET paused='',resumed=? WHERE id=1",
      new Object[] { System.currentTimeMillis() }
    );
  }

  void recover(long userStoppedAt) throws Exception {
    transaction(() -> {
      // The OCR receipt is already durable. Never replay an interrupted decision.
      completeNumbers(null, null);
      int lost = (int) count("SELECT count(*) FROM queue WHERE state='sending'");
      if (lost > 0) {
        db.execSQL(
          "UPDATE diagnostics SET kind='UNCONFIRMED' WHERE attempt IN (SELECT attempt FROM queue WHERE state='sending')"
        );
        db.execSQL(
          "UPDATE queue SET state='error', options='',message='Нет подтверждения ответа' WHERE state='sending'"
        );
        db.execSQL("UPDATE progress SET done=done+? WHERE id=1", new Object[] { lost });
      }
      if (pending() > 0 && userStoppedAt > count("SELECT resumed FROM progress WHERE id=1")) pause("user");
      return null;
    });
  }

  // Called only within the Store transaction. Receiving/received requests belong
  // to their old versions and survive a correction, resplit or temporary trash.
  void publish(JSONArray targets) throws Exception {
    db.delete("targets", null, null);
    db.delete("trashed_books", null, null);
    var eligible = new HashMap<String, String>();
    try (var add = db.compileStatement("INSERT INTO targets VALUES(?,?,?,?,?,?)")) {
      for (int i = 0; i < targets.length(); i++) {
        var row = targets.getJSONArray(i);
        if (row.length() == 2 && row.getString(0).startsWith("b-")) {
          db.execSQL(
            "INSERT INTO trashed_books VALUES(?,?)",
            new Object[] { row.getString(0), row.getLong(1) }
          );
          continue;
        }
        for (int k = 0; k < 3; k++) add.bindString(k + 1, row.getString(k));
        for (int k = 3; k < 6; k++) add.bindLong(k + 1, row.getLong(k));
        add.executeInsert();
        if (!row.isNull(6)) eligible.put(row.getString(0), row.getString(6));
      }
    }
    // Invalidate in-flight numbers on a move, a manual edit (including
    // clearing), a changed scan, a cover selection or trash, even if undone.
    try (var jobs = db.rawQuery("SELECT attempt,page,number_book FROM queue WHERE find_number=1", null)) {
      while (jobs.moveToNext()) {
        if (!jobs.getString(2).equals(eligible.get(jobs.getString(1)))) {
          db.execSQL(
            "UPDATE queue SET find_number=0,detected=NULL WHERE attempt=?",
            new Object[] { jobs.getString(0) }
          );
        }
      }
    }
    db.execSQL("UPDATE queue SET find_number=0,detected=NULL WHERE find_number=1 AND NOT " + ELIGIBLE);
    reconcile();
    db.execSQL(
      "DELETE FROM diagnostics WHERE NOT EXISTS(SELECT 1 FROM targets t WHERE t.page=diagnostics.page)"
    );
  }

  private static final String ELIGIBLE =
    "EXISTS(SELECT 1 FROM targets t WHERE t.page=queue.page AND t.version=queue.version AND t.image=queue.image AND t.active=1 AND t.ready!=1)";

  void reconcile() {
    int obsolete = db.delete("queue", "state='waiting' AND NOT " + ELIGIBLE, null);
    if (obsolete != 0) db.execSQL(
      "UPDATE progress SET total=MAX(done,total-?) WHERE id=1",
      new Object[] { obsolete }
    );
    db.delete(
      "queue",
      "state='error' AND NOT EXISTS(SELECT 1 FROM targets t WHERE t.page=queue.page AND t.version=queue.version AND t.ready!=1)",
      null
    );
  }

  int enqueue(JSONArray items, long revision) throws Exception {
    return transaction(() -> {
      if (count("SELECT revision FROM metadata WHERE id=1") != revision) return -1;
      int before = pending(),
        added = 0;
      for (int i = 0; i < items.length(); i++) {
        var row = items.getJSONObject(i);
        String page = row.getString("page"),
          version = row.getString("version"),
          image = row.getString("image");
        String previous = row.optString("expectedAttempt");
        // Store.commit advances the archive revision on every partial answer.
        // Queue state can change independently, so match the exact failed attempt too.
        String ready = row.optString("expectedReply").isEmpty() ? "0" : "2";
        if (
          count(
            "SELECT count(*) FROM targets WHERE page=? AND version=? AND image=? AND active=1 AND ready=?",
            page,
            version,
            image,
            ready
          ) ==
          0
        ) continue;
        if (
          !previous.isEmpty() &&
          db.delete(
            "queue",
            "page=? AND version=? AND state='error' AND attempt=?",
            new String[] { page, version, previous }
          ) !=
          1
        ) continue;
        JSONObject opts = row.getJSONObject("options");
        if (opts.has("input") || opts.has("apiKey")) throw new IOException("Неверные параметры запроса");
        db.execSQL(
          "INSERT OR IGNORE INTO queue(attempt,page,version,image,model,options,state,turns,find_number,number_book) VALUES(?,?,?,?,?,?,'waiting',?,?,?)",
          new Object[] {
            UUID.randomUUID().toString(),
            page,
            version,
            image,
            opts.getString("model"),
            opts.toString(),
            row.optInt("turns", 0),
            row.has("findNumber") ? (row.getBoolean("findNumber") ? 1 : 0) : null,
            row.optString("book"),
          }
        );
        added += count("SELECT changes()");
      }
      if (added > 0) {
        if (before == 0) db.execSQL("UPDATE progress SET total=0,done=0 WHERE id=1");
        db.execSQL("UPDATE progress SET total=total+? WHERE id=1", new Object[] { added });
        if (!"key".equals(paused())) resume();
      }
      return added;
    });
  }

  static final class Attempt {

    final String id, image, options;
    final int turns;

    Attempt(String id, String image, String options, int turns) {
      this.id = id;
      this.image = image;
      this.options = options;
      this.turns = turns;
    }
  }

  Attempt take() throws Exception {
    return transaction(() -> {
      if (
        !paused().isEmpty() || count("SELECT count(*) FROM queue WHERE state IN ('sending','numbering')") != 0
      ) return null;
      try (
        var row = db.rawQuery(
          "SELECT attempt,image,options,turns FROM queue WHERE state='waiting' AND " +
            ELIGIBLE +
            " ORDER BY seq LIMIT 1",
          null
        )
      ) {
        if (!row.moveToFirst()) return null;
        Attempt attempt = new Attempt(row.getString(0), row.getString(1), row.getString(2), row.getInt(3));
        db.execSQL("UPDATE queue SET state='sending' WHERE attempt=?", new Object[] { attempt.id });
        beginDiagnostic(attempt.id, System.currentTimeMillis());
        return attempt;
      }
    });
  }

  void offline(Attempt a) throws Exception {
    // Only before a connection was established. Never requeue an uncertain delivery.
    transaction(() -> {
      db.delete("diagnostics", "attempt=?", new String[] { a.id });
      db.execSQL(
        "UPDATE queue SET state='waiting' WHERE state='sending' AND attempt=?",
        new Object[] { a.id }
      );
      reconcile();
      return null;
    });
  }

  boolean finish(Attempt a, Vault.Reply reply, RecognitionIssue issue) throws Exception {
    return transaction(() -> {
      if (count("SELECT count(*) FROM queue WHERE attempt=? AND state='sending'", a.id) == 0) return false;
      if (issue == null) {
        db.execSQL("INSERT INTO answers VALUES(?,?)", new Object[] { a.id, reply.body });
        db.execSQL(
          "UPDATE diagnostics SET http=NULLIF(?,0) WHERE attempt=?",
          new Object[] { reply.status, a.id }
        );
        db.execSQL(
          "UPDATE queue SET options='',state='numbering' WHERE attempt=? AND find_number=1",
          new Object[] { a.id }
        );
        if (count("SELECT changes()") == 1) return true;
      } else {
        record(a.id, issue, null);
        if (issue.pause()) pause("key");
      }
      db.execSQL(
        "UPDATE queue SET options='',state=?,message='' WHERE attempt=?",
        new Object[] { issue == null ? "received" : "error", a.id }
      );
      db.execSQL("UPDATE progress SET done=done+1 WHERE id=1");
      reconcile();
      return false;
    });
  }

  // Only a still-pending decision can publish its result. Stop and crash
  // recovery release the same receipt without accepting a late number.
  private void completeNumbers(String id, String number) {
    if (number != null) db.execSQL(
      "UPDATE queue SET detected=? WHERE state='numbering' AND find_number=1 AND attempt=?",
      new Object[] { number, id }
    );
    db.execSQL(
      "UPDATE queue SET state='received' WHERE state='numbering' AND (? IS NULL OR attempt=?)",
      new Object[] { id, id }
    );
    long done = count("SELECT changes()");
    if (done > 0) db.execSQL("UPDATE progress SET done=done+? WHERE id=1", new Object[] { done });
  }

  boolean mayDetect(Attempt a) {
    return (
      count("SELECT count(*) FROM queue WHERE attempt=? AND state='numbering' AND find_number=1", a.id) == 1
    );
  }

  void numberResult(Attempt a, String number) throws Exception {
    try {
      transaction(() -> {
        completeNumbers(a.id, number);
        return null;
      });
    } catch (android.database.sqlite.SQLiteException failure) {
      if (number == null) throw failure;
      releaseNumbers();
    }
  }

  void releaseNumbers() throws Exception {
    transaction(() -> {
      completeNumbers(null, null);
      return null;
    });
  }

  void stop() throws Exception {
    transaction(() -> {
      db.delete("queue", "state='waiting'", null);
      db.execSQL("UPDATE queue SET find_number=0 WHERE state='sending' AND find_number=1");
      completeNumbers(null, null);
      db.execSQL("UPDATE progress SET total=done+?,paused='' WHERE id=1", new Object[] { pending() });
      return null;
    });
  }

  // Ack is atomic with committing parsed Markdown to the version being answered.
  void ack(String id, boolean ok, String outcome, String reply) {
    if (
      id == null ||
      id.isEmpty() ||
      count("SELECT count(*) FROM queue WHERE attempt=? AND state='received'", id) == 0
    ) return;
    db.delete("answers", "attempt=?", new String[] { id });
    var issue = ok && "OK".equals(outcome) ? null : RecognitionIssue.parsed(outcome);
    if (ok) {
      if (issue != null && RecognitionIssue.partial(issue.kind) && !reply.isEmpty()) record(id, issue, reply);
      else db.delete("diagnostics", "attempt=?", new String[] { id });
      db.delete("queue", "attempt=? AND state='received'", new String[] { id });
    } else {
      record(id, issue, null);
      db.execSQL(
        "UPDATE queue SET state='error',message='' WHERE attempt=? AND state='received'",
        new Object[] { id }
      );
      reconcile();
    }
  }

  void discard(String page) {
    int waiting = (int) count("SELECT count(*) FROM queue WHERE page=? AND state='waiting'", page);
    int sending = (int) count(
      "SELECT count(*) FROM queue WHERE page=? AND state IN ('sending','numbering')",
      page
    );
    db.delete("answers", "attempt IN (SELECT attempt FROM queue WHERE page=?)", new String[] { page });
    db.delete("queue", "page=?", new String[] { page });
    db.delete("targets", "page=?", new String[] { page });
    db.delete("diagnostics", "page=?", new String[] { page });
    db.execSQL("UPDATE progress SET total=MAX(done,total-?) WHERE id=1", new Object[] { waiting + sending });
  }

  JSONObject progress() throws JSONException {
    try (var c = db.rawQuery("SELECT total,done,paused FROM progress WHERE id=1", null)) {
      c.moveToFirst();
      return new JSONObject()
        .put("total", c.getInt(0))
        .put("done", c.getInt(1))
        .put("paused", c.getString(2));
    }
  }

  String snapshot() throws Exception {
    return transaction(() -> {
      JSONObject out = progress();
      JSONArray rows = new JSONArray();
      try (
        var c = db.rawQuery(
          "SELECT attempt,page,version,image,model,CASE WHEN state='numbering' THEN 'sending' ELSE state END AS state,message FROM queue ORDER BY seq",
          null
        )
      ) {
        while (c.moveToNext()) {
          JSONObject item = new JSONObject();
          for (int i = 0; i < c.getColumnCount(); i++) item.put(c.getColumnName(i), c.getString(i));
          rows.put(item);
        }
      }
      try (
        var c = db.rawQuery(
          "SELECT a.attempt,a.body,q.find_number,q.detected FROM answers a JOIN queue q ON q.attempt=a.attempt WHERE q.state='received' ORDER BY a.rowid LIMIT 1",
          null
        )
      ) {
        if (c.moveToFirst()) out.put(
          "inbox",
          new JSONObject()
            .put("attempt", c.getString(0))
            .put("body", c.getString(1))
            .put("separate", !c.isNull(2))
            .put("detected", c.getString(3))
        );
      }
      JSONArray diagnostics = new JSONArray();
      try (
        var c = db.rawQuery(
          "SELECT d.attempt,d.page,d.version,d.model,d.kind,d.code,d.reply,d.http,d.started FROM diagnostics d JOIN targets t ON t.page=d.page AND t.version=d.version LEFT JOIN queue q ON q.attempt=d.attempt WHERE q.state='error' OR (d.reply IS NOT NULL AND t.ready=2)",
          null
        )
      ) {
        while (c.moveToNext()) {
          var row = new JSONObject();
          for (int i = 0; i < c.getColumnCount(); i++) if (!c.isNull(i)) row.put(
            c.getColumnName(i),
            i < 7 ? (Object) c.getString(i) : c.getLong(i)
          );
          diagnostics.put(row);
        }
      }
      return out.put("jobs", rows).put("diagnostics", diagnostics).toString();
    });
  }
}
