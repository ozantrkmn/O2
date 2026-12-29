package com.example.agent.plugin.ui;

import com.example.agent.plugin.AgentConfigurable;
import com.example.agent.plugin.AgentSettings;
import com.example.agent.plugin.engine.AgentCallback;
import com.example.agent.plugin.engine.ChatHistoryStore;
import com.example.agent.plugin.engine.OpenAiClient;
import com.example.agent.plugin.engine.StandaloneCodingAgent;
import com.example.agent.plugin.engine.WorkspaceFileService;
import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.CompoundBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Exclusive standalone sidebar panel for O2.
 */
public final class AgentPanel extends JPanel implements Disposable {

    private static final Color ACCENT_BLUE = new JBColor(0xA22629, 0xE04F52);
    private static final Color USER_BG = new JBColor(0xFDF2F2, 0x2F2224);
    private static final Color ASSISTANT_BG = new JBColor(0xF8FAFC, 0x262930);
    private static final Color TOOL_BG = new JBColor(0xF1F5F9, 0x23262C);
    private static final Color APPROVAL_BG = new JBColor(0xFEFCE8, 0x332B1A);
    private static final Color APPROVAL_BORDER = new JBColor(0xCA8A04, 0xEAB308);
    private static final Color ERROR_BG = new JBColor(0xFEF2F2, 0x3B1F22);
    private static final Color SUCCESS_COLOR = new JBColor(0x16A34A, 0x4ADE80);
    private static final Color FAIL_COLOR = new JBColor(0xDC2626, 0xF87171);

    private static final String CARD_CHAT = "CHAT";
    private static final String CARD_HISTORY = "HISTORY";
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MMM d").withZone(ZoneId.systemDefault());

    private final Project project;
    private final Path projectRoot;
    private final WorkspaceFileService fileService;
    private final StandaloneCodingAgent agent;
    private final ChatHistoryStore historyStore;
    private ChatHistoryStore.ChatSession currentSession;

    private final ComboBox<String> modelCombo;
    private final JBLabel chatTitleLabel;
    private final CardLayout contentCards;
    private final JPanel contentCardPanel;
    private boolean showingHistory = false;

    private final JBTextField historySearchField;
    private final DefaultListModel<ChatHistoryStore.ChatSummary> historyListModel;
    private final JBList<ChatHistoryStore.ChatSummary> historyList;
    private List<ChatHistoryStore.ChatSummary> allChatSummaries = Collections.emptyList();

    private final JPanel transcriptPanel;
    private final JBScrollPane transcriptScroll;
    private final JPanel approvalBanner;
    private final JBLabel approvalTitleLabel;
    private final JBLabel approvalDetailLabel;
    private final JButton viewDiffButton;
    private final JButton approveButton;
    private final JButton rejectButton;

    private final JPanel attachedBar;
    private final List<Path> attachedFiles = new ArrayList<>();
    private final JBCheckBox autoApproveCheckBox;
    private final JBLabel statusLabel;
    private final JBTextArea inputArea;
    private final JBScrollPane inputScroll;
    private final JButton sendOrStopButton;

    private final JPopupMenu mentionPopup;
    private final DefaultListModel<String> mentionListModel;
    private final JBList<String> mentionList;
    private volatile List<String> cachedProjectFiles = Collections.emptyList();
    private volatile long projectFilesCachedAtMs = 0L;
    private final AtomicBoolean indexingFiles = new AtomicBoolean(false);
    private int activeMentionAtOffset = -1;
    private int lastMentionPopupHeight = -1;
    private boolean applyingMentionCompletion = false;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean autoApproveEdits = new AtomicBoolean(false);
    private final AtomicLong activeTurnId = new AtomicLong(0L);

    private volatile OpenAiClient cachedClient;
    private volatile String cachedClientKey = "";
    private volatile CompletableFuture<Boolean> pendingApproval;
    private volatile Runnable currentDiffAction;

    public AgentPanel(@NotNull Project project) {
        super(new BorderLayout());
        this.project = project;
        String basePath = project.getBasePath();
        this.projectRoot = basePath != null ? Path.of(basePath) : Path.of(System.getProperty("user.home"));
        this.fileService = new WorkspaceFileService();
        this.agent = new StandaloneCodingAgent(projectRoot);
        this.historyStore = new ChatHistoryStore(
                ChatHistoryStore.projectStorageDir(PathManager.getConfigDir(), projectRoot));

        // --- Top Header (Toolbar + Active Chat Title Strip) ---
        JPanel headerContainer = new JPanel();
        headerContainer.setLayout(new BoxLayout(headerContainer, BoxLayout.Y_AXIS));

        JPanel topBar = new JPanel(new BorderLayout(6, 0));
        topBar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(6, 8)
        ));

        modelCombo = new ComboBox<>();
        modelCombo.setEditable(true);
        modelCombo.setPrototypeDisplayValue("gpt-4o-mini-2024-07-18");
        populateDefaultModels();

        JPanel topRightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        topRightButtons.setOpaque(false);

        JButton refreshModelsBtn = iconButton(AllIcons.Actions.Refresh, "Refresh available models from server");
        refreshModelsBtn.addActionListener(e -> loadModelsAsync());

        JButton historyBtn = iconButton(AllIcons.Vcs.History, "Chats (switch, rename, delete older chats)");
        historyBtn.addActionListener(e -> toggleHistoryView());

        JButton newChatBtn = iconButton(AllIcons.General.Add, "New Chat");
        newChatBtn.addActionListener(e -> onNewChat());

        JButton settingsBtn = iconButton(AllIcons.General.Settings, "O2 Settings");
        settingsBtn.addActionListener(e -> {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
            populateDefaultModels();
            loadModelsAsync();
        });

        topRightButtons.add(refreshModelsBtn);
        topRightButtons.add(historyBtn);
        topRightButtons.add(newChatBtn);
        topRightButtons.add(settingsBtn);

        topBar.add(modelCombo, BorderLayout.CENTER);
        topBar.add(topRightButtons, BorderLayout.EAST);

        // Active chat title strip (click to open chat history)
        JPanel titleStrip = new JPanel(new BorderLayout(6, 0));
        titleStrip.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(4, 10)
        ));
        titleStrip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        titleStrip.setToolTipText("Click to browse or switch chats");

        chatTitleLabel = new JBLabel("New Chat", AllIcons.Vcs.History, JBLabel.LEFT);
        chatTitleLabel.setFont(chatTitleLabel.getFont().deriveFont(Font.BOLD, chatTitleLabel.getFont().getSize2D() - 0.5f));
        JBLabel switchHint = new JBLabel("Chats ▾");
        switchHint.setForeground(JBColor.GRAY);

        titleStrip.add(chatTitleLabel, BorderLayout.CENTER);
        titleStrip.add(switchHint, BorderLayout.EAST);
        titleStrip.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                toggleHistoryView();
            }
        });

        headerContainer.add(topBar);
        headerContainer.add(titleStrip);
        add(headerContainer, BorderLayout.NORTH);

        // --- Center Card Container (CHAT vs HISTORY) ---
        contentCards = new CardLayout();
        contentCardPanel = new JPanel(contentCards);

        JPanel chatViewPanel = new JPanel(new BorderLayout());

        // --- Center Transcript ---
        transcriptPanel = new JPanel();
        transcriptPanel.setLayout(new BoxLayout(transcriptPanel, BoxLayout.Y_AXIS));
        transcriptPanel.setBorder(JBUI.Borders.empty(8));
        transcriptPanel.setBackground(UIUtil.getPanelBackground());

        JPanel transcriptWrapper = new JPanel(new BorderLayout());
        transcriptWrapper.add(transcriptPanel, BorderLayout.NORTH);
        transcriptWrapper.setBackground(UIUtil.getPanelBackground());

        transcriptScroll = new JBScrollPane(
                transcriptWrapper,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );
        transcriptScroll.setBorder(JBUI.Borders.empty());
        transcriptScroll.getVerticalScrollBar().setUnitIncrement(16);
        chatViewPanel.add(transcriptScroll, BorderLayout.CENTER);

        // --- Bottom Area (Approval Banner + Composer) ---
        JPanel bottomContainer = new JPanel();
        bottomContainer.setLayout(new BoxLayout(bottomContainer, BoxLayout.Y_AXIS));

        approvalBanner = new JPanel(new BorderLayout(6, 4));
        approvalBanner.setBackground(APPROVAL_BG);
        approvalBanner.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, APPROVAL_BORDER),
                JBUI.Borders.empty(8, 10)
        ));
        approvalBanner.setVisible(false);

        approvalTitleLabel = new JBLabel();
        approvalTitleLabel.setFont(approvalTitleLabel.getFont().deriveFont(Font.BOLD));
        approvalDetailLabel = new JBLabel();
        approvalDetailLabel.setForeground(JBColor.GRAY);

        JPanel approvalTextCol = new JPanel();
        approvalTextCol.setLayout(new BoxLayout(approvalTextCol, BoxLayout.Y_AXIS));
        approvalTextCol.setOpaque(false);
        approvalTextCol.add(approvalTitleLabel);
        approvalTextCol.add(approvalDetailLabel);

        viewDiffButton = new JButton("View Diff", AllIcons.Actions.Diff);
        viewDiffButton.addActionListener(e -> {
            Runnable action = currentDiffAction;
            if (action != null) {
                action.run();
            }
        });

        approveButton = new JButton("Approve", AllIcons.Actions.Checked);
        approveButton.addActionListener(e -> resolveApproval(true));

        rejectButton = new JButton("Reject", AllIcons.Actions.Cancel);
        rejectButton.addActionListener(e -> resolveApproval(false));

        JPanel approvalButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        approvalButtons.setOpaque(false);
        approvalButtons.add(viewDiffButton);
        approvalButtons.add(rejectButton);
        approvalButtons.add(approveButton);

        approvalBanner.add(approvalTextCol, BorderLayout.CENTER);
        approvalBanner.add(approvalButtons, BorderLayout.SOUTH);
        bottomContainer.add(approvalBanner);

        // Composer panel
        JPanel composer = new JPanel(new BorderLayout(0, 6));
        composer.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, JBColor.border()),
                JBUI.Borders.empty(8)
        ));

        attachedBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        attachedBar.setVisible(false);

        JPanel composerTop = new JPanel(new BorderLayout());
        composerTop.add(attachedBar, BorderLayout.NORTH);

        JPanel controlsRow = new JPanel(new BorderLayout(6, 0));
        JPanel leftControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JButton attachActiveBtn = new JButton("@ Active File");
        attachActiveBtn.setToolTipText("Attach the currently open editor file to this prompt");
        attachActiveBtn.addActionListener(e -> onAttachActiveFile());

        boolean initialAutoApprove = AgentSettings.getInstance().getState().autoApproveEdits;
        autoApproveEdits.set(initialAutoApprove);
        autoApproveCheckBox = new JBCheckBox("Auto-approve edits", initialAutoApprove);
        autoApproveCheckBox.addActionListener(e -> autoApproveEdits.set(autoApproveCheckBox.isSelected()));
        leftControls.add(attachActiveBtn);
        leftControls.add(autoApproveCheckBox);

        statusLabel = new JBLabel("Ready");
        statusLabel.setForeground(JBColor.GRAY);

        controlsRow.add(leftControls, BorderLayout.WEST);
        controlsRow.add(statusLabel, BorderLayout.EAST);
        composerTop.add(controlsRow, BorderLayout.SOUTH);

        inputArea = new JBTextArea(3, 20);
        inputArea.setLineWrap(true);
        inputArea.setWrapStyleWord(true);
        inputArea.getEmptyText().setText("Ask O2... Type @ to attach project files (Enter to send, Shift+Enter for newline)");

        // @file mention autocomplete popup
        mentionListModel = new DefaultListModel<>();
        mentionList = new JBList<>(mentionListModel);
        mentionList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        mentionList.setFocusable(false);
        mentionList.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(
                    @NotNull JList<? extends String> list,
                    String value,
                    int index,
                    boolean selected,
                    boolean hasFocus) {
                if (value == null) {
                    return;
                }
                int slash = value.lastIndexOf('/');
                String fileName = slash >= 0 ? value.substring(slash + 1) : value;
                String dir = slash >= 0 ? value.substring(0, slash) : "";
                setIcon(FileTypeManager.getInstance().getFileTypeByFileName(fileName).getIcon());
                append(fileName, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                if (!dir.isEmpty()) {
                    append("  " + dir, SimpleTextAttributes.GRAYED_ATTRIBUTES);
                }
                if (getOpenEditorRelativePaths().contains(value)) {
                    append("  (open)", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES);
                }
            }
        });
        mentionList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                String picked = mentionList.getSelectedValue();
                if (picked != null) {
                    applyMentionSelection(picked);
                }
            }
        });

        JBScrollPane mentionScroll = new JBScrollPane(mentionList);
        mentionScroll.setBorder(JBUI.Borders.empty());
        mentionScroll.setFocusable(false);

        mentionPopup = new JPopupMenu();
        mentionPopup.setFocusable(false);
        mentionPopup.setBorder(BorderFactory.createLineBorder(JBColor.border()));
        mentionPopup.setLayout(new BorderLayout());
        mentionPopup.add(mentionScroll, BorderLayout.CENTER);

        inputArea.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { SwingUtilities.invokeLater(() -> updateMentionPopup()); }
            @Override public void removeUpdate(DocumentEvent e) { SwingUtilities.invokeLater(() -> updateMentionPopup()); }
            @Override public void changedUpdate(DocumentEvent e) {}
        });

        inputArea.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (mentionPopup.isVisible()) {
                    if (e.getKeyCode() == KeyEvent.VK_DOWN) {
                        e.consume();
                        int next = Math.min(mentionListModel.getSize() - 1, mentionList.getSelectedIndex() + 1);
                        if (next >= 0) {
                            mentionList.setSelectedIndex(next);
                            mentionList.ensureIndexIsVisible(next);
                        }
                        return;
                    }
                    if (e.getKeyCode() == KeyEvent.VK_UP) {
                        e.consume();
                        int prev = Math.max(0, mentionList.getSelectedIndex() - 1);
                        mentionList.setSelectedIndex(prev);
                        mentionList.ensureIndexIsVisible(prev);
                        return;
                    }
                    if (e.getKeyCode() == KeyEvent.VK_ENTER || e.getKeyCode() == KeyEvent.VK_TAB) {
                        e.consume();
                        String picked = mentionList.getSelectedValue();
                        if (picked != null) {
                            applyMentionSelection(picked);
                        } else {
                            hideMentionPopup();
                        }
                        return;
                    }
                    if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                        e.consume();
                        hideMentionPopup();
                        return;
                    }
                }

                if (e.getKeyCode() == KeyEvent.VK_ENTER && !e.isShiftDown() && !e.isControlDown()) {
                    e.consume();
                    if (!running.get()) {
                        onSendPrompt();
                    }
                }
            }
        });
        inputScroll = new JBScrollPane(inputArea);
        inputScroll.setPreferredSize(new Dimension(200, 74));

        sendOrStopButton = new JButton("Send", AllIcons.Actions.Execute);
        sendOrStopButton.addActionListener(e -> {
            if (running.get()) {
                onStop();
            } else {
                onSendPrompt();
            }
        });

        JPanel inputRow = new JPanel(new BorderLayout(6, 0));
        inputRow.add(inputScroll, BorderLayout.CENTER);
        inputRow.add(sendOrStopButton, BorderLayout.EAST);

        composer.add(composerTop, BorderLayout.NORTH);
        composer.add(inputRow, BorderLayout.CENTER);
        bottomContainer.add(composer);

        chatViewPanel.add(bottomContainer, BorderLayout.SOUTH);

        // --- Chat History View ---
        JPanel historyViewPanel = new JPanel(new BorderLayout(0, 6));
        historyViewPanel.setBorder(JBUI.Borders.empty(8));

        JPanel historyHeader = new JPanel(new BorderLayout(6, 0));
        JBLabel historyHeading = new JBLabel("Saved Chats");
        historyHeading.setFont(historyHeading.getFont().deriveFont(Font.BOLD, historyHeading.getFont().getSize2D() + 1f));

        JPanel historyHeaderBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton historyNewBtn = new JButton("New Chat", AllIcons.General.Add);
        historyNewBtn.addActionListener(e -> onNewChat());
        JButton historyBackBtn = new JButton("Back", AllIcons.Actions.Back);
        historyBackBtn.addActionListener(e -> showChatView());
        historyHeaderBtns.add(historyNewBtn);
        historyHeaderBtns.add(historyBackBtn);

        historyHeader.add(historyHeading, BorderLayout.WEST);
        historyHeader.add(historyHeaderBtns, BorderLayout.EAST);

        historySearchField = new JBTextField();
        historySearchField.getEmptyText().setText("Search chats...");
        historySearchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyHistoryFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { applyHistoryFilter(); }
            @Override public void changedUpdate(DocumentEvent e) {}
        });

        JPanel historyTop = new JPanel(new BorderLayout(0, 6));
        historyTop.add(historyHeader, BorderLayout.NORTH);
        historyTop.add(historySearchField, BorderLayout.SOUTH);
        historyViewPanel.add(historyTop, BorderLayout.NORTH);

        historyListModel = new DefaultListModel<>();
        historyList = new JBList<>(historyListModel);
        historyList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        historyList.getEmptyText().setText("No saved chats yet. Start a conversation!");
        historyList.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(
                    @NotNull JList<? extends ChatHistoryStore.ChatSummary> list,
                    ChatHistoryStore.ChatSummary value,
                    int index,
                    boolean selected,
                    boolean hasFocus) {
                if (value == null) {
                    return;
                }
                boolean isCurrent = currentSession != null && value.id().equals(currentSession.id);
                setBorder(JBUI.Borders.empty(6, 8));
                if (isCurrent) {
                    append("● ", new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, ACCENT_BLUE));
                }
                append(value.title(), isCurrent
                        ? SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES
                        : SimpleTextAttributes.REGULAR_ATTRIBUTES);
                String meta = "  ·  " + formatRelativeTime(value.updatedAtMs())
                        + "  ·  " + value.messageCount() + (value.messageCount() == 1 ? " msg" : " msgs");
                if (value.model() != null && !value.model().isBlank()) {
                    meta += "  ·  " + value.model();
                }
                append(meta, SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
        });
        historyList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    ChatHistoryStore.ChatSummary picked = historyList.getSelectedValue();
                    if (picked != null) {
                        openSavedChat(picked.id());
                    }
                }
            }
        });
        historyList.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ENTER) {
                    ChatHistoryStore.ChatSummary picked = historyList.getSelectedValue();
                    if (picked != null) {
                        openSavedChat(picked.id());
                    }
                } else if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    showChatView();
                }
            }
        });

        JBScrollPane historyScroll = new JBScrollPane(historyList);
        historyViewPanel.add(historyScroll, BorderLayout.CENTER);

        JPanel historyActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton openBtn = new JButton("Open", AllIcons.Actions.Execute);
        openBtn.addActionListener(e -> {
            ChatHistoryStore.ChatSummary picked = historyList.getSelectedValue();
            if (picked != null) {
                openSavedChat(picked.id());
            }
        });
        JButton renameBtn = new JButton("Rename", AllIcons.Actions.Edit);
        renameBtn.addActionListener(e -> onRenameSelectedChat());
        JButton deleteBtn = new JButton("Delete", AllIcons.General.Remove);
        deleteBtn.addActionListener(e -> onDeleteSelectedChat());

        historyActions.add(deleteBtn);
        historyActions.add(renameBtn);
        historyActions.add(openBtn);
        historyViewPanel.add(historyActions, BorderLayout.SOUTH);

        contentCardPanel.add(chatViewPanel, CARD_CHAT);
        contentCardPanel.add(historyViewPanel, CARD_HISTORY);
        add(contentCardPanel, BorderLayout.CENTER);

        initializeInitialChat();
        loadModelsAsync();
        refreshProjectFilesAsync(false);
    }

    private void initializeInitialChat() {
        List<ChatHistoryStore.ChatSummary> existing = historyStore.listChats();
        if (!existing.isEmpty()) {
            try {
                ChatHistoryStore.ChatSession latest = historyStore.loadChat(existing.get(0).id());
                if (latest != null && !latest.transcript.isEmpty()) {
                    loadSessionIntoUi(latest);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        startFreshSession();
    }

    private void startFreshSession() {
        currentSession = ChatHistoryStore.ChatSession.createNew(getSelectedModel());
        agent.reset();
        attachedFiles.clear();
        refreshAttachedBar();
        transcriptPanel.removeAll();
        addWelcomeCard();
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        updateChatTitleHeader();
        statusLabel.setText("Ready");
        showChatView();
    }

    private void loadSessionIntoUi(ChatHistoryStore.ChatSession session) {
        activeTurnId.incrementAndGet();
        if (running.getAndSet(false)) {
            onStop();
            updateRunningUi(false);
        }
        hideApprovalBanner();
        hideMentionPopup();
        currentSession = session;
        agent.restoreState(session.llmMessages, session.readFiles);
        attachedFiles.clear();
        refreshAttachedBar();

        if (session.model != null && !session.model.isBlank()) {
            modelCombo.setSelectedItem(session.model);
            modelCombo.getEditor().setItem(session.model);
        }

        transcriptPanel.removeAll();
        if (session.transcript.isEmpty()) {
            addWelcomeCard();
        } else {
            for (ChatHistoryStore.TranscriptItem item : session.transcript) {
                renderTranscriptItem(item);
            }
        }
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        updateChatTitleHeader();
        statusLabel.setText("Ready");
        showChatView();
    }

    private void renderTranscriptItem(ChatHistoryStore.TranscriptItem item) {
        switch (item.kind()) {
            case USER -> addMessageCard("You", item.text(), USER_BG, ACCENT_BLUE, false);
            case ASSISTANT -> addMessageCard("O2", item.text(), ASSISTANT_BG, ACCENT_BLUE, true);
            case THOUGHT -> addThoughtNote(item.text());
            case TOOL -> addToolCard(item.title(), item.text(), item.success());
            case ERROR -> addErrorCard(item.text());
        }
    }

    private void toggleHistoryView() {
        hideMentionPopup();
        if (showingHistory) {
            showChatView();
        } else {
            showHistoryView();
        }
    }

    private void showHistoryView() {
        showingHistory = true;
        refreshHistoryList();
        contentCards.show(contentCardPanel, CARD_HISTORY);
        historySearchField.requestFocusInWindow();
    }

    private void showChatView() {
        showingHistory = false;
        contentCards.show(contentCardPanel, CARD_CHAT);
        inputArea.requestFocusInWindow();
    }

    private void refreshHistoryList() {
        allChatSummaries = historyStore.listChats();
        applyHistoryFilter();
    }

    private void applyHistoryFilter() {
        String q = historySearchField.getText() == null ? "" : historySearchField.getText().trim().toLowerCase();
        historyListModel.clear();
        int currentIndex = -1;
        for (ChatHistoryStore.ChatSummary summary : allChatSummaries) {
            boolean matches = q.isEmpty()
                    || summary.title().toLowerCase().contains(q)
                    || (summary.model() != null && summary.model().toLowerCase().contains(q));
            if (matches) {
                if (currentSession != null && summary.id().equals(currentSession.id)) {
                    currentIndex = historyListModel.getSize();
                }
                historyListModel.addElement(summary);
            }
        }
        if (currentIndex >= 0) {
            historyList.setSelectedIndex(currentIndex);
        } else if (!historyListModel.isEmpty()) {
            historyList.setSelectedIndex(0);
        }
    }

    private void openSavedChat(String chatId) {
        try {
            ChatHistoryStore.ChatSession loaded = historyStore.loadChat(chatId);
            if (loaded != null) {
                loadSessionIntoUi(loaded);
            }
        } catch (Exception ex) {
            Messages.showErrorDialog(project, "Failed to load chat: " + ex.getMessage(), "O2");
        }
    }

    private void onRenameSelectedChat() {
        ChatHistoryStore.ChatSummary picked = historyList.getSelectedValue();
        if (picked == null) {
            return;
        }
        String newTitle = Messages.showInputDialog(
                project,
                "Enter a new title for this chat:",
                "Rename Chat",
                null,
                picked.title(),
                null
        );
        if (newTitle == null || newTitle.isBlank()) {
            return;
        }
        try {
            historyStore.renameChat(picked.id(), newTitle.trim());
            if (currentSession != null && picked.id().equals(currentSession.id)) {
                currentSession.title = newTitle.trim();
                updateChatTitleHeader();
            }
            refreshHistoryList();
        } catch (Exception ex) {
            Messages.showErrorDialog(project, "Failed to rename chat: " + ex.getMessage(), "O2");
        }
    }

    private void onDeleteSelectedChat() {
        ChatHistoryStore.ChatSummary picked = historyList.getSelectedValue();
        if (picked == null) {
            return;
        }
        int choice = Messages.showYesNoDialog(
                project,
                "Delete chat '" + picked.title() + "'?",
                "Delete Chat",
                Messages.getQuestionIcon()
        );
        if (choice != Messages.YES) {
            return;
        }
        try {
            historyStore.deleteChat(picked.id());
            boolean deletedCurrent = currentSession != null && picked.id().equals(currentSession.id);
            refreshHistoryList();
            if (deletedCurrent) {
                if (!allChatSummaries.isEmpty()) {
                    openSavedChat(allChatSummaries.get(0).id());
                    showHistoryView();
                } else {
                    startFreshSession();
                    showHistoryView();
                }
            }
        } catch (Exception ex) {
            Messages.showErrorDialog(project, "Failed to delete chat: " + ex.getMessage(), "O2");
        }
    }

    private void updateChatTitleHeader() {
        String title = currentSession != null && currentSession.title != null && !currentSession.title.isBlank()
                ? currentSession.title
                : "New Chat";
        chatTitleLabel.setText(title);
    }

    private void recordAndPersist(ChatHistoryStore.ItemKind kind, String title, String text, boolean success) {
        if (currentSession == null) {
            currentSession = ChatHistoryStore.ChatSession.createNew(getSelectedModel());
        }
        currentSession.transcript.add(new ChatHistoryStore.TranscriptItem(kind, title, text, success));
        currentSession.updatedAtMs = System.currentTimeMillis();
        currentSession.model = getSelectedModel();
        persistCurrentSessionAsync();
    }

    private void persistCurrentSessionAsync() {
        ChatHistoryStore.ChatSession session = currentSession;
        if (session == null || session.transcript.isEmpty()) {
            return;
        }
        ChatHistoryStore.ChatSession snapshot = new ChatHistoryStore.ChatSession(
                session.id, session.title, session.model, session.createdAtMs, System.currentTimeMillis());
        snapshot.transcript.addAll(session.transcript);
        snapshot.llmMessages.addAll(agent.exportMessages());
        snapshot.readFiles.addAll(agent.exportReadFiles());

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                historyStore.saveChat(snapshot);
            } catch (Exception ignored) {
            }
        });
    }

    private static String formatRelativeTime(long timestampMs) {
        if (timestampMs <= 0) {
            return "";
        }
        long diffSec = Math.max(0, (System.currentTimeMillis() - timestampMs) / 1000L);
        if (diffSec < 60) {
            return "Just now";
        }
        if (diffSec < 3600) {
            return (diffSec / 60) + "m ago";
        }
        if (diffSec < 86_400) {
            return (diffSec / 3600) + "h ago";
        }
        return SHORT_DATE.format(Instant.ofEpochMilli(timestampMs));
    }

    private void addWelcomeCard() {
        String apiKey = AgentSettings.getInstance().getApiKey();
        String msg = apiKey.isEmpty()
                ? "Welcome to O2!\n\nClick the Settings icon in the top-right to configure your API key and endpoint, then ask anything about your project."
                : "Ready to help with " + project.getName() + ".\n\nType @ to pick project files, or click the History icon to switch between older chats.";
        addMessageCard("O2", msg, ASSISTANT_BG, ACCENT_BLUE, false);
    }

    private void onNewChat() {
        activeTurnId.incrementAndGet();
        if (running.getAndSet(false)) {
            onStop();
            updateRunningUi(false);
        }
        hideApprovalBanner();
        hideMentionPopup();
        startFreshSession();
    }

    private void onAttachActiveFile() {
        VirtualFile[] selected = FileEditorManager.getInstance(project).getSelectedFiles();
        if (selected.length == 0) {
            statusLabel.setText("No active editor file");
            return;
        }
        Path p = Path.of(selected[0].getPath()).toAbsolutePath().normalize();
        if (!p.startsWith(projectRoot)) {
            statusLabel.setText("Active file is outside project");
            return;
        }
        if (!attachedFiles.contains(p)) {
            attachedFiles.add(p);
            refreshAttachedBar();
        }
    }

    private void refreshAttachedBar() {
        attachedBar.removeAll();
        for (Path file : new ArrayList<>(attachedFiles)) {
            String rel = projectRoot.relativize(file).toString().replace('\\', '/');
            JButton chip = new JButton("@ " + rel + "  ×");
            chip.putClientProperty("JButton.buttonType", "roundRect");
            chip.addActionListener(e -> {
                attachedFiles.remove(file);
                refreshAttachedBar();
            });
            attachedBar.add(chip);
        }
        attachedBar.setVisible(!attachedFiles.isEmpty());
        attachedBar.revalidate();
        attachedBar.repaint();
    }

    private void onSendPrompt() {
        String prompt = inputArea.getText().trim();
        if (prompt.isEmpty()) {
            return;
        }

        AgentSettings settings = AgentSettings.getInstance();
        String apiKey = settings.getApiKey();
        if (apiKey.isEmpty()) {
            addErrorCard("API key is not configured yet. Click 'Open Settings' to enter your API key.");
            return;
        }

        String selectedModel = getSelectedModel();
        if (selectedModel.isEmpty()) {
            selectedModel = settings.getState().defaultModel;
        }

        List<Path> turnAttachments = new ArrayList<>(attachedFiles);
        StringBuilder userDisplay = new StringBuilder(prompt);
        if (!turnAttachments.isEmpty()) {
            userDisplay.append("\n\nAttached:");
            for (Path p : turnAttachments) {
                userDisplay.append(" @").append(projectRoot.relativize(p).toString().replace('\\', '/'));
            }
        }

        inputArea.setText("");
        hideMentionPopup();
        attachedFiles.clear();
        refreshAttachedBar();

        if (currentSession == null) {
            currentSession = ChatHistoryStore.ChatSession.createNew(selectedModel);
        }
        if ("New Chat".equals(currentSession.title) || currentSession.transcript.isEmpty()) {
            currentSession.title = ChatHistoryStore.deriveTitle(prompt);
            updateChatTitleHeader();
        }
        // Clear the welcome card when the very first real message is sent
        if (currentSession.transcript.isEmpty()) {
            transcriptPanel.removeAll();
        }

        String displayStr = userDisplay.toString();
        addMessageCard("You", displayStr, USER_BG, ACCENT_BLUE, false);
        recordAndPersist(ChatHistoryStore.ItemKind.USER, "You", displayStr, true);

        OpenAiClient client = getOrCreateClient(settings, apiKey);
        String effectiveModel = selectedModel;

        long turnId = activeTurnId.incrementAndGet();
        running.set(true);
        cancelled.set(false);
        updateRunningUi(true);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                agent.runTurn(client, effectiveModel, prompt, turnAttachments, new UiAgentCallback(turnId));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (activeTurnId.get() == turnId) {
                        running.set(false);
                        hideApprovalBanner();
                        updateRunningUi(false);
                        persistCurrentSessionAsync();
                    }
                });
            }
        });
    }

    private void onStop() {
        cancelled.set(true);
        resolveApproval(false);
        statusLabel.setText("Stopping...");
    }

    private void updateRunningUi(boolean isRunning) {
        if (isRunning) {
            sendOrStopButton.setText("Stop");
            sendOrStopButton.setIcon(AllIcons.Actions.Suspend);
        } else {
            sendOrStopButton.setText("Send");
            sendOrStopButton.setIcon(AllIcons.Actions.Execute);
        }
    }

    private OpenAiClient getOrCreateClient(AgentSettings settings, String apiKey) {
        AgentSettings.State s = settings.getState();
        String key = s.baseUrl + "|" + s.defaultModel + "|" + s.timeoutSeconds + "|" + apiKey.hashCode();
        if (cachedClient == null || !key.equals(cachedClientKey)) {
            cachedClient = new OpenAiClient(s.baseUrl, s.defaultModel, apiKey, s.timeoutSeconds);
            cachedClientKey = key;
        }
        return cachedClient;
    }

    private void populateDefaultModels() {
        AgentSettings.State s = AgentSettings.getInstance().getState();
        Set<String> items = new LinkedHashSet<>();
        if (s.defaultModel != null && !s.defaultModel.isBlank()) {
            items.add(s.defaultModel.trim());
        }
        if (s.extraModels != null && !s.extraModels.isBlank()) {
            for (String m : s.extraModels.split(",")) {
                if (!m.trim().isEmpty()) {
                    items.add(m.trim());
                }
            }
        }
        items.add("gpt-4o");
        items.add("gpt-4o-mini");

        String current = getSelectedModel();
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        for (String item : items) {
            model.addElement(item);
        }
        modelCombo.setModel(model);
        String select = !current.isEmpty() ? current : (s.defaultModel != null ? s.defaultModel : "gpt-4o");
        modelCombo.setSelectedItem(select);
        modelCombo.getEditor().setItem(select);
    }

    private void loadModelsAsync() {
        AgentSettings settings = AgentSettings.getInstance();
        String apiKey = settings.getApiKey();
        if (apiKey.isEmpty()) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                List<String> discovered = getOrCreateClient(settings, apiKey).listAvailableModels();
                if (discovered.isEmpty()) {
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    String current = getSelectedModel();
                    Set<String> all = new LinkedHashSet<>();
                    String defaultM = settings.getState().defaultModel;
                    if (defaultM != null && !defaultM.isBlank()) {
                        all.add(defaultM.trim());
                    }
                    all.addAll(discovered);
                    DefaultComboBoxModel<String> comboModel = new DefaultComboBoxModel<>();
                    for (String m : all) {
                        comboModel.addElement(m);
                    }
                    modelCombo.setModel(comboModel);
                    String select = !current.isEmpty() ? current : all.iterator().next();
                    modelCombo.setSelectedItem(select);
                    modelCombo.getEditor().setItem(select);
                });
            } catch (Exception ignored) {
            }
        });
    }

    private String getSelectedModel() {
        Object item = modelCombo.getEditor().getItem();
        return item != null ? item.toString().trim() : "";
    }

    private void addMessageCard(String sender, String text, Color bg, Color accent, boolean showCopy) {
        JPanel card = new JPanel(new BorderLayout(0, 4));
        card.setBackground(bg);
        card.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 3, 0, 0, accent),
                JBUI.Borders.empty(8, 10)
        ));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JBLabel senderLabel = new JBLabel(sender);
        senderLabel.setFont(senderLabel.getFont().deriveFont(Font.BOLD));
        senderLabel.setForeground(accent);
        header.add(senderLabel, BorderLayout.WEST);

        if (showCopy) {
            JButton copyBtn = iconButton(AllIcons.Actions.Copy, "Copy response");
            copyBtn.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(text), null));
            header.add(copyBtn, BorderLayout.EAST);
        }

        JBTextArea body = createReadOnlyArea(text, bg, false);
        card.add(header, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);

        appendCard(card);
    }

    private void addThoughtNote(String thought) {
        JBTextArea area = createReadOnlyArea(thought, UIUtil.getPanelBackground(), false);
        area.setForeground(JBColor.GRAY);
        area.setFont(area.getFont().deriveFont(Font.ITALIC));
        area.setBorder(JBUI.Borders.empty(2, 6));
        area.setAlignmentX(Component.LEFT_ALIGNMENT);
        appendCard(area);
    }

    private void addToolCard(String title, String detail, boolean success) {
        Color borderCol = success ? SUCCESS_COLOR : FAIL_COLOR;
        JPanel card = new JPanel(new BorderLayout(0, 3));
        card.setBackground(TOOL_BG);
        card.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 3, 0, 0, borderCol),
                JBUI.Borders.empty(6, 8)
        ));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JBLabel titleLbl = new JBLabel((success ? "✓ " : "✗ ") + title);
        titleLbl.setFont(titleLbl.getFont().deriveFont(Font.BOLD, titleLbl.getFont().getSize2D() - 1f));
        titleLbl.setForeground(borderCol);
        card.add(titleLbl, BorderLayout.NORTH);

        if (detail != null && !detail.isBlank()) {
            JBTextArea detailArea = createReadOnlyArea(detail, TOOL_BG, true);
            detailArea.setForeground(JBColor.GRAY);
            card.add(detailArea, BorderLayout.CENTER);
        }

        appendCard(card);
    }

    private void addErrorCard(String errorMessage) {
        JPanel card = new JPanel(new BorderLayout(0, 6));
        card.setBackground(ERROR_BG);
        card.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 3, 0, 0, FAIL_COLOR),
                JBUI.Borders.empty(8, 10)
        ));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JBLabel title = new JBLabel("Error");
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setForeground(FAIL_COLOR);

        JBTextArea body = createReadOnlyArea(errorMessage, ERROR_BG, false);

        card.add(title, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);

        if (errorMessage != null && (errorMessage.contains("API key") || errorMessage.contains("401"))) {
            JButton openSettings = new JButton("Open Settings", AllIcons.General.Settings);
            openSettings.addActionListener(e -> ShowSettingsUtil.getInstance()
                    .showSettingsDialog(project, AgentConfigurable.class));
            JPanel btnWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            btnWrap.setOpaque(false);
            btnWrap.add(openSettings);
            card.add(btnWrap, BorderLayout.SOUTH);
        } else if (errorMessage != null && errorMessage.contains("SOVEREIGNTY_VIOLATION_RESTRICTED_CLOUD_FORBIDDEN")) {
            JButton switchRetry = new JButton("Retry with Fallback Model", AllIcons.Actions.Restart);
            switchRetry.addActionListener(e -> {
                switchRetry.setEnabled(false);
                String fallback = modelCombo.getItemCount() > 1 ? modelCombo.getItemAt(1) : getSelectedModel();
                onSwitchModelAndRetry(fallback);
            });
            JPanel btnWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            btnWrap.setOpaque(false);
            btnWrap.add(switchRetry);
            card.add(btnWrap, BorderLayout.SOUTH);
        }

        appendCard(card);
    }

    private void onSwitchModelAndRetry(String onPremModel) {
        if (running.get()) {
            return;
        }
        modelCombo.setSelectedItem(onPremModel);
        modelCombo.getEditor().setItem(onPremModel);

        AgentSettings settings = AgentSettings.getInstance();
        String apiKey = settings.getApiKey();
        if (apiKey.isEmpty()) {
            addErrorCard("API key is not configured yet.");
            return;
        }

        OpenAiClient client = getOrCreateClient(settings, apiKey);
        addThoughtNote("Switched model to " + onPremModel + " (on-premises) and retrying...");

        long turnId = activeTurnId.incrementAndGet();
        running.set(true);
        cancelled.set(false);
        updateRunningUi(true);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                agent.retryCurrentTurn(client, onPremModel, new UiAgentCallback(turnId));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (activeTurnId.get() == turnId) {
                        running.set(false);
                        hideApprovalBanner();
                        updateRunningUi(false);
                        persistCurrentSessionAsync();
                    }
                });
            }
        });
    }

    private void refreshProjectFilesAsync(boolean triggerPopupUpdate) {
        long now = System.currentTimeMillis();
        if (!cachedProjectFiles.isEmpty() && (now - projectFilesCachedAtMs) < 30_000L) {
            return;
        }
        if (!indexingFiles.compareAndSet(false, true)) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                List<String> files = fileService.collectProjectFiles(projectRoot, 15_000);
                cachedProjectFiles = files;
                projectFilesCachedAtMs = System.currentTimeMillis();
                if (triggerPopupUpdate) {
                    SwingUtilities.invokeLater(this::updateMentionPopup);
                }
            } finally {
                indexingFiles.set(false);
            }
        });
    }

    private Set<String> getOpenEditorRelativePaths() {
        Set<String> open = new HashSet<>();
        try {
            for (VirtualFile vf : FileEditorManager.getInstance(project).getOpenFiles()) {
                Path p = Path.of(vf.getPath()).toAbsolutePath().normalize();
                if (p.startsWith(projectRoot)) {
                    open.add(projectRoot.relativize(p).toString().replace('\\', '/'));
                }
            }
        } catch (Exception ignored) {
        }
        return open;
    }

    private void updateMentionPopup() {
        if (applyingMentionCompletion || !inputArea.isShowing()) {
            return;
        }
        String text = inputArea.getText();
        int caret = inputArea.getCaretPosition();
        if (caret <= 0 || caret > text.length()) {
            hideMentionPopup();
            return;
        }

        // Scan backwards from caret until whitespace or '@'
        int atPos = -1;
        for (int i = caret - 1; i >= 0; i--) {
            char ch = text.charAt(i);
            if (Character.isWhitespace(ch)) {
                break;
            }
            if (ch == '@') {
                if (i == 0 || Character.isWhitespace(text.charAt(i - 1))) {
                    atPos = i;
                }
                break;
            }
        }

        if (atPos < 0) {
            hideMentionPopup();
            return;
        }

        activeMentionAtOffset = atPos;
        String query = text.substring(atPos + 1, caret);

        refreshProjectFilesAsync(true);

        Set<String> openFiles = getOpenEditorRelativePaths();
        List<String> pool = cachedProjectFiles;
        if (pool.isEmpty() && !openFiles.isEmpty()) {
            pool = new ArrayList<>(openFiles);
        }

        List<String> suggestions = WorkspaceFileService.rankFileSuggestions(pool, openFiles, query, 14);
        if (suggestions.isEmpty()) {
            hideMentionPopup();
            return;
        }

        mentionListModel.clear();
        for (String s : suggestions) {
            mentionListModel.addElement(s);
        }
        mentionList.setSelectedIndex(0);

        int rows = Math.min(suggestions.size(), 9);
        int rowHeight = 24;
        int popupWidth = Math.max(280, inputScroll.getWidth());
        int popupHeight = rows * rowHeight + 8;

        if (!mentionPopup.isVisible() || popupHeight != lastMentionPopupHeight) {
            if (mentionPopup.isVisible()) {
                mentionPopup.setVisible(false);
            }
            mentionPopup.setPopupSize(popupWidth, popupHeight);
            mentionPopup.show(inputScroll, 0, -popupHeight - 4);
            lastMentionPopupHeight = popupHeight;
        } else {
            mentionPopup.revalidate();
            mentionPopup.repaint();
        }
        inputArea.requestFocusInWindow();
    }

    private void applyMentionSelection(String relativePath) {
        if (activeMentionAtOffset < 0) {
            hideMentionPopup();
            return;
        }
        applyingMentionCompletion = true;
        try {
            String text = inputArea.getText();
            int caret = Math.min(inputArea.getCaretPosition(), text.length());
            int start = Math.min(activeMentionAtOffset, caret);
            String replacement = "@" + relativePath + " ";
            String updated = text.substring(0, start) + replacement + text.substring(caret);
            inputArea.setText(updated);
            inputArea.setCaretPosition(start + replacement.length());
        } finally {
            applyingMentionCompletion = false;
            hideMentionPopup();
            inputArea.requestFocusInWindow();
        }
    }

    private void hideMentionPopup() {
        activeMentionAtOffset = -1;
        lastMentionPopupHeight = -1;
        if (mentionPopup.isVisible()) {
            mentionPopup.setVisible(false);
        }
    }

    private JBTextArea createReadOnlyArea(String text, Color bg, boolean mono) {
        JBTextArea area = new JBTextArea(text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBackground(bg);
        area.setBorder(JBUI.Borders.empty());
        if (mono) {
            area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, Math.max(11, area.getFont().getSize() - 1)));
        }
        return area;
    }

    private void appendCard(Component comp) {
        transcriptPanel.add(comp);
        transcriptPanel.add(Box.createVerticalStrut(8));
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = transcriptScroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private void resolveApproval(boolean approved) {
        CompletableFuture<Boolean> future = pendingApproval;
        pendingApproval = null;
        currentDiffAction = null;
        hideApprovalBanner();
        if (future != null) {
            future.complete(approved);
        }
    }

    private void hideApprovalBanner() {
        Runnable hide = () -> {
            approvalBanner.setVisible(false);
            approvalBanner.revalidate();
            approvalBanner.repaint();
            revalidate();
            repaint();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            hide.run();
        } else {
            SwingUtilities.invokeLater(hide);
        }
    }

    private static JButton iconButton(javax.swing.Icon icon, String tooltip) {
        JButton btn = new JButton(icon);
        btn.setToolTipText(tooltip);
        btn.setPreferredSize(new Dimension(28, 28));
        btn.setFocusable(false);
        return btn;
    }

    @Override
    public void dispose() {
        activeTurnId.incrementAndGet();
        cancelled.set(true);
        resolveApproval(false);
    }

    private final class UiAgentCallback implements AgentCallback {

        private final long turnId;

        private UiAgentCallback(long turnId) {
            this.turnId = turnId;
        }

        private boolean isStale() {
            return activeTurnId.get() != turnId;
        }

        @Override
        public void onStatus(String status) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    statusLabel.setText(status);
                }
            });
        }

        @Override
        public void onThought(String thought) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    addThoughtNote(thought);
                    recordAndPersist(ChatHistoryStore.ItemKind.THOUGHT, "", thought, true);
                }
            });
        }

        @Override
        public void onToolEvent(String toolName, String title, String detail, boolean success) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    addToolCard(title, detail, success);
                    recordAndPersist(ChatHistoryStore.ItemKind.TOOL, title, detail, success);
                }
            });
        }

        @Override
        public void onAssistantMessage(String message) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    addMessageCard("O2", message, ASSISTANT_BG, ACCENT_BLUE, true);
                    recordAndPersist(ChatHistoryStore.ItemKind.ASSISTANT, "O2", message, true);
                }
            });
        }

        @Override
        public void onError(String errorMessage) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    addErrorCard(errorMessage);
                    recordAndPersist(ChatHistoryStore.ItemKind.ERROR, "Error", errorMessage, false);
                }
            });
        }

        @Override
        public boolean requestFileApproval(String relativePath, String reason, String beforeContent, String afterContent) {
            if (isCancelled()) {
                return false;
            }
            if (autoApproveEdits.get()) {
                return true;
            }
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            pendingApproval = future;
            currentDiffAction = () -> SwingUtilities.invokeLater(() -> showNativeDiff(relativePath, beforeContent, afterContent));
            if (isCancelled()) {
                resolveApproval(false);
                return false;
            }

            SwingUtilities.invokeLater(() -> {
                if (isCancelled() || pendingApproval != future) {
                    return;
                }
                approvalTitleLabel.setText("Allow edit to " + relativePath + "?");
                approvalDetailLabel.setText("Reason: " + reason);
                viewDiffButton.setVisible(true);
                approvalBanner.setVisible(true);
                approvalBanner.revalidate();
                approvalBanner.repaint();
                revalidate();
                repaint();
            });

            try {
                return Boolean.TRUE.equals(future.get());
            } catch (Exception e) {
                return false;
            } finally {
                if (pendingApproval == future) {
                    pendingApproval = null;
                    currentDiffAction = null;
                    hideApprovalBanner();
                }
            }
        }

        @Override
        public boolean requestCommandApproval(String command, String cwd, String reason) {
            if (isCancelled()) {
                return false;
            }
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            pendingApproval = future;
            currentDiffAction = null;
            if (isCancelled()) {
                resolveApproval(false);
                return false;
            }

            SwingUtilities.invokeLater(() -> {
                if (isCancelled() || pendingApproval != future) {
                    return;
                }
                approvalTitleLabel.setText("Run command in '" + cwd + "'?");
                approvalDetailLabel.setText(command + "  (" + reason + ")");
                viewDiffButton.setVisible(false);
                approvalBanner.setVisible(true);
                approvalBanner.revalidate();
                approvalBanner.repaint();
                revalidate();
                repaint();
            });

            try {
                return Boolean.TRUE.equals(future.get());
            } catch (Exception e) {
                return false;
            } finally {
                if (pendingApproval == future) {
                    pendingApproval = null;
                    currentDiffAction = null;
                    hideApprovalBanner();
                }
            }
        }

        @Override
        public void onFileWritten(Path file) {
            ApplicationManager.getApplication().invokeLater(() -> {
                VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file);
                if (vf != null) {
                    vf.refresh(false, false);
                }
            });
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get() || isStale();
        }

        private void showNativeDiff(String relativePath, String beforeContent, String afterContent) {
            DiffContentFactory factory = DiffContentFactory.getInstance();
            DiffContent left = factory.create(project, beforeContent != null ? beforeContent : "");
            DiffContent right = factory.create(project, afterContent != null ? afterContent : "");
            SimpleDiffRequest req = new SimpleDiffRequest(
                    "O2 Proposed Edit: " + relativePath,
                    left,
                    right,
                    "Current (" + relativePath + ")",
                    "Proposed (" + relativePath + ")"
            );
            DiffManager.getInstance().showDiff(project, req);
        }
    }
}
