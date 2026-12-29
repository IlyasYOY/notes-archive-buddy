package app.notesbuddy;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.*;
import android.os.*;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Only a user command in the visible app starts the foreground service.
 * WorkManager can finish requests which had not gone to the network yet. */
public final class RecognitionService extends Service {

  static final String CHANNEL = "recognition";
  static final String WAKE = "notesbuddy-recognition";
  static final int NOTICE = 42;
  private static final AtomicBoolean owned = new AtomicBoolean();
  private static boolean recovered;
  static volatile Runnable listener;
  static volatile BooleanSupplier testNetwork;
  private static final ExecutorService io = Executors.newSingleThreadExecutor();
  private static final ExecutorService commands = Executors.newSingleThreadExecutor();
  private static final Handler main = new Handler(Looper.getMainLooper());
  private volatile boolean stopped;
  private int last;

  static void changed() {
    Runnable r = listener;
    if (r != null) main.post(r);
  }

  static synchronized void recover(Context context, Requests q) throws Exception {
    if (recovered) return;
    long userStopped = 0;
    if (Build.VERSION.SDK_INT >= 30) {
      var history = context
        .getSystemService(ActivityManager.class)
        .getHistoricalProcessExitReasons(null, 0, 1);
      if (
        !history.isEmpty() && history.get(0).getReason() == ApplicationExitInfo.REASON_USER_REQUESTED
      ) userStopped = history.get(0).getTimestamp();
    }
    q.recover(userStopped);
    recovered = true;
    if (q.pending() > 0 && q.paused().isEmpty()) schedule(context);
  }

  static boolean online(Context context) {
    BooleanSupplier override = testNetwork;
    if (override != null) return override.getAsBoolean();
    var cm = context.getSystemService(ConnectivityManager.class);
    var caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return (
      caps != null &&
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    );
  }

  private static void schedule(Context context) {
    var work = new OneTimeWorkRequest.Builder(Resume.class)
      .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .setInitialDelay(10, TimeUnit.SECONDS)
      .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
      .build();
    WorkManager.getInstance(context).enqueueUniqueWork(WAKE, ExistingWorkPolicy.KEEP, work);
  }

  static void launch(Context c) {
    schedule(c);
    try {
      c.startForegroundService(new Intent(c, RecognitionService.class));
    } catch (IllegalStateException | SecurityException restricted) {
      // Background start or service quota exhausted. The durable worker owns the pending rows.
      changed();
    }
  }

  static String preference(Context c) {
    String value = c.getSharedPreferences("interface", 0).getString("language", "system");
    return "ru".equals(value) || "en".equals(value) ? value : "system";
  }

  // Read the user's ordered list before Android reorders app resources by availability.
  static volatile android.os.LocaleList testLocales;

  static android.os.LocaleList systemLocales() {
    var override = testLocales;
    return override != null ? override : android.content.res.Resources.getSystem().getConfiguration().getLocales();
  }

  static String language(Context c) {
    String selected = preference(c);
    if (!"system".equals(selected)) return selected;
    var locales = systemLocales();
    for (int i = 0; i < locales.size(); i++) {
      String code = locales.get(i).getLanguage();
      if ("ru".equals(code) || "en".equals(code)) return code;
    }
    return "en";
  }

  private static android.content.res.Resources resources(Context c) {
    var config = new android.content.res.Configuration(c.getResources().getConfiguration());
    config.setLocale(java.util.Locale.forLanguageTag(language(c)));
    return c.createConfigurationContext(config).getResources();
  }

  static void refreshLanguage(Context c) {
    var manager = c.getSystemService(NotificationManager.class);
    if (manager.getNotificationChannel(CHANNEL) == null) return;
    channel(manager, resources(c).getString(R.string.recognition));
    for (var entry : manager.getActiveNotifications()) {
      if (entry.getId() != NOTICE) continue;
      var extras = entry.getNotification().extras;
      int total = extras.getInt(Notification.EXTRA_PROGRESS_MAX);
      int done = extras.getInt(Notification.EXTRA_PROGRESS);
      manager.notify(NOTICE, notification(c, total, done));
    }
  }

  private static void channel(NotificationManager manager, String title) {
    manager.createNotificationChannel(
      new NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
    );
  }

  static Notification notification(Context c, int total, int done) {
    var manager = c.getSystemService(NotificationManager.class);
    var strings = resources(c);
    String title = strings.getString(R.string.recognition);
    channel(manager, title);
    var stop = PendingIntent.getBroadcast(c, 1, new Intent(c, Stop.class), PendingIntent.FLAG_IMMUTABLE);
    var open = PendingIntent.getActivity(
      c,
      2,
      new Intent(c, MainActivity.class).addFlags(
        Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP
      ),
      PendingIntent.FLAG_IMMUTABLE
    );
    var builder = new Notification.Builder(c, CHANNEL)
      .setSmallIcon(R.drawable.ic_queue)
      .setContentTitle(title)
      .setContentIntent(open)
      .setOnlyAlertOnce(true)
      .setOngoing(true)
      .setShowWhen(false)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setProgress(total, done, total == 0)
      .addAction(
        new Notification.Action.Builder(
          (android.graphics.drawable.Icon) null,
          strings.getString(R.string.stop_queue),
          stop
        ).build()
      );
    if (total > 0) builder.setContentText(strings.getString(R.string.processed, done, total));
    if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(
      Notification.FOREGROUND_SERVICE_IMMEDIATE
    );
    return builder.build();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int id) {
    last = id;
    try {
      startForeground(NOTICE, notification(this, 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    } catch (IllegalStateException | SecurityException restricted) {
      stopSelf(id);
      return START_NOT_STICKY;
    }
    io.execute(() -> {
      try {
        drain(getApplicationContext(), () -> stopped, true);
      } finally {
        main.post(() -> {
          if (last == id && !stopped) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(id);
          }
        });
      }
    });
    return START_NOT_STICKY;
  }

  @Override
  public void onTimeout(int startId, int type) {
    stopped = true;
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
    // A previously sent attempt is never started by the fallback worker.
  }

  @Override
  public void onDestroy() {
    stopped = true;
    super.onDestroy();
  }

  public static final class Stop extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
      PendingResult pending = goAsync();
      commands.execute(() -> {
        try (Store s = new Store(context.getApplicationContext())) {
          new Requests(s).stop();
          changed();
        } catch (Exception e) {
          changed();
        } finally {
          pending.finish();
        }
      });
    }
  }

  private static void update(Context c, Requests q) {
    try {
      JSONObject p = q.progress();
      if (q.pending() > 0) c
        .getSystemService(NotificationManager.class)
        .notify(NOTICE, notification(c, p.getInt("total"), p.getInt("done")));
    } catch (Exception denied) {
      /* Notification permission is optional. */
    }
  }

  static void cleanRotations(Context c) {
    io.execute(() -> {
      File[] stale = c
        .getCacheDir()
        .listFiles((dir, name) -> name.startsWith("buddy-request-") && name.endsWith(".png"));
      if (stale != null) for (File f : stale) f.delete();
    });
  }

  static void rotate(File scan, int turns, File output) throws IOException {
    Bitmap source = BitmapFactory.decodeFile(scan.getPath());
    if (source == null) throw new IOException();
    try {
      Matrix matrix = new Matrix();
      matrix.setRotate(-90 * turns);
      Bitmap turned = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, false);
      try (FileOutputStream out = new FileOutputStream(output)) {
        if (!turned.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException();
      } finally {
        if (source != turned) turned.recycle();
      }
    } finally {
      source.recycle();
    }
  }

  private static void execute(
    Context context,
    Store store,
    Requests q,
    Vault vault,
    Requests.Attempt attempt,
    BooleanSupplier stopped
  ) throws Exception {
    File temporary = attempt.turns == 0
      ? null
      : new File(context.getCacheDir(), "buddy-request-" + java.util.UUID.randomUUID() + ".png");
    try {
      recognize(context, store, q, vault, attempt, temporary, stopped);
    } finally {
      if (temporary != null) temporary.delete();
    }
  }

  private static void recognize(
    Context context,
    Store store,
    Requests q,
    Vault vault,
    Requests.Attempt attempt,
    File temporary,
    BooleanSupplier stopped
  ) throws Exception {
    Vault.Reply reply = null;
    RecognitionIssue issue = null;
    long started = SystemClock.elapsedRealtime();
    File f = null;
    var fake = ArchiveModule.testApi;
    long generation = Vault.generation();
    try {
      f = store.file(attempt.image);
      if (temporary != null) {
        rotate(f, attempt.turns, temporary);
        f = temporary;
      }
      reply = fake == null
        ? vault.send(f, attempt.options)
        : new Vault.Reply(200, fake.apply(f, attempt.options));
      if (reply.body == null || reply.body.length() > 400000) throw new RecognitionIssue(
        RecognitionIssue.Kind.FORMAT
      );
    } catch (RecognitionIssue problem) {
      if (problem.kind == RecognitionIssue.Kind.CONNECT && !online(context)) {
        Logbook.record(Logbook.Event.OFFLINE, Logbook.Result.UNAVAILABLE);
        q.offline(attempt);
        return;
      }
      issue = problem;
    } catch (IOException | OutOfMemoryError local) {
      issue = new RecognitionIssue(RecognitionIssue.Kind.IMAGE);
    } catch (Exception unknown) {
      issue = new RecognitionIssue(RecognitionIssue.Kind.UNCONFIRMED);
    }
    Logbook.request(
      attempt.options,
      SystemClock.elapsedRealtime() - started,
      issue,
      issue != null ? issue.http : reply.status
    );
    try {
      if (!q.finish(attempt, reply, issue)) return;
    } catch (Exception cannotSave) {
      Logbook.record(Logbook.Event.RESPONSE, Logbook.Result.FAILED);
      if (issue != null) throw cannotSave;
      q.finish(attempt, null, new RecognitionIssue(RecognitionIssue.Kind.SAVE, reply.status));
      return;
    }
    String number = null;
    try {
      // A mocked OCR transport must never fall through to a live Decisions call.
      var decision = ArchiveModule.testDecision;
      BooleanSupplier current = () ->
        !stopped.getAsBoolean() && generation == Vault.generation() && q.mayDetect(attempt);
      if (
        (fake == null || decision != null) &&
        PageNumber.isPage(reply.body) &&
        online(context) &&
        current.getAsBoolean()
      ) number = vault.number(f, decision, current);
    } catch (Exception | OutOfMemoryError ignored) {
      // A refusal, missing permission or network error never pauses or retries OCR.
    }
    q.numberResult(attempt, number);
  }

  static boolean drain(Context c, BooleanSupplier stopped, boolean inService) {
    // One process, one lane shared by the service and the network worker.
    if (!owned.compareAndSet(false, true)) return false;
    try (Store store = new Store(c)) {
      Requests q = new Requests(store);
      recover(c, q);
      // Exclusive ownership means no previous lookup can still be running.
      // A transient write failure must not strand the saved OCR until restart.
      q.releaseNumbers();
      Vault vault = new Vault(c);
      while (!stopped.getAsBoolean()) {
        if (q.pending() == 0 || !q.paused().isEmpty()) return true;
        if (!online(c)) {
          Logbook.record(Logbook.Event.OFFLINE, Logbook.Result.UNAVAILABLE);
          return false;
        }
        if (ArchiveModule.testApi == null && !vault.has()) {
          q.pause("key");
          return true;
        }
        var a = q.take();
        if (a == null) return true;
        changed();
        update(c, q);
        execute(c, store, q, vault, a, stopped);
        changed();
      }
      return q.pending() == 0;
    } catch (Exception failure) {
      return false;
    } finally {
      if (!inService) c.getSystemService(NotificationManager.class).cancel(NOTICE);
      owned.set(false);
      changed();
    }
  }

  public static final class Resume extends Worker {

    public Resume(@NonNull Context c, @NonNull WorkerParameters params) {
      super(c, params);
    }

    @NonNull
    @Override
    public Result doWork() {
      return drain(getApplicationContext(), this::isStopped, false) ? Result.success() : Result.retry();
    }
  }
}
