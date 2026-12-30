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
        assertTrue(winPrompt.contains("INTENT & ACTION RULES"));
        assertTrue(winPrompt.contains("NEVER call edit_file, write_file"));
        assertTrue(winPrompt.contains("Do NOT run builds, compiles, or test verification commands automatically"));
        assertFalse(winPrompt.contains("consider running a targeted compile or test"));

        String linuxPrompt = StandaloneCodingAgent.buildSystemPrompt("Linux", "amd64");
        assertTrue(linuxPrompt.contains("Linux"));
        assertTrue(linuxPrompt.contains("POSIX sh"));
        assertFalse(linuxPrompt.contains("Windows cmd.exe"));
        assertTrue(linuxPrompt.contains("INTENT & ACTION RULES"));
    }

    @Test
    void runTurnUsesNeutralUserFramingAndGuardedWriteToolDescriptions(@TempDir Path tempDir) {
        List<JsonObject> capturedMessages = new ArrayList<>();
        List<JsonArray> capturedTools = new ArrayList<>();

        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("gpt-4o");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                capturedMessages.addAll(messages);
                capturedTools.add(tools);
                return textResp("Here are the options.");
            }
        };

        List<String> replies = new ArrayList<>();
        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "gpt-4o", "Check this area and tell me what we can do", List.of(), new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) { replies.add(message); }
            @Override public void onError(String errorMessage) { fail("Unexpected error: " + errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return false; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        });

        assertEquals(List.of("Here are the options."), replies);
        String userContent = OpenAiClient.getString(capturedMessages.get(1), "content");
        assertTrue(userContent.contains("USER MESSAGE:\nCheck this area and tell me what we can do"));
        assertFalse(userContent.contains("USER TASK:"));

        String toolsJson = capturedTools.get(0).toString();
        assertTrue(toolsJson.contains("never call for read-only analysis"));
        assertTrue(toolsJson.contains("Only run build/compile/test verification commands when the user explicitly asks"));
    }

    @Test
    void restoreStateRefreshesOutdatedSystemPrompt(@TempDir Path tempDir) {
        ContextManager cm = new ContextManager();
        List<JsonObject> saved = List.of(
                cm.createMessage("system", "Old autonomous prompt\nENVIRONMENT & SHELL RULES:\n- old"),
                cm.createMessage("user", "Earlier prompt"),
                cm.createMessage("assistant", "Earlier reply")
        );

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.restoreState(saved, List.of());

        List<JsonObject> exported = agent.exportMessages();
        assertEquals(3, exported.size());
        String refreshedSystem = OpenAiClient.getString(exported.get(0), "content");
        assertTrue(refreshedSystem.contains("INTENT & ACTION RULES"));
        assertTrue(refreshedSystem.contains("ENVIRONMENT & SHELL RULES:"));
    }

    @Test
    void reasoningEffortEnumParsesValuesSafely() {
        assertEquals(LlmClient.ReasoningEffort.DEFAULT, LlmClient.ReasoningEffort.fromValue(null));
        assertEquals(LlmClient.ReasoningEffort.DEFAULT, LlmClient.ReasoningEffort.fromValue(""));
        assertEquals(LlmClient.ReasoningEffort.DEFAULT, LlmClient.ReasoningEffort.fromValue("default"));
        assertEquals(LlmClient.ReasoningEffort.LOW, LlmClient.ReasoningEffort.fromValue("LOW"));
        assertEquals(LlmClient.ReasoningEffort.MEDIUM, LlmClient.ReasoningEffort.fromValue(" medium "));
        assertEquals(LlmClient.ReasoningEffort.HIGH, LlmClient.ReasoningEffort.fromValue("high"));
        assertEquals(LlmClient.ReasoningEffort.DEFAULT, LlmClient.ReasoningEffort.fromValue("unknown"));
    }

    @Test
    void openAiClientSendsReasoningEffortAndFallsBackWhenModelRejectsIt() throws Exception {
        List<JsonObject> received = new ArrayList<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonObject req = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            received.add(req);

            String model = OpenAiClient.getString(req, "model");
            boolean hasEffort = req.has("reasoning_effort");
            int status;
            String body;
            if ("legacy-model".equals(model) && hasEffort) {
                status = 400;
                body = "{\"error\":{\"message\":\"Unsupported parameter: 'reasoning_effort'\"}}";
            } else {
                status = 200;
                String effort = hasEffort ? OpenAiClient.getString(req, "reasoning_effort") : "none";
                body = "{\"choices\":[{\"finish_reason\":\"stop\",\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"effort=" + effort + "\"}}]}";
            }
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
                    "o3", "sk-test", 10);
            ContextManager cm = new ContextManager();
            List<JsonObject> msgs = List.of(cm.createMessage("user", "hi"));

            // Default omits reasoning_effort
            LlmClient.LlmResponse rDefault = client.complete("o3", msgs, null, "", () -> false);
            assertEquals("effort=none", rDefault.content());
            assertFalse(received.get(0).has("reasoning_effort"));

            // High sends reasoning_effort="high"
            LlmClient.LlmResponse rHigh = client.complete("o3", msgs, null, "high", () -> false);
            assertEquals("effort=high", rHigh.content());
            assertEquals("high", OpenAiClient.getString(received.get(1), "reasoning_effort"));

            // Legacy model rejects reasoning_effort -> automatic retry without it, and cached for next call
            LlmClient.LlmResponse rLegacy1 = client.complete("legacy-model", msgs, null, "high", () -> false);
            assertEquals("effort=none", rLegacy1.content());
            assertEquals(4, received.size());
            assertTrue(received.get(2).has("reasoning_effort"));
            assertFalse(received.get(3).has("reasoning_effort"));

            // Subsequent call to legacy-model skips reasoning_effort immediately
            LlmClient.LlmResponse rLegacy2 = client.complete("legacy-model", msgs, null, "medium", () -> false);
            assertEquals("effort=none", rLegacy2.content());
            assertEquals(5, received.size());
            assertFalse(received.get(4).has("reasoning_effort"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void standaloneAgentForwardsSelectedReasoningEffortToLlmClient(@TempDir Path tempDir) {
        List<String> capturedEfforts = new ArrayList<>();
        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("o3");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                return complete(model, messages, tools, "", cancelled);
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, String reasoningEffort, java.util.function.BooleanSupplier cancelled) {
                capturedEfforts.add(reasoningEffort);
                return textResp("Done.");
            }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "o3", "Analyze this", List.of(), "medium", new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) {}
            @Override public void onError(String errorMessage) { fail(errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return false; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        });

        assertEquals(List.of("medium"), capturedEfforts);
    }

    @Test
    void askModeExposesOnlyReadOnlyToolsBlocksEditsAndSwitchesCleanlyToAgentMode(@TempDir Path tempDir) throws Exception {
        Path demo = tempDir.resolve("Demo.java");
        Files.writeString(demo, "class Demo { int x = 1; }\n", StandardCharsets.UTF_8);

        List<String> capturedSystemPrompts = new ArrayList<>();
        List<String> capturedTools = new ArrayList<>();
        List<String> capturedToolResults = new ArrayList<>();

        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        // Turn 1 (ASK): model hallucinates an edit_file call despite not being given the tool
        scripted.add(toolResp("c1", "edit_file",
                "{\"path\":\"Demo.java\",\"old_text\":\"int x = 1;\",\"new_text\":\"int x = 99;\"}"));
        scripted.add(textResp("Understood, here are your options without editing."));
        // Turn 2 (AGENT): same conversation switches to Agent mode
        scripted.add(textResp("Ready to apply changes."));

        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("muse-glimmer-1.5");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                capturedSystemPrompts.add(OpenAiClient.getString(messages.get(0), "content"));
                capturedTools.add(tools == null ? "" : tools.toString());
                for (JsonObject m : messages) {
                    if ("tool".equals(OpenAiClient.getString(m, "role"))) {
                        capturedToolResults.add(OpenAiClient.getString(m, "content"));
                    }
                }
                return scripted.remove();
            }
        };

        List<String> replies = new ArrayList<>();
        AtomicInteger approvalCalls = new AtomicInteger();
        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) { replies.add(message); }
            @Override public void onError(String errorMessage) { fail(errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) {
                approvalCalls.incrementAndGet();
                return true;
            }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) {
                approvalCalls.incrementAndGet();
                return true;
            }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "muse-glimmer-1.5", "Check Demo.java and tell me options",
                List.of(), "", StandaloneCodingAgent.AgentMode.ASK, cb);

        assertEquals(0, approvalCalls.get(), "Ask mode must never prompt for edit/command approval");
        assertEquals("class Demo { int x = 1; }\n", Files.readString(demo, StandardCharsets.UTF_8));
        assertTrue(capturedSystemPrompts.get(0).contains("Ask (Read-Only)"));
        assertFalse(capturedTools.get(0).contains("\"edit_file\""));
        assertFalse(capturedTools.get(0).contains("\"write_file\""));
        assertFalse(capturedTools.get(0).contains("\"run_command\""));
        assertTrue(capturedTools.get(0).contains("\"search_files\""));
        assertTrue(capturedTools.get(0).contains("\"read_file\""));
        assertTrue(capturedToolResults.stream().anyMatch(r -> r.contains("disabled in Ask (Read-Only) mode")));

        // Switch the same conversation to Agent mode
        agent.runTurn(stub, "muse-glimmer-1.5", "Now apply option 1",
                List.of(), "", StandaloneCodingAgent.AgentMode.AGENT, cb);

        String agentSystemPrompt = capturedSystemPrompts.get(capturedSystemPrompts.size() - 1);
        String agentTools = capturedTools.get(capturedTools.size() - 1);
        assertTrue(agentSystemPrompt.contains("ENVIRONMENT & SHELL RULES:"));
        assertTrue(agentTools.contains("\"edit_file\""));
        assertTrue(agentTools.contains("\"write_file\""));
        assertTrue(agentTools.contains("\"run_command\""));
        assertEquals(List.of("Understood, here are your options without editing.", "Ready to apply changes."), replies);
    }

    @Test
    void parallelReadOnlyToolBatchExecutesAndPreservesToolCallOrder(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("A.java"), "class A { String tag = \"ALPHA\"; }\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("B.java"), "class B { String tag = \"MARKER_B\"; }\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("C.java"), "class C { String tag = \"CHARLIE\"; }\n", StandardCharsets.UTF_8);

        JsonObject batchMsg = new JsonObject();
        batchMsg.addProperty("role", "assistant");
        batchMsg.addProperty("content", "");
        JsonArray tcArray = new JsonArray();
        List<LlmClient.ToolCallRequest> tcList = new ArrayList<>();
        String[][] specs = {
                {"c1", "read_file", "{\"path\":\"A.java\"}"},
                {"c2", "search_files", "{\"query\":\"MARKER_B\",\"path\":\".\"}"},
                {"c3", "read_file", "{\"path\":\"C.java\"}"}
        };
        for (String[] s : specs) {
            tcList.add(new LlmClient.ToolCallRequest(s[0], s[1], s[2]));
            JsonObject tc = new JsonObject();
            tc.addProperty("id", s[0]);
            tc.addProperty("type", "function");
            JsonObject fn = new JsonObject();
            fn.addProperty("name", s[1]);
            fn.addProperty("arguments", s[2]);
            tc.add("function", fn);
            tcArray.add(tc);
        }
        batchMsg.add("tool_calls", tcArray);

        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        scripted.add(new LlmClient.LlmResponse("", tcList, batchMsg));
        scripted.add(textResp("Inspected all 3."));

        List<List<JsonObject>> receivedHistory = new ArrayList<>();
        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("muse-glimmer-1.5");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                receivedHistory.add(new ArrayList<>(messages));
                return scripted.remove();
            }
        };

        List<String> startedTools = new ArrayList<>();
        List<String> completedEvents = new ArrayList<>();
        List<String> replies = new ArrayList<>();
        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "muse-glimmer-1.5", "Check A, B, C", List.of(), "", StandaloneCodingAgent.AgentMode.ASK, new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolStarted(String toolName, String title) { startedTools.add(toolName); }
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {
                assertTrue(success, "Tool failed: " + title + " -> " + detail);
                completedEvents.add(toolName + ":" + title);
            }
            @Override public void onAssistantMessage(String message) { replies.add(message); }
            @Override public void onError(String errorMessage) { fail(errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return false; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        });

        assertEquals(List.of("read_batch"), startedTools);
        assertEquals(3, completedEvents.size());
        assertEquals(List.of("Inspected all 3."), replies);

        // Verify exact tool_call_id order in the second LLM request
        List<JsonObject> secondReq = receivedHistory.get(1);
        List<JsonObject> toolMsgs = secondReq.stream()
                .filter(m -> "tool".equals(OpenAiClient.getString(m, "role")))
                .toList();
        assertEquals(3, toolMsgs.size());
        assertEquals("c1", OpenAiClient.getString(toolMsgs.get(0), "tool_call_id"));
        assertTrue(OpenAiClient.getString(toolMsgs.get(0), "content").contains("ALPHA"));
        assertEquals("c2", OpenAiClient.getString(toolMsgs.get(1), "tool_call_id"));
        assertTrue(OpenAiClient.getString(toolMsgs.get(1), "content").contains("MARKER_B"));
        assertEquals("c3", OpenAiClient.getString(toolMsgs.get(2), "tool_call_id"));
        assertTrue(OpenAiClient.getString(toolMsgs.get(2), "content").contains("CHARLIE"));

        List<String> readFiles = agent.exportReadFiles();
        assertTrue(readFiles.contains("A.java"));
        assertTrue(readFiles.contains("C.java"));
    }

    @Test
    void thinkTagStreamSplitterHandlesChunkSplitTagsAndLeadingNewlines() {
        StringBuilder liveReasoning = new StringBuilder();
        StringBuilder liveContent = new StringBuilder();
        LlmStreamSupport.ThinkTagStreamSplitter splitter = new LlmStreamSupport.ThinkTagStreamSplitter(
                new LlmClient.StreamListener() {
                    @Override public void onReasoningDelta(String delta) { liveReasoning.append(delta); }
                    @Override public void onContentDelta(String delta) { liveContent.append(delta); }
                });

        String[] chunks = {
                "<th", "ink>First ", "check A.", "</t", "hink>\n\n", "Here is ", "the answer."
        };
        for (String c : chunks) {
            splitter.acceptContent(c);
        }
        splitter.finish();

        assertEquals("First check A.", splitter.reasoning());
        assertEquals("First check A.", liveReasoning.toString());
        assertEquals("Here is the answer.", splitter.visibleContent());
        assertEquals("Here is the answer.", liveContent.toString());
    }

    @Test
    void openAiClientStreamsSseExtractsThinkAndFallsBackWhenStreamRejected() throws Exception {
        List<JsonObject> received = new ArrayList<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonObject req = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            received.add(req);
            String model = OpenAiClient.getString(req, "model");
            boolean wantStream = req.has("stream") && req.get("stream").getAsBoolean();

            if ("sse-model".equals(model) && wantStream) {
                String sse = ""
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"<thi\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"nk>Analyzing\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\" code</think>\\n\\nAnswer: \"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"42\"}}]}\n\n"
                        + "data: [DONE]\n\n";
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }

            if ("no-stream-model".equals(model) && wantStream) {
                String err = "{\"error\":{\"message\":\"Parameter 'stream' is not supported for this model\"}}";
                byte[] bytes = err.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(400, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }

            String json = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"reasoning_content\":\"Checked\",\"content\":\"Fallback OK\"}}]}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            OpenAiClient client = new OpenAiClient(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "sse-model", "sk-test", 10);
            ContextManager cm = new ContextManager();
            List<JsonObject> msgs = List.of(cm.createMessage("user", "What is the answer?"));

            StringBuilder streamedReasoning = new StringBuilder();
            StringBuilder streamedContent = new StringBuilder();
            LlmClient.StreamListener listener = new LlmClient.StreamListener() {
                @Override public void onReasoningDelta(String delta) { streamedReasoning.append(delta); }
                @Override public void onContentDelta(String delta) { streamedContent.append(delta); }
            };

            LlmClient.LlmResponse rSse = client.complete("sse-model", msgs, null, "", listener, () -> false);
            assertEquals("Analyzing code", rSse.reasoning());
            assertEquals("Answer: 42", rSse.content());
            assertEquals("Analyzing code", streamedReasoning.toString());
            assertEquals("Answer: 42", streamedContent.toString());

            // Model that rejects stream=true falls back automatically and caches capability
            LlmClient.LlmResponse rNoStream = client.complete("no-stream-model", msgs, null, "", listener, () -> false);
            assertEquals("Fallback OK", rNoStream.content());
            assertEquals("Checked", rNoStream.reasoning());
            assertEquals(3, received.size());
            assertTrue(received.get(1).get("stream").getAsBoolean());
            assertFalse(received.get(2).get("stream").getAsBoolean());

            // Second call to no-stream-model goes straight to stream=false
            client.complete("no-stream-model", msgs, null, "", listener, () -> false);
            assertEquals(4, received.size());
            assertFalse(received.get(3).get("stream").getAsBoolean());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ideBridgeSuppliesActiveEditorContextLiveBufferReadsUndoSafeWritesAndDiagnostics(@TempDir Path tempDir) throws Exception {
        Path demo = tempDir.resolve("src/Demo.java");
        Files.createDirectories(demo.getParent());
        Files.writeString(demo, "class Demo { int x = 1; }\n", StandardCharsets.UTF_8);

        List<String> ideWrittenContent = new ArrayList<>();
        List<String> ideWrittenReasons = new ArrayList<>();

        IdeWorkspaceBridge fakeIde = new IdeWorkspaceBridge() {
            @Override
            public ActiveEditorContext getActiveEditorContext() {
                return new ActiveEditorContext("src/Demo.java", 1, 1, 1, "int x = 10;");
            }

            @Override
            public String readLiveFileContent(Path file) {
                if (file.normalize().equals(demo.toAbsolutePath().normalize())) {
                    return "class Demo { int x = 10; }\n"; // Unsaved in-memory editor edit!
                }
                return null;
            }

            @Override
            public boolean writeFileContent(Path file, String content, String description) {
                ideWrittenContent.add(content);
                ideWrittenReasons.add(description);
                return true;
            }

            @Override
            public List<DiagnosticItem> getDiagnostics(Path targetFile, boolean includeWarnings) {
                return List.of(
                        new DiagnosticItem("src/Demo.java", 1, "ERROR", "Cannot resolve symbol 'foo'")
                );
            }
        };

        Queue<LlmClient.LlmResponse> scripted = new ArrayDeque<>();
        scripted.add(toolResp("c1", "get_diagnostics", "{\"path\":\"src/Demo.java\"}"));
        scripted.add(toolResp("c2", "edit_file",
                "{\"path\":\"src/Demo.java\",\"reason\":\"Fix x\",\"old_text\":\"int x = 10;\",\"new_text\":\"int x = 20;\"}"));
        scripted.add(textResp("Fixed via IDE."));

        List<List<JsonObject>> capturedHistory = new ArrayList<>();
        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("muse-glimmer-1.5");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                capturedHistory.add(new ArrayList<>(messages));
                return scripted.remove();
            }
        };

        List<String> replies = new ArrayList<>();
        StandaloneCodingAgent agent = new StandaloneCodingAgent(
                tempDir, new WorkspaceFileService(), new ContextManager(), new CommandRunner(), fakeIde);

        agent.runTurn(stub, "muse-glimmer-1.5", "Fix this error", List.of(), "", StandaloneCodingAgent.AgentMode.AGENT, new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {
                assertTrue(success, "Tool failed: " + title + " -> " + detail);
            }
            @Override public void onAssistantMessage(String message) { replies.add(message); }
            @Override public void onError(String errorMessage) { fail(errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return true; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        });

        assertEquals(List.of("Fixed via IDE."), replies);

        // 1. Active editor & selection were injected into turn 1 user message
        String firstUserMsg = OpenAiClient.getString(capturedHistory.get(0).get(1), "content");
        assertTrue(firstUserMsg.contains("ACTIVE EDITOR: src/Demo.java (selected lines 1-1):\nint x = 10;"));

        // 2. get_diagnostics returned live IDE error
        List<JsonObject> secondReqTools = capturedHistory.get(1).stream()
                .filter(m -> "tool".equals(OpenAiClient.getString(m, "role")))
                .toList();
        assertTrue(OpenAiClient.getString(secondReqTools.get(0), "content")
                .contains("[ERROR] src/Demo.java:1 - Cannot resolve symbol 'foo'"));

        // 3. edit_file read live unsaved buffer ("int x = 10;") and wrote via IDE bridge
        assertEquals(List.of("class Demo { int x = 20; }\n"), ideWrittenContent);
        assertEquals(List.of("Fix x"), ideWrittenReasons);
    }

    @Test
    void projectRulesAreAutoLoadedCappedAndReloadedBetweenTurns(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve(".o2rules"), "Always use Java 25 records.", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("AGENTS.md"), "Never touch legacy billing SQL.", StandardCharsets.UTF_8);

        List<String> capturedSystemPrompts = new ArrayList<>();
        LlmClient stub = new LlmClient() {
            @Override
            public List<String> listAvailableModels() {
                return List.of("muse-glimmer-1.5");
            }

            @Override
            public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                capturedSystemPrompts.add(OpenAiClient.getString(messages.get(0), "content"));
                return textResp("Got it.");
            }
        };

        AgentCallback cb = new AgentCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onThought(String thought) {}
            @Override public void onToolEvent(String toolName, String title, String detail, boolean success) {}
            @Override public void onAssistantMessage(String message) {}
            @Override public void onError(String errorMessage) { fail(errorMessage); }
            @Override public boolean requestFileApproval(String rel, String reason, String before, String after) { return false; }
            @Override public boolean requestCommandApproval(String cmd, String cwd, String reason) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        };

        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.runTurn(stub, "muse-glimmer-1.5", "Explain module", List.of(), "", StandaloneCodingAgent.AgentMode.ASK, cb);

        String askSys = capturedSystemPrompts.get(0);
        assertTrue(askSys.contains("PROJECT RULES"));
        assertTrue(askSys.contains("--- .o2rules ---\nAlways use Java 25 records."));
        assertTrue(askSys.contains("--- AGENTS.md ---\nNever touch legacy billing SQL."));

        // Update AGENTS.md to exceed MAX_PROJECT_RULES_CHARS and verify live reload + cap
        Files.writeString(tempDir.resolve("AGENTS.md"), "X".repeat(12_000), StandardCharsets.UTF_8);
        agent.runTurn(stub, "muse-glimmer-1.5", "Next question", List.of(), "", StandaloneCodingAgent.AgentMode.AGENT, cb);

        String loadedRules = agent.loadProjectRules();
        assertTrue(loadedRules.length() <= StandaloneCodingAgent.MAX_PROJECT_RULES_CHARS);
        assertTrue(loadedRules.contains("Project rules truncated at " + StandaloneCodingAgent.MAX_PROJECT_RULES_CHARS + " chars"));
        assertTrue(capturedSystemPrompts.get(1).contains("Project rules truncated"));
    }

    @Test
    void contextManagerPreservesOriginalGoalAndModifiedFilesWhenEvictingOldTurns() {
        ContextManager cm = new ContextManager(4_000);
        List<JsonObject> msgs = new ArrayList<>();
        msgs.add(cm.createMessage("system", "sys"));
        msgs.add(cm.createMessage("user",
                "OPERATING SYSTEM: Windows\nWORKSPACE ROOT: /repo\n\nUSER MESSAGE:\nRefactor OrderService to support idempotency keys"));
        msgs.add(cm.createMessage("assistant", "I inspected OrderService and found two places to update."));
        msgs.add(cm.createToolMessage("c1", "read_file", "TOOL RESULT (read_file 'src/OrderService.java'):\n" + "code ".repeat(300)));
        msgs.add(cm.createToolMessage("c2", "edit_file", "TOOL RESULT: edit_file successful on src/OrderService.java."));

        // Add many later turns to force eviction of earlier messages
        for (int i = 1; i <= 10; i++) {
            msgs.add(cm.createMessage("user", "USER MESSAGE:\nFollow-up step " + i + " " + "details ".repeat(60)));
            msgs.add(cm.createMessage("assistant", "Completed step " + i + " " + "explanation ".repeat(60)));
        }

        cm.compactIfNeeded(msgs);

        assertTrue(cm.estimateTotalChars(msgs) <= 4_000,
                "Compacted messages should stay within budget, got " + cm.estimateTotalChars(msgs));
        assertEquals("system", OpenAiClient.getString(msgs.get(0), "role"));

        String summary = OpenAiClient.getString(msgs.get(1), "content");
        assertTrue(summary.startsWith(ContextManager.SUMMARY_HEADER));
        assertTrue(summary.contains("Refactor OrderService to support idempotency keys"),
                "Original user goal must survive compaction: " + summary);
        assertTrue(summary.contains("src/OrderService.java"),
                "Modified/inspected files must survive compaction: " + summary);
        assertFalse("tool".equals(OpenAiClient.getString(msgs.get(2), "role")),
                "Must not leave an orphaned tool message right after summary");

        // Second compaction round (simulating continued conversation after reload) must keep original goal
        for (int i = 11; i <= 16; i++) {
            msgs.add(cm.createMessage("user", "USER MESSAGE:\nLater step " + i + " " + "more ".repeat(80)));
            msgs.add(cm.createMessage("assistant", "Handled later step " + i + " " + "result ".repeat(80)));
        }
        cm.compactIfNeeded(msgs);

        assertTrue(cm.estimateTotalChars(msgs) <= 4_000);
        String summaryAfterRound2 = OpenAiClient.getString(msgs.get(1), "content");
        assertTrue(summaryAfterRound2.contains("Refactor OrderService to support idempotency keys"),
                "Original user goal must survive repeated compaction rounds: " + summaryAfterRound2);
        assertTrue(summaryAfterRound2.contains("src/OrderService.java"));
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
