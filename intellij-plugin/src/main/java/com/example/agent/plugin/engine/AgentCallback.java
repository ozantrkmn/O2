package com.example.agent.plugin.engine;

import java.nio.file.Path;

public interface AgentCallback {

    void onStatus(String status);

    void onThought(String thought);

    void onToolEvent(String toolName, String title, String detail, boolean success);

    void onAssistantMessage(String message);

    void onError(String errorMessage);

    boolean requestFileApproval(String relativePath, String reason, String beforeContent, String afterContent);

    boolean requestCommandApproval(String command, String cwd, String reason);

    void onFileWritten(Path file);

    boolean isCancelled();
}
