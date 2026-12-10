package cn.edu.idle.identity;

import cn.edu.idle.common.*;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final String dummyHash = passwords.encode("timing-only-dummy-password");
    private final JwtEncoder encoder;
    private final long ttl;
    public AuthController(JdbcTemplate jdbc, SecretKey key, @Value("${auth.token-ttl-seconds:7200}") long ttl) {
        this.jdbc = jdbc; this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key)); this.ttl = ttl;
        if (ttl < 60 || ttl > 86400) throw new IllegalArgumentException("Token TTL must be 60..86400 seconds");
    }
    public record Credentials(String username, String password) {}
    private record User(String id, String username, String hash) {}

    @PostMapping("/register")
    ResponseEntity<?> register(@RequestBody Credentials input) {
        validate(input);
        var username = input.username().toLowerCase(Locale.ROOT);
        var id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO identity.users(id,username,password_hash) VALUES (?,?,?)", id, username, passwords.encode(input.password()));
        } catch (DuplicateKeyException duplicate) {
            throw new ApiException(409, "USERNAME_TAKEN", "用户名已存在");
        }
        return ResponseEntity.status(201).body(new SecurityConfig.Account(id, username));
    }

    @PostMapping("/login")
    Map<String, Object> login(@RequestBody Credentials input) {
        if (input == null || input.username() == null || input.username().isBlank()
            || input.password() == null || input.password().isEmpty()) {
            throw new ApiException(400, "INVALID_CREDENTIALS_FORMAT", "请输入用户名和密码");
        }
        if (input.username().length() > 80 || input.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            passwords.matches("timing-only-invalid-login", dummyHash);
            throw new ApiException(401, "INVALID_CREDENTIALS", "用户名或密码错误");
        }
        var users = jdbc.query("SELECT id,username,password_hash FROM identity.users WHERE username=?",
            (rs, row) -> new User(rs.getString(1), rs.getString(2), rs.getString(3)), input.username().toLowerCase(Locale.ROOT));
        var hash = users.isEmpty() ? dummyHash : users.getFirst().hash();
        boolean matched = passwords.matches(input.password(), hash);
        if (!matched || users.isEmpty())
            throw new ApiException(401, "INVALID_CREDENTIALS", "用户名或密码错误");
        var user = users.getFirst(); var now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE))
            .subject(user.id()).claim("username", user.username()).issuedAt(now).notBefore(now).expiresAt(now.plusSeconds(ttl)).build();
        var token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return Map.of("accessToken", token, "tokenType", "Bearer", "expiresIn", ttl, "user", new SecurityConfig.Account(user.id(), user.username()));
    }

    @GetMapping("/me")
    SecurityConfig.Account me(@AuthenticationPrincipal Jwt jwt) {
        var users = jdbc.query("SELECT id,username FROM identity.users WHERE id=?", (rs, row) ->
            new SecurityConfig.Account(rs.getString(1), rs.getString(2)), jwt.getSubject());
        if (users.isEmpty() || !users.getFirst().username().equals(jwt.getClaimAsString("username")))
            throw new ApiException(401, "INVALID_IDENTITY", "账号不存在或身份不匹配");
        return users.getFirst();
    }

    private void validate(Credentials input) {
        if (input == null || input.username() == null || !input.username().matches("[A-Za-z0-9_]{3,40}")
            || input.password() == null || input.password().length() < 10
            || input.password().getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ApiException(400, "INVALID_CREDENTIALS_FORMAT", "用户名须为 3–40 位字母、数字或下划线；密码至少 10 个字符且不超过 72 个 UTF-8 字节");
    }
}
