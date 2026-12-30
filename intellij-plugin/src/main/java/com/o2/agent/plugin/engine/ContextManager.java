package com.o2.agent.plugin.engine;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ContextManager {

    public static final int DEFAULT_MAX_CONTEXT_CHARS = 180_000;
    public static final int MAX_SINGLE_TOOL_OUTPUT_CHARS = 48_000;
    static final String SUMMARY_HEADER = "[CONVERSATION SUMMARY — earlier turns compacted to fit context budget]";

    private static final int KEEP_RECENT_MESSAGES = 8;
    private static final int COMPACTED_PREVIEW_CHARS = 600;
    private static final int RECENT_TOOL_FALLBACK_CHARS = 8_000;
    private static final int MAX_SUMMARY_CHARS = 3_000;
    private static final int MAX_FOLLOW_UPS = 5;
    private static final int MAX_NOTES = 5;
    private static final int MAX_TRACKED_FILES = 20;

    private static final Pattern READ_FILE_PATTERN = Pattern.compile("TOOL RESULT \\(read_file '([^']+)'\\):");
    private static final Pattern MODIFIED_FILE_PATTERN = Pattern.compile("TOOL RESULT: (?:edit_file|write_file) successful on ([^\\s]+?)\\.");

    private final int maxContextChars;

    public ContextManager() {
        this(DEFAULT_MAX_CONTEXT_CHARS);
    }

    public ContextManager(int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }

    public JsonObject createMessage(String role, String content) {
        JsonObject node = new JsonObject();
        node.addProperty("role", role);
        node.addProperty("content", content == null ? "" : content);
        return node;
    }

    public JsonObject createToolMessage(String toolCallId, String toolName, String content) {
        JsonObject node = new JsonObject();
        node.addProperty("role", "tool");
        node.addProperty("tool_call_id", toolCallId);
        node.addProperty("name", toolName);
        node.addProperty("content", content == null ? "" : content);
        return node;
    }

    public void evictOlderFileReads(List<JsonObject> messages, String normalizedRel) {
        String prefix = "TOOL RESULT (read_file '" + normalizedRel + "'):";
        for (JsonObject msg : messages) {
            String role = OpenAiClient.getString(msg, "role");
            String content = OpenAiClient.getString(msg, "content");
            if (("user".equals(role) || "tool".equals(role)) && content.startsWith(prefix)) {
                msg.addProperty("content", prefix + "\n[Outdated file read omitted because a newer read or edit of '"
                        + normalizedRel + "' occurred later in the conversation]");
            }
        }
    }

    public int estimateTotalChars(List<JsonObject> messages) {
        int total = 0;
        for (JsonObject msg : messages) {
            total += msg.toString().length();
        }
        return total;
    }

    public void compactIfNeeded(List<JsonObject> messages) {
        int singleToolLimit = Math.min(MAX_SINGLE_TOOL_OUTPUT_CHARS, Math.max(2_000, maxContextChars / 2));
        for (int i = 1; i < messages.size(); i++) {
            JsonObject msg = messages.get(i);
            if (isToolOutputMessage(msg)) {
                String content = OpenAiClient.getString(msg, "content");
                if (content.length() > singleToolLimit) {
                    msg.addProperty("content", truncateHeadTail(content, singleToolLimit,
                            "tool output truncated to stay within gateway size limits"));
                }
            }
        }

        int total = estimateTotalChars(messages);
        if (total <= maxContextChars) {
            return;
        }

        int protectedStart = Math.max(1, messages.size() - KEEP_RECENT_MESSAGES);
        for (int i = 1; i < protectedStart && total > maxContextChars; i++) {
            JsonObject msg = messages.get(i);
            if (isToolOutputMessage(msg)) {
                total = shrinkMessageContent(msg, COMPACTED_PREVIEW_CHARS, total,
                        "from earlier step to stay within context budget");
            }
        }

        if (total > maxContextChars) {
            int lastIdx = messages.size() - 1;
            for (int i = protectedStart; i < messages.size() && total > maxContextChars; i++) {
                JsonObject msg = messages.get(i);
                if (isToolOutputMessage(msg)) {
                    int targetChars = (i == lastIdx)
                            ? Math.min(RECENT_TOOL_FALLBACK_CHARS, Math.max(COMPACTED_PREVIEW_CHARS, maxContextChars / 3))
                            : COMPACTED_PREVIEW_CHARS;
                    total = shrinkMessageContent(msg, targetChars, total,
                            "to stay within context budget");
                }
            }
        }

        if (total > maxContextChars) {
            int perMsgCap = Math.max(1_000, maxContextChars / Math.max(2, messages.size()));
            for (int i = 1; i < messages.size() && total > maxContextChars; i++) {
                JsonObject msg = messages.get(i);
                if (isSummaryMessage(msg)) {
                    continue;
                }
                String content = OpenAiClient.getString(msg, "content");
                if (content.length() > perMsgCap + 120) {
                    int before = content.length();
                    String shrunk = truncateHeadTail(content, perMsgCap, "truncated to stay within context budget");
                    msg.addProperty("content", shrunk);
                    total -= (before - shrunk.length());
                }
            }
        }

        if (total > maxContextChars && messages.size() > 2) {
            compactOldTurnsIntoSummary(messages);
        }
    }

    private void compactOldTurnsIntoSummary(List<JsonObject> messages) {
        int summaryBudget = Math.min(MAX_SUMMARY_CHARS, Math.max(300, maxContextChars / 4));
        boolean hasSummary = messages.size() > 1 && isSummaryMessage(messages.get(1));
        SummaryState state = hasSummary
                ? SummaryState.parse(OpenAiClient.getString(messages.get(1), "content"))
                : new SummaryState();

        int evictIndex = hasSummary ? 2 : 1;
        int minMessages = hasSummary ? 3 : 2;
        int total = estimateTotalChars(messages);

        while (total > maxContextChars && messages.size() > minMessages && evictIndex < messages.size() - 1) {
            JsonObject removed = messages.remove(evictIndex);
            state.absorb(removed);

            // Keep tool_calls / tool-response pairs consistent by removing immediately orphaned tool messages
            while (evictIndex < messages.size() - 1 && "tool".equals(OpenAiClient.getString(messages.get(evictIndex), "role"))) {
                JsonObject orphanTool = messages.remove(evictIndex);
                state.absorb(orphanTool);
            }

            String summaryText = state.render(summaryBudget);
            if (!hasSummary) {
                messages.add(1, createMessage("user", summaryText));
                hasSummary = true;
                evictIndex = 2;
                minMessages = 3;
            } else {
                messages.get(1).addProperty("content", summaryText);
            }
            total = estimateTotalChars(messages);
        }

        // Last-resort trim if the remaining messages still barely exceed maxContextChars
        if (total > maxContextChars && hasSummary && messages.size() > 1) {
            int excess = total - maxContextChars;
            String currentSummary = OpenAiClient.getString(messages.get(1), "content");
            int target = Math.max(180, currentSummary.length() - excess - 40);
            if (target < currentSummary.length()) {
                messages.get(1).addProperty("content", state.render(target));
            }
        }
    }

    private static boolean isSummaryMessage(JsonObject msg) {
        return "user".equals(OpenAiClient.getString(msg, "role"))
                && OpenAiClient.getString(msg, "content").startsWith(SUMMARY_HEADER);
    }

    private boolean isToolOutputMessage(JsonObject msg) {
        String role = OpenAiClient.getString(msg, "role");
        String content = OpenAiClient.getString(msg, "content");
        return "tool".equals(role)
                || ("user".equals(role) && (content.startsWith("TOOL RESULT") || content.startsWith("TOOL ERROR")));
    }

    private int shrinkMessageContent(JsonObject msg, int maxChars, int currentTotal, String reason) {
        String content = OpenAiClient.getString(msg, "content");
        if (content.length() <= maxChars + 120) {
            return currentTotal;
        }
        int saved = content.length() - maxChars;
        String compacted = content.substring(0, maxChars)
                + "\n... [Compacted " + saved + " chars " + reason + "]";
        msg.addProperty("content", compacted);
        return currentTotal - (content.length() - compacted.length());
    }

    private static String truncateHeadTail(String content, int maxChars, String reason) {
        if (content.length() <= maxChars) {
            return content;
        }
        int head = (maxChars * 3) / 4;
        int tail = Math.max(0, maxChars - head);
        int omitted = content.length() - head - tail;
        return content.substring(0, head)
                + "\n... [" + omitted + " chars omitted: " + reason + "] ...\n"
                + content.substring(content.length() - tail);
    }

    private static final class SummaryState {
        String originalRequest = "";
        final List<String> followUps = new ArrayList<>();
        final Set<String> modifiedFiles = new LinkedHashSet<>();
        final Set<String> inspectedFiles = new LinkedHashSet<>();
        final List<String> assistantNotes = new ArrayList<>();

        static SummaryState parse(String existing) {
            SummaryState st = new SummaryState();
            if (existing == null || existing.isBlank()) {
                return st;
            }
            String section = "";
            for (String rawLine : existing.split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith(SUMMARY_HEADER)) {
                    continue;
                }
                if (line.startsWith("Original request:")) {
                    st.originalRequest = line.substring("Original request:".length()).trim();
                    section = "";
                } else if (line.startsWith("Files modified:")) {
                    parseCsvInto(line.substring("Files modified:".length()), st.modifiedFiles);
                    section = "";
                } else if (line.startsWith("Files inspected:")) {
                    parseCsvInto(line.substring("Files inspected:".length()), st.inspectedFiles);
                    section = "";
                } else if (line.equals("Earlier follow-ups:")) {
                    section = "followUps";
                } else if (line.equals("Earlier notes:")) {
                    section = "notes";
                } else if (line.startsWith("- ")) {
                    String item = line.substring(2).trim();
                    if (!item.isEmpty()) {
                        if ("followUps".equals(section)) {
                            addBounded(st.followUps, item, MAX_FOLLOW_UPS);
                        } else if ("notes".equals(section)) {
                            addBounded(st.assistantNotes, item, MAX_NOTES);
                        }
                    }
                }
            }
            return st;
        }

        void absorb(JsonObject msg) {
            if (msg == null) {
                return;
            }
            String role = OpenAiClient.getString(msg, "role");
            String content = OpenAiClient.getString(msg, "content");
            if (content.isBlank()) {
                return;
            }

            if ("tool".equals(role) || content.startsWith("TOOL RESULT") || content.startsWith("TOOL ERROR")) {
                Matcher mod = MODIFIED_FILE_PATTERN.matcher(content);
                while (mod.find() && modifiedFiles.size() < MAX_TRACKED_FILES) {
                    modifiedFiles.add(mod.group(1));
                }
                Matcher read = READ_FILE_PATTERN.matcher(content);
                while (read.find() && inspectedFiles.size() < MAX_TRACKED_FILES) {
                    inspectedFiles.add(read.group(1));
                }
                return;
            }

            if ("user".equals(role)) {
                String extracted = extractUserPrompt(content);
                if (!extracted.isEmpty()) {
                    if (originalRequest.isEmpty()) {
                        originalRequest = extracted;
                    } else if (!extracted.equals(originalRequest)) {
                        addBounded(followUps, extracted, MAX_FOLLOW_UPS);
                    }
                }
                return;
            }

            if ("assistant".equals(role)) {
                String trimmed = content.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[Tool Call:")) {
                    return;
                }
                String note = compactSingleLine(trimmed, 180);
                if (!note.isEmpty()) {
                    addBounded(assistantNotes, note, MAX_NOTES);
                }
            }
        }

        String render(int maxChars) {
            StringBuilder sb = new StringBuilder(SUMMARY_HEADER);
            if (!originalRequest.isEmpty()) {
                appendLineWithinBudget(sb, "\nOriginal request: " + originalRequest, maxChars);
            }
            if (!modifiedFiles.isEmpty()) {
                appendLineWithinBudget(sb, "\nFiles modified: " + String.join(", ", modifiedFiles), maxChars);
            }
            if (!inspectedFiles.isEmpty()) {
                appendLineWithinBudget(sb, "\nFiles inspected: " + String.join(", ", inspectedFiles), maxChars);
            }
            appendSectionWithinBudget(sb, "\nEarlier follow-ups:", followUps, maxChars);
            appendSectionWithinBudget(sb, "\nEarlier notes:", assistantNotes, maxChars);

            String rendered = sb.toString();
            if (rendered.length() <= maxChars) {
                return rendered;
            }
            return rendered.substring(0, Math.max(0, maxChars - 3)) + "...";
        }

        private static void appendLineWithinBudget(StringBuilder sb, String line, int maxChars) {
            int remaining = maxChars - sb.length();
            if (remaining <= 16) {
                return;
            }
            if (line.length() <= remaining) {
                sb.append(line);
            } else {
                sb.append(line, 0, Math.max(0, remaining - 3)).append("...");
            }
        }

        private static void appendSectionWithinBudget(StringBuilder sb, String heading, List<String> items, int maxChars) {
            if (items.isEmpty() || sb.length() + heading.length() + 12 > maxChars) {
                return;
            }
            // Prefer most recent items when budget is tight
            List<String> selected = new ArrayList<>();
            int budget = maxChars - sb.length() - heading.length();
            for (int i = items.size() - 1; i >= 0; i--) {
                String bullet = "\n- " + items.get(i);
                if (bullet.length() <= budget) {
                    selected.add(0, bullet);
                    budget -= bullet.length();
                } else if (selected.isEmpty() && budget > 24) {
                    selected.add(0, bullet.substring(0, budget - 3) + "...");
                    break;
                } else {
                    break;
                }
            }
            if (!selected.isEmpty()) {
                sb.append(heading);
                for (String b : selected) {
                    sb.append(b);
                }
            }
        }

        private static String extractUserPrompt(String content) {
            String slice = content;
            int msgMarker = slice.indexOf("USER MESSAGE:\n");
            if (msgMarker >= 0) {
                slice = slice.substring(msgMarker + "USER MESSAGE:\n".length());
            } else {
                int taskMarker = slice.indexOf("USER TASK:\n");
                if (taskMarker >= 0) {
                    slice = slice.substring(taskMarker + "USER TASK:\n".length());
                }
            }
            int preloadedMarker = slice.indexOf("\n\nPRE-LOADED FILES");
            if (preloadedMarker >= 0) {
                slice = slice.substring(0, preloadedMarker);
            }
            return compactSingleLine(slice, 240);
        }

        private static String compactSingleLine(String text, int maxLen) {
            String single = text.trim().replaceAll("\\s+", " ");
            if (single.length() <= maxLen) {
                return single;
            }
            return single.substring(0, Math.max(0, maxLen - 3)).trim() + "...";
        }

        private static void parseCsvInto(String csv, Set<String> target) {
            for (String part : csv.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty() && target.size() < MAX_TRACKED_FILES) {
                    target.add(trimmed);
                }
            }
        }

        private static void addBounded(List<String> list, String item, int max) {
            if (list.contains(item)) {
                return;
            }
            if (list.size() >= max) {
                list.remove(0);
            }
            list.add(item);
        }
    }
}
