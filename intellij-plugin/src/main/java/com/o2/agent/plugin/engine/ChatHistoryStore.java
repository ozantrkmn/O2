package com.o2.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Persists per-project chat sessions (UI transcript + LLM history) as JSON files.
 */
public final class ChatHistoryStore {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    public enum ItemKind {
        USER,
        ASSISTANT,
        THOUGHT,
        TOOL,
        ERROR
    }

    public record TranscriptItem(
            ItemKind kind,
            String title,
            String text,
            boolean success) {
    }

    public record ChatSummary(
            String id,
            String title,
            String model,
            long createdAtMs,
            long updatedAtMs,
            int messageCount) {
    }

    public static final class ChatSession {
        public final String id;
        public String title;
        public String model;
        public long createdAtMs;
        public long updatedAtMs;
        public final List<TranscriptItem> transcript = new ArrayList<>();
        public final List<JsonObject> llmMessages = new ArrayList<>();
        public final List<String> readFiles = new ArrayList<>();

        public ChatSession(String id, String title, String model, long createdAtMs, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.model = model;
            this.createdAtMs = createdAtMs;
            this.updatedAtMs = updatedAtMs;
        }

        public static ChatSession createNew(String model) {
            long now = System.currentTimeMillis();
            return new ChatSession(UUID.randomUUID().toString(), "New Chat", model == null ? "" : model, now, now);
        }

        public int userAndAssistantCount() {
            int count = 0;
            for (TranscriptItem item : transcript) {
                if (item.kind() == ItemKind.USER || item.kind() == ItemKind.ASSISTANT) {
                    count++;
                }
            }
            return count;
        }
    }

    private final Path storageDir;

    public ChatHistoryStore(Path storageDir) {
        this.storageDir = storageDir.toAbsolutePath().normalize();
    }

    public static Path projectStorageDir(Path baseConfigDir, Path projectRoot) {
        String key = projectRoot.toAbsolutePath().normalize().toString().toLowerCase();
        String hash = sha256Short(key);
        return baseConfigDir.resolve("o2-agent").resolve("chats").resolve(hash);
    }

    public synchronized List<ChatSummary> listChats() {
        List<ChatSummary> summaries = new ArrayList<>();
        if (!Files.isDirectory(storageDir)) {
            return summaries;
        }
        try (Stream<Path> files = Files.list(storageDir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .forEach(p -> {
                        try {
                            ChatSession session = readSessionFile(p);
                            if (session != null) {
                                summaries.add(new ChatSummary(
                                        session.id,
                                        session.title,
                                        session.model,
                                        session.createdAtMs,
                                        session.updatedAtMs,
                                        session.userAndAssistantCount()
                                ));
                            }
                        } catch (Exception ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
        summaries.sort(Comparator.comparingLong(ChatSummary::updatedAtMs).reversed());
        return summaries;
    }

    public synchronized ChatSession loadChat(String chatId) throws IOException {
        Path file = chatFile(chatId);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        return readSessionFile(file);
    }

    public synchronized void saveChat(ChatSession session) throws IOException {
        if (session == null || session.id == null || session.id.isBlank()) {
            return;
        }
        Files.createDirectories(storageDir);
        JsonObject root = new JsonObject();
        root.addProperty("id", session.id);
        root.addProperty("title", session.title == null || session.title.isBlank() ? "Untitled Chat" : session.title);
        root.addProperty("model", session.model == null ? "" : session.model);
        root.addProperty("createdAtMs", session.createdAtMs);
        root.addProperty("updatedAtMs", session.updatedAtMs);

        JsonArray transcriptArr = new JsonArray();
        for (TranscriptItem item : session.transcript) {
            JsonObject obj = new JsonObject();
            obj.addProperty("kind", item.kind().name());
            obj.addProperty("title", item.title() == null ? "" : item.title());
            obj.addProperty("text", item.text() == null ? "" : item.text());
            obj.addProperty("success", item.success());
            transcriptArr.add(obj);
        }
        root.add("transcript", transcriptArr);

        JsonArray llmArr = new JsonArray();
        for (JsonObject msg : session.llmMessages) {
            llmArr.add(msg.deepCopy());
        }
        root.add("llmMessages", llmArr);

        JsonArray readArr = new JsonArray();
        for (String rel : session.readFiles) {
            readArr.add(rel);
        }
        root.add("readFiles", readArr);

        Path target = chatFile(session.id);
        Path tmp = storageDir.resolve(sanitizeId(session.id) + ".tmp");
        Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public synchronized void renameChat(String chatId, String newTitle) throws IOException {
        ChatSession session = loadChat(chatId);
        if (session == null) {
            return;
        }
        String trimmed = newTitle == null ? "" : newTitle.trim();
        if (!trimmed.isEmpty()) {
            session.title = trimmed;
            saveChat(session);
        }
    }

    public synchronized boolean deleteChat(String chatId) throws IOException {
        return Files.deleteIfExists(chatFile(chatId));
    }

    public static String deriveTitle(String firstUserPrompt) {
        if (firstUserPrompt == null || firstUserPrompt.isBlank()) {
            return "New Chat";
        }
        String singleLine = firstUserPrompt.trim().replaceAll("\\s+", " ");
        if (singleLine.length() <= 54) {
            return singleLine;
        }
        return singleLine.substring(0, 51).trim() + "...";
    }

    private ChatSession readSessionFile(Path file) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            return null;
        }
        JsonElement parsed = JsonParser.parseString(raw);
        if (!parsed.isJsonObject()) {
            return null;
        }
        JsonObject root = parsed.getAsJsonObject();
        String id = OpenAiClient.getString(root, "id");
        if (id.isBlank()) {
            return null;
        }
        String title = OpenAiClient.getString(root, "title");
        if (title.isBlank()) {
            title = "Untitled Chat";
        }
        String model = OpenAiClient.getString(root, "model");
        long created = root.has("createdAtMs") ? root.get("createdAtMs").getAsLong() : 0L;
        long updated = root.has("updatedAtMs") ? root.get("updatedAtMs").getAsLong() : created;

        ChatSession session = new ChatSession(id, title, model, created, updated);

        if (root.has("transcript") && root.get("transcript").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("transcript")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();
                ItemKind kind;
                try {
                    kind = ItemKind.valueOf(OpenAiClient.getString(obj, "kind"));
                } catch (Exception ignored) {
                    continue;
                }
                String itemTitle = OpenAiClient.getString(obj, "title");
                String itemText = OpenAiClient.getString(obj, "text");
                boolean success = !obj.has("success") || obj.get("success").getAsBoolean();
                session.transcript.add(new TranscriptItem(kind, itemTitle, itemText, success));
            }
        }

        if (root.has("llmMessages") && root.get("llmMessages").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("llmMessages")) {
                if (el.isJsonObject()) {
                    session.llmMessages.add(el.getAsJsonObject().deepCopy());
                }
            }
        }

        if (root.has("readFiles") && root.get("readFiles").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("readFiles")) {
                if (el.isJsonPrimitive()) {
                    session.readFiles.add(el.getAsString());
                }
            }
        }

        return session;
    }

    private Path chatFile(String chatId) {
        String safe = sanitizeId(chatId);
        Path resolved = storageDir.resolve(safe + ".json").normalize();
        if (!resolved.startsWith(storageDir)) {
            throw new SecurityException("Invalid chat id: " + chatId);
        }
        return resolved;
    }

    private static String sanitizeId(String id) {
        String cleaned = (id == null ? "" : id).replaceAll("[^A-Za-z0-9_-]", "_");
        return cleaned.isEmpty() ? "chat" : cleaned;
    }

    private static String sha256Short(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
