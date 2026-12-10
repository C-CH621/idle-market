package cn.edu.idle.common;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = SecurityTraceAndExceptionTest.TestApp.class, properties = {
    "auth.jwt-secret=unit-test-only-secret-32-bytes-minimum-not-for-runtime",
    "auth.internal-token=fixed-internal-test-token-32-bytes-minimum"
})
@AutoConfigureMockMvc
class SecurityTraceAndExceptionTest {
    private static final String SECRET = "unit-test-only-secret-32-bytes-minimum-not-for-runtime";
    private static final AtomicReference<String> LAST_IDENTITY_REQUEST_ID = new AtomicReference<>();
    private static volatile int identityStatus = 200;
    private static volatile String identityBody = "";
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
    private static final HttpServer IDENTITY = startIdentityStub();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("auth.identity-base-url", () -> "http://127.0.0.1:" + IDENTITY.getAddress().getPort());
    }

    static HttpServer startIdentityStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext("/api/auth/me", exchange -> {
                try {
                    LAST_IDENTITY_REQUEST_ID.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    var bytes = identityBody.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(identityStatus, bytes.length);
                    try (var out = exchange.getResponseBody()) { out.write(bytes); }
                } catch (Exception ignored) { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @AfterAll static void close() { IDENTITY.stop(0); EXECUTOR.shutdownNow(); }

    @BeforeEach void resetStub() {
        LAST_IDENTITY_REQUEST_ID.set(null);
        identityStatus = 200;
        identityBody = "";
    }

    @Autowired MockMvc http;

    private String validToken(String userId, String username) throws Exception {
        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
            .issuer(SecurityConfig.ISSUER).audience(SecurityConfig.AUDIENCE)
            .subject(userId).claim("username", username)
            .issueTime(Date.from(now.minusSeconds(1))).notBeforeTime(Date.from(now.minusSeconds(1)))
            .expirationTime(Date.from(now.plusSeconds(600))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(SECRET));
        return "Bearer " + jwt.serialize();
    }

    @Test void unauthorizedResponseAlwaysHasRequestId() throws Exception {
        String requestId = UUID.randomUUID().toString();
        http.perform(get("/api/test/protected").header("X-Request-Id", requestId))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("X-Request-Id", requestId))
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        var generated = http.perform(get("/api/test/protected"))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getHeader("X-Request-Id");
        assertNotNull(generated);
        assertDoesNotThrow(() -> UUID.fromString(generated));
    }

    @Test void identityVerificationPropagatesRequestIdAndPreservesItOn503() throws Exception {
        String userId = UUID.randomUUID().toString();
        String requestId = UUID.randomUUID().toString();
        identityStatus = 200;
        identityBody = "{\"id\":\"" + userId + "\",\"username\":\"alice\"}";

        http.perform(get("/api/test/protected")
                .header("Authorization", validToken(userId, "alice"))
                .header("X-Request-Id", requestId))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Request-Id", requestId));
        assertEquals(requestId, LAST_IDENTITY_REQUEST_ID.get());

        String failureTraceId = UUID.randomUUID().toString();
        identityStatus = 500;
        identityBody = "{\"error\":\"down\"}";
        http.perform(get("/api/test/protected")
                .header("Authorization", validToken(userId, "alice"))
                .header("X-Request-Id", failureTraceId))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string("X-Request-Id", failureTraceId))
            .andExpect(jsonPath("$.code").value("IDENTITY_UNAVAILABLE"));
        assertEquals(failureTraceId, LAST_IDENTITY_REQUEST_ID.get());
    }

    @Test void exceptionHandlerMapsDbFailuresTo503AndPreserves400And405() throws Exception {
        String userId = UUID.randomUUID().toString();
        identityStatus = 200;
        identityBody = "{\"id\":\"" + userId + "\",\"username\":\"alice\"}";
        String token = validToken(userId, "alice");

        http.perform(get("/api/test/db-down").header("Authorization", token))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DB_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").isNotEmpty());

        http.perform(get("/api/test/tx-down").header("Authorization", token))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DB_UNAVAILABLE"));

        http.perform(get("/api/test/param").header("Authorization", token))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        http.perform(put("/api/test/protected").header("Authorization", token))
            .andExpect(status().isMethodNotAllowed());
    }

    @SpringBootApplication
    @Import({SecurityConfig.class, ApiExceptionHandler.class})
    static class TestApp {
        @RestController
        static class ProbeController {
            @GetMapping("/api/test/protected")
            Map<String, String> ok() { return Map.of("requestId", String.valueOf(RequestTraceFilter.requestId())); }

            @GetMapping("/api/test/db-down")
            Map<String, String> dbDown() { throw new DataAccessResourceFailureException("simulated connection failure"); }

            @GetMapping("/api/test/tx-down")
            Map<String, String> txDown() { throw new CannotCreateTransactionException("simulated tx open failure"); }

            @GetMapping("/api/test/param")
            Map<String, String> param(@RequestParam String q) { return Map.of("q", q); }
        }
    }
}
