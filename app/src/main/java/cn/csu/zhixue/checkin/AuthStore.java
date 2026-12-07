package cn.csu.zhixue.checkin;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keeps the short-lived business token and CAS session cookie on this device only. */
final class AuthStore {
    private static final String KEY_ALIAS = "zhxg_checkin_auth_v1";
    private static final String PREFS = "private_auth";

    static final class Session {
        final String token;
        final String casual;
        final String casCookie;
        final String username;
        final String password;

        Session(String token, String casual, String casCookie) {
            this(token, casual, casCookie, "", "");
        }

        Session(String token, String casual, String casCookie, String username, String password) {
            this.token = token;
            this.casual = casual;
            this.casCookie = casCookie;
            this.username = username;
            this.password = password;
        }
    }

    private AuthStore() {}

    static void save(Context context, Session session) throws Exception {
        JSONObject data = new JSONObject();
        data.put("token", session.token);
        data.put("casual", session.casual);
        data.put("casCookie", session.casCookie);
        data.put("username", session.username);
        data.put("password", session.password);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));
        prefs(context).edit()
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("value", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .apply();
    }

    static Session load(Context context) {
        String iv = prefs(context).getString("iv", "");
        String value = prefs(context).getString("value", "");
        if (iv.isEmpty() || value.isEmpty()) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            JSONObject data = new JSONObject(new String(cipher.doFinal(
                    Base64.decode(value, Base64.NO_WRAP)), StandardCharsets.UTF_8));
            return new Session(data.optString("token"), data.optString("casual"),
                    data.optString("casCookie"), data.optString("username"),
                    data.optString("password"));
        } catch (Exception error) {
            return null;
        }
    }

    static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
