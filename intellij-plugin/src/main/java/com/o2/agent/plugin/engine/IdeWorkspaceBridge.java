package com.o2.agent.plugin.engine;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Pure-Java bridge between {@link StandaloneCodingAgent} and IntelliJ IDEA's live editor,
 * Document/Undo system, and code-analysis diagnostics. Unit tests use {@link #NOOP} or a stub.
 */
public interface IdeWorkspaceBridge {

    IdeWorkspaceBridge NOOP = new IdeWorkspaceBridge() {
    };

    record ActiveEditorContext(
            String relativePath,
            int caretLine,
            int selectionStartLine,
            int selectionEndLine,
            String selectedText) {

        public boolean hasSelection() {
            return selectedText != null && !selectedText.isBlank();
        }
    }

    record DiagnosticItem(
            String relativePath,
            int line,
            String severity,
            String message) {
    }

    /**
     * Returns lightweight metadata for the currently focused editor inside the project, or {@code null}.
     */
    default ActiveEditorContext getActiveEditorContext() {
        return null;
    }

    /**
     * Returns the live in-memory IDE Document text for {@code file} if cached/open, or {@code null}
     * to fall back to reading from disk.
     */
    default String readLiveFileContent(Path file) {
        return null;
    }

    /**
     * Writes {@code content} to {@code file} through IntelliJ's {@code WriteCommandAction} / {@code Document}
     * API so {@code Ctrl+Z} undo and unsaved buffers stay consistent.
     *
     * @return {@code true} if written via the IDE, or {@code false} to fall back to direct disk I/O.
     */
    default boolean writeFileContent(Path file, String content, String description) throws IOException {
        return false;
    }

    /**
     * Returns live IDE compiler/inspection diagnostics for {@code targetFile}, or for all currently open
     * project files when {@code targetFile} is {@code null}.
     */
    default List<DiagnosticItem> getDiagnostics(Path targetFile, boolean includeWarnings) {
        return List.of();
    }
}
