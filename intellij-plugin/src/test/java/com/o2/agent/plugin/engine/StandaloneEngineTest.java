package com.o2.agent.plugin.engine;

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
        Path f1 = tempDir.resolve("app-data/src/main/java/ActionOrderCard.java");
        Path f2 = tempDir.resolve("app-web/src/main/java/OrderController.java");
        Path f3 = tempDir.resolve("pom.xml");
        Files.createDirectories(f1.getParent());
        Files.createDirectories(f2.getParent());
        Files.writeString(f1, "class ActionOrderCard {}", StandardCharsets.UTF_8);
        Files.writeString(f2, "class OrderController {}", StandardCharsets.UTF_8);
        Files.writeString(f3, "<project/>", StandardCharsets.UTF_8);

        WorkspaceFileService fs = new WorkspaceFileService();
        List<String> all = fs.collectProjectFiles(tempDir, 100);
        assertEquals(3, all.size());

        // Empty query puts open editor file first
        List<String> emptyQuery = WorkspaceFileService.rankFileSuggestions(
                all, java.util.Set.of("app-web/src/main/java/OrderController.java"), "", 10);
        assertEquals("app-web/src/main/java/OrderController.java", emptyQuery.get(0));

        // Prefix/fuzzy query finds ActionOrderCard first
        List<String> fuzzy = WorkspaceFileService.rankFileSuggestions(all, java.util.Set.of(), "aoc", 10);
        assertTrue(fuzzy.contains("app-data/src/main/java/ActionOrderCard.java"));

        List<String> exactPrefix = WorkspaceFileService.rankFileSuggestions(all, java.util.Set.of(), "ActionO", 10);
        assertEquals("app-data/src/main/java/ActionOrderCard.java", exactPrefix.get(0));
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

    @Test
    void executesInlineBracketedToolCallsAndStreamsCommandOutput(@TempDir Path tempDir) throws Exception {
        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        scripted.add(textResp(
                "Running the second-pass scan for quoted interpolation.\n"
                        + "[Tool Call: run_command({\"command\":\"echo \\\"scan-ok (pass 2) [done]\\\"\"})]"));
        scripted.add(textResp("Scan finished successfully."));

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

        List<String> thoughts = new ArrayList<>();
        List<String> started = new ArrayList<>();
        StringBuilder streamedOutput = new StringBuilder();
        List<String> approvedCommands = new ArrayList<>();
        List<String> finalMessages = new ArrayList<>();

        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) { thoughts.add(thought); }
            @Override public void onToolStarted(String toolName, String title) { started.add(toolName + ":" + title); }
            @Override public void onToolOutput(String toolName, String chunk) { streamedOutput.append(chunk); }
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {
                assertTrue(success, "Command should succeed: " + detail);
            }
            @Override public void onAssistantMessage(String message) { finalMessages.add(message); }
            @Override public void onError(String errorMessage) { fail("Unexpected error: " + errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return true; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) {
                approvedCommands.add(cmd);
                return true;
            }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "gpt-4o", "run scan", List.of(), cb);

        assertEquals(List.of("Running the second-pass scan for quoted interpolation."), thoughts);
        assertEquals(List.of("echo \"scan-ok (pass 2) [done]\""), approvedCommands);
        assertEquals(1, started.size());
        assertTrue(started.get(0).startsWith("run_command:"));
        assertTrue(streamedOutput.toString().contains("scan-ok"), "Should stream command stdout live");
        assertEquals(List.of("Scan finished successfully."), finalMessages);
    }

    @Test
    void parsesMultipleBracketedToolCallsWithNestedChars() {
        String text = """
                Checking workspace and running PowerShell.
                [Tool Call: list_files({"path":"."})]
                [Tool Call: run_command({"command":"powershell -NoProfile -ExecutionPolicy Bypass -File scripts\\\\check_build.ps1"})]
                """;
        StandaloneCodingAgent.BracketedToolCalls parsed = StandaloneCodingAgent.parseBracketedToolCalls(text);
        assertNotNull(parsed);
        assertEquals("Checking workspace and running PowerShell.", parsed.preamble());
        assertEquals(2, parsed.calls().size());
        assertEquals("list_files", parsed.calls().get(0).name());
        assertEquals(".", parsed.calls().get(0).args().get("path").getAsString());
        assertEquals("run_command", parsed.calls().get(1).name());
        assertEquals("powershell -NoProfile -ExecutionPolicy Bypass -File scripts\\check_build.ps1",
                parsed.calls().get(1).args().get("command").getAsString());
    }

    @Test
    void commandRunnerAddsBundledMaven3AndProjectJdkToEnvironment(@TempDir Path tempDir) throws Exception {
        Path mavenBin = tempDir.resolve("idea/plugins/maven-plugin/lib/maven3/bin");
        Path projectJdkBin = tempDir.resolve("jdk17/bin");
        Path jbrBin = tempDir.resolve("idea/jbr/bin");
        Files.createDirectories(mavenBin);
        Files.createDirectories(projectJdkBin);
        Files.createDirectories(jbrBin);
        Files.writeString(mavenBin.resolve("mvn.cmd"), "@echo off", StandardCharsets.UTF_8);
        Files.writeString(projectJdkBin.resolve("java.exe"), "", StandardCharsets.UTF_8);
        Files.writeString(jbrBin.resolve("java.exe"), "", StandardCharsets.UTF_8);

        java.util.Map<String, String> env = new java.util.LinkedHashMap<>();
        env.put("Path", "C:\\Windows\\System32");

        CommandRunner.EnvironmentConfig cfg = new CommandRunner.EnvironmentConfig(
                tempDir.resolve("idea"),
                tempDir.resolve("jdk17"),
                tempDir.resolve("idea/jbr"));

        CommandRunner.applyEnvironment(env, cfg, true);

        assertEquals(tempDir.resolve("jdk17").toAbsolutePath().normalize().toString(), env.get("JAVA_HOME"));
        assertEquals(tempDir.resolve("idea/plugins/maven-plugin/lib/maven3").toAbsolutePath().normalize().toString(), env.get("MAVEN_HOME"));
        assertTrue(env.get("Path").contains(mavenBin.toAbsolutePath().normalize().toString()));
        assertTrue(env.get("Path").contains(projectJdkBin.toAbsolutePath().normalize().toString()));
    }

    @Test
    void systemPromptIncludesOperatingSystemAndShellRules() {
        String winPrompt = StandaloneCodingAgent.buildSystemPrompt("Windows 11", "amd64");
        assertTrue(winPrompt.contains("Windows 11"));
        assertTrue(winPrompt.contains("Windows cmd.exe"));
        assertTrue(winPrompt.contains("NEVER emit Unix/POSIX-only commands"));

        String linuxPrompt = StandaloneCodingAgent.buildSystemPrompt("Linux", "amd64");
        assertTrue(linuxPrompt.contains("Linux"));
        assertTrue(linuxPrompt.contains("POSIX sh"));
        assertFalse(linuxPrompt.contains("Windows cmd.exe"));
    }

    @Test
    void thinkingStatusUsesTeammatePhrasesWithoutConsecutiveRepeats() {
        String first = StandaloneCodingAgent.nextThinkingStatus(1);
        String second = StandaloneCodingAgent.nextThinkingStatus(2);
        assertTrue(first.endsWith("..."));
        assertTrue(second.endsWith(" (step 2)..."));
        assertTrue(first.contains("Umit") || first.contains("Resat") || first.contains("Mahocan"),
                "Expected teammate name in status: " + first);
        assertTrue(second.contains("Umit") || second.contains("Resat") || second.contains("Mahocan"),
                "Expected teammate name in status: " + second);
        String firstBase = first.substring(0, first.length() - 3);
        String secondBase = second.substring(0, second.indexOf(" (step 2)..."));
        assertNotEquals(firstBase, secondBase);
    }

    private static LlmClient.LlmResponse textResp(String content) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.addProperty("content", content);
        return new LlmClient.LlmResponse(content, List.of(), msg);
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
