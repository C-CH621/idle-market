package cn.edu.idle.trade;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.DataAccessException;

@RestController
class HealthController {
    private final JdbcTemplate jdbc;
    HealthController(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    @GetMapping("/api/trade/health")
    ResponseEntity<?> health() {
        try { jdbc.queryForObject("SELECT 1", Integer.class); return ResponseEntity.ok(Map.of("status", "UP")); }
        catch (DataAccessException unavailable) { return ResponseEntity.status(503).body(Map.of("status", "DOWN")); }
    }
}

