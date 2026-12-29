package app.notesbuddy;

import static app.notesbuddy.RecognitionIssue.Kind;

import android.content.Context;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.crypto.*;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import okhttp3.*;
import org.json.*;

final class Vault {

  private final Context context;
  private static final String ALIAS = "openai-v1";
  private static final OkHttpClient HTTP = new OkHttpClient.Builder()
    .retryOnConnectionFailure(false)
    .addNetworkInterceptor(chain -> {
      // Do not let HTTP follow-ups resend a metered POST, even on Retry-After: 0.
      var sent = chain.request().tag(AtomicBoolean.class);
      if (sent == null || !sent.compareAndSet(false, true)) throw new IOException();
      var current = chain.request().tag(BooleanSupplier.class);
      if (current != null && !current.getAsBoolean()) throw new IOException();
      return chain.proceed(chain.request());
    })
    .followRedirects(false)
    .followSslRedirects(false)
    .callTimeout(155, TimeUnit.SECONDS)
    .readTimeout(145, TimeUnit.SECONDS)
    .build();

  Vault(Context c) {
    context = c;
  }

  private SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
    KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    gen.init(
      new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    );
    return gen.generateKey();
  }

  boolean has() {
    return context.getSharedPreferences("vault", 0).contains(ALIAS);
  }

  // In-memory only. A restarted process never resumes a paid follow-up.
  private static long generation;

  static synchronized long generation() {
    return generation;
  }

  void save(String value) throws Exception {
    var edit = context.getSharedPreferences("vault", 0).edit();
    if (value.isEmpty()) edit.remove(ALIAS);
    else {
      if (!value.matches("[!-~]{12,512}")) throw new IOException("Проверь ключ API");
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, key());
      edit.putString(
        ALIAS,
        Base64.encodeToString(c.getIV(), 2) +
          "." +
          Base64.encodeToString(c.doFinal(value.getBytes("UTF-8")), 2)
      );
    }
    synchronized (Vault.class) {
      generation++;
      if (!edit.commit()) throw new IOException("Ключ не сохранён");
    }
  }

  private String secret() throws Exception {
    if (!has()) throw new RecognitionIssue(Kind.KEY);
    String[] parts = context.getSharedPreferences("vault", 0).getString(ALIAS, "").split("\\.");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], 2)));
    return new String(cipher.doFinal(Base64.decode(parts[1], 2)), "UTF-8");
  }

  static final class Reply {

    final int status;
    final String body;

    Reply(int status, String body) {
      this.status = status;
      this.body = body;
    }
  }

  // PageNumber checks nesting depth before the first recursive JSON parse.
  static Reply readDecision(Response r) throws IOException {
    if (!r.isSuccessful() || r.body() == null || r.body().source().request(32001)) throw new IOException();
    return new Reply(r.code(), r.body().string());
  }

  static Reply read(Response r) throws IOException {
    if (!r.isSuccessful()) throw RecognitionIssue.from(r);
    if (r.body() == null) throw new RecognitionIssue(Kind.EMPTY, r.code());
    String raw;
    try {
      raw = r.body().string();
    } catch (InterruptedIOException e) {
      throw new RecognitionIssue(Kind.TIMEOUT, r.code());
    } catch (IOException | OutOfMemoryError e) {
      throw new RecognitionIssue(Kind.UNCONFIRMED, r.code());
    }
    if (raw.trim().isEmpty()) throw new RecognitionIssue(Kind.EMPTY, r.code());
    if (raw.length() > 400000) throw new RecognitionIssue(Kind.FORMAT, r.code());
    try {
      var data = new JSONObject(raw);
      if ("failed".equals(data.optString("status"))) throw RecognitionIssue.service(
        r.code(),
        data.optJSONObject("error")
      );
    } catch (JSONException invalid) {
      // The local parser classifies a malformed response and acknowledges it atomically.
    }
    return new Reply(r.code(), raw);
  }

  Reply send(File image, String options) throws JSONException {
    JSONObject body = new JSONObject(options);
    body.put(
      "input",
      new JSONArray().put(
        new JSONObject()
          .put("role", "user")
          .put("content", new JSONArray().put(imagePart(image).put("detail", "original")))
      )
    );
    return post(body.toString(), null);
  }

  String number(File image, java.util.function.BiFunction<File, String, String> fake, BooleanSupplier current)
    throws JSONException {
    var body = PageNumber.request(imagePart(image)).toString();
    if (!current.getAsBoolean()) return null;
    return PageNumber.parse(fake == null ? post(body, current).body : fake.apply(image, body));
  }

  private static JSONObject imagePart(File image) throws JSONException {
    byte[] bytes;
    try {
      bytes = java.nio.file.Files.readAllBytes(image.toPath());
      if (bytes.length == 0) throw new IOException();
    } catch (IOException | SecurityException | OutOfMemoryError e) {
      throw new RecognitionIssue(Kind.IMAGE);
    }
    return new JSONObject()
      .put("type", "input_image")
      .put(
        "image_url",
        (image.getName().endsWith(".jpg") ? "data:image/jpeg;base64," : "data:image/png;base64,") +
          Base64.encodeToString(bytes, 2)
      );
  }

  private Reply post(String body, BooleanSupplier current) {
    boolean decision = current != null;
    String secret;
    try {
      secret = secret();
    } catch (Exception inaccessible) {
      throw new RecognitionIssue(Kind.KEY);
    }
    var sent = new AtomicBoolean();
    Request request = new Request.Builder()
      .tag(AtomicBoolean.class, sent)
      .tag(BooleanSupplier.class, current)
      .url(decision ? "https://api.openai.com/v1/decisions" : "https://api.openai.com/v1/responses")
      .header("Authorization", "Bearer " + secret)
      .post(RequestBody.create(MediaType.get("application/json"), body))
      .build();
    var call = HTTP.newCall(request);
    if (decision) call.timeout().timeout(10, TimeUnit.SECONDS);
    try (Response r = call.execute()) {
      return decision ? readDecision(r) : read(r);
    } catch (IOException e) {
      throw new RecognitionIssue(
        !sent.get() ? Kind.CONNECT : e instanceof InterruptedIOException ? Kind.TIMEOUT : Kind.UNCONFIRMED
      );
    }
  }
}
