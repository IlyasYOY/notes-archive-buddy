package app.notesbuddy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import com.facebook.react.bridge.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class ArchiveModule extends ReactContextBaseJavaModule {

  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private final Store store;
  private final Vault vault;
  private final Vision vision;
  private Promise picker;
  private String attachment;
  private static final int PICK = 4100;
  // Set only by in-process Android instrumentation. Never exposed over the bridge.
  static volatile java.util.function.BiFunction<File, String, String> testApi;

  public String getName() {
    return "Archive";
  }

  ArchiveModule(ReactApplicationContext c) {
    super(c);
    store = new Store(c);
    vault = new Vault(c);
    vision = new Vision(c);
    c.addActivityEventListener(
      new BaseActivityEventListener() {
        public void onActivityResult(Activity a, int code, int result, Intent data) {
          if (code < PICK || code > PICK + 2 || picker == null) return;
          Promise reply = picker;
          picker = null;
          if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            reply.resolve(null);
            return;
          }
          Uri uri = data.getData();
          String snapshot = attachment;
          run(reply, () -> {
            if (!"content".equals(uri.getScheme())) throw new IOException();
            if (code == PICK) return store.photo(uri).getName();
            if (code == PICK + 1) {
              store.exportTo(uri, new JSONArray(snapshot));
              return "ok";
            }
            return store.restore(uri);
          });
        }
      }
    );
  }

  private void run(Promise p, Callable<Object> job) {
    io.execute(() -> {
      try {
        p.resolve(job.call());
      } catch (Exception | OutOfMemoryError e) {
        String msg = e.getMessage();
        p.reject(
          "archive",
          msg != null && msg.matches("^[А-ЯЁ].{0,150}$")
            ? msg
            : "Операция не завершена. Проверь файл и свободное место."
        );
      }
    });
  }

  public Map<String, Object> getConstants() {
    return Collections.singletonMap("root", "file://" + store.media.getAbsolutePath() + "/");
  }

  // Recover cancelled previews and incomplete media writes on cold start.
  @ReactMethod
  public void prune(String names, Promise p) {
    run(p, () -> {
      JSONArray keep = new JSONArray(names);
      Set<String> known = new HashSet<>();
      for (int i = 0; i < keep.length(); i++) known.add(keep.getString(i));
      File[] files = store.media.listFiles();
      if (files != null) for (File f : files)
        if (
          !known.contains(f.getName()) && f.getName().matches("([a-f0-9-]{36}[.](jpg|png)|import.*[.]tmp)")
        ) f.delete();
      return true;
    });
  }

  @ReactMethod
  public void load(Promise p) {
    run(p, store::read);
  }

  @ReactMethod
  public void save(String doc, String names, Promise p) {
    run(p, () -> {
      store.save(doc, new JSONArray(names));
      return true;
    });
  }

  @ReactMethod
  public void hasKey(Promise p) {
    p.resolve(testApi != null || vault.has());
  }

  @ReactMethod
  public void setKey(String value, Promise p) {
    run(p, () -> {
      vault.save(value);
      return vault.has();
    });
  }

  @ReactMethod
  public void recognize(String image, String options, Promise p) {
    run(p, () -> {
      File f = store.file(image);
      if (testApi != null) return testApi.apply(f, options);
      try {
        return vault.send(f, options);
      } catch (Exception e) {
        if (e.getMessage() != null && e.getMessage().startsWith("Ошибка OpenAI")) throw e;
        throw new IOException("Нет ответа. Запрос мог быть оплачен. Проверь сеть и ключ.");
      }
    });
  }

  @ReactMethod
  public void prepareScan(String name, ReadableArray outline, Promise p) {
    double[] expected = new double[8];
    for (int i = 0; i < 8; i++) expected[i] = outline.getDouble(i);
    run(p, () -> new JSONArray(vision.prepare(store.file(name), false, -1, -1, false, expected)).toString());
  }

  @ReactMethod
  public void prepare(String name, boolean full, int turns, int split, boolean correct, Promise p) {
    run(p, () -> new JSONArray(vision.prepare(store.file(name), full, turns, split, correct)).toString());
  }

  @ReactMethod
  public void pick(int mode, String names, Promise p) {
    UiThreadUtil.runOnUiThread(() -> {
      Activity a = getCurrentActivity();
      if (a == null || picker != null) {
        p.reject("busy", "Окно уже открыто");
        return;
      }
      Intent request = new Intent(mode == 1 ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
      request.addCategory(Intent.CATEGORY_OPENABLE);
      request.setType(mode == 0 ? "image/*" : mode == 1 ? "application/zip" : "*/*");
      if (mode == 0) request.putExtra(
        Intent.EXTRA_MIME_TYPES,
        new String[] { "image/jpeg", "image/png", "image/heic", "image/heif" }
      );
      if (mode == 1) request.putExtra(
        Intent.EXTRA_TITLE,
        "Notes-Archive-" + System.currentTimeMillis() + ".zip"
      );
      picker = p;
      attachment = names;
      try {
        a.startActivityForResult(request, PICK + mode);
      } catch (Exception e) {
        picker = null;
        p.reject("picker", "Не удалось открыть файлы");
      }
    });
  }
}
