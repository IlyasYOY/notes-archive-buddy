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

  private record Picker(int code, Promise reply, ImageExport image) {}

  private Picker picker;
  private final ExecutorService mediaIo = Executors.newSingleThreadExecutor();
  private final ExecutorService transfers = Executors.newSingleThreadExecutor();
  private Uri export;
  private final Runnable notifyChange = () -> {
    var ctx = getReactApplicationContext();
    if (ctx.hasActiveReactInstance()) ctx
      .getJSModule(
        com.facebook.react.modules.core.DeviceEventManagerModule
          .RCTDeviceEventEmitter.class
      )
      .emit("buddyArchive", true);
  };
  private static final int PICK = 4100;
  static final int SAVE_IMAGE = PICK + 4;

  boolean awaitingImage() {
    return picker != null && picker.code() == SAVE_IMAGE;
  }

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
    RecognitionService.listener = notifyChange;
    c.addActivityEventListener(
      new BaseActivityEventListener() {
        public void onActivityResult(
          Activity a,
          int code,
          int result,
          Intent data
        ) {
          if (picker == null || picker.code() != code) return;
          Promise reply = picker.reply();
          ImageExport image = picker.image();
          picker = null;
          if (
            result != Activity.RESULT_OK ||
            data == null ||
            data.getData() == null
          ) {
            if (code == PICK + 3) Logbook.record(
              Logbook.Event.LOG_EXPORT,
              Logbook.Result.CANCEL
            );
            reply.resolve(null);
            return;
          }
          Uri uri = data.getData();
          if (image != null) {
            run(transfers, reply, () -> {
              try {
                image.write(
                  getReactApplicationContext().getContentResolver(),
                  uri
                );
              } catch (IOException | SecurityException e) {
                // The picker may have created a document or the user may have selected an existing one.
                throw new IOException(
                  "Не удалось сохранить изображение. В выбранной папке мог остаться неполный файл."
                );
              }
              return true;
            });
            return;
          }
          Logbook.Event event = new Logbook.Event[] {
            Logbook.Event.IMPORT,
            Logbook.Event.BACKUP,
            Logbook.Event.RESTORE,
            Logbook.Event.LOG_EXPORT,
          }[code - PICK];
          run(transfers, reply, event, () -> {
            if (!"content".equals(uri.getScheme())) throw new IOException();
            if (code == PICK) return store.photo(uri).getName();
            if (code == PICK + 1) {
              export = uri;
              return "ok";
            }
            if (code == PICK + 3) {
              Logbook.export(uri);
              return "ok";
            }
            CaptureJournal.finishArchived(getReactApplicationContext(), store);
            return store.restore(uri);
          });
        }
      }
    );
  }

  private void run(Promise p, Callable<Object> job) {
    run(io, p, job);
  }

  private void run(ExecutorService executor, Promise p, Callable<Object> job) {
    run(executor, p, null, job);
  }

  private void run(
    ExecutorService executor,
    Promise p,
    Logbook.Event event,
    Callable<Object> job
  ) {
    executor.execute(() -> {
      try {
        Object result = job.call();
        if (event != null) Logbook.record(event, Logbook.Result.OK);
        p.resolve(result);
      } catch (Exception | OutOfMemoryError e) {
        if (event != null) Logbook.record(event, Logbook.Result.FAILED);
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
    var constants = new HashMap<String, Object>();
    constants.put(
      "preference",
      RecognitionService.preference(getReactApplicationContext())
    );
    constants.put(
      "language",
      RecognitionService.language(getReactApplicationContext())
    );
    constants.put("root", "file://" + store.media.getAbsolutePath() + "/");
    constants.put("shelfOrder", shelfPreferences().getString("order", "{}"));
    return constants;
  }

  @ReactMethod
  public void currentLanguage(Promise promise) {
    run(io, promise, () -> {
      var context = getReactApplicationContext();
      var result = Arguments.createMap();
      result.putString("preference", RecognitionService.preference(context));
      result.putString("language", RecognitionService.language(context));
      return result;
    });
  }

  @ReactMethod
  public void setLanguage(String language, Promise promise) {
    run(io, promise, () -> {
      if (
        !"system".equals(language) &&
        !"ru".equals(language) &&
        !"en".equals(language)
      ) throw new IllegalArgumentException();
      var context = getReactApplicationContext();
      var preferences = context.getSharedPreferences("interface", 0);
      String previous = RecognitionService.preference(context);
      if (!preferences.edit().putString("language", language).commit()) {
        preferences.edit().putString("language", previous).apply();
        throw new IOException();
      }
      try {
        RecognitionService.refreshLanguage(context);
      } catch (SecurityException denied) {
        // Notification permission is independent of the language preference.
      }
      return RecognitionService.language(context);
    });
  }

  private android.content.SharedPreferences shelfPreferences() {
    return getReactApplicationContext().getSharedPreferences("shelf", 0);
  }

  @ReactMethod
  public void saveShelfOrder(String order, Promise p) {
    run(p, () -> {
      var prefs = shelfPreferences();
      String previous = prefs.getString("order", "{}");
      if (!prefs.edit().putString("order", order).commit()) {
        prefs.edit().putString("order", previous).apply();
        throw new IOException("Не удалось сохранить порядок тетрадей.");
      }
      return true;
    });
  }

  // Recover cancelled previews and incomplete media writes on cold start.
  @ReactMethod
  public void prune(String names, Promise p) {
    run(p, () -> {
      // Recovery can intentionally leave an unreadable receipt. In that
      // case even its planned output name may be unavailable, so skip prune.
      if (CaptureJournal.unresolved(getReactApplicationContext())) return true;
      JSONArray keep = new JSONArray(names);
      Set<String> known = store.staged();
      known.addAll(CaptureJournal.retained(getReactApplicationContext()));
      for (int i = 0; i < keep.length(); i++) known.add(keep.getString(i));
      pruneMedia(store.media, known);
      return true;
    });
  }

  @ReactMethod
  public void recoverCaptures(String names, Promise p) {
    run(mediaIo, p, () -> {
      JSONArray values = new JSONArray(names);
      Set<String> known = new HashSet<>();
      for (int i = 0; i < values.length(); i++) known.add(values.getString(i));
      return CaptureJournal.recover(
        getReactApplicationContext(),
        store,
        known
      ).toString();
    });
  }

  @ReactMethod
  public void finishRecoveredCapture(String name, Promise p) {
    run(io, p, () -> {
      CaptureJournal.finishIfArchived(
        getReactApplicationContext(),
        store,
        name
      );
      return true;
    });
  }

  @ReactMethod
  public void discardCapture(String name, Promise p) {
    run(io, p, () -> {
      CaptureJournal.discard(getReactApplicationContext(), name);
      return true;
    });
  }

  static void pruneMedia(File directory, Set<String> known) {
    File[] files = directory.listFiles();
    if (files != null) for (File f : files)
      if (
        !known.contains(f.getName()) &&
        f
          .getName()
          .matches("([a-f0-9-]{36}[.](jpg|png|heic|jpg[.]tmp)|import.*[.]tmp)")
      ) f.delete();
  }

  @Override
  public void invalidate() {
    if (
      RecognitionService.listener == notifyChange
    ) RecognitionService.listener = null;
    super.invalidate();
  }

  @ReactMethod
  public void screen(String name) {
    Logbook.screen(name);
  }

  @ReactMethod
  public void load(double revision, Promise p) {
    run(p, () -> {
      var q = new Requests(store);
      RecognitionService.recover(getReactApplicationContext(), q);
      return revision == store.revision() ? null : store.snapshot();
    });
  }

  @ReactMethod
  public void commit(
    double revision,
    String doc,
    String names,
    String targets,
    String attempt,
    boolean parsed,
    String obsolete,
    String outcome,
    String reply,
    Promise p
  ) {
    run(io, p, Logbook.Event.COMMIT, () -> {
      CaptureJournal.finishArchived(getReactApplicationContext(), store);
      long committed = store.commit(
        (long) revision,
        doc,
        new JSONArray(names),
        new JSONArray(targets),
        attempt,
        parsed,
        new JSONArray(obsolete),
        outcome,
        reply
      );
      if (committed >= 0) {
        try {
          CaptureJournal.finishArchived(getReactApplicationContext(), store);
        } catch (Exception ignored) {
          // The commit already succeeded. The next destructive operation
          // must retire the receipt or leave the archive untouched.
        }
      }
      if (committed >= 0 && !attempt.isEmpty()) Logbook.response(outcome);
      return (double) committed;
    });
  }

  @ReactMethod
  public void clean(boolean all, Promise p) {
    run(p, () -> {
      CaptureJournal.finishArchived(getReactApplicationContext(), store);
      boolean changed = Expiry.purge(store, System.currentTimeMillis(), all);
      if (changed) Logbook.record(Logbook.Event.PURGE, Logbook.Result.OK);
      if (changed) Expiry.schedule(getReactApplicationContext(), store);
      return changed;
    });
  }

  @ReactMethod
  public void exportFile(Promise p) {
    run(transfers, p, Logbook.Event.BACKUP, () -> {
      if (export == null) throw new IOException();
      Uri target = export;
      export = null;
      store.exportSnapshot(target);
      return true;
    });
  }

  @ReactMethod
  public void jobs(Promise p) {
    run(p, () -> new Requests(store).snapshot());
  }

  @ReactMethod
  public void enqueue(String raw, double rev, Promise p) {
    run(io, p, Logbook.Event.QUEUE, () -> {
      var q = new Requests(store);
      int count = q.enqueue(new JSONArray(raw), (long) rev);
      if (count > 0) RecognitionService.launch(getReactApplicationContext());
      return count;
    });
  }

  @ReactMethod
  public void control(boolean resume, Promise p) {
    run(io, p, resume ? Logbook.Event.RESUME : Logbook.Event.PAUSE, () -> {
      var q = new Requests(store);
      if (resume) {
        q.resume();
        if (q.pending() > 0) RecognitionService.launch(
          getReactApplicationContext()
        );
      } else q.stop();
      RecognitionService.changed();
      return true;
    });
  }

  @ReactMethod
  public void askNotifications(Promise p) {
    var prefs = getReactApplicationContext().getSharedPreferences("system", 0);
    boolean ask = !prefs.getBoolean("asked", false);
    if (ask) prefs.edit().putBoolean("asked", true).apply();
    p.resolve(ask);
  }

  @ReactMethod
  public void hasKey(Promise p) {
    p.resolve(testApi != null || vault.has());
  }

  @ReactMethod
  public void setKey(String value, Promise p) {
    run(p, () -> {
      vault.save(value);
      var q = new Requests(store);
      if (!vault.has()) q.pause("key");
      else if ("key".equals(q.paused())) {
        q.resume();
        if (q.pending() > 0) RecognitionService.launch(
          getReactApplicationContext()
        );
      }
      RecognitionService.changed();
      return vault.has();
    });
  }

  @ReactMethod
  public void prepareScan(String name, ReadableArray outline, Promise p) {
    double[] expected = new double[8];
    for (int i = 0; i < 8; i++) expected[i] = outline.getDouble(i);
    run(mediaIo, p, Logbook.Event.CAPTURE, () ->
      new JSONArray(
        vision.prepare(store.file(name), false, expected)
      ).toString()
    );
  }

  @ReactMethod
  public void prepareSingleFull(String name, Promise p) {
    run(mediaIo, p, Logbook.Event.CAPTURE, () -> {
      if (!name.endsWith(".jpg")) throw new IOException("Неверное имя файла");
      File original = store.file(name);
      if (!original.isFile()) throw new IOException(
        "Не удалось прочитать фото"
      );
      File target = store.file(name.substring(0, name.length() - 4) + ".png");
      app.notesbuddy.singlepage.SinglePage.fullOriginal(original, target);
      return new JSONArray(List.of(target.getName())).toString();
    });
  }

  @ReactMethod
  public void prepareSpread(String name, Promise p) {
    run(mediaIo, p, Logbook.Event.CAPTURE, () -> {
      if (!name.endsWith(".jpg")) throw new IOException("Неверное имя файла");
      return new JSONArray(vision.prepareSpread(store.file(name))).toString();
    });
  }

  @ReactMethod
  public void prepare(String name, boolean full, Promise p) {
    run(mediaIo, p, Logbook.Event.IMPORT, () ->
      new JSONArray(vision.prepare(store.file(name), full, null)).toString()
    );
  }

  @ReactMethod
  public void pick(int mode, Promise p) {
    if (mode < 0 || mode > 3) {
      p.reject("picker", "Не удалось открыть файлы");
      return;
    }
    Intent request = new Intent(
      mode == 1 || mode == 3
        ? Intent.ACTION_CREATE_DOCUMENT
        : Intent.ACTION_OPEN_DOCUMENT
    );
    request.addCategory(Intent.CATEGORY_OPENABLE);
    request.setType(
      mode == 0
        ? "image/*"
        : mode == 1
          ? "application/zip"
          : mode == 3
            ? "application/json"
            : "*/*"
    );
    if (mode == 3) request.putExtra(
      Intent.EXTRA_TITLE,
      "Notes-Logs-" + System.currentTimeMillis() + ".json"
    );
    if (mode == 0) request.putExtra(
      Intent.EXTRA_MIME_TYPES,
      new String[] { "image/jpeg", "image/png", "image/heic", "image/heif" }
    );
    if (mode == 1) request.putExtra(
      Intent.EXTRA_TITLE,
      "Notes-Archive-" + System.currentTimeMillis() + ".zip"
    );
    launch(request, PICK + mode, null, p);
  }

  // One bounded bridge request for the overview. Decode only dimensions,
  // never pixel buffers. Missing media remains a layout fallback in JS.
  @ReactMethod
  public void imageRatios(String names, Promise p) {
    run(mediaIo, p, () -> imageRatios(store, names).toString());
  }

  static JSONObject imageRatios(Store store, String names)
    throws JSONException {
    if (
      names == null || names.length() > 16_384
    ) throw new IllegalArgumentException();
    JSONArray requested = new JSONArray(names);
    if (requested.length() > 256) throw new IllegalArgumentException();
    JSONObject ratios = new JSONObject();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < requested.length(); i++) {
      Object value = requested.opt(i);
      if (!(value instanceof String name) || !seen.add(name)) continue;
      try {
        File image = store.file(name);
        if (!image.isFile()) continue;
        var bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(image.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue;
        int width = bounds.outWidth,
          height = bounds.outHeight;
        // PNG scans are normally already upright. Legacy images may have
        // orientation metadata, independent of the archive's user rotation.
        try {
          int degrees = new androidx.exifinterface.media.ExifInterface(
            image
          ).getRotationDegrees();
          if (degrees == 90 || degrees == 270) {
            width = bounds.outHeight;
            height = bounds.outWidth;
          }
        } catch (IOException | RuntimeException ignored) {
          // A readable header is sufficient for the fallback ratio.
        }
        ratios.put(name, (double) width / height);
      } catch (IOException | RuntimeException ignored) {
        // Invalid filenames, inaccessible or corrupt images are omitted.
      }
    }
    return ratios;
  }

  @ReactMethod
  public void imageFormat(String name, Promise p) {
    run(mediaIo, p, () -> ImageExport.inspect(store, name).extension());
  }

  @ReactMethod
  public void saveImage(String name, boolean original, Promise p) {
    transfers.execute(() -> {
      try {
        ImageExport image = ImageExport.inspect(store, name);
        launch(image.request(original), SAVE_IMAGE, image, p);
      } catch (Exception | OutOfMemoryError e) {
        p.reject("image", original ? "Оригинал недоступен" : "Скан недоступен");
      }
    });
  }

  private void launch(Intent request, int code, ImageExport image, Promise p) {
    UiThreadUtil.runOnUiThread(() -> {
      Activity a = getCurrentActivity();
      if (a == null || picker != null) {
        p.reject("busy", "Окно уже открыто");
        return;
      }
      picker = new Picker(code, p, image);
      try {
        a.startActivityForResult(request, code);
      } catch (Exception e) {
        picker = null;
        p.reject("picker", "Не удалось открыть файлы");
      }
    });
  }
}
