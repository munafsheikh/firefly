package ai.firefly.secrets;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptedPropertiesEnvironmentPostProcessorTest {

    private static final String KEY = SecretCipher.generateKey();
    private static final SecretCipher CIPHER = new SecretCipher(Base64.getDecoder().decode(KEY));
    private static final Path NO_FILE = Path.of("does-not-exist", "master.key");

    private static EncryptedPropertiesEnvironmentPostProcessor processor(String key) {
        Map<String, String> vars = key == null ? Map.of() : Map.of(MasterKeyResolver.KEY_VARIABLE, key);
        return new EncryptedPropertiesEnvironmentPostProcessor(new MasterKeyResolver(vars::get, NO_FILE));
    }

    private static StandardEnvironment env(Map<String, Object> high, Map<String, Object> low) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("low", low));
        env.getPropertySources().addFirst(new MapPropertySource("high", high));
        return env;
    }

    @Test
    void decryptsWinningEncryptedValuesOnly() {
        StandardEnvironment env = env(
                Map.of("a.secret", CIPHER.encrypt("alpha"), "b.plain", "kept"),
                Map.of("c.secret", " " + CIPHER.encrypt("gamma") + " ", "b.plain", CIPHER.encrypt("loser")));

        processor(KEY).postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("a.secret")).isEqualTo("alpha");
        assertThat(env.getProperty("c.secret")).isEqualTo("gamma");
        assertThat(env.getProperty("b.plain")).isEqualTo("kept");
        assertThat(env.getPropertySources().get(EncryptedPropertiesEnvironmentPostProcessor.SOURCE_NAME)
                .containsProperty("b.plain")).isFalse();
    }

    private static StandardEnvironment envWithSystemVars(Map<String, Object> systemEnv, Map<String, Object> yaml) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("yaml", yaml));
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("test-systemEnvironment", systemEnv));
        ConfigurationPropertySources.attach(env);
        return env;
    }

    @Test
    void plaintextEnvVarOverrideBeatsEncryptedYamlWithoutNeedingKey() {
        StandardEnvironment env = envWithSystemVars(
                Map.of("FIREFLY_SECURITY_JWT_SECRET", "plain-from-env"),
                Map.of("firefly.security.jwt.secret", CIPHER.encrypt("from-yaml")));

        processor(null).postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("firefly.security.jwt.secret")).isEqualTo("plain-from-env");
    }

    @Test
    void encryptedEnvVarIsDecryptedAndBindsToDottedName() {
        StandardEnvironment env = envWithSystemVars(
                Map.of("FIREFLY_SECURITY_JWT_SECRET", CIPHER.encrypt("from-env")),
                Map.of("firefly.security.jwt.secret", CIPHER.encrypt("from-yaml")));

        processor(KEY).postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("firefly.security.jwt.secret")).isEqualTo("from-env");
        assertThat(env.getProperty("FIREFLY_SECURITY_JWT_SECRET")).isEqualTo("from-env");
    }

    @Test
    void noEncryptedValuesNeedsNoKey() {
        StandardEnvironment env = env(Map.of("x", "y"), Map.of());
        processor(null).postProcessEnvironment(env, new SpringApplication());
        assertThat(env.getPropertySources().contains(EncryptedPropertiesEnvironmentPostProcessor.SOURCE_NAME)).isFalse();
    }

    @Test
    void failsFastWithoutKeyOrWithWrongKey() {
        StandardEnvironment env = env(Map.of("db.password", CIPHER.encrypt("pw")), Map.of());
        assertThatThrownBy(() -> processor(null).postProcessEnvironment(env, new SpringApplication()))
                .hasMessageContaining("db.password").hasMessageContaining(MasterKeyResolver.KEY_VARIABLE);
        assertThatThrownBy(() -> processor(SecretCipher.generateKey()).postProcessEnvironment(env, new SpringApplication()))
                .hasMessageContaining("Cannot decrypt property 'db.password'");
    }

    @Test
    void runsAfterConfigDataIsLoaded() {
        assertThat(processor(KEY).getOrder()).isEqualTo(org.springframework.core.Ordered.LOWEST_PRECEDENCE);
    }
}
