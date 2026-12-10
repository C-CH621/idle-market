package cn.edu.idle.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeepSeekTimeoutTest {
    @Test void timeoutAlsoBoundsAStalledBodyAfterSuccessfulHeaders() throws Exception {
        var executor=Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(executor);
        server.createContext("/chat/completions",exchange -> {
            try {
                exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200,0);
                exchange.getResponseBody().write('{'); exchange.getResponseBody().flush();
                Thread.sleep(1800); exchange.close();
            } catch (Exception ignored) { exchange.close(); }
        });
        server.start();
        try {
            var client=new DeepSeekClient(new ObjectMapper(),"fixed-timeout-test-key","mock-deepseek",
                URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/chat/completions"),HttpClient.newHttpClient(),Duration.ofMillis(200));
            assertTimeoutPreemptively(Duration.ofMillis(1000),() -> {
                var failure=assertThrows(ModelFailure.class,() -> client.complete(new ObjectMapper().createObjectNode(),UUID.randomUUID().toString()));
                assertEquals("MODEL_TIMEOUT",failure.getMessage());
            });
        } finally { server.stop(0); executor.shutdownNow(); }
    }
}
