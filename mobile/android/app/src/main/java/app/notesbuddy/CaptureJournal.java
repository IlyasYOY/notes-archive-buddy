package app.notesbuddy;

import android.content.Context;
import android.util.AtomicFile;
import app.notesbuddy.singlepage.SinglePage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import org.json.*;

/** Durable receipts for auto captures that have already told the user to turn.
 * The file persists until archive commit or explicit discard. No OCR is involved. */
final class CaptureJournal {

  private static File directory(Context context) {
    return new File(context.getFilesDir(), "capture-recovery");
  }

  private static boolean originalName(String name) {
    return name.matches("[a-f0-9-]{36}[.]jpg");
  }

  private static boolean scanName(String name) {
    return name.matches("[a-f0-9-]{36}[.]png");
  }

  private static AtomicFile file(Context context, String name)
    throws IOException {
    if (!originalName(name)) throw new IOException("Capture name");
    return new AtomicFile(new File(directory(context), name + ".json"));
  }

  static boolean has(Context context, String name) {
    try {
      File base = file(context, name).getBaseFile();
      return base.exists() || new File(base.getPath() + ".bak").exists();
    } catch (IOException e) {
      return false;
    }
  }

  private static Set<String> entries(Context context) {
    TreeSet<String> result = new TreeSet<>();
    File[] files = directory(context).listFiles();
    if (files != null) for (File f : files) {
      String n = f.getName().replaceFirst("[.]json(?:[.]bak)?$", "");
      if (originalName(n) && has(context, n)) result.add(n);
    }
    return result;
  }

  static void mark(
    Context context,
    File original,
    File scan,
    SinglePage.RecoveryPlan plan
  ) throws Exception {
    if (
      !originalName(original.getName()) ||
      !scanName(scan.getName()) ||
      !original.isFile() ||
      original.length() <= 0
    ) throw new IOException("Capture media");
    File folder = directory(context);
    if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException(
      "Capture journal"
    );
    JSONArray corners = new JSONArray();
    for (double v : plan.corners()) corners.put(v);
    JSONObject record = new JSONObject()
      .put("version", 1)
      .put("name", original.getName())
      .put("scan", scan.getName())
      .put("bytes", original.length())
      .put("hash", WifiProtocol.digest(original))
      .put("sample", plan.sample())
      .put("raw", plan.raw())
      .put("rotation", plan.rotation())
      .put("frameWidth", plan.frameWidth())
      .put("frameHeight", plan.frameHeight())
      .put("corners", corners)
      .put("width", plan.width())
      .put("height", plan.height());
    AtomicFile journal = file(context, original.getName());
    FileOutputStream out = journal.startWrite();
    try {
      out.write(record.toString().getBytes(StandardCharsets.UTF_8));
      out.getFD().sync();
      journal.finishWrite(out);
    } catch (Exception e) {
      journal.failWrite(out);
      throw e;
    }
    // AtomicFile logs some rename errors rather than throwing. Confirm the
    // exact receipt before emitting the irreversible go-ahead vibration.
    if (
      !Arrays.equals(
        journal.readFully(),
        record.toString().getBytes(StandardCharsets.UTF_8)
      )
    ) throw new IOException("Capture journal");
  }

  private static JSONObject read(Context context, String name)
    throws Exception {
    JSONObject record = new JSONObject(
      new String(file(context, name).readFully(), StandardCharsets.UTF_8)
    );
    if (
      record.getInt("version") != 1 ||
      !name.equals(record.getString("name")) ||
      !scanName(record.getString("scan"))
    ) throw new IOException("Capture journal");
    return record;
  }

  static boolean unresolved(Context context) {
    return !entries(context).isEmpty();
  }

  static Set<String> retained(Context context) {
    Set<String> names = new HashSet<>();
    for (String n : entries(context)) {
      names.add(n);
      try {
        names.add(read(context, n).getString("scan"));
      } catch (Exception ignored) {
        /* keep the original even if a journal is damaged */
      }
    }
    return names;
  }

  static void discard(Context context, String name) throws IOException {
    AtomicFile journal = file(context, name);
    journal.delete();
    if (has(context, name)) throw new IOException("Capture journal");
  }

  static void finishIfArchived(Context context, Store store, String name)
    throws Exception {
    if (!has(context, name)) return;
    String archive = store.read();
    if (
      archive.isEmpty() || !Expiry.files(new JSONObject(archive)).contains(name)
    ) throw new IOException("Архив изменился. Повтори действие.");
    discard(context, name);
  }

  /** Consume all receipts referencing a durable archive before it can be changed. */
  static void finishArchived(Context context, Store store) throws Exception {
    String archive = store.read();
    if (archive.isEmpty()) return;
    Set<String> names = Expiry.files(new JSONObject(archive));
    for (String name : entries(context))
      if (names.contains(name)) discard(context, name);
  }

  private static SinglePage.RecoveryPlan plan(JSONObject record)
    throws Exception {
    JSONArray corners = record.getJSONArray("corners");
    if (corners.length() != 8) throw new IOException("Capture corners");
    double[] q = new double[8];
    for (int i = 0; i < 8; i++) q[i] = corners.getDouble(i);
    return new SinglePage.RecoveryPlan(
      record.getInt("sample"),
      record.getBoolean("raw"),
      record.getInt("rotation"),
      record.getInt("frameWidth"),
      record.getInt("frameHeight"),
      q,
      record.getInt("width"),
      record.getInt("height")
    );
  }

  static JSONArray recover(Context context, Store store, Set<String> known)
    throws Exception {
    JSONArray result = new JSONArray();
    for (String name : entries(context)) {
      try {
        // A crash after commit but before removal must not append a duplicate.
        String archive = store.read();
        if (
          !archive.isEmpty() &&
          Expiry.files(new JSONObject(archive)).contains(name)
        ) {
          finishIfArchived(context, store, name);
          continue;
        }
        if (known.contains(name)) throw new IOException(
          "Архив изменился. Повтори действие."
        );
        JSONObject record = read(context, name);
        String scan = record.getString("scan");
        if (
          known.contains(scan) ||
          (!archive.isEmpty() &&
            Expiry.files(new JSONObject(archive)).contains(scan))
        ) throw new IOException("Архив изменился. Повтори действие.");
        File source = store.file(name),
          target = store.file(scan);
        if (
          !source.isFile() ||
          source.length() != record.getLong("bytes") ||
          !WifiProtocol.digest(source).equals(record.getString("hash"))
        ) throw new IOException("Не удалось восстановить исходный снимок");
        // Always recreate into a fresh temporary PNG. A power loss may leave
        // the previous planned PNG partial even if its file name exists.
        File temp = store.file(UUID.randomUUID() + ".png");
        boolean full = false;
        try {
          try {
            SinglePage.recreateCrop(source, temp, plan(record));
          } catch (Exception | OutOfMemoryError failure) {
            temp.delete();
            // The acknowledged original is still useful. Never invent bounds.
            SinglePage.fullOriginal(source, temp);
            full = true;
          }
          try {
            Files.move(
              temp.toPath(),
              target.toPath(),
              StandardCopyOption.REPLACE_EXISTING,
              StandardCopyOption.ATOMIC_MOVE
            );
          } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(
              temp.toPath(),
              target.toPath(),
              StandardCopyOption.REPLACE_EXISTING
            );
          }
          result.put(
            new JSONObject()
              .put("name", name)
              .put("pages", new JSONArray(List.of(scan)))
              .put("full", full)
          );
          known.add(name);
          known.add(scan);
        } finally {
          temp.delete();
        }
      } catch (Exception | OutOfMemoryError error) {
        // A damaged receipt must not hide a healthy existing archive. Keep
        // all its files for a later retry and report the per-capture failure.
        result.put(new JSONObject().put("name", name).put("error", true));
      }
    }
    return result;
  }
}
