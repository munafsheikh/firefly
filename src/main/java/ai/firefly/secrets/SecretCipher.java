package ai.firefly.secrets;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM encryption for configuration secrets.
 *
 * <p>Wire format: {@code ENC(v1:<base64(iv[12] || ciphertext || tag[16])>)}. GCM authenticates the
 * ciphertext, so a value encrypted under a different master key, or tampered with, fails to
 * decrypt instead of yielding garbage.
 */
public final class SecretCipher {

    public static final String PREFIX = "ENC(";
    public static final String SUFFIX = ")";
    private static final String VERSION = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    public SecretCipher(byte[] keyBytes) {
        if (keyBytes == null || keyBytes.length != KEY_BYTES) {
            throw new IllegalArgumentException("Master key must be exactly " + KEY_BYTES + " bytes (AES-256)");
        }
        this.key = new SecretKeySpec(keyBytes.clone(), "AES");
    }

    /** A new random 256-bit key, base64-encoded — what {@code FIREFLY_MASTER_KEY} expects. */
    public static String generateKey() {
        byte[] bytes = new byte[KEY_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX);
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array();
            return PREFIX + VERSION + Base64.getEncoder().encodeToString(payload) + SUFFIX;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public String decrypt(String encrypted) {
        if (!isEncrypted(encrypted)) {
            throw new IllegalArgumentException("Value is not in ENC(...) form");
        }
        String body = encrypted.substring(PREFIX.length(), encrypted.length() - SUFFIX.length());
        if (!body.startsWith(VERSION)) {
            throw new IllegalArgumentException("Unsupported encrypted value version");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(body.substring(VERSION.length()));
            if (payload.length <= IV_BYTES) {
                throw new IllegalArgumentException("Encrypted value is truncated");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(payload, IV_BYTES, payload.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Cannot decrypt value: wrong master key or corrupted ciphertext", e);
        }
    }
}
