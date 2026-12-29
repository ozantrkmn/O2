package com.o2.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * Open WebUI LLM client backed by a browser-authenticated {@link WebUiAuthClient.AuthSession}.
 * Calls {@code GET /api/models} and {@code POST /api/chat/completions} using the captured session cookies
 * and Bearer token, with cancellation, retries, tool-history flattening fallback, and SSE response support.
 */
public final class WebUiLlmClient implements LlmClient {

    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_BACKOFF_MS = 1000L;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final WebUiAuthClient.AuthSession session;
    private final String defaultModel;
    private final int timeoutSeconds;

    private final Set<String> modelsWithoutNativeTools = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsRequiringFlattenedToolHistory = ConcurrentHashMap.newKeySet();

    public WebUiLlmClient(
            WebUiAuthClient.AuthSession session,
            String defaultModel,
            int timeoutSeconds) {
        if (session == null) {
            throw new IllegalArgumentException("An authenticated browser session is required.");
        }
        this.session = session;
        this.defaultModel = defaultModel == null ? "" : defaultModel.trim();
        this.timeoutSeconds = Math.max(30, timeoutSeconds);
    }

    public WebUiAuthClient.AuthSession getSession() {
        return session;
    }

    public void signOut() {
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(session.portalUrl() + "/api/v1/auths/signout"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Origin", session.portalOrigin())
                    .header("Referer", session.portalUrl() + "/")
                    .header("User-Agent", WebUiAuthClient.USER_AGENT)
                    .GET();
            applyAuthHeaders(req);
            session.httpClient().send(req.build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    @Override
    public List<String> listAvailableModels() throws Exception {
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(session.portalUrl() + "/api/models"))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("Origin", session.portalOrigin())
                .header("Referer", session.portalUrl() + "/")
                .header("User-Agent", WebUiAuthClient.USER_AGENT)
                .GET();
        applyAuthHeaders(reqBuilder);

        HttpResponse<String> resp = session.httpClient().send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        session.applyResponseCookies(resp);

        if (resp.statusCode() == 401) {
            throw new WebUiAuthClient.AuthenticationException(
                    "Your browser session has expired (HTTP 401). Please sign in again.");
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + ": " + resp.body());
        }

        Set<String> models = new LinkedHashSet<>();
        JsonElement parsed = JsonParser.parseString(resp.body());
        JsonArray entries = null;
        if (parsed.isJsonObject() && parsed.getAsJsonObject().has("data")
                && parsed.getAsJsonObject().get("data").isJsonArray()) {
            entries = parsed.getAsJsonObject().getAsJsonArray("data");
        } else if (parsed.isJsonArray()) {
            entries = parsed.getAsJsonArray();
        }
        if (entries != null) {
            for (JsonElement entry : entries) {
                if (entry.isJsonObject() && entry.getAsJsonObject().has("id")) {
                    String id = OpenAiClient.getString(entry.getAsJsonObject(), "id").trim();
                    if (!id.isEmpty()) {
                        models.add(id);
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
        if (effectiveModel.isEmpty()) {
            throw new IllegalStateException("No model selected. Sign in via browser to load available models.");
        }

        boolean hasToolHistory = OpenAiClient.containsToolHistory(messageHistory);
        boolean useFlattenedHistory = modelsRequiringFlattenedToolHistory.contains(effectiveModel);
        boolean sendTools = !modelsWithoutNativeTools.contains(effectiveModel)
                && tools != null && !tools.isEmpty();

        List<JsonObject> outgoingMessages = useFlattenedHistory
                ? OpenAiClient.flattenToolHistory(messageHistory)
                : messageHistory;

        HttpResponse<String> response = sendWithRetries(
                effectiveModel, outgoingMessages, sendTools ? tools : null, isCancelled);

        if (response.statusCode() == 403 && isRestrictedCloudViolation(response.body())) {
            throw new IllegalStateException(
                    "Gateway policy blocked model '" + effectiveModel
                            + "' for this prompt (content may contain emails, credentials, or restricted data). "
                            + "Switch to a local/on-premises model or remove sensitive values. "
                            + "Details: " + response.body());
        }

        // Stage 1 fallback: flatten tool_calls / role="tool" history while keeping native tools enabled
        if (!useFlattenedHistory && hasToolHistory && isToolRejectionStatus(response.statusCode())) {
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            useFlattenedHistory = true;
            outgoingMessages = OpenAiClient.flattenToolHistory(messageHistory);
            response = sendWithRetries(effectiveModel, outgoingMessages, sendTools ? tools : null, isCancelled);
        }

        // Stage 2 fallback: drop native tools parameter and keep flattened history
        if (sendTools && isToolRejectionStatus(response.statusCode())
                && !(response.statusCode() == 403 && isRestrictedCloudViolation(response.body()))) {
            modelsWithoutNativeTools.add(effectiveModel);
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            if (!useFlattenedHistory && hasToolHistory) {
                outgoingMessages = OpenAiClient.flattenToolHistory(messageHistory);
            }
            response = sendWithRetries(effectiveModel, outgoingMessages, null, isCancelled);
        }

        int statusCode = response.statusCode();
        if (statusCode == 401) {
            throw new WebUiAuthClient.AuthenticationException(
                    "Your browser session has expired (HTTP 401). Please sign in again.");
        }
        if (statusCode < 200 || statusCode >= 300) {
            throw new IllegalStateException(
                    "Request failed. HTTP " + statusCode + ": " + response.body());
        }

        return parseResponse(response.body());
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
        long backoffMs = INITIAL_BACKOFF_MS;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(session.portalUrl() + "/api/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Origin", session.portalOrigin())
                    .header("Referer", session.portalUrl() + "/")
                    .header("User-Agent", WebUiAuthClient.USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson));
            applyAuthHeaders(reqBuilder);

            try {
                HttpResponse<String> response = sendCancellable(reqBuilder.build(), isCancelled);
                session.applyResponseCookies(response);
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

    private void applyAuthHeaders(HttpRequest.Builder reqBuilder) {
        String cookieHeader = session.buildCookieHeader();
        if (!cookieHeader.isEmpty()) {
            reqBuilder.header("Cookie", cookieHeader);
        }
        String token = session.bearerToken();
        if (token != null && !token.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + token);
        }
    }

    private HttpResponse<String> sendCancellable(
            HttpRequest request,
            BooleanSupplier isCancelled) throws Exception {

        CompletableFuture<HttpResponse<String>> future =
                session.httpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString());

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

    private boolean isToolRejectionStatus(int status) {
        return status == 400 || status == 403 || status == 422;
    }

    private boolean isRestrictedCloudViolation(String body) {
        return body != null && body.contains("SOVEREIGNTY_VIOLATION_RESTRICTED_CLOUD_FORBIDDEN");
    }

    private boolean isRetryableStatus(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    static LlmResponse parseResponse(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.startsWith("data:")) {
            return parseSseResponse(trimmed);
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
        String content = OpenAiClient.getString(messageNode, "content").trim();

        List<ToolCallRequest> toolCalls = new ArrayList<>();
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
                    toolCalls.add(new ToolCallRequest(id, name, argsJson));
                }
            }
        }

        if (toolCalls.isEmpty() && content.isEmpty()) {
            throw new IllegalStateException("LLM returned an empty response with no tool calls.");
        }

        return new LlmResponse(content, toolCalls, messageNode);
    }

    private static LlmResponse parseSseResponse(String body) {
        StringBuilder contentBuilder = new StringBuilder();
        Map<Integer, StringBuilder> tcArgs = new LinkedHashMap<>();
        Map<Integer, String> tcIds = new LinkedHashMap<>();
        Map<Integer, String> tcNames = new LinkedHashMap<>();

        for (String line : body.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("data:")) {
                continue;
            }
            String payload = trimmed.substring("data:".length()).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) {
                continue;
            }
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(payload);
            } catch (Exception ignored) {
                continue;
            }
            if (!parsed.isJsonObject()) {
                continue;
            }
            JsonObject obj = parsed.getAsJsonObject();
            if (!obj.has("choices") || !obj.get("choices").isJsonArray() || obj.getAsJsonArray("choices").isEmpty()) {
                continue;
            }
            JsonObject choice = obj.getAsJsonArray("choices").get(0).getAsJsonObject();
            JsonObject delta = choice.has("delta") && choice.get("delta").isJsonObject()
                    ? choice.getAsJsonObject("delta")
                    : (choice.has("message") && choice.get("message").isJsonObject()
                    ? choice.getAsJsonObject("message")
                    : null);
            if (delta == null) {
                continue;
            }
            String chunk = OpenAiClient.getString(delta, "content");
            if (!chunk.isEmpty()) {
                contentBuilder.append(chunk);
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
        }

        String content = contentBuilder.toString().trim();
        JsonObject messageNode = new JsonObject();
        messageNode.addProperty("role", "assistant");
        messageNode.addProperty("content", content);

        List<ToolCallRequest> toolCalls = new ArrayList<>();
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
                    toolCalls.add(new ToolCallRequest(id, name, args));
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

        if (toolCalls.isEmpty() && content.isEmpty()) {
            throw new IllegalStateException("LLM returned an empty streaming response.");
        }
        return new LlmResponse(content, toolCalls, messageNode);
    }
}
