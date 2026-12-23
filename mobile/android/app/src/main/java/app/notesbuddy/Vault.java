package app.notesbuddy;

import android.content.Context;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.util.concurrent.TimeUnit;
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
    if (!edit.commit()) throw new IOException("Ключ не сохранён");
  }

  String send(File image, String options) throws Exception {
    if (!has()) throw new IOException("Добавь ключ OpenAI в настройках");
    String[] parts = context.getSharedPreferences("vault", 0).getString(ALIAS, "").split("\\.");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], 2)));
    String secret = new String(cipher.doFinal(Base64.decode(parts[1], 2)), "UTF-8");
    JSONObject body = new JSONObject(options);
    byte[] bytes = java.nio.file.Files.readAllBytes(image.toPath());
    JSONObject content = new JSONObject()
      .put("type", "input_image")
      .put("detail", "original")
      .put("image_url", "data:image/png;base64," + Base64.encodeToString(bytes, 2));
    body.put(
      "input",
      new JSONArray().put(new JSONObject().put("role", "user").put("content", new JSONArray().put(content)))
    );
    Request request = new Request.Builder()
      .url("https://api.openai.com/v1/responses")
      .header("Authorization", "Bearer " + secret)
      .post(RequestBody.create(MediaType.get("application/json"), body.toString()))
      .build();
    try (Response r = HTTP.newCall(request).execute()) {
      if (!r.isSuccessful()) throw new IOException(
        "Ошибка OpenAI (" + r.code() + "). Проверь ключ, модель и лимит."
      );
      return r.body().string();
    }
  }
}
