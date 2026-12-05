package com.cocode.vcode.ide.platform;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.SecretStore;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Objects;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Android KeyStore AES-GCM backed {@link SecretStore} matching the encryption scheme used by
 * {@link com.cocode.vcode.ide.git.core.GitCredentialStore}.
 */
public final class AndroidSecretStore implements SecretStore {

    private static final String TAG = "AndroidSecretStore";
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEYSTORE_ALIAS = "VCodeGitKey";
    private static final String PREFS_NAME = "vcode_secret_store";
    private static final String CIPHER_ALGO = "AES/GCM/NoPadding";
    private static final int GCM_TAG_LENGTH = 128;
    private static final String SEPARATOR = "::";

    private final Context appContext;
    private final IdeLogger logger;

    public AndroidSecretStore(@NonNull Context context, @NonNull IdeLogger logger) {
        Objects.requireNonNull(context, "context");
        this.logger = Objects.requireNonNull(logger, "logger");
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    private SharedPreferences getPrefs() {
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
        ks.load(null);
        if (!ks.containsAlias(KEYSTORE_ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
            kg.init(new KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        }
        KeyStore.SecretKeyEntry entry =
                (KeyStore.SecretKeyEntry) ks.getEntry(KEYSTORE_ALIAS, null);
        if (entry == null) {
            throw new IllegalStateException("Keystore entry missing for alias " + KEYSTORE_ALIAS);
        }
        return entry.getSecretKey();
    }

    @Override
    public void put(@NonNull String key, @NonNull String value) {
        if (key == null || value == null) {
            return;
        }
        try {
            SecretKey secretKey = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(CIPHER_ALGO);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey);
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            String combined = Base64.encodeToString(iv, Base64.NO_WRAP)
                    + SEPARATOR
                    + Base64.encodeToString(encrypted, Base64.NO_WRAP);
            getPrefs().edit().putString(key, combined).apply();
        } catch (Exception e) {
            logger.e(TAG, "Failed to encrypt secret for key: " + key, e);
        }
    }

    @Nullable
    @Override
    public String get(@NonNull String key) {
        if (key == null) {
            return null;
        }
        String combined = getPrefs().getString(key, null);
        if (combined == null || !combined.contains(SEPARATOR)) {
            return null;
        }
        try {
            String[] parts = combined.split(SEPARATOR, 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(parts[1], Base64.NO_WRAP);
            SecretKey secretKey = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(CIPHER_ALGO);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH, iv));
            byte[] decrypted = cipher.doFinal(encrypted);
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (Exception e) {
            logger.e(TAG, "Failed to decrypt secret for key: " + key, e);
            return null;
        }
    }

    @Override
    public void remove(@NonNull String key) {
        if (key != null) {
            getPrefs().edit().remove(key).apply();
        }
    }
}
