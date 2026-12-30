package com.o2.agent.plugin.ui;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.o2.agent.plugin.engine.IdeWorkspaceBridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * IntelliJ Platform implementation of {@link IdeWorkspaceBridge}.
 * Provides active editor/selection context, live Document reads, {@link WriteCommandAction} undo-safe
 * writes, and live {@link HighlightInfo} compiler/inspection diagnostics.
 */
public final class IntelliJIdeBridge implements IdeWorkspaceBridge {

    private static final int MAX_SELECTION_CHARS = 4_000;
    private static final int MAX_DIAGNOSTIC_ITEMS = 50;

    private final Project project;
    private final Path projectRoot;

    public IntelliJIdeBridge(Project project, Path projectRoot) {
        this.project = project;
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    @Override
    public ActiveEditorContext getActiveEditorContext() {
        if (project.isDisposed()) {
            return null;
        }
        AtomicReference<ActiveEditorContext> result = new AtomicReference<>();
        Runnable capture = () -> {
            if (project.isDisposed()) {
                return;
            }
            Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
            if (editor == null) {
                return;
            }
            Document doc = editor.getDocument();
            VirtualFile vf = FileDocumentManager.getInstance().getFile(doc);
            if (vf == null || !vf.isInLocalFileSystem()) {
                return;
            }
            Path p = Path.of(vf.getPath()).toAbsolutePath().normalize();
            if (!p.startsWith(projectRoot)) {
                return;
            }
            String rel = projectRoot.relativize(p).toString().replace('\\', '/');
            int caretOffset = Math.max(0, Math.min(editor.getCaretModel().getOffset(), doc.getTextLength()));
            int caretLine = doc.getLineCount() > 0 ? doc.getLineNumber(caretOffset) + 1 : 1;

            SelectionModel sel = editor.getSelectionModel();
            int selStartLine = 0;
            int selEndLine = 0;
            String selectedText = "";
            if (sel.hasSelection()) {
                int startOff = Math.max(0, Math.min(sel.getSelectionStart(), doc.getTextLength()));
                int endOff = Math.max(startOff, Math.min(sel.getSelectionEnd(), doc.getTextLength()));
                selStartLine = doc.getLineCount() > 0 ? doc.getLineNumber(startOff) + 1 : 1;
                int adjustedEnd = endOff > startOff && endOff > 0 && doc.getCharsSequence().charAt(endOff - 1) == '\n'
                        ? endOff - 1
                        : endOff;
                selEndLine = doc.getLineCount() > 0 ? doc.getLineNumber(adjustedEnd) + 1 : selStartLine;
                String rawSel = sel.getSelectedText();
                if (rawSel != null) {
                    selectedText = rawSel.length() > MAX_SELECTION_CHARS
                            ? rawSel.substring(0, MAX_SELECTION_CHARS) + "\n... [selection truncated]"
                            : rawSel;
                }
            }
            result.set(new ActiveEditorContext(rel, caretLine, selStartLine, selEndLine, selectedText));
        };

        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                capture.run();
            } else {
                ApplicationManager.getApplication().invokeAndWait(capture, ModalityState.any());
            }
        } catch (Exception ignored) {
            return null;
        }
        return result.get();
    }

    @Override
    public String readLiveFileContent(Path file) {
        if (project.isDisposed() || file == null) {
            return null;
        }
        try {
            return ReadAction.computeBlocking(() -> {
                VirtualFile vf = LocalFileSystem.getInstance().findFileByNioFile(file);
                if (vf == null || !vf.isValid()) {
                    return null;
                }
                Document cached = FileDocumentManager.getInstance().getCachedDocument(vf);
                return cached != null ? cached.getText() : null;
            });
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    public boolean writeFileContent(Path file, String content, String description) throws IOException {
        if (project.isDisposed() || file == null || content == null) {
            return false;
        }
        String normalizedLf = content.replace("\r\n", "\n").replace('\r', '\n');
        String commandName = (description == null || description.isBlank())
                ? "O2 Edit"
                : "O2: " + description;

        AtomicBoolean written = new AtomicBoolean(false);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Runnable writeTask = () -> {
            if (project.isDisposed()) {
                return;
            }
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file);
            if (vf == null || !vf.isValid() || vf.isDirectory()) {
                return;
            }
            Document doc = FileDocumentManager.getInstance().getDocument(vf);
            if (doc == null || !doc.isWritable()) {
                return;
            }
            try {
                WriteCommandAction.runWriteCommandAction(project, commandName, null, () -> {
                    doc.setText(normalizedLf);
                    PsiDocumentManager.getInstance(project).commitDocument(doc);
                });
                FileDocumentManager.getInstance().saveDocument(doc);
                written.set(true);
            } catch (Throwable t) {
                failure.set(t);
            }
        };

        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                writeTask.run();
            } else {
                ApplicationManager.getApplication().invokeAndWait(writeTask, ModalityState.nonModal());
            }
        } catch (Exception e) {
            return false;
        }

        if (failure.get() != null) {
            throw new IOException("IDE document write failed: " + failure.get().getMessage(), failure.get());
        }
        return written.get();
    }

    @Override
    public List<DiagnosticItem> getDiagnostics(Path targetFile, boolean includeWarnings) {
        if (project.isDisposed()) {
            return List.of();
        }
        try {
            return ReadAction.computeBlocking(() -> {
                List<VirtualFile> targets = new ArrayList<>();
                if (targetFile != null) {
                    VirtualFile vf = LocalFileSystem.getInstance().findFileByNioFile(targetFile);
                    if (vf != null && vf.isValid() && !vf.isDirectory()) {
                        targets.add(vf);
                    }
                } else {
                    for (VirtualFile vf : FileEditorManager.getInstance(project).getOpenFiles()) {
                        if (vf != null && vf.isValid() && vf.isInLocalFileSystem() && !vf.isDirectory()) {
                            Path p = Path.of(vf.getPath()).toAbsolutePath().normalize();
                            if (p.startsWith(projectRoot)) {
                                targets.add(vf);
                            }
                        }
                    }
                }

                Set<DiagnosticItem> seen = new LinkedHashSet<>();
                for (VirtualFile vf : targets) {
                    Document doc = FileDocumentManager.getInstance().getCachedDocument(vf);
                    if (doc == null && targetFile != null) {
                        doc = FileDocumentManager.getInstance().getDocument(vf);
                    }
                    if (doc == null) {
                        continue;
                    }
                    MarkupModel markupModel = DocumentMarkupModel.forDocument(doc, project, false);
                    if (markupModel == null) {
                        continue;
                    }
                    Path p = Path.of(vf.getPath()).toAbsolutePath().normalize();
                    String rel = p.startsWith(projectRoot)
                            ? projectRoot.relativize(p).toString().replace('\\', '/')
                            : vf.getName();

                    for (RangeHighlighter highlighter : markupModel.getAllHighlighters()) {
                        if (!highlighter.isValid()) {
                            continue;
                        }
                        HighlightInfo info = HighlightInfo.fromRangeHighlighter(highlighter);
                        if (info == null || info.getSeverity() == null) {
                            continue;
                        }
                        HighlightSeverity sev = info.getSeverity();
                        String sevLabel;
                        if (sev.compareTo(HighlightSeverity.ERROR) >= 0) {
                            sevLabel = "ERROR";
                        } else if (includeWarnings && sev.compareTo(HighlightSeverity.WEAK_WARNING) >= 0) {
                            sevLabel = sev.compareTo(HighlightSeverity.WARNING) >= 0 ? "WARNING" : "WEAK_WARNING";
                        } else {
                            continue;
                        }
                        String msg = info.getDescription();
                        if (msg == null || msg.isBlank()) {
                            continue;
                        }
                        int startOff = Math.max(0, Math.min(highlighter.getStartOffset(), doc.getTextLength()));
                        int line = doc.getLineCount() > 0 ? doc.getLineNumber(startOff) + 1 : 1;
                        seen.add(new DiagnosticItem(rel, line, sevLabel, msg.trim()));
                    }
                }

                List<DiagnosticItem> sorted = new ArrayList<>(seen);
                sorted.sort(Comparator
                        .comparingInt((DiagnosticItem d) -> severityRank(d.severity()))
                        .thenComparing(DiagnosticItem::relativePath)
                        .thenComparingInt(DiagnosticItem::line));
                if (sorted.size() > MAX_DIAGNOSTIC_ITEMS) {
                    return new ArrayList<>(sorted.subList(0, MAX_DIAGNOSTIC_ITEMS));
                }
                return sorted;
            });
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static int severityRank(String severity) {
        if ("ERROR".equals(severity)) {
            return 0;
        }
        if ("WARNING".equals(severity)) {
            return 1;
        }
        return 2;
    }
}
