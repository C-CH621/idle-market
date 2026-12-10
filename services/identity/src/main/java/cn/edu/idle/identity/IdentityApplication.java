package cn.edu.idle.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import cn.edu.idle.common.*;

@SpringBootApplication
@Import({SecurityConfig.class, ApiExceptionHandler.class})
public class IdentityApplication {
    public static void main(String[] args) { SpringApplication.run(IdentityApplication.class, args); }
}

