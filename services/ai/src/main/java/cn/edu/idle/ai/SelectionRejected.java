package cn.edu.idle.ai;

import com.fasterxml.jackson.databind.JsonNode;

public class SelectionRejected extends RuntimeException {
    private final JsonNode details;
    public SelectionRejected(JsonNode details) { super("INVALID_SELECTIONS"); this.details = details; }
    public JsonNode details() { return details; }
}
