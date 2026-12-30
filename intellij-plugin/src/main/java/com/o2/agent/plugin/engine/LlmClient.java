package com.o2.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

public interface LlmClient {

    enum ReasoningEffort {
        DEFAULT("", "Default", "Effort: Default"),
        LOW("low", "Low", "Effort: Low"),
        MEDIUM("medium", "Medium", "Effort: Medium"),
        HIGH("high", "High", "Effort: High");

        private final String apiValue;
        private final String displayName;
        private final String compactLabel;

        ReasoningEffort(String apiValue, String displayName, String compactLabel) {
            this.apiValue = apiValue;
            this.displayName = displayName;
            this.compactLabel = compactLabel;
        }

        public String apiValue() {
            return apiValue;
        }

        public String displayName() {
            return displayName;
        }

        public String compactLabel() {
            return compactLabel;
        }

        public boolean isSpecified() {
            return !apiValue.isEmpty();
        }

        public static ReasoningEffort fromValue(String raw) {
            if (raw == null || raw.isBlank()) {
                return DEFAULT;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (ReasoningEffort effort : values()) {
                if (effort.apiValue.equals(normalized) || effort.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                    return effort;
                }
            }
            return DEFAULT;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    interface StreamListener {
        StreamListener NOOP = new StreamListener() {
        };

        default void onReasoningDelta(String delta) {
        }

        default void onContentDelta(String delta) {
        }
    }

    record ToolCallRequest(String id, String name, String argumentsJson) {
    }

    record LlmResponse(
            String content,
            List<ToolCallRequest> toolCalls,
            JsonObject rawAssistantMessage,
            String reasoning) {

        public LlmResponse(String content, List<ToolCallRequest> toolCalls, JsonObject rawAssistantMessage) {
            this(content, toolCalls, rawAssistantMessage, "");
        }

        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }

        public boolean hasReasoning() {
            return reasoning != null && !reasoning.isBlank();
        }
    }

    List<String> listAvailableModels() throws Exception;

    LlmResponse complete(
            String modelOverride,
            List<JsonObject> messages,
            JsonArray tools,
            BooleanSupplier isCancelled) throws Exception;

    default LlmResponse complete(
            String modelOverride,
            List<JsonObject> messages,
            JsonArray tools,
            String reasoningEffort,
            BooleanSupplier isCancelled) throws Exception {
        return complete(modelOverride, messages, tools, isCancelled);
    }

    default LlmResponse complete(
            String modelOverride,
            List<JsonObject> messages,
            JsonArray tools,
            String reasoningEffort,
            StreamListener streamListener,
            BooleanSupplier isCancelled) throws Exception {
        return complete(modelOverride, messages, tools, reasoningEffort, isCancelled);
    }
}
