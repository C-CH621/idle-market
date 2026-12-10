package cn.edu.idle.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.web.client.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    @Bean
    FilterRegistrationBean<RequestTraceFilter> requestTraceFilter() {
        var registration = new FilterRegistrationBean<>(new RequestTraceFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
    public static final String ISSUER = "idle-market";
    public static final String AUDIENCE = "idle-services";

    @Bean
    SecretKey jwtKey(@Value("${auth.jwt-secret}") String secret) {
        var bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32 || secret.startsWith("REPLACE_"))
            throw new IllegalStateException("JWT_SECRET must be a dedicated random secret of at least 32 bytes");
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        return decoder(key);
    }

    public static NimbusJwtDecoder decoder(SecretKey key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> identityClaims = jwt -> {
            try {
                // sub must be a canonical account UUID; all services require the same signed identity and lifetime.
                if (!UUID.fromString(jwt.getSubject()).toString().equals(jwt.getSubject())
                    || jwt.getExpiresAt() == null || jwt.getIssuedAt() == null
                    || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                    || jwt.getIssuedAt().isAfter(Instant.now())
                    || !jwt.getAudience().contains(AUDIENCE)
                    || jwt.getClaimAsString("username") == null || jwt.getClaimAsString("username").isBlank())
                    throw new IllegalArgumentException();
                return OAuth2TokenValidatorResult.success();
            } catch (RuntimeException invalid) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid account claims", null));
            }
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(ISSUER), identityClaims));
        return decoder;
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, ObjectMapper mapper,
            @Value("${auth.identity-base-url:}") String identityBaseUrl,
            @Value("${auth.internal-token:}") String internalToken) throws Exception {
        http.csrf(c -> c.disable()).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(c -> c.disable()).formLogin(c -> c.disable()).httpBasic(c -> c.disable())
            .authorizeHttpRequests(a -> a
                .requestMatchers("/internal/**").access((authentication, context) -> {
                    var supplied = context.getRequest().getHeader("X-Internal-Token");
                    return new AuthorizationDecision(internalToken.length() >= 32 && supplied != null
                        && MessageDigest.isEqual(internalToken.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8)));
                })
                .requestMatchers("/api/auth/health", "/api/trade/health", "/api/ai/health", "/error").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/trade/catalog/validate").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/trade/catalog", "/api/trade/listings", "/api/trade/listings/*", "/api/trade/photos/*/*").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(o -> o.jwt(j -> {}).authenticationEntryPoint((request, response, error) ->
                error(response, mapper, 401, "UNAUTHORIZED", "请登录或重新登录")))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((request, response, error) -> error(response, mapper, 401, "UNAUTHORIZED", "请登录或重新登录"))
                .accessDeniedHandler((request, response, error) -> error(response, mapper, 403, "FORBIDDEN", "无权执行此操作")));
        if (!identityBaseUrl.isBlank()) {
            var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
            factory.setReadTimeout(Duration.ofSeconds(3));
            var client = RestClient.builder().baseUrl(identityBaseUrl).requestFactory(factory).build();
            // No cross-schema queries: identity is checked through the owning service's authenticated HTTP API.
            http.addFilterAfter(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                        throws IOException, ServletException {
                    if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
                        try {
                            var account = client.get().uri("/api/auth/me").headers(h -> {
                                    h.setBearerAuth(token.getToken().getTokenValue());
                                    var traceId = RequestTraceFilter.requestId();
                                    if (traceId != null && !traceId.isBlank()) h.set("X-Request-Id", traceId);
                                })
                                .retrieve().body(Account.class);
                            if (account == null || !token.getName().equals(account.id())
                                || !token.getToken().getClaimAsString("username").equals(account.username())) {
                                error(response, mapper, 401, "INVALID_IDENTITY", "账号不存在或身份不匹配"); return;
                            }
                        } catch (HttpClientErrorException.Unauthorized invalid) {
                            error(response, mapper, 401, "INVALID_IDENTITY", "账号不存在或身份不匹配"); return;
                        } catch (RestClientException unavailable) {
                            error(response, mapper, 503, "IDENTITY_UNAVAILABLE", "账号服务暂时不可用，请稍后重试"); return;
                        }
                    }
                    chain.doFilter(request, response);
                }
            }, BearerTokenAuthenticationFilter.class);
        }
        return http.build();
    }

    public record Account(String id, String username) {}
    private static void error(HttpServletResponse response, ObjectMapper mapper, int status, String code, String message) throws IOException {
        response.setStatus(status); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
        if (status == 401) response.setHeader("WWW-Authenticate", "Bearer");
        mapper.writeValue(response.getWriter(), Map.of("code", code, "message", message));
    }
}
