package app.signalroom.player;

import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.spec.MGF1ParameterSpec;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

final class PairingRelay {
    private final String site;

    record Session(String id, String token, String code, PrivateKey key, long expiresAt) {}
    private record Response(int status, JSONObject body) {}

    static final class Ended extends IOException {}

    PairingRelay(String site) {
        this.site = site.endsWith("/") ? site.substring(0, site.length() - 1) : site;
    }

    Session start(String mac) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        JSONObject body = new JSONObject().put("mac", mac)
                .put("publicKey", Base64.encodeToString(keys.getPublic().getEncoded(), Base64.NO_WRAP));
        Response response = post("/api/start", body);
        if (response.status != 200) throw new IOException("Could not start pairing. Check your internet connection and try again.");
        JSONObject data = response.body;
        long expiresAt = SystemClock.elapsedRealtime() + data.getLong("expiresIn") * 1000;
        return new Session(data.getString("id"), data.getString("token"), data.getString("code"), keys.getPrivate(), expiresAt);
    }

    PlaylistClient.Source poll(Session session) throws Exception {
        if (SystemClock.elapsedRealtime() >= session.expiresAt()) throw new Ended();
        Response response = post("/api/take", deviceBody(session));
        if (response.status == 404) throw new Ended();
        if (response.status != 200) throw new IOException("Could not reach the pairing site.");
        JSONObject envelope = response.body.optJSONObject("envelope");
        if (envelope == null) return null;
        return decrypt(session.key(), envelope);
    }

    static PlaylistClient.Source decrypt(PrivateKey privateKey, JSONObject envelope) throws Exception {
        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
        rsa.init(Cipher.DECRYPT_MODE, privateKey,
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        byte[] key = rsa.doFinal(Base64.decode(envelope.getString("key"), Base64.DEFAULT));
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, Base64.decode(envelope.getString("iv"), Base64.DEFAULT)));
        byte[] plain = aes.doFinal(Base64.decode(envelope.getString("data"), Base64.DEFAULT));
        JSONObject details = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        String type = details.optString("type");
        if (!"m3u".equals(type) && !"xtream".equals(type)) throw new IllegalArgumentException("Unsupported playlist type");
        try {
            return PlaylistClient.Source.create(details.optString("name"), details.optString("address"),
                    details.optString("username"), details.optString("password"), "xtream".equals(type));
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Invalid playlist details", invalid);
        }
    }

    void cancel(Session session) {
        try {
            post("/api/cancel", deviceBody(session));
        } catch (Exception ignored) {
            // The server also expires uncompleted sessions.
        }
    }

    private static JSONObject deviceBody(Session session) throws Exception {
        return new JSONObject().put("id", session.id()).put("token", session.token());
    }

    private Response post(String path, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(site + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        connection.setFixedLengthStreamingMode(payload.length);
        try {
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }
            int status = connection.getResponseCode();
            if (status != 200) return new Response(status, null);
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream reply = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                for (int read; (read = in.read(buffer)) != -1;) {
                    if (reply.size() + read > 65536) throw new IOException("The pairing response is too large.");
                    reply.write(buffer, 0, read);
                }
                return new Response(status, new JSONObject(new String(reply.toByteArray(), StandardCharsets.UTF_8)));
            }
        } finally {
            connection.disconnect();
        }
    }
}
