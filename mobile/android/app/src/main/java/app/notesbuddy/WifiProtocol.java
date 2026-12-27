package app.notesbuddy;

import android.graphics.BitmapFactory;
import android.util.Base64;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Length-prefixed UTF-8 control messages and bounded immutable file streams.
 * Data lives on disk. No image crosses the React Native bridge. */
final class WifiProtocol implements Closeable {

  private static final int MB = 1024 * 1024;
  private static final int MAX_JSON = 32 * MB;
  private static final int MAX_FILE = 80 * MB;
  private final Socket socket;
  private final DataInputStream input;
  private final DataOutputStream output;

  static final class Full extends IOException {}

  WifiProtocol(Socket socket) throws IOException {
    this.socket = socket;
    input = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));
    output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 65536));
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }

  static void require(boolean ok) throws IOException {
    if (!ok) throw new IOException();
  }

  static JSONObject command(String op) throws JSONException {
    return new JSONObject().put("op", op).put("protocol", 1);
  }

  void send(JSONObject data) throws IOException {
    byte[] body = data.toString().getBytes(StandardCharsets.UTF_8);
    require(body.length <= MAX_JSON);
    output.writeInt(body.length);
    output.write(body);
    output.flush();
  }

  JSONObject read(int bound) throws Exception {
    int count = input.readInt();
    require(count > 0 && count <= bound);
    byte[] bytes = new byte[count];
    input.readFully(bytes);
    return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
  }

  String request(String code, WifiIdentity phone) throws Exception {
    send(command("pair").put("cert", phone.encoded()).put("code", code));
    JSONObject answer = read(1024);
    require(answer.getString("op").equals("confirm") && phone.code().equals(answer.getString("pin")));
    return phone.code();
  }

  void awaitApproval() throws Exception {
    socket.setSoTimeout(125000);
    require(read(1024).getString("op").equals("approved"));
  }

  void accept() throws Exception {
    send(command("accept"));
    socket.setSoTimeout(65000);
    require(read(1024).getString("op").equals("paired"));
  }

  static String digest(File file) throws Exception {
    try (InputStream stream = new FileInputStream(file)) {
      return Store.copy(
        stream,
        new OutputStream() {
          public void write(int b) {}

          public void write(byte[] data, int start, int count) {}
        },
        MAX_FILE
      );
    }
  }

  private static void checkPicture(File file, boolean scan) throws IOException {
    BitmapFactory.Options info = new BitmapFactory.Options();
    info.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(file.getAbsolutePath(), info);
    require(info.outWidth > 0 && info.outHeight > 0 && (long) info.outWidth * info.outHeight <= 52000000L);
    require(
      "image/png".equals(info.outMimeType) ||
        "image/jpeg".equals(info.outMimeType) ||
        (!scan && ("image/heif".equals(info.outMimeType) || "image/heic".equals(info.outMimeType)))
    );
  }

  private void download(File target, JSONObject spec, boolean scan) throws Exception {
    MessageDigest hash = MessageDigest.getInstance("SHA-256");
    File tmp = File.createTempFile("import-wifi-", ".tmp", target.getParentFile());
    try {
      try (FileOutputStream dest = new FileOutputStream(tmp)) {
        int remaining = spec.getInt("size");
        byte[] buf = new byte[65536];
        while (remaining > 0) {
          int n = Math.min(remaining, buf.length);
          input.readFully(buf, 0, n);
          hash.update(buf, 0, n);
          dest.write(buf, 0, n);
          remaining -= n;
        }
        require(Base64.encodeToString(hash.digest(), Base64.NO_WRAP).equals(spec.getString("hash")));
        dest.getFD().sync();
      }
      if (target.getName().endsWith(".heic")) {
        try (var source = new DataInputStream(new FileInputStream(tmp))) {
          source.readInt();
          require(!scan && source.readInt() == 0x66747970); // ftyp, displayed via .preview
        }
      } else checkPicture(tmp, scan);
      synchronized (Store.transfers) {
        if (target.exists()) require(digest(target).equals(spec.getString("hash")));
        else Files.move(tmp.toPath(), target.toPath());
      }
    } finally {
      tmp.delete();
    }
  }

  // Known is sent only for the same local SQLite revision and a previously
  // acknowledged session. A restarted Mac always has a new revision token.
  JSONObject sync(Store store, String known, Runnable transferring) throws Exception {
    long revision;
    send(command("sync").put("known", known));
    JSONObject start = read(1024);
    String result = start.getString("op");
    if (result.equals("unlink") || result.equals("unchanged") || result.equals("retry")) return start;
    require(result.equals("catalog"));
    JSONObject snapshot = new JSONObject(store.snapshot());
    revision = snapshot.getLong("revision");
    JSONObject doc = new JSONObject(snapshot.getString("json"));
    require(doc.getInt("version") == 3);
    JSONArray edits = doc.getJSONArray("edits");
    Map<String, JSONObject> index = new LinkedHashMap<>();
    Set<String> media = new TreeSet<>(),
      scans = new HashSet<>();
    for (int i = 0; i < edits.length(); i++) {
      JSONObject e = edits.getJSONObject(i);
      String key = e.getString("key");
      if (key.startsWith("settings.")) continue;
      require(key.matches("[bpf]-[a-z0-9-]+[.][a-z]+"));
      require(index.put(e.getString("id"), e) == null);
      if (key.endsWith(".image") || key.endsWith(".original") || key.endsWith(".preview")) media.add(
        e.getString("value")
      );
      if (key.endsWith(".image")) scans.add(e.getString("value"));
    }
    JSONObject inventory = store.inventory(media);
    send(
      new JSONObject()
        .put("ids", new JSONArray(index.keySet()))
        .put("media", inventory)
        .put("removed", doc.getJSONArray("removed"))
        .put("purged", doc.has("purged") ? doc.getJSONObject("purged") : new JSONObject())
    );
    JSONObject ask = read(MAX_JSON);
    require(ask.getString("op").equals("request"));
    JSONArray missing = ask.getJSONArray("missing"),
      changes = new JSONArray();
    for (int i = 0; i < missing.length(); i++) {
      JSONObject e = index.remove(missing.getString(i));
      require(e != null);
      changes.put(e);
    }
    send(new JSONObject().put("edits", changes));
    JSONObject plan = read(MAX_JSON);
    if (plan.getString("op").equals("full")) throw new Full();
    require(plan.getString("op").equals("plan"));
    JSONArray upload = plan.getJSONArray("upload"),
      delta = plan.getJSONArray("edits");
    JSONObject download = plan.getJSONObject("download");
    if (
      plan.optBoolean("changed", changes.length() + delta.length() + upload.length() + download.length() > 0)
    ) transferring.run();
    Set<String> expected = new TreeSet<>();
    for (int i = 0; i < delta.length(); i++) {
      JSONObject edit = delta.getJSONObject(i);
      String key = edit.getString("key");
      require(key.matches("[bpf]-[a-z0-9-]+[.][a-z]+"));
      if (key.endsWith(".image") || key.endsWith(".original") || key.endsWith(".preview")) {
        String name = edit.getString("value");
        if (!media.contains(name)) expected.add(name);
        if (key.endsWith(".image")) scans.add(name);
      }
    }
    require(expected.size() == download.length());
    long needed = 8L * MB;
    Set<String> verified = new HashSet<>();
    for (String name : expected) {
      File path = store.file(name);
      JSONObject spec = download.getJSONObject(name);
      long length = spec.getLong("size");
      require(length > 0 && length <= MAX_FILE && spec.getString("hash").matches("[A-Za-z0-9+/]{43}="));
      if (path.isFile()) {
        require(path.length() == length && digest(path).equals(spec.getString("hash")));
        verified.add(name);
      } else needed += length;
    }
    if (needed > store.media.getUsableSpace()) throw new Full();
    require(store.revision() == revision);
    send(command("ready").put("have", new JSONArray(verified)));
    for (int i = 0; i < upload.length(); i++) {
      String name = upload.getString(i);
      require(media.remove(name));
      try (FileInputStream source = new FileInputStream(store.file(name))) {
        String hash = Store.copy(source, output, MAX_FILE);
        require(hash.equals(inventory.getJSONObject(name).getString("hash")));
      }
    }
    output.flush();
    require(read(1024).getString("op").equals("files"));
    for (String name : expected) {
      if (verified.contains(name)) continue;
      download(store.file(name), download.getJSONObject(name), scans.contains(name));
      store.db.execSQL("INSERT OR IGNORE INTO wifi_stage VALUES(?)", new Object[] { name });
    }
    require(store.revision() == revision);
    send(command("commit"));
    JSONObject done = read(1024);
    if (done.getString("op").equals("retry")) return done;
    require(done.getString("op").equals("done") && done.getString("token").matches("[a-f0-9]{32}"));
    return done
      .put("revision", revision)
      .put("edits", delta)
      .put("removed", plan.getJSONArray("removed"))
      .put("purged", plan.getJSONObject("purged"));
  }

  void unlink() throws Exception {
    send(command("unlink"));
    require("unlink".equals(read(1024).getString("op")));
  }

  void unlinked() throws Exception {
    send(command("unlinked"));
  }

  void saved() throws Exception {
    send(command("saved"));
  }
}
