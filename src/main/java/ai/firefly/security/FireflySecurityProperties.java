package ai.firefly.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code firefly.security.*}. Any value here may be an {@code ENC(...)} secret (see
 * {@code ai.firefly.secrets}).
 */
@ConfigurationProperties(prefix = "firefly.security")
public class FireflySecurityProperties {

    /** Master switch. When false every request is permitted and no JWT is required. */
    private boolean enabled = true;

    /** Ant-style paths that need a valid JWT. Everything else stays open (dashboard, plugin UIs). */
    private List<String> protectedPaths = new ArrayList<>(List.of(
            "/actuator/**", "/api/secrets/**", "/api/auth/me"));

    /** Ant-style paths that additionally need ROLE_ADMIN. */
    private List<String> adminPaths = new ArrayList<>(List.of("/api/secrets/**"));

    private final Jwt jwt = new Jwt();

    /** Users allowed to obtain a token. Empty = one generated {@code admin} user (password logged once). */
    private List<User> users = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getProtectedPaths() {
        return protectedPaths;
    }

    public void setProtectedPaths(List<String> protectedPaths) {
        this.protectedPaths = protectedPaths;
    }

    public List<String> getAdminPaths() {
        return adminPaths;
    }

    public void setAdminPaths(List<String> adminPaths) {
        this.adminPaths = adminPaths;
    }

    public Jwt getJwt() {
        return jwt;
    }

    public List<User> getUsers() {
        return users;
    }

    public void setUsers(List<User> users) {
        this.users = users;
    }

    public static class Jwt {

        /** HMAC-SHA256 signing secret, at least 32 bytes. Unset = random per start (tokens die on restart). */
        private String secret;

        private String issuer = "firefly";

        private Duration ttl = Duration.ofHours(1);

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }
    }

    public static class User {

        private String username;

        /** Delegating-encoder form, e.g. {@code {bcrypt}$2a$10$...}; {@code {noop}} only for local dev. */
        private String password;

        private List<String> roles = new ArrayList<>(List.of("USER"));

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public List<String> getRoles() {
            return roles;
        }

        public void setRoles(List<String> roles) {
            this.roles = roles;
        }
    }
}
