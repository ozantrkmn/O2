package com.example.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StandaloneEngineTest {

    @Test
    void openAiClientFlattensToolHistoryOn403WhileKeepingNativeTools() throws Exception {
        List<JsonObject> received = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonObject req = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            received.add(req);
            int n = calls.incrementAndGet();

            boolean hasToolMsg = false;
            for (var el : req.getAsJsonArray("messages")) {
                JsonObject m = el.getAsJsonObject();
                if ("tool".equals(OpenAiClient.getString(m, "role")) || m.has("tool_calls")) {
                    hasToolMsg = true;
                    break;
                }
            }

            int status = hasToolMsg ? 403 : 200;
            String body = hasToolMsg
                    ? "{\"code\":\"SOVEREIGNTY_POLICY_DENIED\",\"message\":\"Explicit data classification is required for cloud routing\"}"
                    : "{\"choices\":[{\"finish_reason\":\"stop\",\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"ok-" + n + "\"}}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            OpenAiClient client = new OpenAiClient(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "gpt-4o", "sk-test", 10);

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
            toolResult.addProperty("content", "TOOL RESULT (list_files in '.'):\npom.xml");

            ContextManager cm = new ContextManager();
            List<JsonObject> msgs = List.of(
                    cm.createMessage("system", "sys"),
                    cm.createMessage("user", "list"),
                    assistant,
                    toolResult
            );

            LlmClient.LlmResponse r = client.complete("gpt-4o", msgs, tools, () -> false);
            assertEquals("ok-2", r.content());
            assertEquals(2, received.size());
            assertTrue(received.get(1).has("tools"));
            assertFalse(received.get(1).toString().contains("\"role\":\"tool\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void standaloneAgentEditsFileWithDiffApprovalCallback(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("Demo.java");
        Files.writeString(file, "class Demo {\n  int x = 1;\n}\n", StandardCharsets.UTF_8);

        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        scripted.add(toolResp("c1", "read_file", "{\"path\":\"Demo.java\"}"));
        scripted.add(toolResp("c2", "edit_file",
                "{\"path\":\"Demo.java\",\"reason\":\"increment x\",\"old_text\":\"int x = 1;\",\"new_text\":\"int x = 2;\"}"));
        scripted.add(toolResp("c3", "finish", "{\"message\":\"Updated Demo.java\"}"));

        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("gpt-4o");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                return scripted.remove();
            }
        };

        List<String> finalMessages = new ArrayList<>();
        List<String> capturedBefore = new ArrayList<>();
        List<String> capturedAfter = new ArrayList<>();
        List<Path> writtenFiles = new ArrayList<>();

        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) { finalMessages.add(message); }
            @Override public void onError(String errorMessage) { fail("Unexpected error: " + errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) {
                capturedBefore.add(before);
                capturedAfter.add(after);
                return true;
            }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) { writtenFiles.add(f); }
            @Override public boolean isCancelled() { return false; }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "gpt-4o", "Change x to 2 in Demo.java", List.of(), cb);

        assertEquals("class Demo {\n  int x = 2;\n}\n", Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(List.of("Updated Demo.java"), finalMessages);
        assertEquals(1, writtenFiles.size());
        assertTrue(capturedBefore.get(0).contains("int x = 1;"));
        assertTrue(capturedAfter.get(0).contains("int x = 2;"));
    }

    @Test
    void contextManagerHardCapsHugeRecentToolOutput() {
        ContextManager cm = new ContextManager(10_000);
        List<JsonObject> msgs = new ArrayList<>();
        msgs.add(cm.createMessage("system", "sys"));
        msgs.add(cm.createMessage("user", "search"));
        msgs.add(cm.createToolMessage("c1", "search_files", "TOOL RESULT:\n" + "a".repeat(200_000)));

        cm.compactIfNeeded(msgs);
        assertTrue(cm.estimateTotalChars(msgs) <= 10_000);
    }

    @Test
    void rankFileSuggestionsPrioritizesOpenFilesAndFuzzyMatches(@TempDir Path tempDir) throws Exception {
        Path f1 = tempDir.resolve("xm.dal/src/main/java/ActionBoardingCard.java");
        Path f2 = tempDir.resolve("xm.web/src/main/java/BoardingController.java");
        Path f3 = tempDir.resolve("pom.xml");
        Files.createDirectories(f1.getParent());
        Files.createDirectories(f2.getParent());
        Files.writeString(f1, "class ActionBoardingCard {}", StandardCharsets.UTF_8);
        Files.writeString(f2, "class BoardingController {}", StandardCharsets.UTF_8);
        Files.writeString(f3, "<project/>", StandardCharsets.UTF_8);

        WorkspaceFileService fs = new WorkspaceFileService();
        List<String> all = fs.collectProjectFiles(tempDir, 100);
        assertEquals(3, all.size());

        // Empty query puts open editor file first
        List<String> emptyQuery = WorkspaceFileService.rankFileSuggestions(
                all, java.util.Set.of("xm.web/src/main/java/BoardingController.java"), "", 10);
        assertEquals("xm.web/src/main/java/BoardingController.java", emptyQuery.get(0));

        // Prefix/fuzzy query finds ActionBoardingCard first
        List<String> fuzzy = WorkspaceFileService.rankFileSuggestions(all, java.util.Set.of(), "abc", 10);
        assertTrue(fuzzy.contains("xm.dal/src/main/java/ActionBoardingCard.java"));

        List<String> exactPrefix = WorkspaceFileService.rankFileSuggestions(all, java.util.Set.of(), "ActionB", 10);
        assertEquals("xm.dal/src/main/java/ActionBoardingCard.java", exactPrefix.get(0));
    }

    @Test
    void exportStateDoesNotDeadlockWhileWaitingForCommandApproval(@TempDir Path tempDir) throws Exception {
        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        scripted.add(toolRespWithContent(
                "I will run a shell command to check the directory.",
                "c1", "run_command", "{\"command\":\"echo hello-o2\",\"cwd\":\".\",\"reason\":\"test\"}"));
        scripted.add(toolResp("c2", "finish", "{\"message\":\"Command completed\"}"));

        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("gpt-4o");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                return scripted.remove();
            }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        CountDownLatch waitingForApproval = new CountDownLatch(1);
        CompletableFuture<Boolean> approvalFuture = new CompletableFuture<>();
        List<String> finalMessages = new ArrayList<>();

        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) { finalMessages.add(message); }
            @Override public void onError(String errorMessage) { fail("Unexpected error: " + errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return true; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) {
                waitingForApproval.countDown();
                try {
                    return Boolean.TRUE.equals(approvalFuture.get(5, TimeUnit.SECONDS));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        };

        ExecutorService exec = Executors.newFixedThreadPool(2);
        try {
            Future<?> turnFuture = exec.submit(() ->
                    agent.runTurn(stub, "gpt-4o", "can you run echo hello-o2", List.of(), cb));

            assertTrue(waitingForApproval.await(5, TimeUnit.SECONDS), "Agent should reach command approval");

            // Simulate EDT calling exportMessages()/exportReadFiles() while runTurn is parked in requestCommandApproval
            Future<List<JsonObject>> exportFuture = exec.submit(() -> {
                agent.exportReadFiles();
                return agent.exportMessages();
            });
            List<JsonObject> exported = exportFuture.get(2, TimeUnit.SECONDS);
            assertFalse(exported.isEmpty());

            approvalFuture.complete(true);
            turnFuture.get(10, TimeUnit.SECONDS);
            assertEquals(List.of("Command completed"), finalMessages);
        } finally {
            approvalFuture.complete(false);
            exec.shutdownNow();
        }
    }

    @Test
    void resetDoesNotDeadlockWhileWaitingForCommandApproval(@TempDir Path tempDir) throws Exception {
        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("gpt-4o");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                return toolResp("c1", "run_command", "{\"command\":\"echo hi\",\"cwd\":\".\"}");
            }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        CountDownLatch waitingForApproval = new CountDownLatch(1);
        CompletableFuture<Boolean> approvalFuture = new CompletableFuture<>();

        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) {}
            @Override public void onError(String errorMessage) {}
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return false; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) {
                waitingForApproval.countDown();
                try {
                    return Boolean.TRUE.equals(approvalFuture.get(5, TimeUnit.SECONDS));
                } catch (Exception e) {
                    return false;
                }
            }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        };

        ExecutorService exec = Executors.newFixedThreadPool(2);
        try {
            Future<?> turnFuture = exec.submit(() ->
                    agent.runTurn(stub, "gpt-4o", "run command", List.of(), cb));

            assertTrue(waitingForApproval.await(5, TimeUnit.SECONDS));

            // reset() must not block on the running turn
            exec.submit(agent::reset).get(2, TimeUnit.SECONDS);

            approvalFuture.complete(false);
            turnFuture.get(5, TimeUnit.SECONDS);

            // Reset state should remain clean (only system message)
            assertEquals(1, agent.exportMessages().size());
        } finally {
            approvalFuture.complete(false);
            exec.shutdownNow();
        }
    }

    private static LlmClient.LlmResponse toolResp(String id, String name, String argsJson) {
        return toolRespWithContent("", id, name, argsJson);
    }

    private static LlmClient.LlmResponse toolRespWithContent(String content, String id, String name, String argsJson) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", content);
        JsonArray calls = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("id", id);
        c.addProperty("type", "function");
        JsonObject fn = new JsonObject();
        fn.addProperty("name", name);
        fn.addProperty("arguments", argsJson);
        c.add("function", fn);
        calls.add(c);
        msg.add("tool_calls", calls);
        return new LlmClient.LlmResponse(content, List.of(new LlmClient.ToolCallRequest(id, name, argsJson)), msg);
    }
}
