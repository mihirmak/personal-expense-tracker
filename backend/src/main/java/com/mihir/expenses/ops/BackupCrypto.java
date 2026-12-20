package com.mihir.expenses.ops;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * G-SEC-03: passphrase encryption of backup files in the format of
 * {@code openssl enc -aes-256-cbc -pbkdf2 -iter 600000 -md sha256}, so a backup can be opened without this program:
 * <pre>openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -md sha256 -pass env:TRACKER_BACKUP_PASSPHRASE -in X.db.enc -out X.db</pre>
 * CBC is not authenticated; the restore path runs {@code PRAGMA integrity_check} on the result, which catches a wrong key or damage.
 */
public final class BackupCrypto {
    static final int ITER = 600_000;
    private static final byte[] MAGIC = "Salted__".getBytes(StandardCharsets.US_ASCII);
    private BackupCrypto() {}

    public static void encrypt(Path plain, Path out, char[] passphrase) throws IOException {
        byte[] salt = new byte[8];
        new SecureRandom().nextBytes(salt);
        byte[] ct = run(Cipher.ENCRYPT_MODE, Files.readAllBytes(plain), passphrase, salt);
        byte[] file = new byte[MAGIC.length + salt.length + ct.length];
        System.arraycopy(MAGIC, 0, file, 0, MAGIC.length);
        System.arraycopy(salt, 0, file, MAGIC.length, salt.length);
        System.arraycopy(ct, 0, file, MAGIC.length + salt.length, ct.length);
        Files.write(out, file);
    }

    public static void decrypt(Path enc, Path out, char[] passphrase) throws IOException {
        byte[] file = Files.readAllBytes(enc);
        if (file.length < 16 || !Arrays.equals(Arrays.copyOf(file, 8), MAGIC)) throw new IOException("not an encrypted backup");
        byte[] salt = Arrays.copyOfRange(file, 8, 16);
        Files.write(out, run(Cipher.DECRYPT_MODE, Arrays.copyOfRange(file, 16, file.length), passphrase, salt));
    }

    private static byte[] run(int mode, byte[] data, char[] pass, byte[] salt) throws IOException {
        try {
            byte[] kiv = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pass, salt, ITER, 48 * 8)).getEncoded();
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(mode, new SecretKeySpec(Arrays.copyOfRange(kiv, 0, 32), "AES"), new IvParameterSpec(Arrays.copyOfRange(kiv, 32, 48)));
            return c.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IOException("encryption failed: " + e.getMessage(), e);
        }
    }
}
