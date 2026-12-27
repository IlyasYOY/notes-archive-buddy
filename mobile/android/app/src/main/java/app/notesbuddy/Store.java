package app.notesbuddy;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.json.*;

final class Store implements AutoCloseable {

  @Override
  public void close() {
    db.close();
  }

  private final Context context;
  final File media;
  final SQLiteDatabase db;
  private final Map<String, CachedFile> wifiHashes = new HashMap<>();

  private static final class CachedFile {

    final long modified, size;
    final String hash;

    CachedFile(File file) throws Exception {
      modified = file.lastModified();
      size = file.length();
      hash = WifiProtocol.digest(file);
    }
  }

  // Only used on the serial Wi-Fi lane. Content is immutable by name.
  JSONObject inventory(Set<String> names) throws Exception {
    wifiHashes.keySet().retainAll(names);
    JSONObject result = new JSONObject();
    for (String name : names) {
      File source = file(name);
      CachedFile entry = wifiHashes.get(name);
      if (entry == null || entry.modified != source.lastModified() || entry.size != source.length()) {
        if (!source.isFile() || source.length() == 0) throw new IOException();
        entry = new CachedFile(source);
        wifiHashes.put(name, entry);
      }
      result.put(name, new JSONObject().put("size", entry.size).put("hash", entry.hash));
    }
    return result;
  }

  // A ZIP reads an immutable revision. No media reclamation may run while its
  // files are being streamed. Appending new scans is independent of that lock.
  static final Object transfers = new Object();
  private static final int MB = 1024 * 1024;

  Store(Context c) {
    context = c;
    media = new File(c.getFilesDir(), "scans");
    media.mkdirs();
    db = c.openOrCreateDatabase("archive.db", 0, null);
    db.execSQL("CREATE TABLE IF NOT EXISTS library (id INTEGER PRIMARY KEY, data TEXT NOT NULL)");
    db.execSQL("CREATE TABLE IF NOT EXISTS metadata (id INTEGER PRIMARY KEY, revision INTEGER NOT NULL)");
    db.execSQL("INSERT OR IGNORE INTO metadata VALUES(1,0)");
    db.execSQL("CREATE TABLE IF NOT EXISTS discarded (name TEXT PRIMARY KEY)");
    db.execSQL("CREATE TABLE IF NOT EXISTS shared_archive (enabled INTEGER PRIMARY KEY)");
    db.execSQL("CREATE TABLE IF NOT EXISTS wifi_stage (name TEXT PRIMARY KEY)");
    Requests.init(db);
  }

  File file(String name) throws IOException {
    if (!name.matches("[a-f0-9-]{36}\\.(png|jpg|heic)")) throw new IOException("Неверное имя файла");
    return new File(media, name);
  }

  // Split JSON into UTF-8 chunks to stay within Android's CursorWindow.
  String read() {
    StringBuilder b = new StringBuilder();
    try (var rows = db.rawQuery("SELECT data FROM library ORDER BY id", null)) {
      while (rows.moveToNext()) b.append(rows.getString(0));
    }
    return b.toString();
  }

  boolean manualTrash() {
    return android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM shared_archive", null) > 0;
  }

  long revision() {
    return android.database.DatabaseUtils.longForQuery(db, "SELECT revision FROM metadata WHERE id=1", null);
  }

  Set<String> staged() {
    Set<String> names = new HashSet<>();
    try (var c = db.rawQuery("SELECT name FROM wifi_stage", null)) {
      while (c.moveToNext()) names.add(c.getString(0));
    }
    return names;
  }

  void finishStaging() throws Exception {
    synchronized (transfers) {
      new Requests(this).transaction(() -> {
        db.execSQL("INSERT OR IGNORE INTO discarded SELECT name FROM wifi_stage");
        db.delete("wifi_stage", null, null);
        return null;
      });
      Expiry.collect(this);
    }
  }

  String snapshot() throws Exception {
    return new Requests(this).transaction(() ->
      new JSONObject().put("revision", revision()).put("json", read()).toString()
    );
  }

  private void requireFiles(JSONArray names) throws Exception {
    for (int i = 0; i < names.length(); i++) if (
      file(names.getString(i)).length() == 0
    ) throw new IOException("Не найден скан");
  }

  void write(String json) {
    if (json.contains("\"manualTrash\"")) {
      try {
        if (new JSONObject(json).optBoolean("manualTrash")) db.execSQL(
          "INSERT OR IGNORE INTO shared_archive VALUES(1)"
        );
      } catch (JSONException e) {
        throw new IllegalArgumentException(e);
      }
    }
    db.delete("library", null, null);
    for (int start = 0; start < json.length(); ) {
      int end = Math.min(start + 128000, json.length());
      if (Character.isHighSurrogate(json.charAt(end - 1))) end--;
      db.execSQL("INSERT INTO library(data) VALUES(?)", new Object[] { json.substring(start, end) });
      start = end;
    }
    db.execSQL("UPDATE metadata SET revision=revision+1 WHERE id=1");
  }

  void save(String json, JSONArray names) throws Exception {
    requireFiles(names);
    new Requests(this).transaction(() -> {
      write(json);
      return null;
    });
  }

  long commit(long expected, String json, JSONArray names, JSONArray targets, String attempt, boolean parsed)
    throws Exception {
    return commit(expected, json, names, targets, attempt, parsed, new JSONArray());
  }

  long commit(
    long expected,
    String json,
    JSONArray names,
    JSONArray targets,
    String attempt,
    boolean parsed,
    JSONArray obsolete
  ) throws Exception {
    return commit(expected, json, names, targets, attempt, parsed, obsolete, "", "");
  }

  long commit(
    long expected,
    String json,
    JSONArray names,
    JSONArray targets,
    String attempt,
    boolean parsed,
    JSONArray obsolete,
    String outcome,
    String reply
  ) throws Exception {
    Requests q = new Requests(this);
    long result = q.transaction(() -> {
      if (expected != revision()) return -1L;
      requireFiles(names);
      write(json);
      // Imported tombstones must also retire any local response in flight.
      try (var c = db.rawQuery("SELECT DISTINCT page FROM queue", null)) {
        Set<String> retained = new HashSet<>();
        for (int i = 0; i < targets.length(); i++) retained.add(targets.getJSONArray(i).getString(0));
        List<String> dropped = new ArrayList<>();
        while (c.moveToNext()) if (!retained.contains(c.getString(0))) dropped.add(c.getString(0));
        for (String id : dropped) q.discard(id);
      }
      for (int i = 0; i < obsolete.length(); i++) {
        String name = obsolete.getString(i);
        file(name);
        db.execSQL("INSERT OR IGNORE INTO discarded VALUES(?)", new Object[] { name });
      }
      q.publish(targets);
      q.ack(attempt, parsed, outcome, reply);
      return revision();
    });
    if (result != -1) {
      // The archive transaction is already committed. A scheduler or file
      // cleanup failure must not make the camera capture that frame twice.
      try {
        Expiry.schedule(context, this);
        if (obsolete.length() > 0) Expiry.collect(this);
      } catch (Exception ignored) {}
    }
    return result;
  }

  static String copy(InputStream from, OutputStream to, long limit) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    byte[] buf = new byte[65536];
    for (int n; (n = from.read(buf)) != -1; ) {
      if ((limit -= n) < 0) throw new IOException("Превышен размер файла");
      md.update(buf, 0, n);
      to.write(buf, 0, n);
    }
    return android.util.Base64.encodeToString(md.digest(), 2);
  }

  File photo(Uri uri) throws Exception {
    File out = file(UUID.randomUUID() + ".jpg");
    try (var in = context.getContentResolver().openInputStream(uri); var dest = new FileOutputStream(out)) {
      copy(in, dest, 32L * MB);
      dest.getFD().sync();
    } catch (Exception e) {
      out.delete();
      throw e;
    }
    return out;
  }

  void exportTo(Uri uri, JSONArray names) throws Exception {
    synchronized (transfers) {
      exportTo(uri, names, read());
    }
  }

  void exportSnapshot(Uri uri) throws Exception {
    synchronized (transfers) {
      String snapshot = read();
      exportTo(uri, new JSONArray(Expiry.files(new JSONObject(snapshot))), snapshot);
    }
  }

  private void exportTo(Uri uri, JSONArray names, String snapshot) throws Exception {
    try (
      var zip = new ZipOutputStream(
        new BufferedOutputStream(context.getContentResolver().openOutputStream(uri, "wt"))
      )
    ) {
      JSONObject sums = new JSONObject();
      for (int i = 0; i < names.length(); i++) {
        String name = names.getString(i);
        zip.putNextEntry(new ZipEntry(name));
        try (var in = new FileInputStream(file(name))) {
          sums.put(name, copy(in, zip, 80L * MB));
        }
        zip.closeEntry();
      }
      zip.putNextEntry(new ZipEntry("archive.json"));
      zip.write(
        new JSONObject()
          .put("hashes", sums)
          .put("library", new JSONObject(snapshot))
          .toString()
          .getBytes("UTF-8")
      );
      zip.closeEntry();
    }
  }

  // No archive path is trusted. Validate all entries before adopting immutable
  // files. The UI commits merged metadata in a single SQLite transaction.
  String restore(Uri uri) throws Exception {
    Map<String, File> temp = new HashMap<>();
    try (
      var zip = new ZipInputStream(new BufferedInputStream(context.getContentResolver().openInputStream(uri)))
    ) {
      Map<String, String> sums = new HashMap<>();
      JSONObject meta = null;
      for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
        String name = e.getName();
        if (name.equals("archive.json") && meta == null) {
          var data = new ByteArrayOutputStream();
          copy(zip, data, 32L * MB);
          meta = new JSONObject(data.toString("UTF-8"));
        } else {
          file(name);
          if (temp.containsKey(name) || temp.size() >= 100000) throw new IOException();
          File stage = File.createTempFile("import", ".tmp", media);
          temp.put(name, stage);
          try (var out = new FileOutputStream(stage)) {
            sums.put(name, copy(zip, out, 80L * MB));
          }
        }
        zip.closeEntry();
      }
      if (meta == null || meta.getJSONObject("hashes").length() != sums.size()) throw new IOException();
      for (String name : sums.keySet()) {
        if (!sums.get(name).equals(meta.getJSONObject("hashes").getString(name))) throw new IOException();
        if (file(name).exists()) {
          try (var in = new FileInputStream(file(name))) {
            if (
              !sums
                .get(name)
                .equals(
                  copy(
                    in,
                    new OutputStream() {
                      public void write(int b) {}

                      public void write(byte[] b, int i, int n) {}
                    },
                    80L * MB
                  )
                )
            ) throw new IOException();
          }
        }
      }
      for (String name : temp.keySet())
        if (!file(name).exists()) Files.move(temp.get(name).toPath(), file(name).toPath());
      return meta.toString();
    } finally {
      for (File f : temp.values()) f.delete();
    }
  }
}
