package cn.edu.idle.ai;

import cn.edu.idle.common.BoundedHttp;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;

@Component
public class DeepSeekClient implements ChatModel {
    private static final Logger LOG = LoggerFactory.getLogger(DeepSeekClient.class);
    private final ObjectMapper json;
    private final HttpClient http;
    private final URI endpoint;
    private final String key, model;
    private final Duration timeout;

    @Autowired
    public DeepSeekClient(ObjectMapper json, @Value("${deepseek.api-key:}") String key,
                          @Value("${deepseek.model:deepseek-flash}") String model,
                          @Value("${deepseek.timeout-ms:8000}") int timeoutMs) {
        this(json, key, model, URI.create("https://api.deepseek.com/chat/completions"),
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build(), Duration.ofMillis(timeoutMs));
    }
    // Package-private transport injection for a loopback HTTP test double, unavailable as runtime configuration.
    DeepSeekClient(ObjectMapper json, String key, String model, URI endpoint, HttpClient http, Duration timeout) {
        if (timeout.isNegative() || timeout.isZero() || timeout.toMillis() > 30000 || !model.matches("[A-Za-z0-9._-]{1,80}"))
            throw new IllegalArgumentException("Invalid DeepSeek model or timeout configuration");
        this.json = json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.key = key; this.model = model; this.endpoint = endpoint; this.http = http; this.timeout = timeout;
    }
    @Override public String model() { return model; }
    @Override public Duration timeout() { return timeout; }
    @Override public JsonNode complete(ObjectNode request, String requestId) {
        return complete(request, requestId, timeout);
    }
    @Override public JsonNode complete(ObjectNode request, String requestId, Duration maxTimeout) {
        if (key.isBlank() || key.startsWith("REPLACE_")) throw new ModelFailure("MODEL_NOT_CONFIGURED");
        Duration effective = (maxTimeout == null || maxTimeout.compareTo(timeout) >= 0) ? timeout : maxTimeout;
        String traceId = (requestId == null || requestId.isBlank()) ? UUID.randomUUID().toString() : requestId;
        if (!effective.isPositive()) {
            LOG.warn("requestId={} event=model_timeout model={} elapsedMs=0", traceId, model);
            throw new ModelFailure("MODEL_TIMEOUT");
        }
        long start = System.nanoTime();
        try {
            var payload = request.deepCopy(); payload.put("model", model); payload.put("stream", false);
            payload.set("thinking", json.createObjectNode().put("type", "disabled"));
            LOG.info("requestId={} event=model_request model={} promptVersion={} thinking={}", traceId, model,
                request.path("messages").path(0).path("content").asText().split("\\n", 2)[0], payload.path("thinking").path("type").asText());
            var message = HttpRequest.newBuilder(endpoint).timeout(effective).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key).header("X-Request-Id", traceId)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload), StandardCharsets.UTF_8)).build();
            var response = BoundedHttp.send(http, message, effective);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            LOG.info("requestId={} event=model_response model={} status={} elapsedMs={}", traceId, model, response.statusCode(), elapsedMs);
            if (response.statusCode() != 200) {
                LOG.warn("requestId={} event=model_http_error model={} status={} elapsedMs={}", traceId, model, response.statusCode(), elapsedMs);
                throw new ModelFailure("MODEL_HTTP_ERROR");
            }
            if (response.body().length() > 131072) throw new ModelFailure("MODEL_INVALID_RESPONSE");
            return json.readTree(response.body());
        } catch (ModelFailure expected) { throw expected;
        } catch (HttpTimeoutException timeoutError) {
            LOG.warn("requestId={} event=model_timeout model={} elapsedMs={}", traceId, model, (System.nanoTime() - start) / 1_000_000);
            throw new ModelFailure("MODEL_TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOG.warn("requestId={} event=model_interrupted model={} elapsedMs={}", traceId, model, (System.nanoTime() - start) / 1_000_000);
            throw new ModelFailure("MODEL_INTERRUPTED");
        } catch (Exception unavailable) {
            LOG.warn("requestId={} event=model_unavailable model={} errorType={} elapsedMs={}", traceId, model, unavailable.getClass().getSimpleName(), (System.nanoTime() - start) / 1_000_000);
            throw new ModelFailure("MODEL_UNAVAILABLE");
        }
    }
}
