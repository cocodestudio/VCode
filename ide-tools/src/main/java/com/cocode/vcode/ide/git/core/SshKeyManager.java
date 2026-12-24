package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.Session;

import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.transport.SshTransport;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.ssh.jsch.JschConfigSessionFactory;
import org.eclipse.jgit.transport.ssh.jsch.OpenSshConfig;
import org.eclipse.jgit.util.FS;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Manages SSH keypairs (Ed25519 preferred with RSA-3072 fallback and legacy id_rsa support),
 * owner-only file permissions, pre-seeded known_hosts verification, and JGit transport setup.
 */
public class SshKeyManager {

    private static final String KEY_COMMENT = "vcode@vcode";
    private static final String ED25519_PRIVATE_NAME = "id_ed25519";
    private static final String ED25519_PUBLIC_NAME = "id_ed25519.pub";
    private static final String RSA_PRIVATE_NAME = "id_rsa";
    private static final String RSA_PUBLIC_NAME = "id_rsa.pub";
    private static final String KNOWN_HOSTS_NAME = "known_hosts";
    private static final int RSA_KEY_SIZE = 3072;

    // Official ssh-ed25519 host keys published by GitHub, GitLab, and Bitbucket.
    private static final List<String> DEFAULT_KNOWN_HOSTS = Arrays.asList(
            "github.com ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl",
            "gitlab.com ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAfuCHKVTjquxvt6CM6tdG4SLp1Btn/nOeHHE5UOzRdf",
            "bitbucket.org ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIazEu89wgQZ4bqs3d63QSMzYVa0MuJ2e2gKTKqu+UUO"
    );

    public static File getSshDir() {
        return getSshDir(StoragePaths.Global.get().filesDir());
    }

    public static File getSshDir(@Nullable Object context) {
        return getSshDir();
    }

    public static File getSshDir(@Nullable File filesDir) {
        File root = filesDir != null ? filesDir : StoragePaths.Global.get().filesDir();
        File sshDir = new File(root, ".ssh");
        if (!sshDir.exists()) {
            sshDir.mkdirs();
        }
        return sshDir;
    }

    @NonNull
    public static File getKnownHostsFile(@Nullable File filesDir) {
        return new File(getSshDir(filesDir), KNOWN_HOSTS_NAME);
    }

    /**
     * Returns the active private key file, preferring Ed25519 and falling back to legacy RSA.
     */
    @NonNull
    public static File getPrivateKeyFile(@Nullable File filesDir) {
        File sshDir = getSshDir(filesDir);
        File ed25519 = new File(sshDir, ED25519_PRIVATE_NAME);
        if (ed25519.exists()) {
            return ed25519;
        }
        File rsa = new File(sshDir, RSA_PRIVATE_NAME);
        if (rsa.exists()) {
            return rsa;
        }
        return ed25519;
    }

    @NonNull
    public static File getPublicKeyFile(@Nullable File filesDir) {
        File sshDir = getSshDir(filesDir);
        File ed25519Pub = new File(sshDir, ED25519_PUBLIC_NAME);
        if (ed25519Pub.exists()) {
            return ed25519Pub;
        }
        File rsaPub = new File(sshDir, RSA_PUBLIC_NAME);
        if (rsaPub.exists()) {
            return rsaPub;
        }
        return ed25519Pub;
    }

    public static boolean hasKeys() {
        return hasKeys(StoragePaths.Global.get().filesDir());
    }

    public static boolean hasKeys(@Nullable File filesDir) {
        return getPrivateKeyFile(filesDir).exists() && getPublicKeyFile(filesDir).exists();
    }

    @NonNull
    public static String getKeyAlgorithm(@Nullable File filesDir) {
        try {
            if (!getPublicKeyFile(filesDir).exists()) {
                return "";
            }
            String pub = readPublicKey(filesDir);
            if (pub.startsWith("ssh-ed25519")) {
                return "Ed25519";
            }
            if (pub.startsWith("ssh-rsa")) {
                return "RSA";
            }
            if (pub.startsWith("ecdsa-")) {
                return "ECDSA";
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    @NonNull
    public static String getKeyFingerprintSha256(@Nullable File filesDir) throws Exception {
        String pubLine = readPublicKey(filesDir).trim();
        String[] parts = pubLine.split("\\s+");
        if (parts.length < 2) {
            throw new IllegalArgumentException("Invalid OpenSSH public key format");
        }
        byte[] keyBytes = Base64.getDecoder().decode(parts[1]);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(keyBytes);
        String encoded = Base64.getEncoder().withoutPadding().encodeToString(digest);
        return "SHA256:" + encoded;
    }

    /**
     * Ensures known_hosts exists and includes official host keys for GitHub, GitLab, and Bitbucket
     * without overwriting any host entries already trusted by the user.
     */
    @NonNull
    public static File ensureDefaultKnownHosts(@Nullable File filesDir) throws Exception {
        File knownHosts = getKnownHostsFile(filesDir);
        List<String> existingLines = new ArrayList<>();
        if (knownHosts.exists()) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(knownHosts), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    existingLines.add(line);
                }
            }
        }

        List<String> toAppend = new ArrayList<>();
        for (String entry : DEFAULT_KNOWN_HOSTS) {
            String[] parts = entry.split("\\s+");
            String host = parts[0];
            String type = parts[1];
            boolean alreadyPresent = false;
            for (String existing : existingLines) {
                String trimmed = existing.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                if (trimmed.startsWith(host + " " + type + " ") || trimmed.contains("," + host + " " + type + " ")) {
                    alreadyPresent = true;
                    break;
                }
            }
            if (!alreadyPresent) {
                toAppend.add(entry);
            }
        }

        if (!toAppend.isEmpty() || !knownHosts.exists()) {
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(knownHosts, true), StandardCharsets.UTF_8))) {
                for (String entry : toAppend) {
                    writer.write(entry);
                    writer.newLine();
                }
            }
        }
        return knownHosts;
    }

    /**
     * Appends or replaces a host key entry in known_hosts after explicit user verification.
     */
    public static void trustHostKey(@Nullable File filesDir,
                                    @NonNull String host,
                                    @NonNull String keyType,
                                    @NonNull String base64Key) throws Exception {
        String cleanHost = host.trim();
        String cleanType = keyType.trim();
        String cleanKey = base64Key.trim();
        if (cleanHost.isEmpty() || cleanType.isEmpty() || cleanKey.isEmpty()) {
            throw new IllegalArgumentException("Host, keyType, and base64Key must not be empty");
        }
        File knownHosts = ensureDefaultKnownHosts(filesDir);
        byte[] decoded = Base64.getDecoder().decode(cleanKey);
        JSch jsch = new JSch();
        jsch.setKnownHosts(knownHosts.getAbsolutePath());
        HostKey hk = new HostKey(cleanHost, decoded);
        jsch.getHostKeyRepository().add(hk, null);
    }

    public static TransportConfigCallback getTransportConfigCallback() {
        return getTransportConfigCallback(StoragePaths.Global.get().filesDir());
    }

    public static TransportConfigCallback getTransportConfigCallback(@Nullable File filesDir) {
        File resolvedFilesDir = filesDir != null ? filesDir : StoragePaths.Global.get().filesDir();
        return new TransportConfigCallback() {
            @Override
            public void configure(Transport transport) {
                if (transport instanceof SshTransport) {
                    SshTransport sshTransport = (SshTransport) transport;
                    sshTransport.setSshSessionFactory(new JschConfigSessionFactory() {
                        @Override
                        protected void configure(OpenSshConfig.Host host, Session session) {
                            session.setConfig("StrictHostKeyChecking", "yes");
                            session.setConfig("PubkeyAcceptedAlgorithms",
                                    "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256");
                        }

                        @Override
                        protected JSch createDefaultJSch(FS fs) throws JSchException {
                            JSch defaultJSch = super.createDefaultJSch(fs);
                            defaultJSch.removeAllIdentity();
                            try {
                                File knownHosts = ensureDefaultKnownHosts(resolvedFilesDir);
                                defaultJSch.setKnownHosts(knownHosts.getAbsolutePath());
                            } catch (Exception e) {
                                throw new JSchException("Failed to initialize known_hosts: " + e.getMessage(), e);
                            }
                            if (resolvedFilesDir != null) {
                                File privateKey = getPrivateKeyFile(resolvedFilesDir);
                                if (privateKey.exists()) {
                                    defaultJSch.addIdentity(privateKey.getAbsolutePath());
                                }
                            }
                            return defaultJSch;
                        }
                    });
                }
            }
        };
    }

    public static void generateKeys() throws Exception {
        generateKeyPair(StoragePaths.Global.get().filesDir(), null);
    }

    public static void generateKeys(@Nullable File filesDir) throws Exception {
        generateKeyPair(filesDir, null);
    }

    public static void regenerateKeyPair(@Nullable File filesDir) throws Exception {
        File sshDir = getSshDir(filesDir);
        new File(sshDir, ED25519_PRIVATE_NAME).delete();
        new File(sshDir, ED25519_PUBLIC_NAME).delete();
        new File(sshDir, RSA_PRIVATE_NAME).delete();
        new File(sshDir, RSA_PUBLIC_NAME).delete();
        generateKeyPair(filesDir, null);
    }

    /**
     * Generates an Ed25519 keypair when supported by the runtime JCA provider, falling back to
     * RSA-3072 on older runtimes. Optionally encrypts the private key with the given passphrase.
     */
    public static void generateKeyPair(@Nullable File filesDir, @Nullable String passphrase) throws Exception {
        File sshDir = getSshDir(filesDir);
        JSch jsch = new JSch();
        KeyPair keyPair;
        String privateName;
        String publicName;

        try {
            keyPair = KeyPair.genKeyPair(jsch, KeyPair.ED25519);
            privateName = ED25519_PRIVATE_NAME;
            publicName = ED25519_PUBLIC_NAME;
        } catch (Throwable ed25519Unsupported) {
            keyPair = KeyPair.genKeyPair(jsch, KeyPair.RSA, RSA_KEY_SIZE);
            privateName = RSA_PRIVATE_NAME;
            publicName = RSA_PUBLIC_NAME;
        }

        File privFile = new File(sshDir, privateName);
        File pubFile = new File(sshDir, publicName);

        try {
            if (passphrase != null && !passphrase.isEmpty()) {
                keyPair.writePrivateKey(privFile.getAbsolutePath(), passphrase.getBytes(StandardCharsets.UTF_8));
            } else {
                keyPair.writePrivateKey(privFile.getAbsolutePath());
            }
            keyPair.writePublicKey(pubFile.getAbsolutePath(), KEY_COMMENT);
        } finally {
            keyPair.dispose();
        }

        applyOwnerOnlyPermissions(privFile);
    }

    @NonNull
    public static String readPublicKey() throws Exception {
        return readPublicKey(StoragePaths.Global.get().filesDir());
    }

    @NonNull
    public static String readPublicKey(@Nullable File filesDir) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(getPublicKeyFile(filesDir)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static void applyOwnerOnlyPermissions(@NonNull File file) {
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
    }
}
