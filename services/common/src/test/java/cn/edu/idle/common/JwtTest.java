package cn.edu.idle.common;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.*;
import java.time.Instant;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import static org.junit.jupiter.api.Assertions.*;

class JwtTest {
    private final String secret = "unit-test-only-secret-32-bytes-minimum-not-for-runtime";
    private final org.springframework.security.oauth2.jwt.JwtDecoder decoder = SecurityConfig.decoder(new SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
    private JWTClaimsSet.Builder claims() {
        var now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(SecurityConfig.ISSUER).audience(SecurityConfig.AUDIENCE).subject(UUID.randomUUID().toString())
            .issueTime(Date.from(now.minusSeconds(1))).notBeforeTime(Date.from(now.minusSeconds(1))).expirationTime(Date.from(now.plusSeconds(600))).claim("username", "buyer_a");
    }
    private String sign(JWTClaimsSet.Builder claims, String key, JWSAlgorithm algorithm) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(algorithm), claims.build()); jwt.sign(new MACSigner(key)); return jwt.serialize();
    }
    @Test void acceptsOnlyCorrectlySignedAccountTokens() throws Exception {
        assertNotNull(decoder.decode(sign(claims(), secret, JWSAlgorithm.HS256)));
        assertThrows(JwtException.class, () -> decoder.decode(sign(claims(), "different-random-signature-key-at-least-32-bytes", JWSAlgorithm.HS256)));
        assertThrows(JwtException.class, () -> decoder.decode(new PlainJWT(claims().build()).serialize()));
    }
    @Test void rejectsExpiredFutureMissingAndInvalidAccountClaims() throws Exception {
        for (var invalid : List.of(claims().expirationTime(Date.from(Instant.now().minusSeconds(1))), claims().expirationTime(null),
                claims().subject("seller-forged"), claims().subject(null), claims().claim("username", ""),
                claims().issuer("other"), claims().audience("other"), claims().issueTime(null),
                claims().notBeforeTime(Date.from(Instant.now().plusSeconds(60))), claims().issueTime(Date.from(Instant.now().plusSeconds(60))))) {
            assertThrows(JwtException.class, () -> decoder.decode(sign(invalid, secret, JWSAlgorithm.HS256)));
        }
    }
}
