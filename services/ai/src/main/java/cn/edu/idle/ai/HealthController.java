package cn.edu.idle.ai;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {
    @GetMapping("/api/ai/health")
    Map<String, String> health() { return Map.of("status", "UP"); }
}

