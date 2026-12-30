package com.o2.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final Set<String> modelsWithoutReasoningEffort = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsWithoutStreaming = ConcurrentHashMap.newKeySet();

    private record HttpAttemptResult(int statusCode, String errorBody, LlmResponse parsedResponse) {
        boolean isSuccess() {
            return statusCode >= 200 && statusCode < 300 && parsedResponse != null;
        }
    }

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
        return complete(modelOverride, messageHistory, tools, "", StreamListener.NOOP, isCancelled);
    }

    @Override
    public LlmResponse complete(
            String modelOverride,
            List<JsonObject> messageHistory,
            JsonArray tools,
            String reasoningEffort,
            BooleanSupplier isCancelled) throws Exception {
        return complete(modelOverride, messageHistory, tools, reasoningEffort, StreamListener.NOOP, isCancelled);
    }

    @Override
    public LlmResponse complete(
            String modelOverride,
            List<JsonObject> messageHistory,
            JsonArray tools,
            String reasoningEffort,
            StreamListener streamListener,
            BooleanSupplier isCancelled) throws Exception {

        String effectiveModel = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : this.defaultModel;

        String normalizedEffort = ReasoningEffort.fromValue(reasoningEffort).apiValue();
        boolean sendReasoningEffort = !normalizedEffort.isEmpty()
                && !modelsWithoutReasoningEffort.contains(effectiveModel);
        boolean wantStream = streamListener != null
                && streamListener != StreamListener.NOOP
                && !modelsWithoutStreaming.contains(effectiveModel);

        boolean hasToolHistory = containsToolHistory(messageHistory);
        boolean useFlattenedHistory = modelsRequiringFlattenedToolHistory.contains(effectiveModel);
        boolean sendTools = !modelsWithoutNativeTools.contains(effectiveModel)
                && tools != null && !tools.isEmpty();

        List<JsonObject> outgoingMessages = useFlattenedHistory
                ? flattenToolHistory(messageHistory)
                : messageHistory;

        HttpAttemptResult response = sendWithRetries(
                effectiveModel, outgoingMessages, sendTools ? tools : null,
                sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);

        if (response.statusCode() == 403 && isRestrictedCloudViolation(response.errorBody())) {
            throw new IllegalStateException(
                    "Gateway sovereignty policy blocked model '" + effectiveModel
                            + "' for this prompt (content may contain emails, credentials, or restricted data). "
                            + "Switch to a local/on-premises model or remove sensitive values. "
                            + "Details: " + response.errorBody());
        }

        // Fallback for models/gateways that reject stream=true
        if (wantStream && LlmStreamSupport.isStreamRejection(response.statusCode(), response.errorBody())) {
            modelsWithoutStreaming.add(effectiveModel);
            wantStream = false;
            response = sendWithRetries(
                    effectiveModel, outgoingMessages, sendTools ? tools : null,
                    sendReasoningEffort ? normalizedEffort : null, false, streamListener, isCancelled);
        }

        // Stage 0 fallback: drop reasoning_effort if model/gateway explicitly rejects it
        if (sendReasoningEffort && isReasoningEffortRejection(response.statusCode(), response.errorBody())) {
            modelsWithoutReasoningEffort.add(effectiveModel);
            sendReasoningEffort = false;
            response = sendWithRetries(
                    effectiveModel, outgoingMessages, sendTools ? tools : null, null,
                    wantStream, streamListener, isCancelled);
        }

        // Stage 1 fallback: flatten tool_calls / role="tool" history while keeping native tools enabled
        if (!useFlattenedHistory && hasToolHistory && isToolRejectionStatus(response.statusCode())) {
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            useFlattenedHistory = true;
            outgoingMessages = flattenToolHistory(messageHistory);
            response = sendWithRetries(
                    effectiveModel, outgoingMessages, sendTools ? tools : null,
                    sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);
        }

        // Stage 2 fallback: drop native tools parameter and keep flattened history
        if (sendTools && isToolRejectionStatus(response.statusCode())
                && !(response.statusCode() == 403 && isRestrictedCloudViolation(response.errorBody()))) {
            modelsWithoutNativeTools.add(effectiveModel);
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            if (!useFlattenedHistory && hasToolHistory) {
                outgoingMessages = flattenToolHistory(messageHistory);
            }
            response = sendWithRetries(
                    effectiveModel, outgoingMessages, null,
                    sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);
        }

        // Stage 3 fallback: retry without reasoning_effort on generic 400/422 rejections
        if (sendReasoningEffort
                && (response.statusCode() == 400 || response.statusCode() == 422)
                && !isRestrictedCloudViolation(response.errorBody())) {
            HttpAttemptResult withoutEffort = sendWithRetries(
                    effectiveModel, outgoingMessages,
                    modelsWithoutNativeTools.contains(effectiveModel) ? null : (sendTools ? tools : null),
                    null, wantStream, streamListener, isCancelled);
            if (withoutEffort.isSuccess()) {
                modelsWithoutReasoningEffort.add(effectiveModel);
                response = withoutEffort;
            }
        }

        if (!response.isSuccess()) {
            throw new IllegalStateException(
                    "API request failed. HTTP " + response.statusCode() + ": " + response.errorBody());
        }

        return response.parsedResponse();
    }

    static boolean isReasoningEffortRejection(int status, String body) {
        if (status != 400 && status != 422) {
            return false;
        }
        if (body == null || body.isBlank()) {
            return false;
        }
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("reasoning_effort") || lower.contains("reasoning");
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

    private HttpAttemptResult sendWithRetries(
            String effectiveModel,
            List<JsonObject> messageHistory,
            JsonArray tools,
            String reasoningEffort,
            boolean stream,
            StreamListener streamListener,
            BooleanSupplier isCancelled) throws Exception {

        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", effectiveModel);
        requestBody.addProperty("temperature", 0.1);
        requestBody.addProperty("stream", stream);
        if (reasoningEffort != null && !reasoningEffort.isBlank()) {
            requestBody.addProperty("reasoning_effort", reasoningEffort);
        }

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
                .header("Accept", stream ? "text/event-stream, application/json" : "application/json")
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
                if (stream) {
                    HttpResponse<InputStream> response = sendCancellableStream(request, isCancelled);
                    int status = response.statusCode();
                    if (status < 200 || status >= 300) {
                        String errBody = readAndClose(response.body());
                        if (isRetryableStatus(status) && attempt < MAX_RETRIES) {
                            sleepCancellable(backoffMs, isCancelled);
                            backoffMs *= 2;
                            continue;
                        }
                        return new HttpAttemptResult(status, errBody, null);
                    }
                    String contentType = response.headers().firstValue("Content-Type").orElse("");
                    LlmResponse parsed = LlmStreamSupport.readStreamOrJson(
                            response.body(), contentType, streamListener, isCancelled);
                    return new HttpAttemptResult(status, "", parsed);
                }

                HttpResponse<String> response = sendCancellable(request, isCancelled);
                int status = response.statusCode();
                if (isRetryableStatus(status) && attempt < MAX_RETRIES) {
                    sleepCancellable(backoffMs, isCancelled);
                    backoffMs *= 2;
                    continue;
                }
                if (status < 200 || status >= 300) {
                    return new HttpAttemptResult(status, response.body(), null);
                }
                LlmResponse parsed = LlmStreamSupport.parseBufferedResponse(response.body());
                return new HttpAttemptResult(status, "", parsed);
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

    private HttpResponse<InputStream> sendCancellableStream(
            HttpRequest request,
            BooleanSupplier isCancelled) throws Exception {

        CompletableFuture<HttpResponse<InputStream>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());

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

    private static String readAndClose(InputStream in) {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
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

    static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return "";
        }
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : "";
    }
}
