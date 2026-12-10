package cn.edu.idle.identity;

import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AuthTest {
    @Autowired MockMvc http;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtDecoder decoder;
    @BeforeEach void schema() {
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS identity");
        jdbc.execute("CREATE TABLE IF NOT EXISTS identity.users(id VARCHAR(64) PRIMARY KEY,username VARCHAR(80) UNIQUE NOT NULL,password_hash VARCHAR(512) NOT NULL)");
    }
    @Test void registrationHashLoginAndAccountIdentity() throws Exception {
        var username = "test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        var body = json.writeValueAsString(java.util.Map.of("username", username, "password", "Test-password-2026!"));
        http.perform(post("/api/auth/register").contentType("application/json").content(body)).andExpect(status().isCreated());
        var hash = jdbc.queryForObject("SELECT password_hash FROM identity.users WHERE username=?", String.class, username);
        assertTrue(hash.startsWith("$2a$12$")); assertNotEquals("Test-password-2026!", hash);
        http.perform(post("/api/auth/register").contentType("application/json").content(body)).andExpect(status().isConflict());
        var response = http.perform(post("/api/auth/login").contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.expiresIn").value(7200)).andReturn();
        var token = json.readTree(response.getResponse().getContentAsString()).get("accessToken").asText();
        var jwt = decoder.decode(token); assertEquals(username, jwt.getClaimAsString("username")); assertNotNull(jwt.getExpiresAt());
        http.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(jwt.getSubject()));
        jdbc.update("DELETE FROM identity.users WHERE id=?", jwt.getSubject());
        http.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }
    @Test void rejectsUnknownUserWrongPasswordAndBadInput() throws Exception {
        http.perform(post("/api/auth/login").contentType("application/json").content("{\"username\":\"missing_user\",\"password\":\"Wrong-password!\"}"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        http.perform(post("/api/auth/register").contentType("application/json").content("{\"username\":\"a\",\"password\":\"short\"}"))
            .andExpect(status().isBadRequest());
        http.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }
    @Test void loginReturns401ForMalformedShortOrOver72BytePasswordsAnd400OnlyWhenEmpty() throws Exception {
        var username = "login_" + UUID.randomUUID().toString().replace("-", "").substring(0, 18);
        var registerBody = json.writeValueAsString(java.util.Map.of("username", username, "password", "Valid-password-2026!"));
        http.perform(post("/api/auth/register").contentType("application/json").content(registerBody)).andExpect(status().isCreated());

        // Short wrong password for existing user -> 401 INVALID_CREDENTIALS (never 400)
        http.perform(post("/api/auth/login").contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("username", username, "password", "short"))))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // Over 72 UTF-8 bytes password -> 401 INVALID_CREDENTIALS (constant-time dummyHash, never 400 or 500)
        http.perform(post("/api/auth/login").contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("username", username, "password", "a".repeat(80)))))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // Non-matching username pattern + short password -> 401 INVALID_CREDENTIALS
        http.perform(post("/api/auth/login").contentType("application/json").content("{\"username\":\"a\",\"password\":\"123\"}"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // Missing or empty username/password -> 400
        http.perform(post("/api/auth/login").contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest());
        http.perform(post("/api/auth/login").contentType("application/json").content("{\"username\":\"\",\"password\":\"Valid-password-2026!\"}"))
            .andExpect(status().isBadRequest());
        http.perform(post("/api/auth/login").contentType("application/json").content("{\"username\":\"" + username + "\",\"password\":\"\"}"))
            .andExpect(status().isBadRequest());

        // Unauthorized /me still carries X-Request-Id
        String requestId = UUID.randomUUID().toString();
        http.perform(get("/api/auth/me").header("X-Request-Id", requestId))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("X-Request-Id", requestId));
    }
}
