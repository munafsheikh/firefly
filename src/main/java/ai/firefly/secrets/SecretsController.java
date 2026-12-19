package ai.firefly.secrets;

import ai.firefly.logging.Logged;
import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Encrypt-only endpoint (ADMIN, JWT) for producing {@code ENC(...)} values with the server's
 * master key. There is deliberately no decrypt endpoint.
 */
@RestController
@RequestMapping("/api/secrets")
@SecurityRequirement(name = "bearerAuth")
@Timed(value = "firefly.api.secrets", description = "Secrets API latency", histogram = true)
public class SecretsController {

    private final MasterKeyResolver keyResolver;

    public SecretsController(MasterKeyResolver keyResolver) {
        this.keyResolver = keyResolver;
    }

    public record EncryptRequest(String value) {
    }

    @Logged(logArgs = false, logResult = false)
    @PostMapping("/encrypt")
    public ResponseEntity<Map<String, String>> encrypt(@RequestBody EncryptRequest request) {
        if (request == null || request.value() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "'value' is required"));
        }
        return keyResolver.cipher()
                .map(cipher -> ResponseEntity.ok(Map.of("encrypted", cipher.encrypt(request.value()))))
                .orElseGet(() -> ResponseEntity.status(503).body(Map.of("error",
                        "No master key configured: set " + MasterKeyResolver.KEY_VARIABLE)));
    }
}
