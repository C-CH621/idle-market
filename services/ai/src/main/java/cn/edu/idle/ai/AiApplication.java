package cn.edu.idle.ai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import cn.edu.idle.common.*;

@SpringBootApplication
@Import({SecurityConfig.class, ApiExceptionHandler.class})
public class AiApplication {
    public static void main(String[] args) { SpringApplication.run(AiApplication.class, args); }
}

