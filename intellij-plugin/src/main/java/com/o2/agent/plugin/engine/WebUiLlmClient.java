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
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import java.util.function.Consumer;

/**
 * Open WebUI LLM client backed by a browser-authenticated {@link WebUiAuthClient.AuthSession}.
 * Calls {@code GET /api/models} and {@code POST /api/chat/completions} using the captured session cookies
 * and Bearer token, with silent OIDC refresh and interactive pause-and-resume recovery on HTTP 401.
 */
public final class WebUiLlmClient implements LlmClient {

    @FunctionalInterface
    public interface SessionRefreshHandler {
        WebUiAuthClient.AuthSession requestInteractiveReLogin(String portalUrl, BooleanSupplier isCancelled);
    }

    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_BACKOFF_MS = 1000L;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Object refreshLock = new Object();
    private volatile WebUiAuthClient.AuthSession session;
    private final String defaultModel;
    private final int timeoutSeconds;
    private final WebUiAuthClient authClient;
    private final Consumer<WebUiAuthClient.SavedSession> onSessionUpdated;
    private final SessionRefreshHandler interactiveRefreshHandler;

    private final Set<String> modelsWithoutNativeTools = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsRequiringFlattenedToolHistory = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsWithoutReasoningEffort = ConcurrentHashMap.newKeySet();
    private final Set<String> modelsWithoutStreaming = ConcurrentHashMap.newKeySet();

    private record HttpAttemptResult(int statusCode, String errorBody, LlmResponse parsedResponse) {
        boolean isSuccess() {
            return statusCode >= 200 && statusCode < 300 && parsedResponse != null;
        }
    }

    public WebUiLlmClient(
            WebUiAuthClient.AuthSession session,
            String defaultModel,
            int timeoutSeconds) {
        this(session, defaultModel, timeoutSeconds, null, null);
    }

    public WebUiLlmClient(
            WebUiAuthClient.AuthSession session,
            String defaultModel,
            int timeoutSeconds,
            Consumer<WebUiAuthClient.SavedSession> onSessionUpdated,
            SessionRefreshHandler interactiveRefreshHandler) {
        if (session == null) {
            throw new IllegalArgumentException("An authenticated browser session is required.");
        }
        this.session = session;
        this.defaultModel = defaultModel == null ? "" : defaultModel.trim();
        this.timeoutSeconds = Math.max(30, timeoutSeconds);
        this.authClient = new WebUiAuthClient();
        this.onSessionUpdated = onSessionUpdated;
        this.interactiveRefreshHandler = interactiveRefreshHandler;
        if (onSessionUpdated != null) {
            this.session.setOnSessionUpdated(onSessionUpdated);
        }
    }

    public WebUiAuthClient.AuthSession getSession() {
        return session;
    }

    public boolean keepAliveAndSilentRefresh() {
        WebUiAuthClient.AuthSession cur = this.session;
        try {
            if (authClient.keepAlive(cur)) {
                return true;
            }
        } catch (Exception ignored) {
            return true; // Transient network hiccup: don't prematurely mark session expired
        }
        WebUiAuthClient.AuthSession refreshed = tryRefreshSession(cur, false, () -> false);
        return refreshed != null;
    }

    public void signOut() {
        WebUiAuthClient.AuthSession cur = this.session;
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(cur.portalUrl() + "/api/v1/auths/signout"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Origin", cur.portalOrigin())
                    .header("Referer", cur.portalUrl() + "/")
                    .header("User-Agent", WebUiAuthClient.USER_AGENT)
                    .GET();
            applyAuthHeaders(cur, req, "/api/v1/auths/signout");
            cur.httpClient().send(req.build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    @Override
    public List<String> listAvailableModels() throws Exception {
        WebUiAuthClient.AuthSession cur = this.session;
        HttpResponse<String> resp = sendListModels(cur);
        if (resp.statusCode() == 401) {
            WebUiAuthClient.AuthSession refreshed = tryRefreshSession(cur, false, () -> false);
            if (refreshed != null) {
                resp = sendListModels(refreshed);
            }
        }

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

    private HttpResponse<String> sendListModels(WebUiAuthClient.AuthSession cur)
            throws IOException, InterruptedException {
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(cur.portalUrl() + "/api/models"))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("Origin", cur.portalOrigin())
                .header("Referer", cur.portalUrl() + "/")
                .header("User-Agent", WebUiAuthClient.USER_AGENT)
                .GET();
        applyAuthHeaders(cur, reqBuilder, "/api/models");
        HttpResponse<String> resp = cur.httpClient().send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        cur.applyResponseCookies(resp);
        return resp;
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
        if (effectiveModel.isEmpty()) {
            throw new IllegalStateException("No model selected. Sign in via browser to load available models.");
        }

        String normalizedEffort = ReasoningEffort.fromValue(reasoningEffort).apiValue();
        boolean sendReasoningEffort = !normalizedEffort.isEmpty()
                && !modelsWithoutReasoningEffort.contains(effectiveModel);
        boolean wantStream = streamListener != null
                && streamListener != StreamListener.NOOP
                && !modelsWithoutStreaming.contains(effectiveModel);

        boolean hasToolHistory = OpenAiClient.containsToolHistory(messageHistory);
        boolean useFlattenedHistory = modelsRequiringFlattenedToolHistory.contains(effectiveModel);
        boolean sendTools = !modelsWithoutNativeTools.contains(effectiveModel)
                && tools != null && !tools.isEmpty();

        List<JsonObject> outgoingMessages = useFlattenedHistory
                ? OpenAiClient.flattenToolHistory(messageHistory)
                : messageHistory;

        HttpAttemptResult response = sendWithRetriesAndAuthRecovery(
                effectiveModel, outgoingMessages, sendTools ? tools : null,
                sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);

        if (response.statusCode() == 403 && isRestrictedCloudViolation(response.errorBody())) {
            throw new IllegalStateException(
                    "Gateway policy blocked model '" + effectiveModel
                            + "' for this prompt (content may contain emails, credentials, or restricted data). "
                            + "Switch to a local/on-premises model or remove sensitive values. "
                            + "Details: " + response.errorBody());
        }

        // Fallback for gateways/models that reject stream=true
        if (wantStream && LlmStreamSupport.isStreamRejection(response.statusCode(), response.errorBody())) {
            modelsWithoutStreaming.add(effectiveModel);
            wantStream = false;
            response = sendWithRetriesAndAuthRecovery(
                    effectiveModel, outgoingMessages, sendTools ? tools : null,
                    sendReasoningEffort ? normalizedEffort : null, false, streamListener, isCancelled);
        }

        // Stage 0 fallback: drop reasoning_effort if model/gateway explicitly rejects it
        if (sendReasoningEffort && OpenAiClient.isReasoningEffortRejection(response.statusCode(), response.errorBody())) {
            modelsWithoutReasoningEffort.add(effectiveModel);
            sendReasoningEffort = false;
            response = sendWithRetriesAndAuthRecovery(
                    effectiveModel, outgoingMessages, sendTools ? tools : null, null,
                    wantStream, streamListener, isCancelled);
        }

        // Stage 1 fallback: flatten tool_calls / role="tool" history while keeping native tools enabled
        if (!useFlattenedHistory && hasToolHistory && isToolRejectionStatus(response.statusCode())) {
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            useFlattenedHistory = true;
            outgoingMessages = OpenAiClient.flattenToolHistory(messageHistory);
            response = sendWithRetriesAndAuthRecovery(
                    effectiveModel, outgoingMessages, sendTools ? tools : null,
                    sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);
        }

        // Stage 2 fallback: drop native tools parameter and keep flattened history
        if (sendTools && isToolRejectionStatus(response.statusCode())
                && !(response.statusCode() == 403 && isRestrictedCloudViolation(response.errorBody()))) {
            modelsWithoutNativeTools.add(effectiveModel);
            modelsRequiringFlattenedToolHistory.add(effectiveModel);
            if (!useFlattenedHistory && hasToolHistory) {
                outgoingMessages = OpenAiClient.flattenToolHistory(messageHistory);
            }
            response = sendWithRetriesAndAuthRecovery(
                    effectiveModel, outgoingMessages, null,
                    sendReasoningEffort ? normalizedEffort : null, wantStream, streamListener, isCancelled);
        }

        // Stage 3 fallback: retry without reasoning_effort on generic 400/422 rejections
        if (sendReasoningEffort
                && (response.statusCode() == 400 || response.statusCode() == 422)
                && !isRestrictedCloudViolation(response.errorBody())) {
            HttpAttemptResult withoutEffort = sendWithRetriesAndAuthRecovery(
                    effectiveModel, outgoingMessages,
                    modelsWithoutNativeTools.contains(effectiveModel) ? null : (sendTools ? tools : null),
                    null, wantStream, streamListener, isCancelled);
            if (withoutEffort.isSuccess()) {
                modelsWithoutReasoningEffort.add(effectiveModel);
                response = withoutEffort;
            }
        }

        int statusCode = response.statusCode();
        if (statusCode == 401) {
            throw new WebUiAuthClient.AuthenticationException(
                    "Your browser session has expired (HTTP 401). Please sign in again.");
        }
        if (!response.isSuccess()) {
            throw new IllegalStateException(
                    "Request failed. HTTP " + statusCode + ": " + response.errorBody());
        }

        return response.parsedResponse();
    }

    private HttpAttemptResult sendWithRetriesAndAuthRecovery(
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
        long backoffMs = INITIAL_BACKOFF_MS;
        boolean attemptedAuthRecovery = false;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                throw new CancellationException("Cancelled by user.");
            }
            WebUiAuthClient.AuthSession cur = this.session;
            HttpRequest request = buildChatRequest(cur, requestJson, stream);

            try {
                if (stream) {
                    HttpResponse<InputStream> response = sendCancellableStream(cur, request, isCancelled);
                    cur.applyResponseCookies(response);
                    int status = response.statusCode();

                    if (status == 401 && !attemptedAuthRecovery) {
                        readAndClose(response.body());
                        attemptedAuthRecovery = true;
                        WebUiAuthClient.AuthSession refreshed = tryRefreshSession(cur, true, isCancelled);
                        if (isCancelled != null && isCancelled.getAsBoolean()) {
                            throw new CancellationException("Cancelled by user.");
                        }
                        if (refreshed != null) {
                            HttpRequest retriedRequest = buildChatRequest(refreshed, requestJson, true);
                            response = sendCancellableStream(refreshed, retriedRequest, isCancelled);
                            refreshed.applyResponseCookies(response);
                            status = response.statusCode();
                        } else {
                            return new HttpAttemptResult(401, "", null);
                        }
                    }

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

                HttpResponse<String> response = sendCancellable(cur, request, isCancelled);
                cur.applyResponseCookies(response);
                int status = response.statusCode();

                if (status == 401 && !attemptedAuthRecovery) {
                    attemptedAuthRecovery = true;
                    WebUiAuthClient.AuthSession refreshed = tryRefreshSession(cur, true, isCancelled);
                    if (isCancelled != null && isCancelled.getAsBoolean()) {
                        throw new CancellationException("Cancelled by user.");
                    }
                    if (refreshed != null) {
                        HttpRequest retriedRequest = buildChatRequest(refreshed, requestJson, false);
                        response = sendCancellable(refreshed, retriedRequest, isCancelled);
                        refreshed.applyResponseCookies(response);
                        status = response.statusCode();
                    }
                }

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

    private WebUiAuthClient.AuthSession tryRefreshSession(
            WebUiAuthClient.AuthSession expired,
            boolean allowInteractive,
            BooleanSupplier isCancelled) {
        synchronized (refreshLock) {
            // If another thread already refreshed the session, reuse it
            if (this.session != expired) {
                return this.session;
            }
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                return null;
            }

            // 1. Try silent OIDC refresh using existing SSO cookies (no UI popup)
            WebUiAuthClient.AuthSession refreshed = authClient.trySilentOidcRefresh(expired);

            // 2. If SSO session itself expired and we're in an active operation, pause and ask user to re-login
            if (refreshed == null && allowInteractive && interactiveRefreshHandler != null) {
                if (isCancelled != null && isCancelled.getAsBoolean()) {
                    return null;
                }
                refreshed = interactiveRefreshHandler.requestInteractiveReLogin(expired.portalUrl(), isCancelled);
            }

            if (refreshed != null) {
                if (onSessionUpdated != null) {
                    refreshed.setOnSessionUpdated(onSessionUpdated);
                    try {
                        onSessionUpdated.accept(refreshed.toSavedSession());
                    } catch (Exception ignored) {
                    }
                }
                this.session = refreshed;
            }
            return refreshed;
        }
    }

    private HttpRequest buildChatRequest(WebUiAuthClient.AuthSession cur, String requestJson, boolean stream) {
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(cur.portalUrl() + "/api/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Accept", stream ? "text/event-stream, application/json" : "application/json")
                .header("Origin", cur.portalOrigin())
                .header("Referer", cur.portalUrl() + "/")
                .header("User-Agent", WebUiAuthClient.USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(requestJson));
        applyAuthHeaders(cur, reqBuilder, "/api/chat/completions");
        return reqBuilder.build();
    }

    private void applyAuthHeaders(WebUiAuthClient.AuthSession cur, HttpRequest.Builder reqBuilder, String path) {
        String cookieHeader = cur.buildCookieHeaderForPath(path);
        if (!cookieHeader.isEmpty()) {
            reqBuilder.header("Cookie", cookieHeader);
        }
        String token = cur.bearerToken();
        if (token != null && !token.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + token);
        }
    }

    private HttpResponse<String> sendCancellable(
            WebUiAuthClient.AuthSession cur,
            HttpRequest request,
            BooleanSupplier isCancelled) throws Exception {

        CompletableFuture<HttpResponse<String>> future =
                cur.httpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString());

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

    private HttpResponse<InputStream> sendCancellableStream(
            WebUiAuthClient.AuthSession cur,
            HttpRequest request,
            BooleanSupplier isCancelled) throws Exception {

        CompletableFuture<HttpResponse<InputStream>> future =
                cur.httpClient().sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());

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
        return LlmStreamSupport.parseBufferedResponse(body);
    }
}
