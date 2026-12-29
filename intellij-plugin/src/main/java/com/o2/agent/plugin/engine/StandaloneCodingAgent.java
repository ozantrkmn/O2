package com.o2.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StandaloneCodingAgent {

    private static final int MAX_STEPS = 30;
    private static final Pattern AT_FILE_PATTERN =
            Pattern.compile("@(?:file:)?([A-Za-z0-9_./\\\\-]+\\.[A-Za-z0-9]+)");

    private static final List<String> THINKING_PHRASES = List.of(
            "Mahocan, We Have a Problem",
            "Asking Umit if it works on his machine",
            "Waiting for Resat's rubber duck approval",
            "Blaming Mahocan in git blame",
            "Summoning Umit for emergency code review",
            "Resat says don't touch that legacy line",
            "Convincing Mahocan it's a feature, not a bug",
            "Borrowing Umit's secret caffeine stash",
            "Checking if Resat already fixed this",
            "Mahocan is staring intensely at the stack trace",
            "Umit, hold my coffee, refactoring this",
            "Resat, brace yourself, running the build",
            "Translating Mahocan's ancient TODO comment",
            "Consulting the Council of Umit, Resat & Mahocan",
            "Hiding this hack before Umit sees the PR",
            "Resat deployed on Friday, investigating",
            "Mahocan unlocked 10x senior engineer mode",
            "Asking Umit why this regex works",
            "Resat is negotiating with the compiler",
            "Mahocan found the missing semicolon",
            "Umit's sixth sense detected a null pointer",
            "Sending Resat a suspiciously clean diff",
            "Mahocan, engage the warp drive",
            "Umit says one more refactor won't hurt",
            "Resat is herding rogue threads",
            "Pinging Mahocan for moral support",
            "Umit and Resat are debating tabs vs spaces",
            "Mahocan whispered sweet nothings to the JVM",
            "Channeling Umit's debugging superpowers",
            "Resat approved this message (probably)"
    );
    private static final AtomicInteger LAST_THINKING_INDEX = new AtomicInteger(-1);

    public static String nextThinkingStatus(int stepNumber) {
        int size = THINKING_PHRASES.size();
        int prev = LAST_THINKING_INDEX.get();
        int idx = ThreadLocalRandom.current().nextInt(size);
        if (size > 1 && idx == prev) {
            idx = (idx + 1 + ThreadLocalRandom.current().nextInt(size - 1)) % size;
        }
        LAST_THINKING_INDEX.set(idx);
        String phrase = THINKING_PHRASES.get(idx);
        return stepNumber > 1 ? phrase + " (step " + stepNumber + ")..." : phrase + "...";
    }

    private static final String BASE_SYSTEM_PROMPT = """
        You are an autonomous software engineering agent running inside IntelliJ IDEA.

        You solve tasks step-by-step using the provided tools:
        - search_files: Fast text or regex search across the project (or a subdirectory). Always use this first to find usages of classes, methods, fields, or SQL columns.
        - list_files: List files in a directory.
        - read_file: Read a file's contents with line numbers (optionally with start_line and end_line for large files).
        - edit_file: Modify an existing file by replacing exact code blocks. Pass either "old_text"+"new_text" or a "changes" array for multiple edits in one call.
        - write_file: Create a new file or overwrite a small file.
        - run_command: Execute a shell command in the workspace (e.g., mvn test-compile, mvn test, git status, git diff). Requires user approval.
        - finish: Complete the task and present a clear summary of all changes made.

        WORKFLOW & RULES:
        - Always search with search_files rather than guessing file paths.
        - Prefer the built-in tools (search_files, list_files, read_file, edit_file, write_file) instead of shell commands for inspecting, searching, or modifying files.
        - Before editing or overwriting an existing file, read it first (files pre-loaded via @file are already read).
        - Note: read_file output prefixes lines with "<line_number> | ". Do NOT include the "<line_number> | " prefix in edit_file's old_text or new_text.
        - Keep old_text minimal yet unique (enough surrounding lines so it matches only once in the file).
        - After making Java/Maven code changes, consider running a targeted compile or test via run_command to verify your changes.
        - If native tool calling is unavailable, respond with ONLY a single valid JSON object (no markdown fences) matching one of these schemas:
          {"thought":"...","action":"search_files","query":"...","path":"."}
          {"thought":"...","action":"list_files","path":"."}
          {"thought":"...","action":"read_file","path":"...","start_line":1,"end_line":200}
          {"thought":"...","action":"edit_file","path":"...","reason":"...","changes":[{"old_text":"...","new_text":"..."}]}
          {"thought":"...","action":"write_file","path":"...","content":"...","reason":"..."}
          {"thought":"...","action":"run_command","command":"...","cwd":".","reason":"..."}
          {"thought":"...","action":"finish","message":"..."}
        """;

    static String buildSystemPrompt(String osName, String osArch) {
        String safeOs = (osName == null || osName.isBlank()) ? "Unknown" : osName.trim();
        String safeArch = (osArch == null || osArch.isBlank()) ? "" : " (" + osArch.trim() + ")";
        boolean isWindows = safeOs.toLowerCase(Locale.ROOT).contains("win");

        if (isWindows) {
            return BASE_SYSTEM_PROMPT + """

                ENVIRONMENT & SHELL RULES:
                - Operating System: %s%s
                - Shell used by run_command: Windows cmd.exe (cmd.exe /c)
                - NEVER emit Unix/POSIX-only commands (such as ls, grep, sed, awk, cat, head, tail, find, rm -rf, chmod, export, or single-quoted bash syntax) in run_command.
                - Use valid Windows cmd.exe syntax (e.g., dir, type, findstr, del, gradlew.bat, mvn, git) or invoke PowerShell explicitly via: powershell -NoProfile -Command "..."
                - Use double quotes (") instead of single quotes (') for cmd.exe arguments, and remember cmd.exe does not expand ~ or $VAR (use %%VAR%%).
                - Maven (mvn) and Java are available in run_command (IntelliJ's bundled Maven/JDK are added automatically when not on global PATH).
                """.formatted(safeOs, safeArch);
        }

        return BASE_SYSTEM_PROMPT + """

            ENVIRONMENT & SHELL RULES:
            - Operating System: %s%s
            - Shell used by run_command: POSIX sh (sh -c)
            - Use standard POSIX shell syntax (e.g., mvn, ./gradlew, git).
            - Maven (mvn) and Java are available in run_command (IntelliJ's bundled Maven/JDK are added automatically when not on global PATH).
            """.formatted(safeOs, safeArch);
    }

    private static String currentSystemPrompt() {
        return buildSystemPrompt(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    private static boolean isWindowsHost() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private final Path projectRoot;
    private final WorkspaceFileService files;
    private final ContextManager contextManager;
    private final CommandRunner commandRunner;
    private final JsonArray toolDefinitions;

    private final Object stateLock = new Object();
    private final List<JsonObject> messages = new ArrayList<>();
    private final Set<Path> readFiles = new HashSet<>();
    private long stateEpoch = 0L;

    public StandaloneCodingAgent(Path projectRoot) {
        this(projectRoot, new WorkspaceFileService(), new ContextManager(), new CommandRunner());
    }

    public StandaloneCodingAgent(
            Path projectRoot,
            WorkspaceFileService files,
            ContextManager contextManager,
            CommandRunner commandRunner) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.files = files;
        this.contextManager = contextManager;
        this.commandRunner = commandRunner;
        this.toolDefinitions = buildToolDefinitions();
        reset();
    }

    public void reset() {
        synchronized (stateLock) {
            stateEpoch++;
            messages.clear();
            readFiles.clear();
            messages.add(contextManager.createMessage("system", currentSystemPrompt()));
        }
    }

    public List<JsonObject> exportMessages() {
        synchronized (stateLock) {
            List<JsonObject> copy = new ArrayList<>(messages.size());
            for (JsonObject msg : messages) {
                copy.add(msg.deepCopy());
            }
            return copy;
        }
    }

    public List<String> exportReadFiles() {
        synchronized (stateLock) {
            List<String> rels = new ArrayList<>(readFiles.size());
            for (Path p : readFiles) {
                try {
                    if (p.startsWith(projectRoot)) {
                        rels.add(projectRoot.relativize(p).toString().replace('\\', '/'));
                    }
                } catch (Exception ignored) {
                }
            }
            return rels;
        }
    }

    public void restoreState(List<JsonObject> savedMessages, List<String> savedReadFiles) {
        List<Path> resolvedReadFiles = new ArrayList<>();
        if (savedReadFiles != null) {
            for (String rel : savedReadFiles) {
                try {
                    Path p = files.resolvePath(projectRoot, rel);
                    if (Files.exists(p)) {
                        resolvedReadFiles.add(p);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        synchronized (stateLock) {
            stateEpoch++;
            messages.clear();
            readFiles.clear();
            if (savedMessages == null || savedMessages.isEmpty()) {
                messages.add(contextManager.createMessage("system", currentSystemPrompt()));
            } else {
                boolean hasSystem = "system".equals(OpenAiClient.getString(savedMessages.get(0), "role"));
                if (!hasSystem) {
                    messages.add(contextManager.createMessage("system", currentSystemPrompt()));
                }
                for (int i = 0; i < savedMessages.size(); i++) {
                    JsonObject msg = savedMessages.get(i).deepCopy();
                    if (i == 0 && hasSystem && !OpenAiClient.getString(msg, "content").contains("ENVIRONMENT & SHELL RULES:")) {
                        msg.addProperty("content", currentSystemPrompt());
                    }
                    messages.add(msg);
                }
            }
            readFiles.addAll(resolvedReadFiles);
        }
    }

    public void runTurn(
            LlmClient llm,
            String modelName,
            String userPrompt,
            List<Path> attachedFiles,
            AgentCallback callback) {

        long turnEpoch = currentEpoch();
        StringBuilder attachedContext = new StringBuilder();

        if (attachedFiles != null) {
            for (Path p : attachedFiles) {
                if (p != null) {
                    try {
                        Path norm = p.toAbsolutePath().normalize();
                        if (norm.startsWith(projectRoot)) {
                            String rel = projectRoot.relativize(norm).toString().replace('\\', '/');
                            autoAttachFile(turnEpoch, rel, attachedContext);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        Matcher matcher = AT_FILE_PATTERN.matcher(userPrompt);
        while (matcher.find()) {
            autoAttachFile(turnEpoch, matcher.group(1), attachedContext);
        }

        StringBuilder initialTurnInput = new StringBuilder();
        if (getMessageCount() <= 1) {
            String osName = System.getProperty("os.name", "Unknown");
            String shellLabel = isWindowsHost() ? "Windows cmd.exe (cmd.exe /c)" : "POSIX sh (sh -c)";
            initialTurnInput.append("OPERATING SYSTEM: ").append(osName)
                    .append("\nSHELL: ").append(shellLabel)
                    .append("\nWORKSPACE ROOT: ")
                    .append(projectRoot.toString().replace('\\', '/'))
                    .append("\nTOP-LEVEL MODULES/DIRECTORIES:\n")
                    .append(files.listTopLevelEntries(projectRoot))
                    .append("\n\n");
        }
        initialTurnInput.append("USER TASK:\n").append(userPrompt.trim());
        if (attachedContext.length() > 0) {
            initialTurnInput.append("\n\nPRE-LOADED FILES (already read, you do NOT need to call read_file on these):\n")
                    .append(attachedContext);
        }

        try {
            appendMessage(turnEpoch, contextManager.createMessage("user", initialTurnInput.toString()));
        } catch (CancellationException cancelled) {
            callback.onStatus("Cancelled");
            return;
        }
        runAgentLoop(turnEpoch, llm, modelName, callback);
    }

    /**
     * Resumes/retries the current conversation state with another model (for example,
     * after switching to an on-premises model following a gateway sovereignty error).
     */
    public void retryCurrentTurn(
            LlmClient llm,
            String modelName,
            AgentCallback callback) {
        long turnEpoch;
        synchronized (stateLock) {
            if (messages.size() <= 1) {
                callback.onError("Nothing to retry yet.");
                return;
            }
            turnEpoch = stateEpoch;
        }
        runAgentLoop(turnEpoch, llm, modelName, callback);
    }

    private void runAgentLoop(long turnEpoch, LlmClient llm, String modelName, AgentCallback callback) {
        for (int step = 0; step < MAX_STEPS; step++) {
            if (callback.isCancelled() || currentEpoch() != turnEpoch) {
                callback.onStatus("Cancelled");
                return;
            }

            try {
                List<JsonObject> requestMessages = prepareMessagesForLlm(turnEpoch);
                callback.onStatus(nextThinkingStatus(step + 1));

                LlmClient.LlmResponse response = llm.complete(
                        modelName, requestMessages, toolDefinitions,
                        () -> callback.isCancelled() || currentEpoch() != turnEpoch);

                if (response.hasToolCalls()) {
                    appendMessage(turnEpoch, response.rawAssistantMessage());
                    String preamble = stripThinkBlock(response.content());
                    if (!preamble.isBlank()) {
                        callback.onThought(preamble);
                    }

                    for (LlmClient.ToolCallRequest tc : response.toolCalls()) {
                        if (callback.isCancelled() || currentEpoch() != turnEpoch) {
                            callback.onStatus("Cancelled");
                            return;
                        }
                        JsonObject argsObj;
                        try {
                            JsonElement parsed = JsonParser.parseString(tc.argumentsJson());
                            argsObj = parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
                        } catch (Exception parseEx) {
                            appendMessage(turnEpoch, contextManager.createToolMessage(
                                    tc.id(), tc.name(),
                                    "TOOL ERROR: Invalid JSON arguments for '" + tc.name() + "': " + parseEx.getMessage()));
                            continue;
                        }

                        ToolOutcome outcome = executeTool(turnEpoch, tc.name(), argsObj, callback);
                        if (outcome.endTurn()) {
                            callback.onStatus("Ready");
                            return;
                        }
                        appendMessage(turnEpoch, contextManager.createToolMessage(tc.id(), tc.name(), outcome.resultText()));
                    }
                    continue;
                }

                String rawContent = response.content() == null ? "" : response.content();
                String visibleContent = stripThinkBlock(rawContent);

                // Fallback 1: inline bracketed tool calls such as [Tool Call: run_command({...})]
                // (models sometimes mirror this format after flattened tool history)
                BracketedToolCalls bracketed = parseBracketedToolCalls(visibleContent);
                if (bracketed != null && !bracketed.calls().isEmpty()) {
                    appendMessage(turnEpoch, contextManager.createMessage("assistant", visibleContent));
                    if (!bracketed.preamble().isBlank()) {
                        callback.onThought(bracketed.preamble());
                    }

                    StringBuilder combinedResults = new StringBuilder();
                    for (ParsedToolCall tc : bracketed.calls()) {
                        if (callback.isCancelled() || currentEpoch() != turnEpoch) {
                            callback.onStatus("Cancelled");
                            return;
                        }
                        ToolOutcome outcome = executeTool(turnEpoch, tc.name(), tc.args(), callback);
                        if (outcome.endTurn()) {
                            callback.onStatus("Ready");
                            return;
                        }
                        if (combinedResults.length() > 0) {
                            combinedResults.append("\n\n");
                        }
                        combinedResults.append(outcome.resultText());
                    }
                    appendMessage(turnEpoch, contextManager.createMessage("user", combinedResults.toString()));
                    continue;
                }

                // Fallback 2: single JSON action object {"action": "...", ...}
                String cleanedJson = cleanJson(rawContent);
                JsonObject action = tryParseActionJson(cleanedJson);

                if (action == null) {
                    appendMessage(turnEpoch, contextManager.createMessage("assistant", visibleContent));
                    callback.onAssistantMessage(visibleContent);
                    callback.onStatus("Ready");
                    return;
                }

                appendMessage(turnEpoch, contextManager.createMessage("assistant", cleanedJson));
                String thought = OpenAiClient.getString(action, "thought");
                if (!thought.isBlank()) {
                    callback.onThought(thought);
                }

                String type = OpenAiClient.getString(action, "action");
                ToolOutcome outcome = executeTool(turnEpoch, type, action, callback);
                if (outcome.endTurn()) {
                    callback.onStatus("Ready");
                    return;
                }
                appendMessage(turnEpoch, contextManager.createMessage("user", outcome.resultText()));

            } catch (CancellationException cancelled) {
                callback.onStatus("Cancelled");
                return;
            } catch (Exception e) {
                callback.onError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                callback.onStatus("Error");
                return;
            }
        }

        summarizeOnStepLimit(turnEpoch, llm, modelName, callback);
    }

    private record ToolOutcome(String resultText, boolean endTurn) {
        static ToolOutcome cont(String text) {
            return new ToolOutcome(text, false);
        }

        static ToolOutcome stop() {
            return new ToolOutcome("", true);
        }
    }

    private ToolOutcome executeTool(long turnEpoch, String toolName, JsonObject args, AgentCallback callback) {
        try {
            switch (toolName) {
                case "search_files":
                case "search_text": {
                    String query = OpenAiClient.getString(args, "query");
                    String relativeDir = OpenAiClient.getString(args, "path");
                    if (relativeDir.isBlank()) {
                        relativeDir = ".";
                    }
                    if (query.isBlank()) {
                        return ToolOutcome.cont("TOOL ERROR: search_files requires a non-empty 'query'.");
                    }
                    Path dir = files.resolvePath(projectRoot, relativeDir);
                    String title = "Search '" + query + "' in " + relativeDir;
                    callback.onStatus(title + "...");
                    callback.onToolStarted("search_files", title);
                    String matches = files.searchProjectText(projectRoot, dir, query);
                    callback.onToolEvent("search_files", title, summarizeLines(matches, 6), true);
                    return ToolOutcome.cont("TOOL RESULT (search_files for '" + query + "' in '" + relativeDir + "'):\n" + matches);
                }

                case "list_files": {
                    String relativeDir = OpenAiClient.getString(args, "path");
                    if (relativeDir.isBlank()) {
                        relativeDir = ".";
                    }
                    Path dir = files.resolvePath(projectRoot, relativeDir);
                    String title = "List files in " + relativeDir;
                    callback.onStatus(title + "...");
                    callback.onToolStarted("list_files", title);
                    String listing = files.listProjectFiles(projectRoot, dir);
                    callback.onToolEvent("list_files", title, summarizeLines(listing, 6), true);
                    return ToolOutcome.cont("TOOL RESULT (list_files in '" + relativeDir + "'):\n" + listing);
                }

                case "read_file": {
                    String relativePath = OpenAiClient.getString(args, "path");
                    if (relativePath.isBlank()) {
                        return ToolOutcome.cont("TOOL ERROR: read_file requires a non-empty 'path'.");
                    }
                    Path file = files.resolveExistingPath(projectRoot, relativePath);
                    String normalizedRel = projectRoot.relativize(file).toString().replace('\\', '/');
                    int startLine = getInt(args, "start_line", 0);
                    int endLine = getInt(args, "end_line", 0);
                    String title = "Read " + normalizedRel
                            + (startLine > 0 && endLine >= startLine ? " (lines " + startLine + "-" + endLine + ")" : "");
                    callback.onStatus(title + "...");
                    callback.onToolStarted("read_file", title);

                    if (!Files.exists(file) || !Files.isRegularFile(file)) {
                        callback.onToolEvent("read_file", title, "File not found", false);
                        return ToolOutcome.cont("TOOL ERROR: File not found: " + relativePath + ". Use search_files to locate the exact path.");
                    }

                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    markFileRead(turnEpoch, file);
                    String formatted = files.formatFileForContext(content, startLine, endLine);
                    evictOlderFileReads(turnEpoch, normalizedRel);
                    callback.onToolEvent("read_file", title, content.split("\r?\n", -1).length + " lines", true);
                    return ToolOutcome.cont("TOOL RESULT (read_file '" + normalizedRel + "'):\n" + formatted);
                }

                case "edit_file": {
                    String relativePath = OpenAiClient.getString(args, "path");
                    String reason = OpenAiClient.getString(args, "reason");
                    if (reason.isBlank()) {
                        reason = "Update " + relativePath;
                    }
                    if (relativePath.isBlank()) {
                        return ToolOutcome.cont("TOOL ERROR: edit_file requires a non-empty 'path'.");
                    }

                    Path file = files.resolveExistingPath(projectRoot, relativePath);
                    String normalizedRel = projectRoot.relativize(file).toString().replace('\\', '/');
                    String title = "Edit " + normalizedRel;

                    if (!Files.exists(file)) {
                        callback.onToolEvent("edit_file", title, "File does not exist", false);
                        return ToolOutcome.cont("TOOL ERROR: File does not exist: " + normalizedRel);
                    }

                    String currentContent = Files.readString(file, StandardCharsets.UTF_8);
                    markFileRead(turnEpoch, file);
                    String updatedContent = currentContent;

                    JsonElement changesElem = args.get("changes");
                    if (changesElem != null && changesElem.isJsonArray() && !changesElem.getAsJsonArray().isEmpty()) {
                        for (JsonElement chElem : changesElem.getAsJsonArray()) {
                            if (!chElem.isJsonObject()) {
                                continue;
                            }
                            JsonObject change = chElem.getAsJsonObject();
                            String oldText = OpenAiClient.getString(change, "old_text");
                            String newText = OpenAiClient.getString(change, "new_text");
                            if (oldText.isEmpty()) {
                                callback.onToolEvent("edit_file", title, "Empty old_text in changes", false);
                                return ToolOutcome.cont("TOOL ERROR: edit_file 'changes' entry has an empty 'old_text'.");
                            }
                            WorkspaceFileService.ReplaceResult res = files.replaceSnippet(updatedContent, oldText, newText);
                            if (res.status() == WorkspaceFileService.ReplaceResult.Status.NOT_FOUND) {
                                callback.onToolEvent("edit_file", title, "Snippet not found", false);
                                return ToolOutcome.cont("TOOL ERROR: edit_file failed because 'old_text' did not match "
                                        + normalizedRel + ":\n" + oldText + "\nCheck exact lines (without line number prefixes).");
                            }
                            if (res.status() == WorkspaceFileService.ReplaceResult.Status.AMBIGUOUS) {
                                callback.onToolEvent("edit_file", title, "Snippet ambiguous (" + res.matchCount() + " matches)", false);
                                return ToolOutcome.cont("TOOL ERROR: edit_file 'old_text' matched " + res.matchCount()
                                        + " places in " + normalizedRel + ". Include more surrounding lines.");
                            }
                            updatedContent = res.updatedContent();
                        }
                    } else {
                        String oldText = OpenAiClient.getString(args, "old_text");
                        String newText = OpenAiClient.getString(args, "new_text");
                        if (oldText.isEmpty()) {
                            callback.onToolEvent("edit_file", title, "Missing old_text/changes", false);
                            return ToolOutcome.cont("TOOL ERROR: edit_file requires either 'old_text'/'new_text' or a non-empty 'changes' array.");
                        }
                        WorkspaceFileService.ReplaceResult res = files.replaceSnippet(currentContent, oldText, newText);
                        if (res.status() == WorkspaceFileService.ReplaceResult.Status.NOT_FOUND) {
                            callback.onToolEvent("edit_file", title, "Snippet not found", false);
                            return ToolOutcome.cont("TOOL ERROR: edit_file failed because 'old_text' was not found in "
                                    + normalizedRel + ". Make sure it matches exact lines (without line number prefixes).");
                        }
                        if (res.status() == WorkspaceFileService.ReplaceResult.Status.AMBIGUOUS) {
                            callback.onToolEvent("edit_file", title, "Snippet ambiguous (" + res.matchCount() + " matches)", false);
                            return ToolOutcome.cont("TOOL ERROR: edit_file 'old_text' matched " + res.matchCount()
                                    + " places in " + normalizedRel + ". Include more surrounding lines.");
                        }
                        updatedContent = res.updatedContent();
                    }

                    callback.onStatus("Waiting for approval: " + title);
                    boolean approved = callback.requestFileApproval(normalizedRel, reason, currentContent, updatedContent);
                    if (!approved) {
                        callback.onToolEvent("edit_file", title, "Declined by user", false);
                        return ToolOutcome.cont("TOOL RESULT: edit_file on " + normalizedRel + " was rejected by user.");
                    }

                    writeFile(file, updatedContent, callback);
                    evictOlderFileReads(turnEpoch, normalizedRel);
                    callback.onToolEvent("edit_file", title, reason, true);
                    return ToolOutcome.cont("TOOL RESULT: edit_file successful on " + normalizedRel + ".");
                }

                case "write_file": {
                    String relativePath = OpenAiClient.getString(args, "path");
                    String content = OpenAiClient.getString(args, "content");
                    String reason = OpenAiClient.getString(args, "reason");
                    if (reason.isBlank()) {
                        reason = "Write " + relativePath;
                    }
                    if (relativePath.isBlank() || content.isEmpty()) {
                        return ToolOutcome.cont("TOOL ERROR: write_file requires 'path' and 'content'.");
                    }

                    Path file = files.resolveExistingPath(projectRoot, relativePath);
                    String normalizedRel = projectRoot.relativize(file).toString().replace('\\', '/');
                    String title = "Write " + normalizedRel;

                    boolean existed = Files.exists(file);
                    if (existed && !isFileRead(file)) {
                        callback.onToolEvent("write_file", title, "Refused to overwrite unread file", false);
                        return ToolOutcome.cont("TOOL ERROR: Refusing to overwrite unread file " + normalizedRel
                                + ". Call read_file or edit_file instead.");
                    }

                    String previousContent = existed ? Files.readString(file, StandardCharsets.UTF_8) : "";
                    callback.onStatus("Waiting for approval: " + title);
                    boolean approved = callback.requestFileApproval(normalizedRel, reason, previousContent, content);
                    if (!approved) {
                        callback.onToolEvent("write_file", title, "Declined by user", false);
                        return ToolOutcome.cont("TOOL RESULT: write_file on " + normalizedRel + " was rejected by user.");
                    }

                    writeFile(file, content, callback);
                    markFileRead(turnEpoch, file);
                    evictOlderFileReads(turnEpoch, normalizedRel);
                    callback.onToolEvent("write_file", title, reason, true);
                    return ToolOutcome.cont("TOOL RESULT: write_file successful on " + normalizedRel + ".");
                }

                case "run_command": {
                    String command = OpenAiClient.getString(args, "command");
                    String cwdRel = OpenAiClient.getString(args, "cwd");
                    if (cwdRel.isBlank()) {
                        cwdRel = ".";
                    }
                    int timeoutSec = getInt(args, "timeout_seconds", 120);
                    String reason = OpenAiClient.getString(args, "reason");
                    if (reason.isBlank()) {
                        reason = "Run command: " + command;
                    }
                    if (command.isBlank()) {
                        return ToolOutcome.cont("TOOL ERROR: run_command requires a non-empty 'command'.");
                    }

                    Path workDir = files.resolvePath(projectRoot, cwdRel);
                    String title = "Run: " + command;
                    callback.onStatus("Waiting for approval: " + title);
                    boolean approved = callback.requestCommandApproval(command, cwdRel, reason);
                    if (!approved) {
                        callback.onToolEvent("run_command", title, "Declined by user", false);
                        return ToolOutcome.cont("TOOL RESULT: run_command rejected by user.");
                    }

                    callback.onStatus("Running: " + command);
                    callback.onToolStarted("run_command", title);
                    CommandRunner.ExecutionOutcome exec = commandRunner.run(
                            workDir, command, timeoutSec,
                            () -> callback.isCancelled() || currentEpoch() != turnEpoch,
                            chunk -> callback.onToolOutput("run_command", chunk));
                    boolean ok = exec.exitCode() == 0 && !exec.timedOut();
                    callback.onToolEvent("run_command", title,
                            "Exit " + exec.exitCode() + (exec.timedOut() ? " (TIMED OUT)" : "") + "\n" + summarizeLines(exec.output(), 20),
                            ok);
                    return ToolOutcome.cont("TOOL RESULT (run_command '" + command + "'):\n"
                            + "Exit code: " + exec.exitCode()
                            + (exec.timedOut() ? " (TIMED OUT)" : "")
                            + "\nOutput:\n" + exec.output());
                }

                case "finish": {
                    String message = OpenAiClient.getString(args, "message");
                    callback.onAssistantMessage(message.isBlank() ? "Task completed." : message);
                    return ToolOutcome.stop();
                }

                default:
                    return ToolOutcome.cont("TOOL ERROR: Unknown action '" + toolName
                            + "'. Use search_files, list_files, read_file, edit_file, write_file, run_command, or finish.");
            }
        } catch (IllegalArgumentException | SecurityException | IOException recoverable) {
            callback.onToolEvent(toolName, toolName, recoverable.getMessage(), false);
            return ToolOutcome.cont("TOOL ERROR (" + toolName + "): " + recoverable.getMessage());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Command interrupted.");
        }
    }

    private void writeFile(Path file, String content, AgentCallback callback) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
        callback.onFileWritten(file);
    }

    private void autoAttachFile(long turnEpoch, String rawPath, StringBuilder attachedContext) {
        if (rawPath == null || rawPath.isBlank()) {
            return;
        }
        try {
            Path file = files.resolveExistingPath(projectRoot, rawPath);
            if (Files.exists(file) && Files.isRegularFile(file) && !isFileRead(file)) {
                String rel = projectRoot.relativize(file).toString().replace('\\', '/');
                String content = Files.readString(file, StandardCharsets.UTF_8);
                markFileRead(turnEpoch, file);
                attachedContext.append("\n--- ATTACHED FILE: ")
                        .append(rel)
                        .append(" ---\n")
                        .append(files.formatFileForContext(content, 0, 0))
                        .append("\n--- END OF ")
                        .append(rel)
                        .append(" ---\n");
            }
        } catch (Exception ignored) {
        }
    }

    private void summarizeOnStepLimit(long turnEpoch, LlmClient llm, String modelName, AgentCallback callback) {
        try {
            appendMessage(turnEpoch, contextManager.createMessage(
                    "user",
                    "Step limit reached for this turn. Summarize concisely what you completed so far and what remains."));
            List<JsonObject> requestMessages = prepareMessagesForLlm(turnEpoch);
            LlmClient.LlmResponse finalResp = llm.complete(
                    modelName, requestMessages, null,
                    () -> callback.isCancelled() || currentEpoch() != turnEpoch);
            String raw = finalResp.content() == null ? "" : finalResp.content();
            JsonObject action = tryParseActionJson(cleanJson(raw));
            String summary = action != null ? OpenAiClient.getString(action, "message") : stripThinkBlock(raw);
            if (!summary.isBlank()) {
                callback.onAssistantMessage(summary);
                callback.onStatus("Ready");
                return;
            }
        } catch (Exception ignored) {
        }
        callback.onAssistantMessage("Step limit reached for this turn. Reply 'continue' to keep going.");
        callback.onStatus("Ready");
    }

    private long currentEpoch() {
        synchronized (stateLock) {
            return stateEpoch;
        }
    }

    private int getMessageCount() {
        synchronized (stateLock) {
            return messages.size();
        }
    }

    private void appendMessage(long turnEpoch, JsonObject message) {
        synchronized (stateLock) {
            if (stateEpoch != turnEpoch) {
                throw new CancellationException("Session changed.");
            }
            messages.add(message);
        }
    }

    private List<JsonObject> prepareMessagesForLlm(long turnEpoch) {
        synchronized (stateLock) {
            if (stateEpoch != turnEpoch) {
                throw new CancellationException("Session changed.");
            }
            contextManager.compactIfNeeded(messages);
            List<JsonObject> snapshot = new ArrayList<>(messages.size());
            for (JsonObject msg : messages) {
                snapshot.add(msg.deepCopy());
            }
            return snapshot;
        }
    }

    private void evictOlderFileReads(long turnEpoch, String normalizedRel) {
        synchronized (stateLock) {
            if (stateEpoch != turnEpoch) {
                throw new CancellationException("Session changed.");
            }
            contextManager.evictOlderFileReads(messages, normalizedRel);
        }
    }

    private void markFileRead(long turnEpoch, Path file) {
        synchronized (stateLock) {
            if (stateEpoch != turnEpoch) {
                throw new CancellationException("Session changed.");
            }
            readFiles.add(file);
        }
    }

    private boolean isFileRead(Path file) {
        synchronized (stateLock) {
            return readFiles.contains(file);
        }
    }

    private static int getInt(JsonObject obj, String key, int defaultVal) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultVal;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception ignored) {
            return defaultVal;
        }
    }

    private static String summarizeLines(String text, int maxLines) {
        if (text == null || text.isBlank()) {
            return "(empty)";
        }
        String[] lines = text.split("\r?\n");
        if (lines.length <= maxLines) {
            return text.trim();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < maxLines; i++) {
            sb.append(lines[i]).append("\n");
        }
        sb.append("... (").append(lines.length - maxLines).append(" more lines)");
        return sb.toString().trim();
    }

    record ParsedToolCall(String name, JsonObject args) {
    }

    record BracketedToolCalls(String preamble, List<ParsedToolCall> calls) {
    }

    static BracketedToolCalls parseBracketedToolCalls(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        List<ParsedToolCall> calls = new ArrayList<>();
        StringBuilder preamble = new StringBuilder();
        int len = text.length();
        int cursor = 0;

        while (cursor < len) {
            int marker = indexOfIgnoreCase(text, "[Tool Call:", cursor);
            if (marker < 0) {
                preamble.append(text, cursor, len);
                break;
            }

            int pos = marker + "[Tool Call:".length();
            while (pos < len && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
            int nameStart = pos;
            while (pos < len && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
                pos++;
            }
            String toolName = text.substring(nameStart, pos);
            while (pos < len && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }

            if (toolName.isEmpty() || pos >= len || text.charAt(pos) != '(') {
                preamble.append(text, cursor, marker + 1);
                cursor = marker + 1;
                continue;
            }
            pos++; // skip '('
            while (pos < len && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }

            if (pos >= len || text.charAt(pos) != '{') {
                preamble.append(text, cursor, marker + 1);
                cursor = marker + 1;
                continue;
            }

            int jsonEnd = findMatchingJsonObjectEnd(text, pos);
            if (jsonEnd < 0) {
                preamble.append(text, cursor, marker + 1);
                cursor = marker + 1;
                continue;
            }

            String jsonStr = text.substring(pos, jsonEnd + 1);
            JsonObject argsObj;
            try {
                JsonElement parsed = JsonParser.parseString(jsonStr);
                if (!parsed.isJsonObject()) {
                    preamble.append(text, cursor, marker + 1);
                    cursor = marker + 1;
                    continue;
                }
                argsObj = parsed.getAsJsonObject();
            } catch (Exception ignored) {
                preamble.append(text, cursor, marker + 1);
                cursor = marker + 1;
                continue;
            }

            int afterJson = jsonEnd + 1;
            while (afterJson < len && Character.isWhitespace(text.charAt(afterJson))) {
                afterJson++;
            }
            if (afterJson >= len || text.charAt(afterJson) != ')') {
                preamble.append(text, cursor, marker + 1);
                cursor = marker + 1;
                continue;
            }
            afterJson++; // skip ')'
            while (afterJson < len && Character.isWhitespace(text.charAt(afterJson))) {
                afterJson++;
            }
            if (afterJson < len && text.charAt(afterJson) == ']') {
                afterJson++; // skip ']'
            }

            preamble.append(text, cursor, marker);
            calls.add(new ParsedToolCall(toolName, argsObj));
            cursor = afterJson;
        }

        if (calls.isEmpty()) {
            return null;
        }
        return new BracketedToolCalls(preamble.toString().trim(), calls);
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int fromIndex) {
        int max = haystack.length() - needle.length();
        for (int i = Math.max(0, fromIndex); i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    private static int findMatchingJsonObjectEnd(String text, int openBraceIdx) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = openBraceIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private static JsonObject tryParseActionJson(String candidate) {
        if (candidate == null || !candidate.startsWith("{") || !candidate.endsWith("}")) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(candidate);
            if (parsed.isJsonObject()) {
                JsonObject obj = parsed.getAsJsonObject();
                if (obj.has("action") && obj.get("action").isJsonPrimitive()) {
                    return obj;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static String stripThinkBlock(String response) {
        if (response == null) {
            return "";
        }
        String result = response.trim();
        int thinkEnd = result.indexOf("</think>");
        if (thinkEnd >= 0) {
            result = result.substring(thinkEnd + 8).trim();
        }
        return result;
    }

    static String cleanJson(String response) {
        String result = stripThinkBlock(response);
        if (result.startsWith("```json")) {
            result = result.substring(7);
        } else if (result.startsWith("```")) {
            result = result.substring(3);
        }
        if (result.endsWith("```")) {
            result = result.substring(0, result.length() - 3);
        }
        result = result.trim();
        int firstBrace = result.indexOf('{');
        int lastBrace = result.lastIndexOf('}');
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            result = result.substring(firstBrace, lastBrace + 1);
        }
        return result.trim();
    }

    private static JsonArray buildToolDefinitions() {
        JsonArray tools = new JsonArray();

        Map<String, JsonObject> searchProps = new LinkedHashMap<>();
        searchProps.put("query", prop("string", "Plain text or regex pattern to search for"));
        searchProps.put("path", prop("string", "Relative directory to search in (default '.')"));
        tools.add(toolSpec("search_files", "Fast text or regex search across the project or a subdirectory.", searchProps, List.of("query")));

        Map<String, JsonObject> listProps = new LinkedHashMap<>();
        listProps.put("path", prop("string", "Relative directory path (default '.')"));
        tools.add(toolSpec("list_files", "List source files in a directory.", listProps, List.of()));

        Map<String, JsonObject> readProps = new LinkedHashMap<>();
        readProps.put("path", prop("string", "Relative path to the file"));
        readProps.put("start_line", prop("integer", "Optional 1-based start line"));
        readProps.put("end_line", prop("integer", "Optional 1-based inclusive end line"));
        tools.add(toolSpec("read_file", "Read a file's contents with line numbers.", readProps, List.of("path")));

        JsonObject changeItem = new JsonObject();
        changeItem.addProperty("type", "object");
        JsonObject changeProps = new JsonObject();
        changeProps.add("old_text", prop("string", "Exact existing text without line number prefixes"));
        changeProps.add("new_text", prop("string", "Replacement text"));
        changeItem.add("properties", changeProps);
        JsonArray changeReq = new JsonArray();
        changeReq.add("old_text");
        changeReq.add("new_text");
        changeItem.add("required", changeReq);

        JsonObject changesArray = new JsonObject();
        changesArray.addProperty("type", "array");
        changesArray.addProperty("description", "Multiple ordered replacements in the same file");
        changesArray.add("items", changeItem);

        Map<String, JsonObject> editProps = new LinkedHashMap<>();
        editProps.put("path", prop("string", "Relative path to the file"));
        editProps.put("reason", prop("string", "Short explanation of why this edit is needed"));
        editProps.put("old_text", prop("string", "Exact existing text for a single edit"));
        editProps.put("new_text", prop("string", "Replacement text for a single edit"));
        editProps.put("changes", changesArray);
        tools.add(toolSpec("edit_file", "Modify an existing file by replacing exact code blocks. Requires user approval.", editProps, List.of("path")));

        Map<String, JsonObject> writeProps = new LinkedHashMap<>();
        writeProps.put("path", prop("string", "Relative path to the file"));
        writeProps.put("content", prop("string", "Complete file content"));
        writeProps.put("reason", prop("string", "Short explanation of why this write is needed"));
        tools.add(toolSpec("write_file", "Create a new file or overwrite an entire small file. Requires user approval.", writeProps, List.of("path", "content")));

        Map<String, JsonObject> runProps = new LinkedHashMap<>();
        boolean win = isWindowsHost();
        runProps.put("command", prop("string", win
                ? "Windows cmd.exe command to execute (do NOT use Unix commands like ls, grep, cat, head, tail, or rm -rf)"
                : "POSIX sh command to execute"));
        runProps.put("cwd", prop("string", "Optional relative working directory (default '.')"));
        runProps.put("timeout_seconds", prop("integer", "Optional timeout in seconds (default 120)"));
        runProps.put("reason", prop("string", "Short explanation of why this command is needed"));
        tools.add(toolSpec("run_command", win
                ? "Run a Windows cmd.exe shell command inside the workspace (e.g., mvn test-compile, mvn test, git status, dir). Never use Unix-only commands."
                : "Run a POSIX sh shell command inside the workspace (e.g., mvn test-compile, mvn test, git diff).",
                runProps, List.of("command")));

        Map<String, JsonObject> finishProps = new LinkedHashMap<>();
        finishProps.put("message", prop("string", "Clear summary of all changes and findings"));
        tools.add(toolSpec("finish", "Complete the task and present a clear summary to the user.", finishProps, List.of("message")));

        return tools;
    }

    private static JsonObject toolSpec(
            String name,
            String description,
            Map<String, JsonObject> properties,
            List<String> required) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "function");
        JsonObject fn = new JsonObject();
        fn.addProperty("name", name);
        fn.addProperty("description", description);
        JsonObject params = new JsonObject();
        params.addProperty("type", "object");
        JsonObject propsObj = new JsonObject();
        for (Map.Entry<String, JsonObject> entry : properties.entrySet()) {
            propsObj.add(entry.getKey(), entry.getValue());
        }
        params.add("properties", propsObj);
        if (!required.isEmpty()) {
            JsonArray reqArr = new JsonArray();
            for (String r : required) {
                reqArr.add(r);
            }
            params.add("required", reqArr);
        }
        fn.add("parameters", params);
        root.add("function", fn);
        return root;
    }

    private static JsonObject prop(String type, String description) {
        JsonObject p = new JsonObject();
        p.addProperty("type", type);
        p.addProperty("description", description);
        return p;
    }
}
