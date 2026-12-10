package cn.edu.idle.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;

public interface ChatModel {
    JsonNode complete(ObjectNode request, String requestId);
    default JsonNode complete(ObjectNode request, String requestId, Duration maxTimeout) {
        return complete(request, requestId);
    }
    default Duration timeout() {
        return Duration.ofSeconds(8);
    }
    String model();
}
