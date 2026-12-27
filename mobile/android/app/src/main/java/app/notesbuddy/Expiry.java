package app.notesbuddy;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Retention is measured from the last move to trash. No RN session is needed. */
public final class Expiry extends Worker {

  static final long RETENTION = TimeUnit.DAYS.toMillis(30);
  static final String NAME = "notesbuddy-trash";

  public Expiry(@NonNull Context context, @NonNull WorkerParameters params) {
    super(context, params);
  }

  private static final String TRASH =
    "(SELECT page AS id,trashed FROM targets WHERE trashed>0 UNION ALL SELECT book,trashed FROM trashed_books)";

  // Set once on pairing. Unlinking must never start a new retention clock.
  static void share(Context context, Store store) throws Exception {
    synchronized (Store.transfers) {
      new Requests(store).transaction(() -> {
        JSONObject doc = new JSONObject(store.read());
        if (!doc.optBoolean("manualTrash")) store.write(doc.put("manualTrash", true).toString());
        return null;
      });
      WorkManager.getInstance(context).cancelUniqueWork(NAME);
    }
  }

  static long nextExpiryStart(Store store) {
    if (store.manualTrash()) return 0;
    return new Requests(store).count("SELECT coalesce(min(trashed),0) FROM " + TRASH);
  }

  static void schedule(Context c, Store store) {
    long next = nextExpiryStart(store);
    if (next == 0) return;
    enqueue(c, next, ExistingWorkPolicy.REPLACE);
  }

  private static void enqueue(Context c, long ts, ExistingWorkPolicy policy) {
    long delay = Math.max(0, ts + RETENTION - System.currentTimeMillis());
    WorkManager.getInstance(c).enqueueUniqueWork(
      NAME,
      policy,
      new OneTimeWorkRequest.Builder(Expiry.class).setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
    );
  }

  @Override
  @NonNull
  public Result doWork() {
    try (Store store = new Store(getApplicationContext())) {
      boolean changed = purge(store, System.currentTimeMillis(), false);
      if (changed) RecognitionService.changed();
      long next = nextExpiryStart(store);
      if (next > 0) enqueue(getApplicationContext(), next, ExistingWorkPolicy.APPEND_OR_REPLACE);
      return Result.success();
    } catch (Exception e) {
      return Result.retry();
    }
  }

  static Set<String> files(JSONObject doc) throws JSONException {
    Set<String> result = new LinkedHashSet<>();
    JSONArray edits = doc.getJSONArray("edits");
    for (int i = 0; i < edits.length(); i++) {
      JSONObject e = edits.getJSONObject(i);
      String key = e.getString("key");
      if (key.endsWith(".original") || key.endsWith(".image") || key.endsWith(".preview")) result.add(
        e.getString("value")
      );
    }
    return result;
  }

  // Keep original identifiers in shared .active and .cover edits. Merge filters
  // tombstones before materialising either field, including from older ZIPs.
  static void compact(JSONObject doc, Set<String> erase) throws JSONException {
    JSONArray edits = doc.getJSONArray("edits"),
      removed = doc.getJSONArray("removed");
    for (int i = 0; i < removed.length(); i++) erase.add(removed.getString(i));
    Set<String> ancestors = new HashSet<>(),
      frames = new HashSet<>(),
      live = new HashSet<>();
    Map<String, String> membership = new HashMap<>();
    for (int i = 0; i < edits.length(); i++) {
      JSONObject e = edits.getJSONObject(i);
      String k = e.getString("key"),
        id = k.substring(0, k.indexOf('.'));
      if (k.endsWith(".frame")) membership.put(id, e.getString("value"));
      if (k.endsWith(".active")) {
        frames.add(id);
        JSONArray parents = e.getJSONArray("parents");
        for (int p = 0; p < parents.length(); p++) ancestors.add(parents.getString(p));
      }
    }
    for (int i = 0; i < edits.length(); i++) {
      JSONObject e = edits.getJSONObject(i);
      String key = e.getString("key");
      if (!key.endsWith(".active") || ancestors.contains(e.getString("id"))) continue;
      JSONArray active = e.getJSONArray("value");
      for (int a = 0; a < active.length(); a++) if (!erase.contains(active.getString(a))) live.add(
        key.substring(0, key.indexOf('.'))
      );
    }
    frames.removeAll(live);
    erase.addAll(frames);
    for (var pair : membership.entrySet()) if (erase.contains(pair.getValue())) erase.add(pair.getKey());
    JSONArray retained = new JSONArray();
    for (int i = 0; i < edits.length(); i++) {
      JSONObject e = edits.getJSONObject(i);
      String k = e.getString("key");
      if (!erase.contains(k.substring(0, k.indexOf('.')))) retained.put(e);
    }
    doc.put("edits", retained).put("removed", new JSONArray(erase));
  }

  static void retire(Store store, Set<String> previous, Set<String> keep) {
    previous.removeAll(keep);
    for (String name : previous)
      store.db.execSQL("INSERT OR IGNORE INTO discarded VALUES(?)", new Object[] { name });
  }

  static void collect(Store store) throws Exception {
    synchronized (Store.transfers) {
      List<String> unused = new ArrayList<>();
      try (var c = store.db.rawQuery("SELECT name FROM discarded", null)) {
        while (c.moveToNext()) unused.add(c.getString(0));
      }
      if (unused.isEmpty()) return;
      new Requests(store).transaction(() -> {
        Set<String> keep = files(new JSONObject(store.read()));
        for (String name : unused) {
          var f = store.file(name);
          if (keep.contains(name) || !f.exists() || f.delete()) store.db.delete(
            "discarded",
            "name=?",
            new String[] { name }
          );
        }
        return null;
      });
    }
  }

  static boolean purge(Store store, long now, boolean all) throws Exception {
    synchronized (Store.transfers) {
      Requests q = new Requests(store);
      boolean changed = q.transaction(() -> {
        if (!all && store.manualTrash()) return false;
        Set<String> erase = new LinkedHashSet<>();
        String where = "trashed>0" + (all ? "" : " AND trashed<=" + (now - RETENTION));
        try (var rows = store.db.rawQuery("SELECT id FROM " + TRASH + " WHERE " + where, null)) {
          while (rows.moveToNext()) erase.add(rows.getString(0));
        }
        if (erase.isEmpty()) return false;
        JSONObject doc = new JSONObject(store.read());
        if (doc.getInt("version") != 2 && doc.getInt("version") != 3) throw new JSONException("version");
        Set<String> before = files(doc);
        JSONArray previous = doc.getJSONArray("removed");
        compact(doc, erase);
        if (doc.getInt("version") == 3) {
          Set<String> fresh = new LinkedHashSet<>(erase);
          for (int i = 0; i < previous.length(); i++) fresh.remove(previous.getString(i));
          JSONObject times = doc.optJSONObject("purged");
          if (times == null) times = new JSONObject();
          for (String id : fresh) times.put(id, now);
          doc.put("purged", times);
        }
        for (String id : erase) {
          if (id.startsWith("p-")) q.discard(id);
          if (id.startsWith("b-")) store.db.delete("trashed_books", "book=?", new String[] { id });
        }
        retire(store, before, files(doc));
        store.write(doc.toString());
        return true;
      });
      collect(store);
      return changed;
    }
  }
}
