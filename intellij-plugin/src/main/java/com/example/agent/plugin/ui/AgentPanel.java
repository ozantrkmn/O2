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
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.AnimatedIcon;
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
import javax.swing.JEditorPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.CompoundBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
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

    private static final Color ACCENT_BLUE = new JBColor(0xA22629, 0xE85D60);
    private static final Color USER_ACCENT = new JBColor(0x2563EB, 0x60A5FA);
    private static final Color USER_BG = new JBColor(0xEFF6FF, 0x242C3A);
    private static final Color USER_BORDER = new JBColor(0xBFDBFE, 0x334155);
    private static final Color ASSISTANT_BG = new JBColor(0xFFFFFF, 0x262930);
    private static final Color CARD_BORDER = new JBColor(0xE2E8F0, 0x383C46);
    private static final Color TOOL_BG = new JBColor(0xF8FAFC, 0x22252B);
    private static final Color CODE_BG = new JBColor(0xF1F5F9, 0x1B1E24);
    private static final Color CODE_BORDER = new JBColor(0xCBD5E1, 0x343944);
    private static final Color INLINE_CODE_BG = new JBColor(0xE2E8F0, 0x323743);
    private static final Color INLINE_CODE_FG = new JBColor(0x991B1B, 0xFCA5A5);
    private static final Color MUTED_TEXT = new JBColor(0x52525B, 0xA8B0BC);
    private static final Color THOUGHT_BG = new JBColor(0xF8FAFC, 0x202329);
    private static final Color APPROVAL_BG = new JBColor(0xFFFBEB, 0x32291A);
    private static final Color APPROVAL_BORDER = new JBColor(0xD97706, 0xF59E0B);
    private static final Color ERROR_BG = new JBColor(0xFEF2F2, 0x3B1F22);
    private static final Color SUCCESS_COLOR = new JBColor(0x15803D, 0x4ADE80);
    private static final Color FAIL_COLOR = new JBColor(0xDC2626, 0xF87171);

    private enum ApprovalKind {
        NONE,
        FILE_EDIT,
        COMMAND
    }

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
    private RunningToolCard activeToolCard;
    private Component activeToolCardSpacer;
    private final JPanel approvalBanner;
    private final JBLabel approvalTitleLabel;
    private final JBTextArea approvalCommandArea;
    private final JBScrollPane approvalCommandScroll;
    private final JBLabel approvalReasonLabel;
    private final JBCheckBox approvalAutoApproveCheckBox;
    private final JButton viewDiffButton;
    private final JButton approveButton;
    private final JButton rejectButton;

    private final JPanel attachedBar;
    private final List<Path> attachedFiles = new ArrayList<>();
    private final JBCheckBox autoApproveCheckBox;
    private final JBCheckBox autoApproveCommandsCheckBox;
    private final JBLabel statusLabel;
    private final JBTextArea inputArea;
    private final JBScrollPane inputScroll;
    private final JButton sendOrStopButton;
    private int chatFontSize;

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
    private final AtomicBoolean autoApproveCommands = new AtomicBoolean(false);
    private final AtomicLong activeTurnId = new AtomicLong(0L);

    private volatile OpenAiClient cachedClient;
    private volatile String cachedClientKey = "";
    private volatile CompletableFuture<Boolean> pendingApproval;
    private volatile ApprovalKind pendingApprovalKind = ApprovalKind.NONE;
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
        this.chatFontSize = clampFontSize(AgentSettings.getInstance().getState().chatFontSize);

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
            syncSettingsToUi();
            loadModelsAsync();
        });

        topRightButtons.add(refreshModelsBtn);
        topRightButtons.add(historyBtn);
        topRightButtons.add(newChatBtn);
        topRightButtons.add(settingsBtn);

        topBar.add(modelCombo, BorderLayout.CENTER);
        topBar.add(topRightButtons, BorderLayout.EAST);

        // Active chat title strip (click title to open chat history; quick font zoom on right)
        JPanel titleStrip = new JPanel(new BorderLayout(6, 0));
        titleStrip.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(4, 10)
        ));

        chatTitleLabel = new JBLabel("New Chat", AllIcons.Vcs.History, JBLabel.LEFT);
        chatTitleLabel.setFont(chatTitleLabel.getFont().deriveFont(Font.BOLD));
        chatTitleLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        chatTitleLabel.setToolTipText("Click to browse or switch chats");
        chatTitleLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                toggleHistoryView();
            }
        });

        JPanel titleRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        titleRight.setOpaque(false);

        JButton fontDownBtn = compactTextButton("A−", "Decrease chat font size");
        fontDownBtn.addActionListener(e -> adjustChatFontSize(-1));

        JButton fontUpBtn = compactTextButton("A+", "Increase chat font size");
        fontUpBtn.addActionListener(e -> adjustChatFontSize(1));

        JBLabel switchHint = new JBLabel("Chats ▾");
        switchHint.setForeground(MUTED_TEXT);
        switchHint.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        switchHint.setToolTipText("Browse or switch chats");
        switchHint.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                toggleHistoryView();
            }
        });

        titleRight.add(fontDownBtn);
        titleRight.add(fontUpBtn);
        titleRight.add(Box.createHorizontalStrut(4));
        titleRight.add(switchHint);

        titleStrip.add(chatTitleLabel, BorderLayout.CENTER);
        titleStrip.add(titleRight, BorderLayout.EAST);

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
        transcriptPanel.setBorder(JBUI.Borders.empty(10));
        transcriptPanel.setBackground(UIUtil.getPanelBackground());

        ScrollablePanel transcriptWrapper = new ScrollablePanel(new BorderLayout());
        transcriptWrapper.add(transcriptPanel, BorderLayout.NORTH);
        transcriptWrapper.setBackground(UIUtil.getPanelBackground());

        transcriptScroll = new JBScrollPane(
                transcriptWrapper,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );
        transcriptScroll.setBorder(JBUI.Borders.empty());
        transcriptScroll.getVerticalScrollBar().setUnitIncrement(20);
        transcriptScroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                transcriptPanel.revalidate();
            }
        });
        chatViewPanel.add(transcriptScroll, BorderLayout.CENTER);

        // --- Bottom Area (Approval Banner + Composer) ---
        JPanel bottomContainer = new JPanel();
        bottomContainer.setLayout(new BoxLayout(bottomContainer, BoxLayout.Y_AXIS));

        approvalBanner = new JPanel(new BorderLayout(0, 6));
        approvalBanner.setBackground(APPROVAL_BG);
        approvalBanner.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(2, 0, 0, 0, APPROVAL_BORDER),
                JBUI.Borders.empty(10, 12)
        ));
        approvalBanner.setVisible(false);

        approvalTitleLabel = new JBLabel("", AllIcons.General.Warning, JBLabel.LEFT);
        approvalTitleLabel.setFont(getChatBodyFont(Font.BOLD));
        approvalTitleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        approvalCommandArea = new JBTextArea(2, 24);
        approvalCommandArea.setEditable(false);
        approvalCommandArea.setLineWrap(true);
        approvalCommandArea.setWrapStyleWord(true);
        approvalCommandArea.setFont(getMonoFont());
        approvalCommandArea.setBackground(CODE_BG);
        approvalCommandArea.setForeground(UIUtil.getLabelForeground());
        approvalCommandArea.setBorder(JBUI.Borders.empty(6, 8));

        approvalCommandScroll = new JBScrollPane(
                approvalCommandArea,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );
        approvalCommandScroll.setBorder(BorderFactory.createLineBorder(CODE_BORDER));
        approvalCommandScroll.setPreferredSize(new Dimension(240, JBUI.scale(52)));
        approvalCommandScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, JBUI.scale(96)));
        approvalCommandScroll.setAlignmentX(Component.LEFT_ALIGNMENT);

        approvalReasonLabel = new JBLabel();
        approvalReasonLabel.setForeground(MUTED_TEXT);
        approvalReasonLabel.setFont(getChatSmallFont());
        approvalReasonLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        approvalAutoApproveCheckBox = new JBCheckBox("Auto-approve further commands", false);
        approvalAutoApproveCheckBox.setOpaque(false);
        approvalAutoApproveCheckBox.setFont(getChatSmallFont());
        approvalAutoApproveCheckBox.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel approvalTextCol = new JPanel();
        approvalTextCol.setLayout(new BoxLayout(approvalTextCol, BoxLayout.Y_AXIS));
        approvalTextCol.setOpaque(false);
        approvalTextCol.add(approvalTitleLabel);
        approvalTextCol.add(Box.createVerticalStrut(6));
        approvalTextCol.add(approvalCommandScroll);
        approvalTextCol.add(Box.createVerticalStrut(4));
        approvalTextCol.add(approvalReasonLabel);
        approvalTextCol.add(Box.createVerticalStrut(4));
        approvalTextCol.add(approvalAutoApproveCheckBox);

        viewDiffButton = new JButton("View Diff", AllIcons.Actions.Diff);
        viewDiffButton.addActionListener(e -> {
            Runnable action = currentDiffAction;
            if (action != null) {
                action.run();
            }
        });

        approveButton = new JButton("Approve", AllIcons.Actions.Checked);
        approveButton.putClientProperty("JButton.buttonType", "default");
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
                JBUI.Borders.empty(8, 10, 8, 10)
        ));

        attachedBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        attachedBar.setVisible(false);

        JPanel composerTop = new JPanel(new BorderLayout(0, 4));
        composerTop.add(attachedBar, BorderLayout.NORTH);

        JPanel controlsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton attachActiveBtn = new JButton("@ File");
        attachActiveBtn.setToolTipText("Attach the currently open editor file to this prompt");
        attachActiveBtn.addActionListener(e -> onAttachActiveFile());

        AgentSettings.State initialSettings = AgentSettings.getInstance().getState();
        autoApproveEdits.set(initialSettings.autoApproveEdits);
        autoApproveCheckBox = new JBCheckBox("Auto-edits", initialSettings.autoApproveEdits);
        autoApproveCheckBox.setToolTipText("Automatically approve file edits without asking");
        autoApproveCheckBox.addActionListener(e -> autoApproveEdits.set(autoApproveCheckBox.isSelected()));

        autoApproveCommands.set(initialSettings.autoApproveCommands);
        autoApproveCommandsCheckBox = new JBCheckBox("Auto-cmds", initialSettings.autoApproveCommands);
        autoApproveCommandsCheckBox.setToolTipText("Automatically approve shell commands (git, powershell, mvn, etc.) without asking");
        autoApproveCommandsCheckBox.addActionListener(e -> autoApproveCommands.set(autoApproveCommandsCheckBox.isSelected()));

        controlsRow.add(attachActiveBtn);
        controlsRow.add(autoApproveCheckBox);
        controlsRow.add(autoApproveCommandsCheckBox);
        composerTop.add(controlsRow, BorderLayout.SOUTH);

        inputArea = new JBTextArea(3, 20);
        inputArea.setLineWrap(true);
        inputArea.setWrapStyleWord(true);
        inputArea.setFont(getChatBodyFont(Font.PLAIN));
        inputArea.setBorder(JBUI.Borders.empty(6, 8));
        inputArea.getEmptyText().setText("Ask O2... Type @ to attach files (Enter to send, Shift+Enter for newline)");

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

        statusLabel = new JBLabel("Ready");
        statusLabel.setForeground(MUTED_TEXT);
        statusLabel.setFont(getChatSmallFont());

        JBLabel shortcutHint = new JBLabel("Enter send · Shift+Enter newline");
        shortcutHint.setForeground(MUTED_TEXT);
        shortcutHint.setFont(getChatSmallFont());

        JPanel statusRow = new JPanel(new BorderLayout(6, 0));
        statusRow.setBorder(JBUI.Borders.emptyTop(2));
        statusRow.add(statusLabel, BorderLayout.CENTER);
        statusRow.add(shortcutHint, BorderLayout.EAST);

        composer.add(composerTop, BorderLayout.NORTH);
        composer.add(inputRow, BorderLayout.CENTER);
        composer.add(statusRow, BorderLayout.SOUTH);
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
        clearActiveToolCard();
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
        clearActiveToolCard();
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
            case USER -> addMessageCard("You", item.text(), USER_BG, USER_ACCENT, false);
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
                ? "**Welcome to O2!**\n\nClick the **Settings** icon in the top-right to configure your API key and endpoint, then ask anything about your project."
                : "**Ready to help** with `" + project.getName() + "`.\n\n- Type `@` to attach project files\n- Use **A− / A+** above to adjust chat font size\n- Click **Chats ▾** to switch between saved conversations";
        addMessageCard("O2", msg, ASSISTANT_BG, ACCENT_BLUE, false);
    }

    private void onNewChat() {
        activeTurnId.incrementAndGet();
        if (running.getAndSet(false)) {
            onStop();
            updateRunningUi(false);
        }
        hideApprovalBanner();
        clearActiveToolCard();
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
        addMessageCard("You", displayStr, USER_BG, USER_ACCENT, false);
        scrollToBottom();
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
                        clearActiveToolCard();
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
            statusLabel.setIcon(AnimatedIcon.Default.INSTANCE);
        } else {
            sendOrStopButton.setText("Send");
            sendOrStopButton.setIcon(AllIcons.Actions.Execute);
            statusLabel.setIcon(null);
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
        boolean isUser = "You".equals(sender);
        Color borderColor = isUser ? USER_BORDER : CARD_BORDER;
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 6), bg, borderColor, 10);
        card.setBorder(JBUI.Borders.empty(10, 12));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JBLabel senderLabel = new JBLabel(sender);
        senderLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        senderLabel.setForeground(accent);
        header.add(senderLabel, BorderLayout.WEST);

        if (showCopy) {
            JButton copyBtn = iconButton(AllIcons.Actions.Copy, "Copy response");
            copyBtn.addActionListener(e -> {
                Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new StringSelection(text), null);
                copyBtn.setIcon(AllIcons.Actions.Checked);
                copyBtn.setToolTipText("Copied!");
                Timer resetTimer = new Timer(1500, evt -> {
                    copyBtn.setIcon(AllIcons.Actions.Copy);
                    copyBtn.setToolTipText("Copy response");
                });
                resetTimer.setRepeats(false);
                resetTimer.start();
            });
            header.add(copyBtn, BorderLayout.EAST);
        }

        Component body = isUser
                ? createReadOnlyArea(text, bg, false)
                : createMarkdownPane(text, bg);
        card.add(header, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);

        appendCard(card);
    }

    private void addThoughtNote(String thought) {
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 2), THOUGHT_BG, CARD_BORDER, 8);
        card.setBorder(JBUI.Borders.empty(7, 11));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JBTextArea area = createReadOnlyArea(thought, THOUGHT_BG, false);
        area.setForeground(MUTED_TEXT);
        area.setFont(getChatBodyFont(Font.PLAIN).deriveFont((float) Math.max(11, chatFontSize - 1)));
        card.add(area, BorderLayout.CENTER);
        appendCard(card);
    }

    private void addToolCard(String title, String detail, boolean success) {
        Color statusColor = success ? SUCCESS_COLOR : FAIL_COLOR;
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 4), TOOL_BG, CARD_BORDER, 8);
        card.setBorder(JBUI.Borders.empty(7, 10));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        boolean hasDetail = detail != null && !detail.isBlank();
        boolean initiallyExpanded = hasDetail && !success;

        JPanel header = new JPanel(new BorderLayout(6, 0));
        header.setOpaque(false);

        JBLabel titleLbl = new JBLabel((success ? "✓ " : "✗ ") + title);
        titleLbl.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        titleLbl.setForeground(statusColor);
        header.add(titleLbl, BorderLayout.CENTER);

        JBLabel toggleLbl = new JBLabel(initiallyExpanded ? "▾ Hide" : "▸ Details");
        toggleLbl.setFont(getChatSmallFont());
        toggleLbl.setForeground(MUTED_TEXT);
        if (hasDetail) {
            header.add(toggleLbl, BorderLayout.EAST);
            header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            header.setToolTipText("Click to expand or collapse output");
        }

        card.add(header, BorderLayout.NORTH);

        if (hasDetail) {
            JPanel detailWrap = new JPanel(new BorderLayout());
            detailWrap.setBackground(CODE_BG);
            detailWrap.setBorder(new CompoundBorder(
                    BorderFactory.createLineBorder(CODE_BORDER),
                    JBUI.Borders.empty(6, 8)
            ));
            JBTextArea detailArea = createReadOnlyArea(detail, CODE_BG, true);
            detailArea.setForeground(UIUtil.getLabelForeground());
            detailWrap.add(detailArea, BorderLayout.CENTER);
            detailWrap.setVisible(initiallyExpanded);
            card.add(detailWrap, BorderLayout.CENTER);

            header.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    boolean next = !detailWrap.isVisible();
                    detailWrap.setVisible(next);
                    toggleLbl.setText(next ? "▾ Hide" : "▸ Details");
                    card.revalidate();
                    card.repaint();
                    transcriptPanel.revalidate();
                }
            });
        }

        appendCard(card);
    }

    private void addErrorCard(String errorMessage) {
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 6), ERROR_BG, FAIL_COLOR, 10);
        card.setBorder(JBUI.Borders.empty(10, 12));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JBLabel title = new JBLabel("Error", AllIcons.General.Error, JBLabel.LEFT);
        title.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        title.setForeground(FAIL_COLOR);

        JBTextArea body = createReadOnlyArea(errorMessage, ERROR_BG, false);

        card.add(title, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);

        if (errorMessage != null && (errorMessage.contains("API key") || errorMessage.contains("401"))) {
            JButton openSettings = new JButton("Open Settings", AllIcons.General.Settings);
            openSettings.addActionListener(e -> {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
                syncSettingsToUi();
            });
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
                        clearActiveToolCard();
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
        area.setForeground(UIUtil.getLabelForeground());
        area.setBorder(JBUI.Borders.empty());
        area.setFont(mono ? getMonoFont() : getChatBodyFont(Font.PLAIN));
        return area;
    }

    private JEditorPane createMarkdownPane(String markdown, Color bg) {
        JEditorPane pane = new JEditorPane();
        pane.setContentType("text/html");
        pane.setEditorKit(new HTMLEditorKit());
        pane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        pane.setEditable(false);
        pane.setOpaque(false);
        pane.setBackground(bg);
        pane.setBorder(JBUI.Borders.empty());
        pane.setFont(getChatBodyFont(Font.PLAIN));
        pane.setText(MarkdownHtmlRenderer.renderMarkdown(markdown, buildMarkdownTheme()));
        pane.setCaretPosition(0);
        return pane;
    }

    private MarkdownHtmlRenderer.Theme buildMarkdownTheme() {
        Font body = getChatBodyFont(Font.PLAIN);
        Font mono = getMonoFont();
        return new MarkdownHtmlRenderer.Theme(
                body.getFamily(),
                mono.getFamily(),
                body.getSize(),
                UIUtil.getLabelForeground(),
                MUTED_TEXT,
                ACCENT_BLUE,
                CODE_BG,
                CODE_BORDER,
                INLINE_CODE_BG,
                INLINE_CODE_FG,
                ACCENT_BLUE
        );
    }

    private Font getChatBodyFont(int style) {
        Font base = UIUtil.getLabelFont();
        return base.deriveFont(style, JBUI.scaleFontSize((float) chatFontSize));
    }

    private Font getChatSmallFont() {
        Font base = UIUtil.getLabelFont();
        return base.deriveFont(Font.PLAIN, JBUI.scaleFontSize((float) Math.max(11, chatFontSize - 2)));
    }

    private Font getMonoFont() {
        String family = Font.MONOSPACED;
        try {
            String editorFont = EditorColorsManager.getInstance().getGlobalScheme().getEditorFontName();
            if (editorFont != null && !editorFont.isBlank()) {
                family = editorFont;
            }
        } catch (Exception ignored) {
        }
        return new Font(family, Font.PLAIN, Math.round(JBUI.scaleFontSize((float) Math.max(11, chatFontSize - 1))));
    }

    private static int clampFontSize(int size) {
        if (size < AgentSettings.MIN_CHAT_FONT_SIZE) {
            return AgentSettings.DEFAULT_CHAT_FONT_SIZE;
        }
        return Math.min(size, AgentSettings.MAX_CHAT_FONT_SIZE);
    }

    private void adjustChatFontSize(int delta) {
        int updated = Math.max(
                AgentSettings.MIN_CHAT_FONT_SIZE,
                Math.min(AgentSettings.MAX_CHAT_FONT_SIZE, chatFontSize + delta));
        if (updated == chatFontSize) {
            return;
        }
        chatFontSize = updated;
        AgentSettings.getInstance().getState().chatFontSize = updated;
        applyTypographyUpdates();
    }

    private void syncSettingsToUi() {
        AgentSettings.State s = AgentSettings.getInstance().getState();
        autoApproveEdits.set(s.autoApproveEdits);
        autoApproveCheckBox.setSelected(s.autoApproveEdits);
        autoApproveCommands.set(s.autoApproveCommands);
        autoApproveCommandsCheckBox.setSelected(s.autoApproveCommands);

        int configuredSize = clampFontSize(s.chatFontSize);
        if (configuredSize != chatFontSize) {
            chatFontSize = configuredSize;
            applyTypographyUpdates();
        }
    }

    private void applyTypographyUpdates() {
        inputArea.setFont(getChatBodyFont(Font.PLAIN));
        approvalTitleLabel.setFont(getChatBodyFont(Font.BOLD));
        approvalCommandArea.setFont(getMonoFont());
        approvalReasonLabel.setFont(getChatSmallFont());
        approvalAutoApproveCheckBox.setFont(getChatSmallFont());
        statusLabel.setFont(getChatSmallFont());

        // Re-render current transcript with updated font size
        clearActiveToolCard();
        transcriptPanel.removeAll();
        if (currentSession == null || currentSession.transcript.isEmpty()) {
            addWelcomeCard();
        } else {
            for (ChatHistoryStore.TranscriptItem item : currentSession.transcript) {
                renderTranscriptItem(item);
            }
        }
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
    }

    private boolean isNearBottom() {
        JScrollBar bar = transcriptScroll.getVerticalScrollBar();
        int extent = bar.getModel().getExtent();
        int max = bar.getMaximum();
        int val = bar.getValue();
        return (val + extent + 80) >= max;
    }

    private void scrollToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = transcriptScroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private void showRunningToolCard(String title) {
        clearActiveToolCard();
        boolean shouldScroll = isNearBottom();
        RunningToolCard card = new RunningToolCard(title);
        Component spacer = Box.createVerticalStrut(10);
        activeToolCard = card;
        activeToolCardSpacer = spacer;
        transcriptPanel.add(card);
        transcriptPanel.add(spacer);
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        if (shouldScroll) {
            scrollToBottom();
        }
    }

    private void clearActiveToolCard() {
        Runnable clear = () -> {
            if (activeToolCard != null) {
                activeToolCard.stopTimer();
                transcriptPanel.remove(activeToolCard);
                activeToolCard = null;
            }
            if (activeToolCardSpacer != null) {
                transcriptPanel.remove(activeToolCardSpacer);
                activeToolCardSpacer = null;
            }
            transcriptPanel.revalidate();
            transcriptPanel.repaint();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            clear.run();
        } else {
            SwingUtilities.invokeLater(clear);
        }
    }

    private void appendCard(Component comp) {
        boolean shouldScroll = isNearBottom();
        transcriptPanel.add(comp);
        transcriptPanel.add(Box.createVerticalStrut(10));
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        if (shouldScroll) {
            scrollToBottom();
        }
    }

    private void resolveApproval(boolean approved) {
        CompletableFuture<Boolean> future = pendingApproval;
        ApprovalKind kind = pendingApprovalKind;
        pendingApproval = null;
        pendingApprovalKind = ApprovalKind.NONE;
        currentDiffAction = null;

        if (approved && SwingUtilities.isEventDispatchThread() && approvalAutoApproveCheckBox.isSelected()) {
            if (kind == ApprovalKind.COMMAND) {
                autoApproveCommands.set(true);
                autoApproveCommandsCheckBox.setSelected(true);
            } else if (kind == ApprovalKind.FILE_EDIT) {
                autoApproveEdits.set(true);
                autoApproveCheckBox.setSelected(true);
            }
        }

        hideApprovalBanner();
        if (future != null) {
            future.complete(approved);
        }
    }

    private void hideApprovalBanner() {
        Runnable hide = () -> {
            approvalAutoApproveCheckBox.setSelected(false);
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

    private static JButton compactTextButton(String label, String tooltip) {
        JButton btn = new JButton(label);
        btn.setToolTipText(tooltip);
        btn.setFocusable(false);
        btn.setMargin(JBUI.insets(1, 5));
        btn.setFont(UIUtil.getLabelFont().deriveFont(Font.BOLD, JBUI.scaleFontSize(11f)));
        return btn;
    }

    private static final class ScrollablePanel extends JPanel implements Scrollable {
        ScrollablePanel(BorderLayout layout) {
            super(layout);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return Math.max(24, visibleRect.height - 24);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static class RoundedPanel extends JPanel {
        private final Color fillColor;
        private final Color borderColor;
        private final int arc;

        RoundedPanel(BorderLayout layout, Color fillColor, Color borderColor, int arc) {
            super(layout);
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.arc = arc;
            setOpaque(false);
        }

        @Override
        public Dimension getMaximumSize() {
            Dimension pref = getPreferredSize();
            return new Dimension(Integer.MAX_VALUE, pref.height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(fillColor);
                g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                g2.setColor(borderColor);
                g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    private final class RunningToolCard extends RoundedPanel {
        private static final int MAX_LIVE_CHARS = 8_000;

        private final long startedAtMs;
        private final JBLabel elapsedLabel;
        private final JBTextArea liveOutputArea;
        private final JBScrollPane liveOutputScroll;
        private final StringBuilder outputBuffer = new StringBuilder();
        private final Timer elapsedTimer;

        RunningToolCard(String title) {
            super(new BorderLayout(0, 6), TOOL_BG, USER_ACCENT, 8);
            this.startedAtMs = System.currentTimeMillis();
            setBorder(JBUI.Borders.empty(8, 10));
            setAlignmentX(Component.LEFT_ALIGNMENT);

            JPanel header = new JPanel(new BorderLayout(8, 0));
            header.setOpaque(false);

            JBLabel titleLbl = new JBLabel(title, AnimatedIcon.Default.INSTANCE, JBLabel.LEFT);
            titleLbl.setFont(getChatSmallFont().deriveFont(Font.BOLD));
            titleLbl.setForeground(USER_ACCENT);

            elapsedLabel = new JBLabel("Running · 0s");
            elapsedLabel.setFont(getChatSmallFont());
            elapsedLabel.setForeground(MUTED_TEXT);

            header.add(titleLbl, BorderLayout.CENTER);
            header.add(elapsedLabel, BorderLayout.EAST);
            add(header, BorderLayout.NORTH);

            liveOutputArea = new JBTextArea();
            liveOutputArea.setEditable(false);
            liveOutputArea.setLineWrap(true);
            liveOutputArea.setWrapStyleWord(true);
            liveOutputArea.setFont(getMonoFont());
            liveOutputArea.setBackground(CODE_BG);
            liveOutputArea.setForeground(UIUtil.getLabelForeground());
            liveOutputArea.setBorder(JBUI.Borders.empty(6, 8));

            liveOutputScroll = new JBScrollPane(
                    liveOutputArea,
                    ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            );
            liveOutputScroll.setBorder(BorderFactory.createLineBorder(CODE_BORDER));
            liveOutputScroll.setPreferredSize(new Dimension(240, JBUI.scale(120)));
            liveOutputScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, JBUI.scale(150)));
            liveOutputScroll.setVisible(false);
            add(liveOutputScroll, BorderLayout.CENTER);

            elapsedTimer = new Timer(1000, e -> {
                long sec = Math.max(0L, (System.currentTimeMillis() - startedAtMs) / 1000L);
                elapsedLabel.setText("Running · " + sec + "s");
            });
            elapsedTimer.setRepeats(true);
            elapsedTimer.start();
        }

        void appendOutput(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            outputBuffer.append(chunk);
            if (outputBuffer.length() > MAX_LIVE_CHARS) {
                outputBuffer.delete(0, outputBuffer.length() - MAX_LIVE_CHARS);
            }
            boolean revealed = !liveOutputScroll.isVisible();
            if (revealed) {
                liveOutputScroll.setVisible(true);
            }
            liveOutputArea.setText(outputBuffer.toString());
            liveOutputArea.setCaretPosition(liveOutputArea.getDocument().getLength());
            if (revealed) {
                revalidate();
                transcriptPanel.revalidate();
            }
        }

        String elapsedLabelSuffix() {
            long elapsedMs = Math.max(0L, System.currentTimeMillis() - startedAtMs);
            if (elapsedMs < 1000L) {
                return "";
            }
            return " (" + (elapsedMs / 1000L) + "s)";
        }

        void stopTimer() {
            elapsedTimer.stop();
        }
    }

    @Override
    public void dispose() {
        activeTurnId.incrementAndGet();
        cancelled.set(true);
        clearActiveToolCard();
        resolveApproval(false);
    }

    private final class UiAgentCallback implements AgentCallback {

        private final long turnId;
        private final Object outputLock = new Object();
        private final StringBuilder pendingOutput = new StringBuilder();
        private final AtomicBoolean outputFlushScheduled = new AtomicBoolean(false);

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
        public void onToolStarted(String toolName, String title) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    showRunningToolCard(title);
                }
            });
        }

        @Override
        public void onToolOutput(String toolName, String chunk) {
            if (chunk == null || chunk.isEmpty() || isStale()) {
                return;
            }
            synchronized (outputLock) {
                pendingOutput.append(chunk);
                if (pendingOutput.length() > 16_000) {
                    pendingOutput.delete(0, pendingOutput.length() - 16_000);
                }
            }
            if (outputFlushScheduled.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(() -> {
                    outputFlushScheduled.set(false);
                    if (isStale() || activeToolCard == null) {
                        synchronized (outputLock) {
                            pendingOutput.setLength(0);
                        }
                        return;
                    }
                    String batch;
                    synchronized (outputLock) {
                        batch = pendingOutput.toString();
                        pendingOutput.setLength(0);
                    }
                    if (!batch.isEmpty()) {
                        boolean shouldScroll = isNearBottom();
                        activeToolCard.appendOutput(batch);
                        if (shouldScroll) {
                            scrollToBottom();
                        }
                    }
                });
            }
        }

        @Override
        public void onToolEvent(String toolName, String title, String detail, boolean success) {
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    String durationSuffix = activeToolCard != null ? activeToolCard.elapsedLabelSuffix() : "";
                    clearActiveToolCard();
                    String displayTitle = title + durationSuffix;
                    addToolCard(displayTitle, detail, success);
                    recordAndPersist(ChatHistoryStore.ItemKind.TOOL, displayTitle, detail, success);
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
            pendingApprovalKind = ApprovalKind.FILE_EDIT;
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
                approvalCommandArea.setText(relativePath);
                approvalCommandArea.setCaretPosition(0);
                approvalCommandScroll.setVisible(false);
                approvalReasonLabel.setText("Reason: " + reason);
                approvalReasonLabel.setVisible(reason != null && !reason.isBlank());
                approvalAutoApproveCheckBox.setText("Auto-approve further file edits");
                approvalAutoApproveCheckBox.setToolTipText("Automatically approve all subsequent file edits in this session");
                approvalAutoApproveCheckBox.setSelected(false);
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
                    pendingApprovalKind = ApprovalKind.NONE;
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
            if (autoApproveCommands.get()) {
                return true;
            }
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            pendingApproval = future;
            pendingApprovalKind = ApprovalKind.COMMAND;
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
                approvalCommandArea.setText(command);
                approvalCommandArea.setCaretPosition(0);
                approvalCommandScroll.setVisible(true);
                boolean showReason = reason != null && !reason.isBlank() && !reason.equals("Run command: " + command);
                approvalReasonLabel.setText(showReason ? "Reason: " + reason : "");
                approvalReasonLabel.setVisible(showReason);
                approvalAutoApproveCheckBox.setText("Auto-approve further commands");
                approvalAutoApproveCheckBox.setToolTipText("Automatically approve all subsequent shell commands (git, powershell, mvn, etc.) in this session");
                approvalAutoApproveCheckBox.setSelected(false);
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
                    pendingApprovalKind = ApprovalKind.NONE;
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
