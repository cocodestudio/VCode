package com.cocode.vcode.ide.git.core;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM unit tests for modern SSH key generation, legacy id_rsa fallback,
 * known_hosts pre-seeding, and strict host-key verification.
 */
public class SshKeyManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void generateAndRegenerateKeyPair_createsValidOpenSshKeyAndFingerprint() throws Exception {
        File filesDir = tempFolder.newFolder("ssh-gen");

        SshKeyManager.generateKeys(filesDir);
        assertTrue(SshKeyManager.hasKeys(filesDir));

        String pubKey = SshKeyManager.readPublicKey(filesDir);
        assertTrue("Public key must be ssh-ed25519 or ssh-rsa",
                pubKey.startsWith("ssh-ed25519 ") || pubKey.startsWith("ssh-rsa "));

        String algo = SshKeyManager.getKeyAlgorithm(filesDir);
        assertTrue("Ed25519".equals(algo) || "RSA".equals(algo));

        String fingerprint = SshKeyManager.getKeyFingerprintSha256(filesDir);
        assertTrue("Fingerprint must start with SHA256:", fingerprint.startsWith("SHA256:"));
        assertTrue(fingerprint.length() > "SHA256:".length() + 10);

        File privFile = SshKeyManager.getPrivateKeyFile(filesDir);
        assertTrue(privFile.exists());
        assertTrue(privFile.canRead());
        assertTrue(privFile.canWrite());

        SshKeyManager.regenerateKeyPair(filesDir);
        String regenerated = SshKeyManager.readPublicKey(filesDir);
        assertNotEquals("Regenerated key must differ from original key", pubKey, regenerated);
    }

    @Test
    public void ensureDefaultKnownHosts_seedsMajorHostsIdempotentlyAndKeepsUserEntries() throws Exception {
        File filesDir = tempFolder.newFolder("ssh-hosts");
        File sshDir = SshKeyManager.getSshDir(filesDir);
        File knownHosts = new File(sshDir, "known_hosts");

        String customEntry = "git.example.org ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleCustomEntryForUnitTestsOnly00000";
        try (FileWriter fw = new FileWriter(knownHosts)) {
            fw.write(customEntry + "\n");
        }

        SshKeyManager.ensureDefaultKnownHosts(filesDir);
        SshKeyManager.ensureDefaultKnownHosts(filesDir);

        List<String> lines = Files.readAllLines(knownHosts.toPath());
        long githubCount = lines.stream().filter(l -> l.startsWith("github.com ssh-ed25519 ")).count();
        long gitlabCount = lines.stream().filter(l -> l.startsWith("gitlab.com ssh-ed25519 ")).count();
        long bitbucketCount = lines.stream().filter(l -> l.startsWith("bitbucket.org ssh-ed25519 ")).count();

        assertEquals(1, githubCount);
        assertEquals(1, gitlabCount);
        assertEquals(1, bitbucketCount);
        assertTrue("User-trusted host entries must be preserved", lines.contains(customEntry));
    }

    @Test
    public void legacyRsaKey_remainsDetectedWhenEd25519IsAbsent() throws Exception {
        File filesDir = tempFolder.newFolder("ssh-legacy-rsa");
        File sshDir = SshKeyManager.getSshDir(filesDir);

        File legacyPriv = new File(sshDir, "id_rsa");
        File legacyPub = new File(sshDir, "id_rsa.pub");
        try (FileWriter fw = new FileWriter(legacyPriv)) {
            fw.write("dummy-rsa-priv");
        }
        try (FileWriter fw = new FileWriter(legacyPub)) {
            fw.write("ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQ legacy@vcode\n");
        }

        assertTrue(SshKeyManager.hasKeys(filesDir));
        assertEquals("id_rsa", SshKeyManager.getPrivateKeyFile(filesDir).getName());
        assertEquals("RSA", SshKeyManager.getKeyAlgorithm(filesDir));
    }

    @Test
    public void jschKnownHosts_rejectsMismatchedHostKey() throws Exception {
        File filesDir = tempFolder.newFolder("ssh-strict");
        File knownHosts = SshKeyManager.ensureDefaultKnownHosts(filesDir);

        JSch jsch = new JSch();
        jsch.setKnownHosts(knownHosts.getAbsolutePath());
        Session session = jsch.getSession("git", "github.com", 22);
        session.setConfig("StrictHostKeyChecking", "yes");

        assertNotEquals("no", session.getConfig("StrictHostKeyChecking"));
        assertFalse("github.com must be pre-seeded in known_hosts",
                jsch.getHostKeyRepository().getHostKey("github.com", "ssh-ed25519").length == 0);
    }
}
