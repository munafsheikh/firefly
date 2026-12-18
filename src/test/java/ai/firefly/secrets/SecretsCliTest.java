package ai.firefly.secrets;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecretsCliTest {

    private static final Path NO_FILE = Path.of("does-not-exist", "master.key");

    private record Result(int code, String out, String err) {
    }

    private static Result run(String stdin, MasterKeyResolver keys, String... args) throws Exception {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             ByteArrayOutputStream err = new ByteArrayOutputStream();
             StringReader source = new StringReader(stdin);
             BufferedReader in = new BufferedReader(source);
             PrintStream outStream = new PrintStream(out, true);
             PrintStream errStream = new PrintStream(err, true)) {
            int code = SecretsCli.run(args, in, outStream, errStream, keys);
            return new Result(code, out.toString().trim(), err.toString().trim());
        }
    }

    @Test
    void generateEncryptDecrypt() throws Exception {
        MasterKeyResolver none = new MasterKeyResolver(n -> null, NO_FILE);
        Result key = run("", none, "generate-key");
        assertThat(key.code()).isZero();
        assertThat(Base64.getDecoder().decode(key.out())).hasSize(32);

        MasterKeyResolver keys = new MasterKeyResolver(Map.of(MasterKeyResolver.KEY_VARIABLE, key.out())::get, NO_FILE);
        Result enc = run("p@ss\n", keys, "encrypt");
        assertThat(enc.code()).isZero();
        assertThat(enc.out()).startsWith("ENC(v1:");

        Result dec = run(enc.out() + "\n", keys, "decrypt");
        assertThat(dec.out()).isEqualTo("p@ss");

        assertThat(run("ENC(v1:AAAAAAAAAAAAAAAAAAAAAAAA)", keys, "decrypt").code()).isEqualTo(1);
    }

    @Test
    void reportsMissingKeyAndUsage() throws Exception {
        MasterKeyResolver none = new MasterKeyResolver(n -> null, NO_FILE);
        Result noKey = run("x", none, "encrypt");
        assertThat(noKey.code()).isEqualTo(2);
        assertThat(noKey.err()).contains(MasterKeyResolver.KEY_VARIABLE);

        assertThat(run("", none).code()).isZero();
        Result bad = run("", none, "bogus");
        assertThat(bad.code()).isEqualTo(64);
        assertThat(bad.err()).contains("usage");
    }
}
