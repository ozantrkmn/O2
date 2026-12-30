package com.o2.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Shared SSE streaming parser and {@code <think>...</think>} / {@code reasoning_content} extractor
 * used by both {@link OpenAiClient} and {@link WebUiLlmClient}.
 */
final class LlmStreamSupport {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private LlmStreamSupport() {
    }

    /**
     * Stateful chunk-safe splitter that separates inline {@code <think>...</think>} blocks
     * (even when tags are split across SSE chunks) from visible assistant content.
     */
    static final class ThinkTagStreamSplitter {
        private static final String OPEN_TAG = "<think>";
        private static final String CLOSE_TAG = "</think>";

        private final StringBuilder pending = new StringBuilder();
        private final StringBuilder reasoningBuffer = new StringBuilder();
        private final StringBuilder contentBuffer = new StringBuilder();
        private final LlmClient.StreamListener listener;
        private boolean inThink = false;
        private boolean seenVisibleContent = false;

        ThinkTagStreamSplitter(LlmClient.StreamListener listener) {
            this.listener = listener != null ? listener : LlmClient.StreamListener.NOOP;
        }

        void acceptReasoning(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            reasoningBuffer.append(chunk);
            listener.onReasoningDelta(chunk);
        }

        void acceptContent(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            pending.append(chunk);
            drain(false);
        }

        void finish() {
            drain(true);
        }

        String reasoning() {
            return reasoningBuffer.toString().trim();
        }

        String visibleContent() {
            return contentBuffer.toString().trim();
        }

        private void drain(boolean eof) {
            while (pending.length() > 0) {
                String tag = inThink ? CLOSE_TAG : OPEN_TAG;
                int idx = indexOfIgnoreCase(pending, tag);
                if (idx >= 0) {
                    if (idx > 0) {
                        emit(pending.substring(0, idx), inThink);
                    }
                    pending.delete(0, idx + tag.length());
                    inThink = !inThink;
                    continue;
                }

                if (eof) {
                    emit(pending.toString(), inThink);
                    pending.setLength(0);
                    return;
                }

                int keep = trailingTagPrefixLength(pending, tag);
                int emitLen = pending.length() - keep;
                if (emitLen > 0) {
                    emit(pending.substring(0, emitLen), inThink);
                    pending.delete(0, emitLen);
                }
                return;
            }
        }

        private void emit(String text, boolean asReasoning) {
            if (text.isEmpty()) {
                return;
            }
            if (asReasoning) {
                reasoningBuffer.append(text);
                listener.onReasoningDelta(text);
                return;
            }
            String out = text;
            if (!seenVisibleContent) {
                int i = 0;
                while (i < out.length() && (out.charAt(i) == '\r' || out.charAt(i) == '\n')) {
                    i++;
                }
                if (i == out.length()) {
                    return;
                }
                out = out.substring(i);
                seenVisibleContent = true;
            }
            contentBuffer.append(out);
            listener.onContentDelta(out);
        }

        private static int indexOfIgnoreCase(CharSequence haystack, String needle) {
            int max = haystack.length() - needle.length();
            for (int i = 0; i <= max; i++) {
                boolean match = true;
                for (int j = 0; j < needle.length(); j++) {
                    if (Character.toLowerCase(haystack.charAt(i + j)) != needle.charAt(j)) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    return i;
                }
            }
            return -1;
        }

        private static int trailingTagPrefixLength(CharSequence text, String tag) {
            int maxLen = Math.min(text.length(), tag.length() - 1);
            for (int len = maxLen; len > 0; len--) {
                int start = text.length() - len;
                boolean match = true;
                for (int j = 0; j < len; j++) {
                    if (Character.toLowerCase(text.charAt(start + j)) != tag.charAt(j)) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    return len;
                }
            }
            return 0;
        }
    }

    static boolean isStreamRejection(int status, String body) {
        if (status != 400 && status != 422) {
            return false;
        }
        if (body == null || body.isBlank()) {
            return false;
        }
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("stream");
    }

    static LlmClient.LlmResponse readStreamOrJson(
            InputStream inputStream,
            String contentType,
            LlmClient.StreamListener listener,
            BooleanSupplier isCancelled) throws IOException {

        LlmClient.StreamListener safeListener = listener != null ? listener : LlmClient.StreamListener.NOOP;
        AtomicBoolean streamDone = new AtomicBoolean(false);
        Thread cancelWatcher = null;
        if (isCancelled != null) {
            cancelWatcher = new Thread(() -> {
                while (!streamDone.get()) {
                    if (isCancelled.getAsBoolean()) {
                        try {
                            inputStream.close();
                        } catch (IOException ignored) {
                        }
                        return;
                    }
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            }, "o2-stream-cancel-watcher");
            cancelWatcher.setDaemon(true);
            cancelWatcher.start();
        }

        boolean declaredSse = contentType != null
                && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            SseAccumulator acc = new SseAccumulator(safeListener);
            StringBuilder nonSseBuffer = new StringBuilder();
            boolean decidedMode = declaredSse;
            boolean sseMode = declaredSse;

            String line;
            while ((line = reader.readLine()) != null) {
                if (isCancelled != null && isCancelled.getAsBoolean()) {
                    throw new CancellationException("Cancelled by user.");
                }
                String trimmed = line.trim();
                if (!decidedMode) {
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    if (trimmed.startsWith("data:") || trimmed.startsWith("event:") || trimmed.startsWith(":")) {
                        sseMode = true;
                        decidedMode = true;
                    } else {
                        sseMode = false;
                        decidedMode = true;
                    }
                }

                if (sseMode) {
                    if (acc.acceptLine(trimmed)) {
                        break;
                    }
                } else {
                    nonSseBuffer.append(line).append('\n');
                }
            }

            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }

            if (sseMode) {
                return acc.finish();
            }

            LlmClient.LlmResponse parsed = parseJsonResponse(nonSseBuffer.toString());
            if (parsed.hasReasoning()) {
                safeListener.onReasoningDelta(parsed.reasoning());
            }
            if (parsed.content() != null && !parsed.content().isEmpty()) {
                safeListener.onContentDelta(parsed.content());
            }
            return parsed;
        } catch (IOException ioEx) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }
            throw ioEx;
        } finally {
            streamDone.set(true);
            if (cancelWatcher != null) {
                cancelWatcher.interrupt();
            }
        }
    }

    static LlmClient.LlmResponse parseBufferedResponse(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.startsWith("data:")) {
            SseAccumulator acc = new SseAccumulator(LlmClient.StreamListener.NOOP);
            for (String line : trimmed.split("\\r?\\n")) {
                if (acc.acceptLine(line.trim())) {
                    break;
                }
            }
            return acc.finish();
        }
        return parseJsonResponse(trimmed);
    }

    static LlmClient.LlmResponse parseJsonResponse(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalStateException("LLM returned an empty response body.");
        }

        JsonObject root = JsonParser.parseString(trimmed).getAsJsonObject();
        JsonArray choices = root.has("choices") && root.get("choices").isJsonArray()
                ? root.getAsJsonArray("choices")
                : null;
        if (choices == null || choices.isEmpty() || !choices.get(0).isJsonObject()) {
            throw new IllegalStateException("LLM response missing choices[0]: " + body);
        }
        JsonObject first = choices.get(0).getAsJsonObject();
        if (!first.has("message") || !first.get("message").isJsonObject()) {
            throw new IllegalStateException("LLM response missing choices[0].message: " + body);
        }

        JsonObject messageNode = first.getAsJsonObject("message").deepCopy();
        String rawContent = OpenAiClient.getString(messageNode, "content");
        String structuredReasoning = extractReasoningField(messageNode);

        ThinkTagStreamSplitter splitter = new ThinkTagStreamSplitter(LlmClient.StreamListener.NOOP);
        if (!structuredReasoning.isEmpty()) {
            splitter.acceptReasoning(structuredReasoning);
        }
        if (!rawContent.isEmpty()) {
            splitter.acceptContent(rawContent);
        }
        splitter.finish();

        String visibleContent = splitter.visibleContent();
        String reasoning = splitter.reasoning();
        messageNode.addProperty("content", visibleContent);

        List<LlmClient.ToolCallRequest> toolCalls = new ArrayList<>();
        JsonElement tcElem = messageNode.get("tool_calls");
        if (tcElem != null && tcElem.isJsonArray()) {
            for (JsonElement item : tcElem.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject tc = item.getAsJsonObject();
                String id = OpenAiClient.getString(tc, "id");
                if (id.isBlank()) {
                    id = "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                }
                JsonObject fn = tc.has("function") && tc.get("function").isJsonObject()
                        ? tc.getAsJsonObject("function")
                        : new JsonObject();
                String name = OpenAiClient.getString(fn, "name");
                JsonElement argsElem = fn.get("arguments");
                String argsJson = (argsElem != null && argsElem.isJsonPrimitive())
                        ? argsElem.getAsString()
                        : (argsElem != null && argsElem.isJsonObject() ? GSON.toJson(argsElem) : "{}");
                if (!name.isBlank()) {
                    toolCalls.add(new LlmClient.ToolCallRequest(id, name, argsJson));
                }
            }
        }

        if (toolCalls.isEmpty() && visibleContent.isEmpty() && reasoning.isEmpty()) {
            throw new IllegalStateException("LLM returned an empty response with no tool calls.");
        }

        return new LlmClient.LlmResponse(visibleContent, toolCalls, messageNode, reasoning);
    }

    private static String extractReasoningField(JsonObject node) {
        if (node == null) {
            return "";
        }
        String r = OpenAiClient.getString(node, "reasoning_content");
        if (!r.isEmpty()) {
            return r;
        }
        r = OpenAiClient.getString(node, "reasoning");
        if (!r.isEmpty()) {
            return r;
        }
        return OpenAiClient.getString(node, "thinking");
    }

    private static final class SseAccumulator {
        private final ThinkTagStreamSplitter splitter;
        private final Map<Integer, StringBuilder> tcArgs = new LinkedHashMap<>();
        private final Map<Integer, String> tcIds = new LinkedHashMap<>();
        private final Map<Integer, String> tcNames = new LinkedHashMap<>();

        SseAccumulator(LlmClient.StreamListener listener) {
            this.splitter = new ThinkTagStreamSplitter(listener);
        }

        /**
         * Processes a single trimmed SSE line. Returns {@code true} on {@code [DONE]}.
         */
        boolean acceptLine(String trimmed) {
            if (!trimmed.startsWith("data:")) {
                return false;
            }
            String payload = trimmed.substring("data:".length()).trim();
            if (payload.isEmpty()) {
                return false;
            }
            if ("[DONE]".equals(payload)) {
                return true;
            }
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(payload);
            } catch (Exception ignored) {
                return false;
            }
            if (!parsed.isJsonObject()) {
                return false;
            }
            JsonObject obj = parsed.getAsJsonObject();
            if (!obj.has("choices") || !obj.get("choices").isJsonArray() || obj.getAsJsonArray("choices").isEmpty()) {
                return false;
            }
            JsonObject choice = obj.getAsJsonArray("choices").get(0).getAsJsonObject();
            JsonObject delta = choice.has("delta") && choice.get("delta").isJsonObject()
                    ? choice.getAsJsonObject("delta")
                    : (choice.has("message") && choice.get("message").isJsonObject()
                    ? choice.getAsJsonObject("message")
                    : null);
            if (delta == null) {
                return false;
            }

            String reasoningChunk = extractReasoningField(delta);
            if (!reasoningChunk.isEmpty()) {
                splitter.acceptReasoning(reasoningChunk);
            }
            String contentChunk = OpenAiClient.getString(delta, "content");
            if (!contentChunk.isEmpty()) {
                splitter.acceptContent(contentChunk);
            }

            JsonElement tcElem = delta.get("tool_calls");
            if (tcElem != null && tcElem.isJsonArray()) {
                int fallbackIdx = 0;
                for (JsonElement item : tcElem.getAsJsonArray()) {
                    if (!item.isJsonObject()) {
                        continue;
                    }
                    JsonObject tc = item.getAsJsonObject();
                    int idx = tc.has("index") && tc.get("index").isJsonPrimitive()
                            ? tc.get("index").getAsInt()
                            : fallbackIdx++;
                    String id = OpenAiClient.getString(tc, "id");
                    if (!id.isBlank()) {
                        tcIds.put(idx, id);
                    }
                    if (tc.has("function") && tc.get("function").isJsonObject()) {
                        JsonObject fn = tc.getAsJsonObject("function");
                        String name = OpenAiClient.getString(fn, "name");
                        if (!name.isBlank()) {
                            tcNames.put(idx, tcNames.getOrDefault(idx, "") + name);
                        }
                        String argPart = OpenAiClient.getString(fn, "arguments");
                        if (!argPart.isEmpty()) {
                            tcArgs.computeIfAbsent(idx, k -> new StringBuilder()).append(argPart);
                        }
                    }
                }
            }
            return false;
        }

        LlmClient.LlmResponse finish() {
            splitter.finish();
            String content = splitter.visibleContent();
            String reasoning = splitter.reasoning();

            JsonObject messageNode = new JsonObject();
            messageNode.addProperty("role", "assistant");
            messageNode.addProperty("content", content);

            List<LlmClient.ToolCallRequest> toolCalls = new ArrayList<>();
            if (!tcNames.isEmpty()) {
                JsonArray tcArray = new JsonArray();
                for (Map.Entry<Integer, String> entry : tcNames.entrySet()) {
                    int idx = entry.getKey();
                    String id = tcIds.getOrDefault(idx, "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
                    String name = entry.getValue().trim();
                    String args = tcArgs.containsKey(idx) ? tcArgs.get(idx).toString() : "{}";
                    if (args.isBlank()) {
                        args = "{}";
                    }
                    if (!name.isEmpty()) {
                        toolCalls.add(new LlmClient.ToolCallRequest(id, name, args));
                        JsonObject tcJson = new JsonObject();
                        tcJson.addProperty("id", id);
                        tcJson.addProperty("type", "function");
                        JsonObject fnJson = new JsonObject();
                        fnJson.addProperty("name", name);
                        fnJson.addProperty("arguments", args);
                        tcJson.add("function", fnJson);
                        tcArray.add(tcJson);
                    }
                }
                if (!tcArray.isEmpty()) {
                    messageNode.add("tool_calls", tcArray);
                }
            }

            if (toolCalls.isEmpty() && content.isEmpty() && reasoning.isEmpty()) {
                throw new IllegalStateException("LLM returned an empty streaming response.");
            }
            return new LlmClient.LlmResponse(content, toolCalls, messageNode, reasoning);
        }
    }
}
