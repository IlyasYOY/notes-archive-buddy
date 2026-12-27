package app.notesbuddy;

import android.content.Context;
import android.net.*;
import android.net.nsd.*;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Resolve only the expected anonymous service. Every endpoint, including the
 * QR endpoint and cached addresses, must be directly on a Wi-Fi subnet. */
final class WifiLink {

  static final String TYPE = "_nab-sync._tcp.";
  private final ConnectivityManager networks;
  private final NsdManager dns;
  private final AtomicReference<Socket> active = new AtomicReference<>();
  private volatile long generation;
  private volatile boolean foreground;
  private volatile CountDownLatch waiting;

  WifiLink(Context context) {
    networks = context.getSystemService(ConnectivityManager.class);
    dns = context.getSystemService(NsdManager.class);
  }

  static final class Invitation {

    final String pin, code;
    final InetSocketAddress address;

    Invitation(String value) throws Exception {
      if (value == null || value.length() > 192) throw new IOException();
      String[] parts = value.split("[|]", -1);
      if (
        parts.length != 5 ||
        !parts[0].equals("nab1") ||
        !parts[2].matches("[0-9]{1,5}") ||
        !parts[3].matches("[a-f0-9]{64}") ||
        !parts[4].matches("[a-zA-Z0-9_-]{43}")
      ) throw new IOException();
      pin = parts[3];
      code = parts[4];
      address = address(parts[1], Integer.parseInt(parts[2]));
    }
  }

  static InetSocketAddress address(String ip, int port) throws Exception {
    if (port <= 0 || port > 65535 || !InetAddresses.isNumericAddress(ip)) throw new IOException();
    InetAddress parsed = InetAddresses.parseNumericAddress(ip);
    if (
      !(parsed instanceof Inet4Address) ||
      parsed.isAnyLocalAddress() ||
      parsed.isLoopbackAddress() ||
      parsed.isMulticastAddress()
    ) throw new IOException();
    return new InetSocketAddress(parsed, port);
  }

  void resume() {
    foreground = true;
  }

  void pause() {
    foreground = false;
    cancel();
  }

  void cancel() {
    generation++;
    CountDownLatch latch = waiting;
    if (latch != null) latch.countDown();
    Socket socket = active.getAndSet(null);
    if (socket != null) try {
      socket.close();
    } catch (IOException ignored) {}
  }

  long start() throws IOException {
    long ticket = generation;
    check(ticket);
    return ticket;
  }

  void check(long ticket) throws IOException {
    if (!foreground || ticket != generation) throw new InterruptedIOException();
  }

  Network wifi(InetAddress target) {
    for (Network network : networks.getAllNetworks()) {
      NetworkCapabilities caps = networks.getNetworkCapabilities(network);
      if (
        caps == null ||
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
      ) continue;
      if (onSubnet(networks.getLinkProperties(network), target)) return network;
    }
    return null;
  }

  static boolean onSubnet(LinkProperties props, InetAddress target) {
    if (props == null) return false;
    for (LinkAddress local : props.getLinkAddresses()) {
      if (!(local.getAddress() instanceof Inet4Address) || local.getPrefixLength() <= 0) continue;
      if (
        target == null ||
        (!target.equals(local.getAddress()) &&
          new IpPrefix(local.getAddress(), local.getPrefixLength()).contains(target))
      ) return true;
    }
    return false;
  }

  // The VPN may forbid selecting any other network, even for a directly
  // connected peer. Let Android route that socket, never request a bypass.
  static boolean viaVpn(boolean vpn, boolean wifi, boolean cellular) throws NoRouteToHostException {
    if (!vpn) return false;
    if (!wifi || cellular) throw new NoRouteToHostException();
    return true;
  }

  private static boolean viaVpn(NetworkCapabilities caps) throws NoRouteToHostException {
    if (caps == null) throw new NoRouteToHostException();
    return viaVpn(
      caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
      caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    );
  }

  // A plain socket follows the VPN, whose physical transport can change
  // without closing the connection. Stop the transfer if Wi-Fi goes away.
  private final class VpnSocket extends Socket {

    private final Network vpn, local;
    private final InetAddress peer;
    private final ConnectivityManager.NetworkCallback monitor = new ConnectivityManager.NetworkCallback() {
      @Override
      public void onLost(Network network) {
        if (network.equals(vpn)) abort();
      }

      @Override
      public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
        try {
          if (!vpn.equals(network) || !viaVpn(caps)) abort();
        } catch (NoRouteToHostException unavailable) {
          abort();
        }
      }
    };

    private final ConnectivityManager.NetworkCallback physical = new ConnectivityManager.NetworkCallback() {
      @Override
      public void onLost(Network network) {
        if (network.equals(local)) abort();
      }

      @Override
      public void onLinkPropertiesChanged(Network network, LinkProperties props) {
        if (network.equals(local) && !onSubnet(props, peer)) abort();
      }
    };

    VpnSocket(Network vpn, Network local, InetAddress peer) throws IOException {
      this.vpn = vpn;
      this.local = local;
      this.peer = peer;
      synchronized (this) {
        networks.registerDefaultNetworkCallback(monitor);
        try {
          networks.registerNetworkCallback(
            new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            physical
          );
        } catch (RuntimeException e) {
          networks.unregisterNetworkCallback(monitor);
          throw e;
        }
      }
    }

    void abort() {
      try {
        close();
      } catch (IOException ignored) {}
    }

    @Override
    public synchronized void close() throws IOException {
      if (isClosed()) return;
      try {
        super.close();
      } finally {
        networks.unregisterNetworkCallback(monitor);
        networks.unregisterNetworkCallback(physical);
      }
    }
  }

  static boolean denied(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof SecurityException) return true;
      if (
        cause instanceof ErrnoException errno &&
        (errno.errno == OsConstants.EACCES || errno.errno == OsConstants.EPERM)
      ) return true;
      // Some Android socket factories only expose the symbolic errno.
      if (
        cause instanceof SocketException &&
        cause.getMessage() != null &&
        cause.getMessage().matches(".*\\b(EPERM|EACCES)\\b.*")
      ) return true;
    }
    return false;
  }

  Socket connect(long ticket, InetSocketAddress address) throws IOException {
    check(ticket);
    InetAddress peer = address.getAddress();
    if (peer == null) throw new NoRouteToHostException();
    Network network = wifi(peer);
    if (network == null) throw new NoRouteToHostException();
    Network current = networks.getActiveNetwork();
    boolean vpn = current != null && viaVpn(networks.getNetworkCapabilities(current));
    Socket socket = vpn ? new VpnSocket(current, network, peer) : network.getSocketFactory().createSocket();
    active.set(socket);
    try {
      check(ticket);
      if (vpn && !current.equals(networks.getActiveNetwork())) throw new NoRouteToHostException();
      socket.connect(address, 2500);
      check(ticket);
      if (
        !network.equals(wifi(peer)) ||
        (vpn &&
          (!current.equals(networks.getActiveNetwork()) || !viaVpn(networks.getNetworkCapabilities(current))))
      ) throw new NoRouteToHostException();
      return socket;
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e;
    }
  }

  InetSocketAddress find(long ticket, String pin) throws Exception {
    check(ticket);
    String service = "NAB-" + pin.substring(0, 16);
    AtomicReference<InetSocketAddress> result = new AtomicReference<>();
    CountDownLatch latch = new CountDownLatch(1);
    waiting = latch;
    NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
      public void onDiscoveryStarted(String type) {}

      public void onDiscoveryStopped(String type) {}

      public void onServiceLost(NsdServiceInfo info) {}

      public void onStartDiscoveryFailed(String type, int error) {
        latch.countDown();
      }

      public void onStopDiscoveryFailed(String type, int error) {}

      public void onServiceFound(NsdServiceInfo info) {
        if (!service.equals(info.getServiceName()) || ticket != generation) return;
        try {
          dns.resolveService(
            info,
            new NsdManager.ResolveListener() {
              public void onResolveFailed(NsdServiceInfo i, int error) {
                latch.countDown();
              }

              public void onServiceResolved(NsdServiceInfo i) {
                try {
                  List<InetAddress> addresses = android.os.Build.VERSION.SDK_INT >= 34
                    ? i.getHostAddresses()
                    : Collections.singletonList(i.getHost());
                  for (InetAddress host : addresses) {
                    if (!(host instanceof Inet4Address)) continue;
                    InetSocketAddress candidate = address(host.getHostAddress(), i.getPort());
                    if (wifi(host) != null) {
                      result.set(candidate);
                      break;
                    }
                  }
                } catch (Exception ignored) {}
                latch.countDown();
              }
            }
          );
        } catch (RuntimeException unavailable) {
          // The local network permission or Wi-Fi may disappear during discovery.
          latch.countDown();
        }
      }
    };
    try {
      check(ticket);
      dns.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
      latch.await(3500, TimeUnit.MILLISECONDS);
    } finally {
      waiting = null;
      try {
        dns.stopServiceDiscovery(listener);
      } catch (RuntimeException ignored) {}
    }
    check(ticket);
    if (result.get() == null) throw new NoRouteToHostException();
    return result.get();
  }
}
