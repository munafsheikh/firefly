package ai.firefly.secrets;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Decrypts every {@code ENC(...)} property value at startup, from any source (yaml, env vars,
 * command line, plugin config). For each key only the winning (highest-precedence) value is
 * considered, and the plaintext is added as the highest-precedence source so it shadows exactly
 * that value. Runs after config data has been loaded. Fails fast if encrypted values exist but
 * no master key is available, or a value doesn't decrypt.
 */
public class EncryptedPropertiesEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String SOURCE_NAME = "fireflyDecryptedSecrets";

    private final MasterKeyResolver keyResolver;

    public EncryptedPropertiesEnvironmentPostProcessor() {
        this(MasterKeyResolver.fromSystem());
    }

    EncryptedPropertiesEnvironmentPostProcessor(MasterKeyResolver keyResolver) {
        this.keyResolver = keyResolver;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, String> encrypted = winningEncryptedValues(environment);
        if (encrypted.isEmpty()) {
            return;
        }
        SecretCipher cipher = keyResolver.cipher().orElseThrow(() -> new IllegalStateException(
                "Found " + encrypted.size() + " ENC(...) properties " + encrypted.keySet()
                        + " but no master key: set " + MasterKeyResolver.KEY_VARIABLE + ", "
                        + MasterKeyResolver.KEY_FILE_VARIABLE + " or ~/.firefly/master.key"));

        Map<String, Object> decrypted = new LinkedHashMap<>();
        encrypted.forEach((key, value) -> {
            try {
                decrypted.put(key, cipher.decrypt(value));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Cannot decrypt property '" + key + "': " + e.getMessage(), e);
            }
        });
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, decrypted));
    }

    private static Map<String, String> winningEncryptedValues(ConfigurableEnvironment environment) {
        Map<String, String> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (SOURCE_NAME.equals(source.getName()) || !(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                if (!seen.add(name)) {
                    continue;
                }
                Object value = enumerable.getProperty(name);
                if (value != null && SecretCipher.isEncrypted(value.toString().trim())) {
                    result.put(name, value.toString().trim());
                }
            }
        }
        return result;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
