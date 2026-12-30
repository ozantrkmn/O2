package com.o2.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class WebUiClientTest {

    @Test
    void verifyBrowserCaptureDiscoversModelsCompletesChatAndPersistsSession() throws Exception {
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(false));
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();

            List<WebUiAuthClient.SavedCookie> capturedCookies = List.of(
                    new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true),
                    new WebUiAuthClient.SavedCookie("owui-session", "sess-abc", "127.0.0.1", "/", false, true),
                    new WebUiAuthClient.SavedCookie("blankDomain", "ignored2", "", "/", false, true),
                    new WebUiAuthClient.SavedCookie("other", "ignored", "other.example.com", "/", true, true)
            );

            WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(portalUrl, "", capturedCookies);
            assertEquals("Alice Smith", session.userName());
            assertEquals("alice@example.com", session.userEmail());
            assertEquals("Alice Smith (alice@example.com)", session.displayIdentity());
            assertEquals("browser-jwt-1", session.bearerToken());
            assertFalse(session.buildCookieHeader().contains("ignored"));
            assertFalse(session.buildCookieHeader().contains("ignored2"));

            // Round-trip via SavedSession JSON (as stored in PasswordSafe)
            WebUiAuthClient.SavedSession saved = WebUiAuthClient.SavedSession.fromJson(session.toSavedSession().toJson());
            assertNotNull(saved);
            WebUiAuthClient.AuthSession restored = WebUiAuthClient.restoreSession(saved);
            assertNotNull(restored);

            WebUiLlmClient client = new WebUiLlmClient(restored, "", 30);
            List<String> models = client.listAvailableModels();
            assertEquals(List.of("claude-sonnet", "qwen3-coder"), models);

            ContextManager cm = new ContextManager();
            LlmClient.LlmResponse resp = client.complete(
                    "qwen3-coder",
                    List.of(cm.createMessage("user", "Hello")),
                    null,
                    () -> false);
            assertEquals("Hello from Open WebUI!", resp.content());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void resolveLoginStartUrlDetectsSingleOidcProviderFromConfig() throws Exception {
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(false));
        server.start();
        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();

            assertEquals(portalUrl + "/oauth/oidc/login", authClient.resolveLoginStartUrl(portalUrl));
            String pastedIdpUrl = "https://sso.example.com/auth/realms/corp/protocol/openid-connect/auth"
                    + "?response_type=code&client_id=openwebui"
                    + "&redirect_uri=" + URLEncoder.encode(portalUrl + "/oauth/oidc/callback", StandardCharsets.UTF_8);
            assertEquals(portalUrl + "/oauth/oidc/login", authClient.resolveLoginStartUrl(pastedIdpUrl));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void expiredBrowserSessionThrowsAuthenticationExceptionOn401() throws Exception {
        HttpServer server = createMockPortalServer(new AtomicBoolean(true), new AtomicBoolean(false));
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();
            WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true)));

            WebUiLlmClient client = new WebUiLlmClient(session, "qwen3-coder", 30);
            ContextManager cm = new ContextManager();

            WebUiAuthClient.AuthenticationException ex = assertThrows(
                    WebUiAuthClient.AuthenticationException.class,
                    () -> client.complete("qwen3-coder", List.of(cm.createMessage("user", "Ping")), null, () -> false));
            assertTrue(ex.getMessage().contains("401"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void midOperation401SilentlyRefreshesViaSsoCookieWithoutInterruptingTurn() throws Exception {
        java.util.concurrent.atomic.AtomicInteger tokenGen = new java.util.concurrent.atomic.AtomicInteger(1);
        java.util.concurrent.atomic.AtomicBoolean firstChatExpired = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicReference<WebUiAuthClient.SavedSession> persisted = new java.util.concurrent.atomic.AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/config", ex -> sendJson(ex, 200,
                "{\"status\":true,\"oauth\":{\"providers\":{\"oidc\":\"SSO\"}},\"features\":{\"enable_login_form\":false}}"));
        server.createContext("/oauth/oidc/login", ex -> {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ex.getResponseHeaders().add("Set-Cookie", "owui-session=st-1; Path=/");
            ex.getResponseHeaders().add("Location", base + "/auth/realms/demo/protocol/openid-connect/auth?state=s1");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/auth/realms/demo/protocol/openid-connect/auth", ex -> {
            String cookie = String.join("; ", ex.getRequestHeaders().getOrDefault("Cookie", List.of()));
            assertTrue(cookie.contains("KEYCLOAK_IDENTITY=sso-valid"), "Expected /auth SSO cookie to be sent");
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ex.getResponseHeaders().add("Location", base + "/oauth/oidc/callback?state=s1&code=c1");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/oauth/oidc/callback", ex -> {
            int next = tokenGen.incrementAndGet();
            ex.getResponseHeaders().add("Set-Cookie", "token=browser-jwt-" + next + "; Path=/; HttpOnly");
            ex.getResponseHeaders().add("Location", "/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/", ex -> {
            byte[] b = "<html><body>OK</body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.createContext("/api/v1/auths/", ex -> {
            String expected = "browser-jwt-" + tokenGen.get();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + expected).equals(auth)) {
                sendJson(ex, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            sendJson(ex, 200, "{\"id\":\"u1\",\"name\":\"Alice\",\"email\":\"alice@example.com\",\"token\":\"" + expected + "\"}");
        });
        server.createContext("/api/chat/completions", ex -> {
            if (firstChatExpired.compareAndSet(true, false)) {
                sendJson(ex, 401, "{\"detail\":\"Session expired\"}");
                return;
            }
            String expected = "browser-jwt-" + tokenGen.get();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + expected).equals(auth)) {
                sendJson(ex, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            sendJson(ex, 200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Resumed seamlessly!\"}}]}");
        });
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient.AuthSession initial = new WebUiAuthClient.AuthSession(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(
                            new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true),
                            new WebUiAuthClient.SavedCookie("KEYCLOAK_IDENTITY", "sso-valid", "127.0.0.1", "/auth", false, true)
                    ),
                    "Alice", "alice@example.com", "user", System.currentTimeMillis());

            WebUiLlmClient client = new WebUiLlmClient(initial, "qwen3-coder", 30, persisted::set,
                    (url, cancelled) -> fail("Interactive prompt should not be needed when SSO cookie refreshes silently"));

            ContextManager cm = new ContextManager();
            LlmClient.LlmResponse resp = client.complete(
                    "qwen3-coder", List.of(cm.createMessage("user", "Continue")), null, () -> false);

            assertEquals("Resumed seamlessly!", resp.content());
            assertEquals("browser-jwt-2", client.getSession().bearerToken());
            assertNotNull(persisted.get());
            assertEquals("browser-jwt-2", persisted.get().bearerToken());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void midOperation401FallsBackToInteractiveHandlerAndResumesTurn() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean firstExpired = new java.util.concurrent.atomic.AtomicBoolean(true);
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(false));
        server.removeContext("/api/chat/completions");
        server.createContext("/api/chat/completions", exchange -> {
            if (firstExpired.compareAndSet(true, false)) {
                sendJson(exchange, 401, "{\"detail\":\"Expired\"}");
                return;
            }
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            sendJson(exchange, 200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Resumed after sign-in!\"}}]}");
        });
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient.AuthSession expired = new WebUiAuthClient.AuthSession(
                    portalUrl,
                    "old-jwt",
                    List.of(new WebUiAuthClient.SavedCookie("token", "old-jwt", "127.0.0.1", "/", false, true)),
                    "Alice", "alice@example.com", "user", System.currentTimeMillis());

            WebUiAuthClient.AuthSession fresh = new WebUiAuthClient.AuthSession(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true)),
                    "Alice", "alice@example.com", "user", System.currentTimeMillis());

            java.util.concurrent.atomic.AtomicInteger prompts = new java.util.concurrent.atomic.AtomicInteger();
            WebUiLlmClient client = new WebUiLlmClient(expired, "qwen3-coder", 30, null, (url, cancelled) -> {
                prompts.incrementAndGet();
                return fresh;
            });

            ContextManager cm = new ContextManager();
            LlmClient.LlmResponse resp = client.complete(
                    "qwen3-coder", List.of(cm.createMessage("user", "Keep going")), null, () -> false);

            assertEquals(1, prompts.get());
            assertEquals("Resumed after sign-in!", resp.content());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void webUiClientFlattensToolHistoryOn403WhileKeepingNativeTools() throws Exception {
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(true));
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();
            WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true)));
            WebUiLlmClient client = new WebUiLlmClient(session, "qwen3-coder", 30);

            JsonArray tools = new JsonArray();
            JsonObject tool = new JsonObject();
            tool.addProperty("type", "function");
            JsonObject fn = new JsonObject();
            fn.addProperty("name", "list_files");
            tool.add("function", fn);
            tools.add(tool);

            JsonObject assistant = new JsonObject();
            assistant.addProperty("role", "assistant");
            assistant.addProperty("content", "");
            JsonArray tcArr = new JsonArray();
            JsonObject tc = new JsonObject();
            tc.addProperty("id", "c1");
            tc.addProperty("type", "function");
            JsonObject tcFn = new JsonObject();
            tcFn.addProperty("name", "list_files");
            tcFn.addProperty("arguments", "{\"path\":\".\"}");
            tc.add("function", tcFn);
            tcArr.add(tc);
            assistant.add("tool_calls", tcArr);

            JsonObject toolResult = new JsonObject();
            toolResult.addProperty("role", "tool");
            toolResult.addProperty("tool_call_id", "c1");
            toolResult.addProperty("name", "list_files");
            toolResult.addProperty("content", "TOOL RESULT (list_files):\npom.xml");

            ContextManager cm = new ContextManager();
            LlmClient.LlmResponse resp = client.complete(
                    "qwen3-coder",
                    List.of(cm.createMessage("system", "sys"), cm.createMessage("user", "list"), assistant, toolResult),
                    tools,
                    () -> false);
            assertEquals("Hello from Open WebUI!", resp.content());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void extractsPortalOriginFromRootApiOidcAndCopiedIdpUrls() {
        assertEquals("https://ai.example.com",
                WebUiAuthClient.extractPortalUrl("https://ai.example.com/"));
        assertEquals("https://ai.example.com",
                WebUiAuthClient.extractPortalUrl("https://ai.example.com/api/v1"));
        assertEquals("https://ai.example.com",
                WebUiAuthClient.extractPortalUrl("https://ai.example.com/oauth/oidc/login"));
        assertEquals("https://ai.example.com",
                WebUiAuthClient.extractPortalUrl(
                        "https://sso.example.com/auth/realms/demo/protocol/openid-connect/auth?response_type=code"
                                + "&client_id=openwebui&redirect_uri=https%3A%2F%2Fai.example.com%2Foauth%2Foidc%2Fcallback"));
    }

    @Test
    void detectsAuthenticatedPortalUrlVsAuthAndOAuthRoutes() {
        String portal = "https://ai.example.com";
        assertFalse(WebUiAuthClient.isAuthenticatedPortalUrl(
                "https://ai.example.com/auth/realms/demo/protocol/openid-connect/auth?client_id=openwebui", portal));
        assertFalse(WebUiAuthClient.isAuthenticatedPortalUrl(
                "https://ai.example.com/oauth/oidc/login", portal));
        assertFalse(WebUiAuthClient.isAuthenticatedPortalUrl(
                "https://ai.example.com/oauth/oidc/callback?code=123", portal));
        assertFalse(WebUiAuthClient.isAuthenticatedPortalUrl(
                "https://ai.example.com/auth", portal));
        assertFalse(WebUiAuthClient.isAuthenticatedPortalUrl(
                "https://idp.external.example.com/oauth2/authorize", portal));

        assertTrue(WebUiAuthClient.isAuthenticatedPortalUrl("https://ai.example.com/", portal));
        assertTrue(WebUiAuthClient.isAuthenticatedPortalUrl("https://ai.example.com/c/abc123", portal));
    }

    @Test
    void parseSseResponseReassemblesContentAndToolCalls() {
        String sse = """
                data: {"choices":[{"delta":{"content":"Working "}}]}

                data: {"choices":[{"delta":{"content":"on it.","tool_calls":[{"index":0,"id":"call_1","function":{"name":"read_file","arguments":"{\\"path\\":"}}]}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"README.md\\"}"}}]}}]}

                data: [DONE]
                """;
        LlmClient.LlmResponse parsed = WebUiLlmClient.parseResponse(sse);
        assertEquals("Working on it.", parsed.content());
        assertEquals(1, parsed.toolCalls().size());
        assertEquals("read_file", parsed.toolCalls().get(0).name());
        assertEquals("{\"path\":\"README.md\"}", parsed.toolCalls().get(0).argumentsJson());
    }

    @Test
    void webUiClientSendsReasoningEffortAndFallsBackWhenRejected() throws Exception {
        List<JsonObject> received = new java.util.ArrayList<>();
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(false));
        server.removeContext("/api/chat/completions");
        server.createContext("/api/chat/completions", exchange -> {
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = JsonParser.parseString(reqBody).getAsJsonObject();
            received.add(req);
            String model = OpenAiClient.getString(req, "model");
            if ("no-reasoning".equals(model) && req.has("reasoning_effort")) {
                sendJson(exchange, 400, "{\"detail\":\"reasoning_effort is not supported\"}");
                return;
            }
            String effort = req.has("reasoning_effort") ? OpenAiClient.getString(req, "reasoning_effort") : "none";
            sendJson(exchange, 200,
                    "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"web-effort=" + effort + "\"}}]}");
        });
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();
            WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true)));
            WebUiLlmClient client = new WebUiLlmClient(session, "qwen3-coder", 30);

            ContextManager cm = new ContextManager();
            List<JsonObject> msgs = List.of(cm.createMessage("user", "Check"));

            LlmClient.LlmResponse rLow = client.complete("qwen3-coder", msgs, null, "low", () -> false);
            assertEquals("web-effort=low", rLow.content());
            assertEquals("low", OpenAiClient.getString(received.get(0), "reasoning_effort"));

            LlmClient.LlmResponse rFallback = client.complete("no-reasoning", msgs, null, "high", () -> false);
            assertEquals("web-effort=none", rFallback.content());
            assertEquals(3, received.size());
            assertTrue(received.get(1).has("reasoning_effort"));
            assertFalse(received.get(2).has("reasoning_effort"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void webUiClientStreamsSseReasoningAndContentDeltas() throws Exception {
        HttpServer server = createMockPortalServer(new AtomicBoolean(false), new AtomicBoolean(false));
        server.removeContext("/api/chat/completions");
        server.createContext("/api/chat/completions", exchange -> {
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            String sse = ""
                    + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Step 1: inspect.\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"Option A \"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"looks best.\"}}]}\n\n"
                    + "data: [DONE]\n\n";
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            String portalUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            WebUiAuthClient authClient = new WebUiAuthClient();
            WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(
                    portalUrl,
                    "browser-jwt-1",
                    List.of(new WebUiAuthClient.SavedCookie("token", "browser-jwt-1", "127.0.0.1", "/", false, true)));
            WebUiLlmClient client = new WebUiLlmClient(session, "muse-glimmer-1.5", 30);

            StringBuilder liveReasoning = new StringBuilder();
            StringBuilder liveContent = new StringBuilder();
            LlmClient.StreamListener listener = new LlmClient.StreamListener() {
                @Override public void onReasoningDelta(String delta) { liveReasoning.append(delta); }
                @Override public void onContentDelta(String delta) { liveContent.append(delta); }
            };

            ContextManager cm = new ContextManager();
            LlmClient.LlmResponse resp = client.complete(
                    "muse-glimmer-1.5",
                    List.of(cm.createMessage("user", "What are our options?")),
                    null, "", listener, () -> false);

            assertEquals("Step 1: inspect.", resp.reasoning());
            assertEquals("Option A looks best.", resp.content());
            assertEquals("Step 1: inspect.", liveReasoning.toString());
            assertEquals("Option A looks best.", liveContent.toString());
        } finally {
            server.stop(0);
        }
    }

    private HttpServer createMockPortalServer(
            AtomicBoolean expireChatCall,
            AtomicBoolean rejectToolRole) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/api/config", exchange -> sendJson(exchange, 200,
                "{\"status\":true,\"oauth\":{\"providers\":{\"oidc\":\"Corporate SSO\"}},\"features\":{\"enable_login_form\":false}}"));

        server.createContext("/api/v1/auths/", exchange -> {
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            sendJson(exchange, 200,
                    "{\"id\":\"u1\",\"name\":\"Alice Smith\",\"email\":\"alice@example.com\",\"role\":\"user\",\"token\":\"browser-jwt-1\"}");
        });

        server.createContext("/api/models", exchange -> {
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            sendJson(exchange, 200,
                    "{\"data\":[{\"id\":\"qwen3-coder\"},{\"id\":\"claude-sonnet\"}]}");
        });

        server.createContext("/api/chat/completions", exchange -> {
            if (expireChatCall.get()) {
                sendJson(exchange, 401, "{\"detail\":\"Session expired\"}");
                return;
            }
            if (!isAuthorized(exchange)) {
                sendJson(exchange, 401, "{\"detail\":\"Not authenticated\"}");
                return;
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = JsonParser.parseString(reqBody).getAsJsonObject();
            if (rejectToolRole.get()) {
                for (var el : req.getAsJsonArray("messages")) {
                    JsonObject m = el.getAsJsonObject();
                    if ("tool".equals(OpenAiClient.getString(m, "role")) || m.has("tool_calls")) {
                        sendJson(exchange, 403, "{\"detail\":\"Tool role rejected\"}");
                        return;
                    }
                }
            }
            sendJson(exchange, 200,
                    "{\"choices\":[{\"finish_reason\":\"stop\",\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Hello from Open WebUI!\"}}]}");
        });

        return server;
    }

    private static boolean isAuthorized(HttpExchange exchange) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String cookie = String.join("; ", exchange.getRequestHeaders().getOrDefault("Cookie", List.of()));
        return "Bearer browser-jwt-1".equals(auth) && cookie.contains("token=browser-jwt-1");
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
