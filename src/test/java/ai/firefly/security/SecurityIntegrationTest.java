package ai.firefly.security;

import ai.firefly.observability.RequestIdFilter;
import ai.firefly.secrets.MasterKeyResolver;
import ai.firefly.secrets.SecretCipher;
import ai.firefly.testdoc.postman.PostmanTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End to end over a real port: JWT issuance and enforcement, the secrets API, JSON metrics and the
 * request-id header. Also generates {@code target/postman/SecurityIntegrationTest.postman_collection.json}.
 */
@AutoConfigureMetrics
@PostmanTests(suite = "Security & Observability")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "firefly.security.jwt.secret=integration-test-secret-that-is-at-least-32-bytes",
        "firefly.security.users[0].username=admin",
        "firefly.security.users[0].password={noop}admin-pw",
        "firefly.security.users[0].roles=ADMIN,USER",
        "firefly.security.users[1].username=viewer",
        "firefly.security.users[1].password={noop}viewer-pw",
        "firefly.security.users[1].roles=USER"
})
class SecurityIntegrationTest {

    private static final String MASTER_KEY = SecretCipher.generateKey();

    @LocalServerPort
    private int port;

    @BeforeAll
    static void masterKey() {
        System.setProperty(MasterKeyResolver.KEY_VARIABLE, MASTER_KEY);
    }

    @AfterAll
    static void clearMasterKey() {
        System.clearProperty(MasterKeyResolver.KEY_VARIABLE);
    }

    private RestClient client() {
        return RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> true, (req, res) -> { })
                .build();
    }

    @SuppressWarnings("unchecked")
    private String token(String user, String password) {
        Map<String, Object> body = client().post().uri("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("username", user, "password", password))
                .retrieve().body(Map.class);
        return (String) body.get("access_token");
    }

    @Test
    void issuesBearerTokenForValidCredentials() {
        ResponseEntity<Map> response = client().post().uri("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("username", "admin", "password", "admin-pw"))
                .retrieve().toEntity(Map.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("token_type", "Bearer").containsEntry("expires_in", 3600);
        assertThat((String) response.getBody().get("access_token")).contains(".");
    }

    @Test
    void rejectsBadCredentials() {
        ResponseEntity<Map> response = client().post().uri("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("username", "admin", "password", "wrong"))
                .retrieve().toEntity(Map.class);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getBody()).containsEntry("error", "Invalid credentials");
    }

    @Test
    void protectedEndpointNeedsToken() {
        assertThat(client().get().uri("/api/auth/me").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(401);
        assertThat(client().get().uri("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt")
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void meReturnsIdentityFromToken() {
        ResponseEntity<Map> response = client().get().uri("/api/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("viewer", "viewer-pw"))
                .retrieve().toEntity(Map.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("username", "viewer");
        assertThat(response.getBody().get("roles")).asList().containsExactly("USER");
    }

    @Test
    void secretsEncryptRequiresAdminAndRoundTrips() {
        String viewer = token("viewer", "viewer-pw");
        assertThat(client().post().uri("/api/secrets/encrypt").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)
                .body(Map.of("value", "pat-123")).retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(403);

        ResponseEntity<Map> response = client().post().uri("/api/secrets/encrypt")
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("admin", "admin-pw"))
                .body(Map.of("value", "pat-123")).retrieve().toEntity(Map.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        String encrypted = (String) response.getBody().get("encrypted");
        assertThat(new SecretCipher(Base64.getDecoder().decode(MASTER_KEY)).decrypt(encrypted)).isEqualTo("pat-123");
    }

    @Test
    void healthIsPublicAndCarriesRequestId() {
        ResponseEntity<Map> response = client().get().uri("/actuator/health")
                .header(RequestIdFilter.HEADER, "trace-42").retrieve().toEntity(Map.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("status", "UP");
        assertThat(response.getHeaders().getFirst(RequestIdFilter.HEADER)).isEqualTo("trace-42");
    }

    @Test
    void timedEndpointsShowUpInPrometheusScrape() {
        assertThat(client().get().uri("/api/theme").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(200);
        assertThat(client().get().uri("/actuator/prometheus").retrieve().toBodilessEntity()
                .getStatusCode().value()).isEqualTo(401);

        ResponseEntity<String> scrape = client().get().uri("/actuator/prometheus")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("admin", "admin-pw"))
                .retrieve().toEntity(String.class);

        assertThat(scrape.getStatusCode().value()).isEqualTo(200);
        assertThat(scrape.getBody())
                .contains("firefly_api_theme_seconds_count")
                .contains("http_server_requests_seconds_count")
                .contains("application=\"firefly\"");
    }
}
