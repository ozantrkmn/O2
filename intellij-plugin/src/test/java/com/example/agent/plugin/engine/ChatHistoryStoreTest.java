package com.example.agent.plugin.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatHistoryStoreTest {

    @Test
    void saveListLoadRenameDeleteChats(@TempDir Path tempDir) throws Exception {
        ChatHistoryStore store = new ChatHistoryStore(tempDir.resolve("chats"));
        ContextManager cm = new ContextManager();

        ChatHistoryStore.ChatSession older = new ChatHistoryStore.ChatSession(
                "chat-1", "Old Task", "gpt-4o-mini", 1000L, 2000L);
        older.transcript.add(new ChatHistoryStore.TranscriptItem(
                ChatHistoryStore.ItemKind.USER, "You", "Hello old", true));
        older.transcript.add(new ChatHistoryStore.TranscriptItem(
                ChatHistoryStore.ItemKind.ASSISTANT, "O2", "Hi old", true));
        older.llmMessages.add(cm.createMessage("system", "sys"));
        older.llmMessages.add(cm.createMessage("user", "Hello old"));
        older.llmMessages.add(cm.createMessage("assistant", "Hi old"));
        older.readFiles.add("pom.xml");

        ChatHistoryStore.ChatSession newer = new ChatHistoryStore.ChatSession(
                "chat-2", "New Task", "gpt-4o", 3000L, 5000L);
        newer.transcript.add(new ChatHistoryStore.TranscriptItem(
                ChatHistoryStore.ItemKind.USER, "You", "Check security", true));

        store.saveChat(older);
        store.saveChat(newer);

        List<ChatHistoryStore.ChatSummary> list = store.listChats();
        assertEquals(2, list.size());
        assertEquals("chat-2", list.get(0).id(), "Most recently updated chat must appear first");
        assertEquals("chat-1", list.get(1).id());
        assertEquals(2, list.get(1).messageCount());

        ChatHistoryStore.ChatSession reloaded = store.loadChat("chat-1");
        assertNotNull(reloaded);
        assertEquals("Old Task", reloaded.title);
        assertEquals("gpt-4o-mini", reloaded.model);
        assertEquals(2, reloaded.transcript.size());
        assertEquals(3, reloaded.llmMessages.size());
        assertEquals(List.of("pom.xml"), reloaded.readFiles);

        store.renameChat("chat-1", "Renamed Task");
        assertEquals("Renamed Task", store.loadChat("chat-1").title);

        assertTrue(store.deleteChat("chat-2"));
        assertEquals(1, store.listChats().size());
        assertNull(store.loadChat("chat-2"));
    }

    @Test
    void agentRestoresSavedSessionAndContinuesConversation(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("App.java"), "class App {}\n", StandardCharsets.UTF_8);

        ChatHistoryStore store = new ChatHistoryStore(tempDir.resolve("store"));
        ContextManager cm = new ContextManager();

        ChatHistoryStore.ChatSession saved = new ChatHistoryStore.ChatSession(
                "chat-resume", "Resume Test", "gpt-4o", 1000L, 2000L);
        saved.llmMessages.add(cm.createMessage("system", "sys"));
        saved.llmMessages.add(cm.createMessage("user", "Previous question"));
        saved.llmMessages.add(cm.createMessage("assistant", "Previous answer"));
        saved.readFiles.add("App.java");
        store.saveChat(saved);

        ChatHistoryStore.ChatSession loaded = store.loadChat("chat-resume");
        StandaloneCodingAgent agent = new StandaloneCodingAgent(tempDir);
        agent.restoreState(loaded.llmMessages, loaded.readFiles);

        List<JsonObject> capturedMessages = new ArrayList<>();
        LlmClient stub = new LlmClient() {
            @Override public List<String> listAvailableModels() { return List.of("gpt-4o"); }
            @Override public LlmResponse complete(String model, List<JsonObject> messages, JsonArray tools, java.util.function.BooleanSupplier cancelled) {
                capturedMessages.addAll(messages);
                JsonObject msg = new JsonObject();
                msg.addProperty("role", "assistant");
                msg.addProperty("content", "Continued answer");
                return new LlmResponse("Continued answer", List.of(), msg);
            }
        };

        List<String> replies = new ArrayList<>();
        agent.runTurn(stub, "gpt-4o", "Follow-up question", List.of(), new AgentCallback() {
            @Override public void onStatus(String s) {}
            @Override public void onThought(String t) {}
            @Override public void onToolEvent(String n, String ti, String d, boolean ok) {}
            @Override public void onAssistantMessage(String m) { replies.add(m); }
            @Override public void onError(String e) { fail(e); }
            @Override public boolean requestFileApproval(String r, String re, String b, String a) { return false; }
            @Override public boolean requestCommandApproval(String c, String cw, String re) { return false; }
            @Override public void onFileWritten(Path f) {}
            @Override public boolean isCancelled() { return false; }
        });

        assertEquals(List.of("Continued answer"), replies);
        assertEquals(4, capturedMessages.size(), "System + prior user + prior assistant + new user");
        assertEquals("Previous question", OpenAiClient.getString(capturedMessages.get(1), "content"));
        assertTrue(OpenAiClient.getString(capturedMessages.get(3), "content").contains("Follow-up question"));
        assertEquals(List.of("App.java"), agent.exportReadFiles());
    }

    @Test
    void deriveTitleNormalizesWhitespaceAndTruncatesLongPrompts() {
        assertEquals("New Chat", ChatHistoryStore.deriveTitle("   "));
        assertEquals("Fix NPE in BoardingCard", ChatHistoryStore.deriveTitle("  Fix NPE\nin   BoardingCard "));
        String longPrompt = "A".repeat(100);
        String derived = ChatHistoryStore.deriveTitle(longPrompt);
        assertEquals(54, derived.length());
        assertTrue(derived.endsWith("..."));
    }
}
