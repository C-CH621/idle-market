package cn.edu.idle.identity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class HealthTest {
    @Autowired MockMvc http;
    @Test void healthExposesOnlyStatus() throws Exception {
        http.perform(get("/api/auth/health")).andExpect(status().isOk())
            .andExpect(content().json("{\"status\":\"UP\"}", true));
    }
}

