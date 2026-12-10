package cn.edu.idle.ai;

import cn.edu.idle.common.SecurityConfig;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
public class SessionController {
    @GetMapping("/api/ai/session")
    SecurityConfig.Account session(@AuthenticationPrincipal Jwt jwt) {
        return new SecurityConfig.Account(jwt.getSubject(), jwt.getClaimAsString("username"));
    }
}
