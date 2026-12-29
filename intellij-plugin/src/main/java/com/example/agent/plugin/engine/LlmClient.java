package com.example.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.function.BooleanSupplier;

public interface LlmClient {

    record ToolCallRequest(String id, String name, String argumentsJson) {
    }

    record LlmResponse(
            String content,
            List<ToolCallRequest> toolCalls,
            JsonObject rawAssistantMessage) {

        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }

    List<String> listAvailableModels() throws Exception;

    LlmResponse complete(
            String modelOverride,
            List<JsonObject> messages,
            JsonArray tools,
            BooleanSupplier isCancelled) throws Exception;
}
