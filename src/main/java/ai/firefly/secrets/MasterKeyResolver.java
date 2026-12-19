package ai.firefly.secrets;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;
import java.util.function.Function;

/**
 * Finds the master key, first match wins:
 * <ol>
 *   <li>{@code FIREFLY_MASTER_KEY} (system property or environment variable) — base64 of 32 bytes</li>
 *   <li>the file named by {@code FIREFLY_MASTER_KEY_FILE}</li>
 *   <li>{@code ~/.firefly/master.key}</li>
 * </ol>
 * The key never lives in {@code application.yaml}; only {@code ENC(...)} ciphertext does.
 */
public final class MasterKeyResolver {

    public static final String KEY_VARIABLE = "FIREFLY_MASTER_KEY";
    public static final String KEY_FILE_VARIABLE = "FIREFLY_MASTER_KEY_FILE";

    private final Function<String, String> lookup;
    private final Path defaultKeyFile;

    public MasterKeyResolver(Function<String, String> lookup, Path defaultKeyFile) {
        this.lookup = lookup;
        this.defaultKeyFile = defaultKeyFile;
    }

    public static MasterKeyResolver fromSystem() {
        return new MasterKeyResolver(
                name -> Optional.ofNullable(System.getProperty(name)).orElseGet(() -> System.getenv(name)),
                Path.of(System.getProperty("user.home"), ".firefly", "master.key"));
    }

    public Optional<byte[]> resolve() {
        String inline = lookup.apply(KEY_VARIABLE);
        if (inline != null && !inline.isBlank()) {
            return Optional.of(decode(inline, KEY_VARIABLE));
        }
        String file = lookup.apply(KEY_FILE_VARIABLE);
        if (file != null && !file.isBlank()) {
            return Optional.of(read(Path.of(file)));
        }
        return Files.isRegularFile(defaultKeyFile) ? Optional.of(read(defaultKeyFile)) : Optional.empty();
    }

    public Optional<SecretCipher> cipher() {
        return resolve().map(SecretCipher::new);
    }

    private static byte[] read(Path path) {
        try {
            return decode(Files.readString(path, StandardCharsets.UTF_8), path.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read master key file " + path, e);
        }
    }

    private static byte[] decode(String base64, String source) {
        try {
            return Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Master key from " + source + " is not valid base64", e);
        }
    }
}
