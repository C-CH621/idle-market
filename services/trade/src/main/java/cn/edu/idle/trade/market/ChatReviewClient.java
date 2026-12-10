package cn.edu.idle.trade.market;

import cn.edu.idle.common.ApiException;
import cn.edu.idle.common.BoundedHttp;
import cn.edu.idle.common.ChatModeration;
import cn.edu.idle.common.RequestTraceFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ChatReviewClient {
    private static final long WINDOW_NANOS = Duration.ofMinutes(1).toNanos();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(13);
    private final ObjectMapper json;
    private final String internalToken;
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Semaphore inflight = new Semaphore(6);
    private final LinkedHashMap<String, ArrayDeque<Long>> attempts = new LinkedHashMap<>(32, 0.75f, true);

    ChatReviewClient(ObjectMapper json, @Value("${auth.internal-token:}") String internalToken,
                     @Value("${chat.ai-base-url:http://127.0.0.1:18083}") String aiBaseUrl) {
        this.json = json;
        this.internalToken = internalToken;
        this.endpoint = URI.create(aiBaseUrl).resolve("/internal/chat/moderate");
    }

    ChatModeration.Decision review(ChatModeration.Request input) {
        if (!inflight.tryAcquire()) throw unavailable();
        try {
            String traceId = RequestTraceFilter.requestId();
            var request = HttpRequest.newBuilder(endpoint).timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json").header("X-Internal-Token", internalToken)
                .header("X-Request-Id", traceId == null ? java.util.UUID.randomUUID().toString() : traceId)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(input))).build();
            var response = BoundedHttp.send(http, request, REQUEST_TIMEOUT);
            if (response.statusCode() != 200) throw unavailable();
            var result = json.readValue(response.body(), ChatModeration.Result.class);
            if (result == null || result.decision() == null) throw unavailable();
            return result.decision();
        } catch (IOException invalidOrUnavailable) {
            throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } finally {
            inflight.release();
        }
    }

    synchronized void reserveAttempt(String sender) {
        long now = System.nanoTime();
        var queue = attempts.computeIfAbsent(sender, ignored -> new ArrayDeque<>());
        if (attempts.size() > 4096) attempts.pollFirstEntry();
        while (!queue.isEmpty() && now - queue.getFirst() >= WINDOW_NANOS) queue.removeFirst();
        if (queue.size() >= 12) throw new ApiException(429, "CHAT_RATE_LIMIT", "发送太快，请稍等再试");
        queue.addLast(now);
    }

    private static ApiException unavailable() {
        return new ApiException(503, "CHAT_REVIEW_UNAVAILABLE", "审核暂时不可用，消息未发送，请稍后重试");
    }
}
