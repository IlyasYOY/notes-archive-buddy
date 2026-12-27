package app.notesbuddy;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.Socket;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

/** One app-private, non-exportable signing key. No access to the model API key. */
final class WifiIdentity extends X509ExtendedKeyManager {

  private static final String ALIAS = "nab-wifi-client-v1";
  private final PrivateKey key;
  private final X509Certificate certificate;

  private static KeyStore store() throws Exception {
    KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
    keys.load(null);
    return keys;
  }

  static void forget() throws Exception {
    store().deleteEntry(ALIAS);
  }

  WifiIdentity(boolean fresh) throws Exception {
    if (fresh) {
      forget();
      KeyPairGenerator generator = KeyPairGenerator.getInstance(
        KeyProperties.KEY_ALGORITHM_EC,
        "AndroidKeyStore"
      );
      generator.initialize(
        new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
          .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
          // Conscrypt signs an already hashed TLS transcript using NONEwithECDSA.
          .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
          .setCertificateSubject(new X500Principal("CN=Notes Archive Buddy Android"))
          .setCertificateNotBefore(new Date(System.currentTimeMillis() - 86400000L))
          .setCertificateNotAfter(new Date(System.currentTimeMillis() + 3650L * 86400000L))
          .build()
      );
      generator.generateKeyPair();
    }
    KeyStore keys = store();
    key = (PrivateKey) keys.getKey(ALIAS, null);
    certificate = (X509Certificate) keys.getCertificate(ALIAS);
    if (key == null || certificate == null) throw new KeyStoreException();
  }

  String encoded() throws Exception {
    return Base64.encodeToString(certificate.getEncoded(), Base64.NO_WRAP);
  }

  static String pin(X509Certificate cert) throws GeneralSecurityException {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
    StringBuilder result = new StringBuilder();
    for (byte b : digest) result.append(Integer.toHexString(256 + (b & 255)).substring(1));
    return result.toString();
  }

  String code() throws GeneralSecurityException {
    return pin(certificate).substring(0, 8).toUpperCase(java.util.Locale.ROOT);
  }

  static SSLSocket tls(Socket raw, String mac, WifiIdentity paired) throws Exception {
    if (!mac.matches("[a-f0-9]{64}")) throw new CertificateException();
    X509TrustManager trust = new X509TrustManager() {
      public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
      }

      public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
        throw new CertificateException();
      }

      public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
        if (chain == null || chain.length != 1) throw new CertificateException();
        try {
          chain[0].checkValidity();
          if (!mac.equals(pin(chain[0]))) throw new CertificateException();
        } catch (GeneralSecurityException e) {
          throw new CertificateException(e);
        }
      }
    };
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(
      paired == null ? new KeyManager[0] : new KeyManager[] { paired },
      new TrustManager[] { trust },
      null
    );
    SSLSocket socket = (SSLSocket) context
      .getSocketFactory()
      .createSocket(raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
    socket.setEnabledProtocols(new String[] { "TLSv1.3", "TLSv1.2" });
    socket.setSoTimeout(8000);
    socket.startHandshake();
    socket.setSoTimeout(45000);
    return socket;
  }

  public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
    return ALIAS;
  }

  public String chooseEngineClientAlias(String[] types, Principal[] issuers, SSLEngine engine) {
    return ALIAS;
  }

  public String[] getClientAliases(String type, Principal[] issuers) {
    return new String[] { ALIAS };
  }

  public X509Certificate[] getCertificateChain(String alias) {
    return ALIAS.equals(alias) ? new X509Certificate[] { certificate } : null;
  }

  public PrivateKey getPrivateKey(String alias) {
    return ALIAS.equals(alias) ? key : null;
  }

  public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
    return null;
  }

  public String[] getServerAliases(String type, Principal[] issuers) {
    return null;
  }
}
