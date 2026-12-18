package ai.firefly.security;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Stateless JWT security. {@code POST /api/auth/token} exchanges username/password for an HS256
 * token; paths in {@code firefly.security.protected-paths} then require
 * {@code Authorization: Bearer <token>}. Everything else stays open so the dashboard and plugin
 * UIs keep working unchanged; widen {@code protected-paths} (e.g. {@code /api/**}) to lock down more.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FireflySecurityProperties.class)
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class SecurityConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(SecurityConfiguration.class);
    private static final int MIN_SECRET_BYTES = 32;

    @Bean
    SecurityFilterChain fireflySecurityFilterChain(HttpSecurity http, FireflySecurityProperties props,
                                                   JwtDecoder jwtDecoder) throws Exception {
        // Token-based and stateless: no cookies/sessions are ever trusted, so CSRF does not apply.
        http.csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable())
            .headers(h -> h.frameOptions(f -> f.sameOrigin()));

        if (!props.isEnabled()) {
            http.authorizeHttpRequests(a -> a.anyRequest().permitAll());
            return http.build();
        }

        http.authorizeHttpRequests(a -> {
            a.requestMatchers("/api/auth/token", "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll();
            if (!props.getAdminPaths().isEmpty()) {
                a.requestMatchers(props.getAdminPaths().toArray(String[]::new)).hasRole("ADMIN");
            }
            if (!props.getProtectedPaths().isEmpty()) {
                a.requestMatchers(props.getProtectedPaths().toArray(String[]::new)).authenticated();
            }
            a.anyRequest().permitAll();
        });
        http.oauth2ResourceServer(o -> o.jwt(j -> j.decoder(jwtDecoder)
                .jwtAuthenticationConverter(jwtAuthenticationConverter())));
        return http.build();
    }

    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(JwtTokenService.ROLES_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    SecretKey fireflyJwtSigningKey(FireflySecurityProperties props) {
        return new SecretKeySpec(signingKeyBytes(props.getJwt().getSecret()), "HmacSHA256");
    }

    static byte[] signingKeyBytes(String secret) {
        if (secret == null || secret.isBlank()) {
            LOG.atWarn().addKeyValue("event", "security.jwt.ephemeralKey")
                    .log("firefly.security.jwt.secret is not set; using a random key — tokens become invalid on restart");
            byte[] random = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(random);
            return random;
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("firefly.security.jwt.secret must be at least " + MIN_SECRET_BYTES
                    + " bytes for HS256 (got " + bytes.length + ")");
        }
        return bytes;
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey fireflyJwtSigningKey) {
        return NimbusJwtEncoder.withSecretKey(fireflyJwtSigningKey).algorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey fireflyJwtSigningKey, FireflySecurityProperties props) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(fireflyJwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(props.getJwt().getIssuer()));
        return decoder;
    }

    @Bean
    JwtTokenService jwtTokenService(JwtEncoder jwtEncoder, FireflySecurityProperties props) {
        return new JwtTokenService(jwtEncoder, props.getJwt().getIssuer(), props.getJwt().getTtl(), Clock.systemUTC());
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService fireflyUserDetailsService(FireflySecurityProperties props, PasswordEncoder encoder) {
        List<UserDetails> users = new ArrayList<>();
        for (FireflySecurityProperties.User user : props.getUsers()) {
            users.add(User.withUsername(user.getUsername())
                    .password(user.getPassword())
                    .roles(user.getRoles().toArray(String[]::new))
                    .build());
        }
        if (users.isEmpty()) {
            byte[] raw = new byte[18];
            new SecureRandom().nextBytes(raw);
            String generated = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            LOG.atWarn().addKeyValue("event", "security.generatedAdmin").addKeyValue("username", "admin")
                    .log("No firefly.security.users configured. Generated admin password (dev only): {}", generated);
            users.add(User.withUsername("admin").password(encoder.encode(generated)).roles("ADMIN", "USER").build());
        }
        return new InMemoryUserDetailsManager(users);
    }

    @Bean
    AuthenticationManager fireflyAuthenticationManager(UserDetailsService fireflyUserDetailsService,
                                                       PasswordEncoder encoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(fireflyUserDetailsService);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }
}
