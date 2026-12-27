package app.notesbuddy;

import static org.junit.Assert.*;

import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.system.ErrnoException;
import android.system.OsConstants;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import javax.net.ssl.SSLHandshakeException;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

/** Exercises the native transport without a camera, screen interaction or user archive. */
@RunWith(AndroidJUnit4.class)
public class WifiRouteTest extends Sandbox {

  @Test
  public void selectionAndErrors() throws Exception {
    assertFalse(WifiLink.viaVpn(false, true, false));
    assertFalse(WifiLink.viaVpn(false, false, true)); // only a bound Wi-Fi socket is allowed
    assertTrue(WifiLink.viaVpn(true, true, false));
    assertThrows(NoRouteToHostException.class, () -> WifiLink.viaVpn(true, false, true));
    assertThrows(NoRouteToHostException.class, () -> WifiLink.viaVpn(true, true, true));
    assertThrows(NoRouteToHostException.class, () -> WifiLink.viaVpn(true, false, false));
    assertEquals("wifi", WifiModule.failure(new NoRouteToHostException(), "pair"));
    assertEquals("restricted", WifiModule.failure(new SecurityException(), "pair"));
    assertEquals("restricted", WifiModule.failure(new SocketException("bind failed: EPERM"), "pair"));
    assertEquals(
      "restricted",
      WifiModule.failure(new IOException(new ErrnoException("bind", OsConstants.EACCES)), "pair")
    );
    assertEquals("waiting", WifiModule.failure(new ConnectException(), "pair"));
    assertEquals("waiting", WifiModule.failure(new SocketTimeoutException(), "pair"));
    assertEquals("trust", WifiModule.failure(new SSLHandshakeException("test"), "pair"));
    assertEquals("invite", WifiModule.failure(new EOFException(), "invite"));
    assertEquals("pair", WifiModule.failure(new IOException(), "pair"));
  }

  private WifiLink.Invitation decode(File invitation) throws Exception {
    var pixels = android.graphics.BitmapFactory.decodeFile(invitation.getPath());
    assertNotNull(pixels);
    assertTrue(invitation.delete());
    int n = pixels.getWidth();
    int[] rgb = new int[n * n];
    pixels.getPixels(rgb, 0, n, 0, 0, n, n);
    return new WifiLink.Invitation(PairCamera.decode(new QRCodeReader(), new RGBLuminanceSource(n, n, rgb)));
  }

  @Test
  public void device() throws Exception {
    Assume.assumeTrue("vpn".equals(InstrumentationRegistry.getArguments().getString("route")));
    assertEquals("app.notesbuddy.uitest", context.getPackageName());
    var networks = context.getSystemService(ConnectivityManager.class);
    var caps = networks.getNetworkCapabilities(networks.getActiveNetwork());
    assertNotNull(caps);
    assertTrue("Expected VPN", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
    assertTrue("Expected Wi-Fi", caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
    var dir = context.getFilesDir();
    var invite = decode(new File(dir, "invite.png"));
    WifiLink link = new WifiLink(context);
    link.resume();
    try (Store scratch = new Store(context)) {
      store = scratch;
      assertTrue(store.read().isEmpty());
      archive(1, 0, false, true);
      for (int i = 0; i < edits.length(); i++) edits.getJSONObject(i).put("legacy", true);
      JSONObject doc = new JSONObject().put("version", 3).put("edits", edits).put("removed", new JSONArray());
      store.save(doc.toString(), names);
      long ticket = link.start();
      assertThrows(NoRouteToHostException.class, () ->
        link.connect(ticket, WifiLink.address("192.0.2.1", 1))
      );
      var phoneKey = new WifiIdentity(true);
      try (var raw = link.connect(ticket, invite.address)) {
        String wrong = (invite.pin.startsWith("0") ? "1" : "0") + invite.pin.substring(1);
        assertThrows(SSLHandshakeException.class, () -> WifiIdentity.tls(raw, wrong, null));
      }
      try (
        var raw = link.connect(ticket, invite.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, invite.pin, null))
      ) {
        String code = client.request(invite.code, phoneKey);
        Files.write(
          new File(dir, "confirm").toPath(),
          code.getBytes(java.nio.charset.StandardCharsets.US_ASCII)
        );
        client.awaitApproval();
        client.accept();
      }
      String token;
      try (
        var raw = link.connect(ticket, invite.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, invite.pin, new WifiIdentity(false)))
      ) {
        JSONObject reply = client.sync(store, "", () -> {});
        assertEquals("done", reply.getString("op"));
        token = reply.getString("token");
        // The two fixtures have distinct IDs and no conflicts. The normal JS
        // merge and UI are exercised by WifiTest on the emulator.
        JSONArray delta = reply.getJSONArray("edits");
        for (int i = 0; i < delta.length(); i++) edits.put(delta.getJSONObject(i));
        assertEquals(4, Expiry.files(doc).size());
        store.save(doc.toString(), new JSONArray(Expiry.files(doc)));
        store.finishStaging();
        client.saved();
      }
      long revision = store.revision();
      link.pause();
      assertThrows(InterruptedIOException.class, () -> link.connect(ticket, invite.address));
      link.resume();
      try (
        var raw = link.connect(link.start(), invite.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, invite.pin, new WifiIdentity(false)))
      ) {
        assertEquals(
          "unchanged",
          client.sync(store, token, () -> fail("Unexpected transfer")).getString("op")
        );
        assertEquals(revision, store.revision());
      }
      // No foreground UI required. Exercise both directions over the
      // actual route and rotate both identities between the sessions.
      try (
        var raw = link.connect(link.start(), invite.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, invite.pin, phoneKey))
      ) {
        client.unlink();
        client.unlinked();
      }
      WifiIdentity.forget();
      File ready = new File(dir, "ready");
      waitUntil("new invitation", ready::exists, 15000);
      var second = decode(new File(dir, "second.png"));
      assertNotEquals(invite.pin, second.pin);
      var nextKey = new WifiIdentity(true);
      try (
        var raw = link.connect(link.start(), second.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, second.pin, null))
      ) {
        String code = client.request(second.code, nextKey);
        Files.write(
          new File(dir, "second-confirm").toPath(),
          code.getBytes(java.nio.charset.StandardCharsets.US_ASCII)
        );
        client.awaitApproval();
        client.accept();
      }
      File stopped = new File(dir, "unlinking");
      waitUntil("Mac requested unlink", stopped::exists, 15000);
      try (
        var raw = link.connect(link.start(), second.address);
        var client = new WifiProtocol(WifiIdentity.tls(raw, second.pin, nextKey))
      ) {
        assertEquals("unlink", client.sync(store, "", () -> fail("Revoked pair sent data")).getString("op"));
        client.unlinked();
      }
      assertEquals(revision, store.revision());
      assertEquals(4, Expiry.files(new JSONObject(store.read())).size());
      assertTrue(
        networks
          .getNetworkCapabilities(networks.getActiveNetwork())
          .hasTransport(NetworkCapabilities.TRANSPORT_VPN)
      );
    } finally {
      link.pause();
      WifiIdentity.forget();
    }
  }
}
