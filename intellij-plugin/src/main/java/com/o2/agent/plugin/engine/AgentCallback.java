package com.o2.agent.plugin.engine;

import java.nio.file.Path;

public interface AgentCallback {

    void onStatus(String status);

    void onThought(String thought);

    default void onStreamStarted() {
    }

    default void onReasoningDelta(String delta) {
    }

    default void onContentDelta(String delta) {
    }

    default void onReasoningComplete(String reasoning, long durationMs) {
    }

    default void onStreamFinished() {
    }

    default void onToolStarted(String toolName, String title) {
    }

    default void onToolOutput(String toolName, String chunk) {
    }

    void onToolEvent(String toolName, String title, String detail, boolean success);

    void onAssistantMessage(String message);

    void onError(String errorMessage);

    boolean requestFileApproval(String relativePath, String reason, String beforeContent, String afterContent);

    boolean requestCommandApproval(String command, String cwd, String reason);

    void onFileWritten(Path file);

    boolean isCancelled();
}
