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

final class Store {

  private final Context context;
  final File media;
  private final SQLiteDatabase db;
  private static final int MB = 1024 * 1024;

  Store(Context c) {
    context = c;
    media = new File(c.getFilesDir(), "scans");
    media.mkdirs();
    db = c.openOrCreateDatabase("archive.db", 0, null);
    db.execSQL("CREATE TABLE IF NOT EXISTS library (id INTEGER PRIMARY KEY, data TEXT NOT NULL)");
  }

  File file(String name) throws IOException {
    if (!name.matches("[a-f0-9-]{36}\\.(png|jpg)")) throw new IOException("Неверное имя файла");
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

  void save(String json, JSONArray names) throws Exception {
    for (int i = 0; i < names.length(); i++) if (
      file(names.getString(i)).length() == 0
    ) throw new IOException("Не найден скан");
    db.beginTransaction();
    try {
      db.delete("library", null, null);
      for (int start = 0; start < json.length(); ) {
        int end = Math.min(start + 128000, json.length());
        if (Character.isHighSurrogate(json.charAt(end - 1))) end--;
        db.execSQL("INSERT INTO library(data) VALUES(?)", new Object[] { json.substring(start, end) });
        start = end;
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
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
          .put("library", new JSONObject(read()))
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
