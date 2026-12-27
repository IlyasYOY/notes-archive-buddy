package app.notesbuddy;

import android.app.KeyguardManager;
import android.content.*;
import android.os.PowerManager;
import com.facebook.react.bridge.*;
import com.facebook.react.module.annotations.ReactModule;
import com.facebook.react.modules.core.DeviceEventManagerModule;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLException;
import org.json.*;

/** Only the foreground React host owns this link. Never an Android worker. */
@ReactModule(name = "BuddyWifi")
public final class WifiModule extends ReactContextBaseJavaModule implements LifecycleEventListener {

  private final ExecutorService lane = Executors.newSingleThreadExecutor();
  private final SharedPreferences state;
  private final WifiLink link;
  private final Store store;
  private volatile boolean visible;
  private volatile boolean pairing;
  private volatile int transfers;
  private volatile String phase = "idle",
    confirmation = "";
  private WifiProtocol pending;
  private long waitingFor,
    version = -1;
  private String token = "",
    candidateToken;

  public String getName() {
    return "BuddyWifi";
  }

  WifiModule(ReactApplicationContext c) {
    super(c);
    state = c.getSharedPreferences("nab-wifi", Context.MODE_PRIVATE);
    link = new WifiLink(c);
    store = new Store(c);
    c.addLifecycleEventListener(this);
  }

  private boolean active() {
    Context c = getReactApplicationContext();
    return (
      visible &&
      !c.getSystemService(KeyguardManager.class).isKeyguardLocked() &&
      c.getSystemService(PowerManager.class).isInteractive()
    );
  }

  @Override
  public void onHostResume() {
    visible = true;
    link.resume();
  }

  @Override
  public void onHostPause() {
    visible = false;
    link.pause();
    lane.execute(() -> {
      closePending();
      phase = "idle";
    });
  }

  @Override
  public void onHostDestroy() {
    onHostPause();
  }

  @Override
  public void invalidate() {
    getReactApplicationContext().removeLifecycleEventListener(this);
    onHostPause();
    lane.execute(store::close);
    lane.shutdown();
    super.invalidate();
  }

  static String failure(Exception error, String fallback) {
    if (WifiLink.denied(error)) return "restricted";
    if (error instanceof NoRouteToHostException) return "wifi";
    if (
      error instanceof SSLException || error instanceof java.security.GeneralSecurityException
    ) return "trust";
    if (error instanceof SocketTimeoutException || error instanceof SocketException) return "waiting";
    return fallback;
  }

  private void notifyStatus() {
    var context = getReactApplicationContext();
    if (visible && context.hasActiveReactInstance()) {
      context.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class).emit("buddyWifiStatus", null);
    }
  }

  // The camera hands the invitation directly to the native transport.
  // Neither frames nor the single-use secret cross the React bridge.
  synchronized void submit(String raw) {
    if (!active() || state.contains("pin") || pairing) return;
    long ticket;
    try {
      ticket = link.start();
    } catch (IOException stopped) {
      return;
    }
    pairing = true;
    phase = "connecting";
    notifyStatus();
    lane.execute(() -> {
      String problem = "pair";
      try {
        link.check(ticket);
        WifiLink.Invitation qr = new WifiLink.Invitation(raw);
        problem = "failed";
        if (!active() || state.contains("pin")) throw new IOException();
        WifiIdentity phone = new WifiIdentity(true);
        problem = "waiting";
        try (
          Socket socket = link.connect(ticket, qr.address);
          WifiProtocol client = new WifiProtocol(WifiIdentity.tls(socket, qr.pin, null))
        ) {
          problem = "invite";
          confirmation = client.request(qr.code, phone);
          phase = "confirm";
          notifyStatus();
          client.awaitApproval();
          link.check(ticket);
          if (!active()) throw new InterruptedIOException();
          problem = "failed";
          client.accept();
          link.check(ticket);
          Expiry.share(getReactApplicationContext(), store);
          if (
            !state
              .edit()
              .putString("pin", qr.pin)
              .putString("host", qr.address.getAddress().getHostAddress())
              .putInt("port", qr.address.getPort())
              .commit()
          ) throw new IOException();
          version = -1;
          phase = "idle";
        }
      } catch (Exception e) {
        phase = failure(e, problem);
      } finally {
        confirmation = "";
        pairing = false;
        notifyStatus();
      }
    });
  }

  @ReactMethod
  public void status(Promise p) {
    WritableMap response = Arguments.createMap();
    response.putBoolean("paired", state.contains("pin"));
    response.putBoolean("unlinking", state.getBoolean("unlinking", false));
    response.putInt("transfers", transfers);
    response.putString("phase", phase);
    response.putString("confirm", confirmation);
    response.putDouble("last", state.getLong("last", 0));
    p.resolve(response);
  }

  @ReactMethod
  public void cancel(Promise p) {
    link.cancel();
    lane.execute(() -> {
      closePending();
      phase = "idle";
      p.resolve(null);
    });
  }

  private void revoke() throws IOException {
    if (!state.edit().putBoolean("unlinking", true).commit()) throw new IOException();
    version = -1;
    token = "";
    phase = "idle";
  }

  private void forgetLocal() throws Exception {
    WifiIdentity.forget();
    if (!state.edit().clear().commit()) throw new IOException();
    phase = "idle";
    store.finishStaging();
  }

  @ReactMethod
  public void unlink(boolean localOnly, Promise p) {
    link.cancel();
    lane.execute(() -> {
      closePending();
      try {
        if (state.contains("pin")) {
          revoke();
          if (localOnly) forgetLocal();
        }
        p.resolve(null);
      } catch (Exception e) {
        p.reject("unlink", "Не удалось разорвать пару.");
      }
    });
  }

  private void closePending() {
    if (pending != null) try {
      pending.close();
    } catch (IOException ignored) {}
    pending = null;
  }

  private WifiProtocol connect(long ticket, WifiIdentity phone, String pin, InetSocketAddress address)
    throws Exception {
    Socket raw = link.connect(ticket, address);
    try {
      return new WifiProtocol(WifiIdentity.tls(raw, pin, phone));
    } catch (Exception e) {
      raw.close();
      throw e;
    }
  }

  private WifiProtocol open(long ticket, String pin) throws Exception {
    WifiIdentity phone = new WifiIdentity(false);
    InetSocketAddress remote;
    try {
      remote = WifiLink.address(state.getString("host", ""), state.getInt("port", 0));
      return connect(ticket, phone, pin, remote);
    } catch (IOException e) {
      if (WifiLink.denied(e)) throw e;
      link.check(ticket);
      try {
        remote = link.find(ticket, pin);
      } catch (Exception unavailable) {
        link.check(ticket);
        // Failure to discover a replacement address must not turn an
        // authentication error or a refused connection into "no Wi-Fi".
        throw e;
      }
      WifiProtocol client = connect(ticket, phone, pin, remote);
      state
        .edit()
        .putString("host", remote.getAddress().getHostAddress())
        .putInt("port", remote.getPort())
        .apply();
      return client;
    }
  }

  @ReactMethod
  public void exchange(boolean force, Promise p) {
    lane.execute(() -> {
      String answer = null;
      try {
        String pin = state.getString("pin", null);
        if (!active() || pin == null || pending != null) return;
        if (link.wifi(null) == null) throw new NoRouteToHostException();
        waitingFor = link.start();
        pending = open(waitingFor, pin);
        // This lane serializes all pair transitions. Once revoked, even a
        // restart may use the old identity only to deliver the revocation.
        if (state.getBoolean("unlinking", false)) {
          pending.unlink();
          link.check(waitingFor);
          pending.unlinked();
          forgetLocal();
          return;
        }
        long current = store.revision();
        boolean known = !force && version == current;
        JSONObject reply = pending.sync(store, known ? token : "", () -> {
          phase = "sync";
          notifyStatus();
        });
        link.check(waitingFor);
        if (!active()) throw new InterruptedIOException();
        if ("unlink".equals(reply.getString("op"))) {
          revoke();
          pending.unlinked();
          forgetLocal();
        } else if ("done".equals(reply.getString("op"))) {
          candidateToken = reply.getString("token");
          answer = reply.toString();
        } else if ("unchanged".equals(reply.getString("op"))) {
          phase = "ok";
          if (force) state.edit().putLong("last", System.currentTimeMillis()).apply();
        } else phase = "idle";
      } catch (WifiProtocol.Full e) {
        phase = "full";
      } catch (Exception e) {
        phase = failure(e, pending == null && e instanceof IOException ? "waiting" : "failed");
      } finally {
        if (answer == null) closePending();
        p.resolve(answer);
      }
    });
  }

  @ReactMethod
  public void finish(double revision, Promise p) {
    lane.execute(() -> {
      try {
        if (pending != null && active() && revision >= 0) {
          link.check(waitingFor);
          store.finishStaging();
          pending.saved();
          if ("sync".equals(phase)) transfers++;
          version = (long) revision;
          token = candidateToken;
          state.edit().putLong("last", System.currentTimeMillis()).apply();
          phase = "ok";
        } else phase = revision == -2 ? "failed" : "idle";
      } catch (Exception e) {
        phase = failure(e, "waiting");
      } finally {
        closePending();
        p.resolve(null);
      }
    });
  }
}
