package ai.firefly.secrets;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Decrypts every {@code ENC(...)} property value at startup, from any source (yaml, env vars,
 * command line, plugin config). Only a value that actually wins its property (by precedence and
 * relaxed binding) is decrypted, and the plaintext is added as the highest-precedence source so it
 * shadows exactly that value. Runs after config data has been loaded. Fails fast if encrypted values exist but
 * no master key is available, or a value doesn't decrypt.
 */
public class EncryptedPropertiesEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String SOURCE_NAME = "fireflyDecryptedSecrets";
    public static final String ENV_SOURCE_NAME = "fireflyDecryptedSecrets-systemEnvironment";

    private final MasterKeyResolver keyResolver;

    public EncryptedPropertiesEnvironmentPostProcessor() {
        this(MasterKeyResolver.fromSystem());
    }

    EncryptedPropertiesEnvironmentPostProcessor(MasterKeyResolver keyResolver) {
        this.keyResolver = keyResolver;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Candidate> encrypted = winningEncryptedValues(environment);
        if (encrypted.isEmpty()) {
            return;
        }
        SecretCipher cipher = keyResolver.cipher().orElseThrow(() -> new IllegalStateException(
                "Found " + encrypted.size() + " ENC(...) properties " + encrypted.keySet()
                        + " but no master key: set " + MasterKeyResolver.KEY_VARIABLE + ", "
                        + MasterKeyResolver.KEY_FILE_VARIABLE + " or ~/.firefly/master.key"));

        Map<String, Object> decrypted = new LinkedHashMap<>();
        Map<String, Object> decryptedEnv = new LinkedHashMap<>();
        encrypted.forEach((key, candidate) -> {
            try {
                (candidate.fromSystemEnvironment() ? decryptedEnv : decrypted).put(key, cipher.decrypt(candidate.value()));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Cannot decrypt property '" + key + "': " + e.getMessage(), e);
            }
        });
        // Env-style names (FIREFLY_SECURITY_JWT_SECRET) only bind through relaxed mapping when the
        // source is a SystemEnvironmentPropertySource whose name ends in "-systemEnvironment".
        if (!decryptedEnv.isEmpty()) {
            environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(ENV_SOURCE_NAME, decryptedEnv));
        }
        if (!decrypted.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, decrypted));
        }
    }

    private record Candidate(String value, boolean fromSystemEnvironment) {
    }

    /**
     * Every raw {@code ENC(...)} value whose property is actually won by it. The winner is what the
     * environment resolves for that name, with relaxed binding, so a plaintext
     * {@code FIREFLY_SECURITY_JWT_SECRET} beats an encrypted {@code firefly.security.jwt.secret} in yaml.
     */
    private static Map<String, Candidate> winningEncryptedValues(ConfigurableEnvironment environment) {
        Map<String, Candidate> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (isOwnSource(source) || !(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                if (!seen.add(name)) {
                    continue;
                }
                Object raw = enumerable.getProperty(name);
                String value = raw == null ? null : raw.toString().trim();
                if (SecretCipher.isEncrypted(value) && value.equals(effectiveValue(environment, name))) {
                    result.put(name, new Candidate(value, source instanceof SystemEnvironmentPropertySource));
                }
            }
        }
        return result;
    }

    private static String effectiveValue(ConfigurableEnvironment environment, String name) {
        try {
            String effective = environment.getProperty(name);
            return effective == null ? null : effective.trim();
        } catch (IllegalArgumentException unresolvablePlaceholder) {
            return null;
        }
    }

    private static boolean isOwnSource(PropertySource<?> source) {
        return SOURCE_NAME.equals(source.getName()) || ENV_SOURCE_NAME.equals(source.getName());
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
