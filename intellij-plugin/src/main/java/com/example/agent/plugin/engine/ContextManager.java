package com.example.agent.plugin.engine;

import com.google.gson.JsonObject;

import java.util.List;

public final class ContextManager {

    public static final int DEFAULT_MAX_CONTEXT_CHARS = 180_000;
    public static final int MAX_SINGLE_TOOL_OUTPUT_CHARS = 48_000;
    private static final int KEEP_RECENT_MESSAGES = 8;
    private static final int COMPACTED_PREVIEW_CHARS = 600;
    private static final int RECENT_TOOL_FALLBACK_CHARS = 8_000;

    private final int maxContextChars;

    public ContextManager() {
        this(DEFAULT_MAX_CONTEXT_CHARS);
    }

    public ContextManager(int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }

    public JsonObject createMessage(String role, String content) {
        JsonObject node = new JsonObject();
        node.addProperty("role", role);
        node.addProperty("content", content == null ? "" : content);
        return node;
    }

    public JsonObject createToolMessage(String toolCallId, String toolName, String content) {
        JsonObject node = new JsonObject();
        node.addProperty("role", "tool");
        node.addProperty("tool_call_id", toolCallId);
        node.addProperty("name", toolName);
        node.addProperty("content", content == null ? "" : content);
        return node;
    }

    public void evictOlderFileReads(List<JsonObject> messages, String normalizedRel) {
        String prefix = "TOOL RESULT (read_file '" + normalizedRel + "'):";
        for (JsonObject msg : messages) {
            String role = OpenAiClient.getString(msg, "role");
            String content = OpenAiClient.getString(msg, "content");
            if (("user".equals(role) || "tool".equals(role)) && content.startsWith(prefix)) {
                msg.addProperty("content", prefix + "\n[Outdated file read omitted because a newer read or edit of '"
                        + normalizedRel + "' occurred later in the conversation]");
            }
        }
    }

    public int estimateTotalChars(List<JsonObject> messages) {
        int total = 0;
        for (JsonObject msg : messages) {
            total += msg.toString().length();
        }
        return total;
    }

    public void compactIfNeeded(List<JsonObject> messages) {
        int singleToolLimit = Math.min(MAX_SINGLE_TOOL_OUTPUT_CHARS, Math.max(2_000, maxContextChars / 2));
        for (int i = 1; i < messages.size(); i++) {
            JsonObject msg = messages.get(i);
            if (isToolOutputMessage(msg)) {
                String content = OpenAiClient.getString(msg, "content");
                if (content.length() > singleToolLimit) {
                    msg.addProperty("content", truncateHeadTail(content, singleToolLimit,
                            "tool output truncated to stay within gateway size limits"));
                }
            }
        }

        int total = estimateTotalChars(messages);
        if (total <= maxContextChars) {
            return;
        }

        int protectedStart = Math.max(1, messages.size() - KEEP_RECENT_MESSAGES);
        for (int i = 1; i < protectedStart && total > maxContextChars; i++) {
            JsonObject msg = messages.get(i);
            if (isToolOutputMessage(msg)) {
                total = shrinkMessageContent(msg, COMPACTED_PREVIEW_CHARS, total,
                        "from earlier step to stay within context budget");
            }
        }

        if (total > maxContextChars) {
            int lastIdx = messages.size() - 1;
            for (int i = protectedStart; i < messages.size() && total > maxContextChars; i++) {
                JsonObject msg = messages.get(i);
                if (isToolOutputMessage(msg)) {
                    int targetChars = (i == lastIdx)
                            ? Math.min(RECENT_TOOL_FALLBACK_CHARS, Math.max(COMPACTED_PREVIEW_CHARS, maxContextChars / 3))
                            : COMPACTED_PREVIEW_CHARS;
                    total = shrinkMessageContent(msg, targetChars, total,
                            "to stay within context budget");
                }
            }
        }

        if (total > maxContextChars) {
            int perMsgCap = Math.max(1_000, maxContextChars / Math.max(2, messages.size()));
            for (int i = 1; i < messages.size() && total > maxContextChars; i++) {
                JsonObject msg = messages.get(i);
                String content = OpenAiClient.getString(msg, "content");
                if (content.length() > perMsgCap + 120) {
                    int before = content.length();
                    String shrunk = truncateHeadTail(content, perMsgCap, "truncated to stay within context budget");
                    msg.addProperty("content", shrunk);
                    total -= (before - shrunk.length());
                }
            }
        }

        while (total > maxContextChars && messages.size() > 2) {
            JsonObject removed = messages.remove(1);
            total -= removed.toString().length();
            while (messages.size() > 2 && "tool".equals(OpenAiClient.getString(messages.get(1), "role"))) {
                JsonObject orphanTool = messages.remove(1);
                total -= orphanTool.toString().length();
            }
        }
    }

    private boolean isToolOutputMessage(JsonObject msg) {
        String role = OpenAiClient.getString(msg, "role");
        String content = OpenAiClient.getString(msg, "content");
        return "tool".equals(role)
                || ("user".equals(role) && (content.startsWith("TOOL RESULT") || content.startsWith("TOOL ERROR")));
    }

    private int shrinkMessageContent(JsonObject msg, int maxChars, int currentTotal, String reason) {
        String content = OpenAiClient.getString(msg, "content");
        if (content.length() <= maxChars + 120) {
            return currentTotal;
        }
        int saved = content.length() - maxChars;
        String compacted = content.substring(0, maxChars)
                + "\n... [Compacted " + saved + " chars " + reason + "]";
        msg.addProperty("content", compacted);
        return currentTotal - (content.length() - compacted.length());
    }

    private String truncateHeadTail(String content, int maxChars, String reason) {
        if (content.length() <= maxChars) {
            return content;
        }
        int head = (maxChars * 3) / 4;
        int tail = Math.max(0, maxChars - head);
        int omitted = content.length() - head - tail;
        return content.substring(0, head)
                + "\n... [" + omitted + " chars omitted: " + reason + "] ...\n"
                + content.substring(content.length() - tail);
    }
}
