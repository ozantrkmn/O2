package com.example.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * OpenAI-compatible HTTP client with cancellation, retries, /models discovery,
 * and automatic flattened tool-history fallback for gateways/models with strict tool-message schemas.
 */
public final class OpenAiClient implements LlmClient {

    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_BACKOFF_MS = 1000L;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final HttpClient httpClient;
    private final String baseUrl;
    private final String defaultModel;
    private final String apiKey;
    private final int timeoutSeconds;

    private final Set<String> modelsWithoutNativeTools = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsRequiringFlattenedToolHistory = ConcurrentHashMap.newKeySet();

    public OpenAiClient(String baseUrl, String defaultModel, String apiKey, int timeoutSeconds) {
        this.baseUrl = (baseUrl == null ? "" : baseUrl.trim()).replaceAll("/+$", "");
        this.defaultModel = defaultModel == null ? "" : defaultModel.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.timeoutSeconds = Math.max(30, timeoutSeconds);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .build();
    }

    @Override
    public List<String> listAvailableModels() throws Exception {
        if (baseUrl.isEmpty()) {
            throw new IllegalArgumentException("API Base URL is not configured.");
        }
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/models"))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET();
        if (!apiKey.isEmpty()) {
            reqBuilder.header("Authorization", "Bearer " + apiKey);
        }
        HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + ": " + resp.body());
        }

        Set<String> models = new LinkedHashSet<>();
        JsonElement parsed = JsonParser.parseString(resp.body());
        if (parsed.isJsonObject() && parsed.getAsJsonObject().has("data")) {
            JsonElement data = parsed.getAsJsonObject().get("data");
            if (data.isJsonArray()) {
                for (JsonElement entry : data.getAsJsonArray()) {
                    if (entry.isJsonObject() && entry.getAsJsonObject().has("id")) {
                        String id = entry.getAsJsonObject().get("id").getAsString().trim();
                        if (!id.isEmpty()) {
                            models.add(id);
                        }
                    }
                }
            }
        }
        List<String> sorted = new ArrayList<>(models);
        sorted.sort(String::compareToIgnoreCase);
        return sorted;
    }

    @Override
    public LlmResponse complete(
            String modelOverride,
            List<JsonObject> messageHistory,
            JsonArray tools,
            BooleanSupplier isCancelled) throws Exception {

        String effectiveModel = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : this.defaultModel;

        boolean hasToolHistory = containsToolHistory(messageHistory);
        boolean useFlattenedHistory = modelsRequiringFlattenedToolHistory.contains(effectiveModel);
        boolean sendTools = !modelsWithoutNativeTools.contains(effectiveModel)
                && tools != null && !tools.isEmpty();

        List<JsonObject> outgoingMessages = useFlattenedHistory
                ? flattenToolHistory(messageHistory)
                : messageHistory;

        HttpResponse<String> response = sendWithRetries(
                effectiveModel, outgoingMessages, sendTools ? tools : null, isCancelled);

        if (response.statusCode() == 403 && isRestrictedCloudViolation(response.body())) {
            throw new IllegalStateException(
                    "Gateway sovereignty policy blocked model '" + effectiveModel
                            + "' for this prompt (content may contain emails, credentials, or restricted data). "
                            + "Switch to a local/on-premises model or remove sensitive values. "
                            + "Details: " + response.body());
        }

        // Stage 1 fallback: flatten tool_calls / role="tool" history while keeping native tools enabled
        if (!useFlattenedHistory && hasToolHistory && isToolRejectionStatus(response.statusCode())) {
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            useFlattenedHistory = true;
            outgoingMessages = flattenToolHistory(messageHistory);
            response = sendWithRetries(effectiveModel, outgoingMessages, sendTools ? tools : null, isCancelled);
        }

        // Stage 2 fallback: drop native tools parameter and keep flattened history
        if (sendTools && isToolRejectionStatus(response.statusCode())
                && !(response.statusCode() == 403 && isRestrictedCloudViolation(response.body()))) {
            modelsWithoutNativeTools.add(effectiveModel);
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            if (!useFlattenedHistory && hasToolHistory) {
                outgoingMessages = flattenToolHistory(messageHistory);
            }
            response = sendWithRetries(effectiveModel, outgoingMessages, null, isCancelled);
        }

        int statusCode = response.statusCode();
        if (statusCode < 200 || statusCode >= 300) {
            throw new IllegalStateException(
                    "API request failed. HTTP " + statusCode + ": " + response.body());
        }

        return parseResponse(response.body());
    }

    private boolean isToolRejectionStatus(int status) {
        return status == 400 || status == 403 || status == 422;
    }

    private boolean isRestrictedCloudViolation(String body) {
        return body != null && body.contains("SOVEREIGNTY_VIOLATION_RESTRICTED_CLOUD_FORBIDDEN");
    }

    static boolean containsToolHistory(List<JsonObject> messageHistory) {
        if (messageHistory == null) {
            return false;
        }
        for (JsonObject msg : messageHistory) {
            if ("tool".equals(getString(msg, "role"))) {
                return true;
            }
            JsonElement tc = msg.get("tool_calls");
            if (tc != null && tc.isJsonArray() && !tc.getAsJsonArray().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    static List<JsonObject> flattenToolHistory(List<JsonObject> messageHistory) {
        List<JsonObject> flattened = new ArrayList<>(messageHistory.size());
        for (JsonObject msg : messageHistory) {
            String role = getString(msg, "role");
            if ("assistant".equals(role)) {
                StringBuilder text = new StringBuilder();
                String existing = getString(msg, "content").trim();
                if (!existing.isEmpty()) {
                    text.append(existing);
                }
                JsonElement tcElem = msg.get("tool_calls");
                if (tcElem != null && tcElem.isJsonArray()) {
                    for (JsonElement item : tcElem.getAsJsonArray()) {
                        if (!item.isJsonObject()) {
                            continue;
                        }
                        JsonObject fn = item.getAsJsonObject().has("function")
                                && item.getAsJsonObject().get("function").isJsonObject()
                                ? item.getAsJsonObject().getAsJsonObject("function")
                                : new JsonObject();
                        String name = getString(fn, "name");
                        if (name.isEmpty()) {
                            name = "tool";
                        }
                        JsonElement argsElem = fn.get("arguments");
                        String argsStr = (argsElem != null && argsElem.isJsonPrimitive())
                                ? argsElem.getAsString()
                                : (argsElem == null || argsElem.isJsonNull() ? "{}" : GSON.toJson(argsElem));
                        if (text.length() > 0) {
                            text.append("\n");
                        }
                        text.append("[Tool Call: ").append(name).append("(").append(argsStr).append(")]");
                    }
                }
                JsonObject plain = new JsonObject();
                plain.addProperty("role", "assistant");
                plain.addProperty("content", text.toString());
                flattened.add(plain);
            } else if ("tool".equals(role)) {
                String toolName = getString(msg, "name");
                if (toolName.isEmpty()) {
                    toolName = "tool";
                }
                String content = getString(msg, "content");
                String entry = (content.startsWith("TOOL RESULT") || content.startsWith("TOOL ERROR"))
                        ? content
                        : "TOOL RESULT (" + toolName + "):\n" + content;
                appendOrMergeUserMessage(flattened, entry);
            } else if ("user".equals(role)) {
                appendOrMergeUserMessage(flattened, getString(msg, "content"));
            } else {
                JsonObject copy = new JsonObject();
                copy.addProperty("role", role);
                copy.addProperty("content", getString(msg, "content"));
                flattened.add(copy);
            }
        }
        return flattened;
    }

    private static void appendOrMergeUserMessage(List<JsonObject> flattened, String content) {
        if (!flattened.isEmpty()) {
            JsonObject last = flattened.get(flattened.size() - 1);
            if ("user".equals(getString(last, "role"))) {
                String prev = getString(last, "content");
                last.addProperty("content", prev.isEmpty() ? content : prev + "\n\n" + content);
                return;
            }
        }
        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", content);
        flattened.add(userMsg);
    }

    private HttpResponse<String> sendWithRetries(
            String effectiveModel,
            List<JsonObject> messageHistory,
            JsonArray tools,
            BooleanSupplier isCancelled) throws Exception {

        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", effectiveModel);
        requestBody.addProperty("temperature", 0.1);
        requestBody.addProperty("stream", false);

        JsonArray messages = new JsonArray();
        for (JsonObject msg : messageHistory) {
            messages.add(msg);
        }
        requestBody.add("messages", messages);
        if (tools != null && !tools.isEmpty()) {
            requestBody.add("tools", tools);
            requestBody.addProperty("tool_choice", "auto");
        }

        String requestJson = GSON.toJson(requestBody);

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson));

        if (!apiKey.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + apiKey);
        }

        HttpRequest request = requestBuilder.build();
        long backoffMs = INITIAL_BACKOFF_MS;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }
            try {
                HttpResponse<String> response = sendCancellable(request, isCancelled);
                int status = response.statusCode();
                if (isRetryableStatus(status) && attempt < MAX_RETRIES) {
                    sleepCancellable(backoffMs, isCancelled);
                    backoffMs *= 2;
                    continue;
                }
                return response;
            } catch (IOException ex) {
                if (attempt >= MAX_RETRIES) {
                    throw ex;
                }
                sleepCancellable(backoffMs, isCancelled);
                backoffMs *= 2;
            }
        }
        throw new IllegalStateException("Exhausted LLM retries.");
    }

    private HttpResponse<String> sendCancellable(
            HttpRequest request,
            BooleanSupplier isCancelled) throws Exception {

        CompletableFuture<HttpResponse<String>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());

        while (true) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                future.cancel(true);
                throw new CancellationException("Cancelled by user.");
            }
            try {
                return future.get(150, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // Keep polling cancellation
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) {
                    throw ex;
                }
                throw new RuntimeException(cause);
            }
        }
    }

    private void sleepCancellable(long millis, BooleanSupplier isCancelled) throws InterruptedException {
        long remaining = millis;
        while (remaining > 0) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }
            long step = Math.min(100, remaining);
            Thread.sleep(step);
            remaining -= step;
        }
    }

    private boolean isRetryableStatus(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private LlmResponse parseResponse(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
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
        String content = getString(messageNode, "content").trim();

        List<ToolCallRequest> toolCalls = new ArrayList<>();
        JsonElement tcElem = messageNode.get("tool_calls");
        if (tcElem != null && tcElem.isJsonArray()) {
            for (JsonElement item : tcElem.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject tc = item.getAsJsonObject();
                String id = getString(tc, "id");
                if (id.isBlank()) {
                    id = "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                }
                JsonObject fn = tc.has("function") && tc.get("function").isJsonObject()
                        ? tc.getAsJsonObject("function")
                        : new JsonObject();
                String name = getString(fn, "name");
                JsonElement argsElem = fn.get("arguments");
                String argsJson = (argsElem != null && argsElem.isJsonPrimitive())
                        ? argsElem.getAsString()
                        : (argsElem != null && argsElem.isJsonObject() ? GSON.toJson(argsElem) : "{}");
                if (!name.isBlank()) {
                    toolCalls.add(new ToolCallRequest(id, name, argsJson));
                }
            }
        }

        if (toolCalls.isEmpty() && content.isEmpty()) {
            throw new IllegalStateException("LLM returned an empty response with no tool calls.");
        }

        return new LlmResponse(content, toolCalls, messageNode);
    }

    static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return "";
        }
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : "";
    }
}
