package cn.edu.idle.trade;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import cn.edu.idle.common.*;

@SpringBootApplication
@EnableScheduling
@Import({SecurityConfig.class, ApiExceptionHandler.class})
public class TradeApplication {
    public static void main(String[] args) { SpringApplication.run(TradeApplication.class, args); }
}

