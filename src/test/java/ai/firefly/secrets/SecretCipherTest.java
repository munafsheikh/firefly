package ai.firefly.secrets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCipherTest {

    private static final String KEY = SecretCipher.generateKey();

    private static SecretCipher cipher(String base64) {
        return new SecretCipher(Base64.getDecoder().decode(base64));
    }

    @Test
    void roundTripsAndUsesFreshIvEachTime() {
        SecretCipher c = cipher(KEY);
        String a = c.encrypt("s3cr3t ✓");
        String b = c.encrypt("s3cr3t ✓");

        assertThat(a).startsWith("ENC(v1:").endsWith(")").isNotEqualTo(b);
        assertThat(SecretCipher.isEncrypted(a)).isTrue();
        assertThat(c.decrypt(a)).isEqualTo("s3cr3t ✓");
        assertThat(c.decrypt(b)).isEqualTo("s3cr3t ✓");
    }

    @Test
    void wrongKeyOrTamperingIsRejected() {
        String sealed = cipher(KEY).encrypt("value");
        assertThatThrownBy(() -> cipher(SecretCipher.generateKey()).decrypt(sealed))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("wrong master key");

        char last = sealed.charAt(sealed.length() - 3);
        String tampered = sealed.substring(0, sealed.length() - 3) + (last == 'A' ? 'B' : 'A') + sealed.substring(sealed.length() - 2);
        assertThatThrownBy(() -> cipher(KEY).decrypt(tampered)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMalformedInput() {
        SecretCipher c = cipher(KEY);
        assertThatThrownBy(() -> c.decrypt("plain")).hasMessageContaining("ENC(");
        assertThatThrownBy(() -> c.decrypt("ENC(v9:abc)")).hasMessageContaining("version");
        assertThatThrownBy(() -> c.decrypt("ENC(v1:AAAA)")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SecretCipher(new byte[16])).hasMessageContaining("32 bytes");
        assertThat(SecretCipher.isEncrypted(null)).isFalse();
        assertThat(SecretCipher.isEncrypted("ENC(x")).isFalse();
    }

    @Test
    void resolverPrefersInlineThenFileThenDefault(@TempDir Path dir) throws Exception {
        Path defaultFile = dir.resolve("master.key");
        assertThat(new MasterKeyResolver(n -> null, defaultFile).resolve()).isEmpty();

        String fileKey = SecretCipher.generateKey();
        Files.writeString(defaultFile, fileKey + "\n");
        assertThat(new MasterKeyResolver(n -> null, defaultFile).resolve()).get()
                .isEqualTo(Base64.getDecoder().decode(fileKey));

        Path other = dir.resolve("other.key");
        String otherKey = SecretCipher.generateKey();
        Files.writeString(other, otherKey);
        Map<String, String> fileVar = Map.of(MasterKeyResolver.KEY_FILE_VARIABLE, other.toString());
        assertThat(new MasterKeyResolver(fileVar::get, defaultFile).resolve()).get()
                .isEqualTo(Base64.getDecoder().decode(otherKey));

        Map<String, String> both = Map.of(MasterKeyResolver.KEY_VARIABLE, KEY,
                MasterKeyResolver.KEY_FILE_VARIABLE, other.toString());
        assertThat(new MasterKeyResolver(both::get, defaultFile).resolve()).get()
                .isEqualTo(Base64.getDecoder().decode(KEY));

        assertThatThrownBy(() -> new MasterKeyResolver(Map.of(MasterKeyResolver.KEY_VARIABLE, "%%%")::get, defaultFile).resolve())
                .hasMessageContaining("not valid base64");
    }
}
