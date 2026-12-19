package ai.firefly.secrets;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Offline secret tooling, no running server needed:
 * <pre>
 * java -Dloader.main=ai.firefly.secrets.SecretsCli -jar firefly.jar generate-key
 * echo -n 's3cr3t' | FIREFLY_MASTER_KEY=... java -Dloader.main=ai.firefly.secrets.SecretsCli -jar firefly.jar encrypt
 * </pre>
 * Values are read from stdin so they never land in shell history or the process list.
 */
public final class SecretsCli {

    private SecretsCli() {
    }

    public static void main(String[] args) throws IOException {
        int code;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            code = run(args, in, System.out, System.err, MasterKeyResolver.fromSystem());
        }
        if (code != 0) {
            System.exit(code);
        }
    }

    static int run(String[] args, BufferedReader in, PrintStream out, PrintStream err, MasterKeyResolver keys)
            throws IOException {
        String command = args.length > 0 ? args[0] : "help";
        switch (command) {
            case "generate-key" -> {
                out.println(SecretCipher.generateKey());
                return 0;
            }
            case "encrypt", "decrypt" -> {
                var cipher = keys.cipher();
                if (cipher.isEmpty()) {
                    err.println("No master key: set " + MasterKeyResolver.KEY_VARIABLE + " or "
                            + MasterKeyResolver.KEY_FILE_VARIABLE + ", or create ~/.firefly/master.key");
                    return 2;
                }
                String input = readAll(in);
                try {
                    out.println("encrypt".equals(command) ? cipher.get().encrypt(input) : cipher.get().decrypt(input.trim()));
                    return 0;
                } catch (IllegalArgumentException e) {
                    err.println(e.getMessage());
                    return 1;
                }
            }
            default -> {
                err.println("usage: SecretsCli generate-key | encrypt | decrypt   (value on stdin)");
                return "help".equals(command) ? 0 : 64;
            }
        }
    }

    private static String readAll(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            sb.append(buf, 0, n);
        }
        String value = sb.toString();
        return value.endsWith("\n") ? value.substring(0, value.length() - 1) : value;
    }
}
