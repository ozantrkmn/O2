package com.o2.agent.plugin.ui;

import com.o2.agent.plugin.AgentConfigurable;
import com.o2.agent.plugin.AgentSettings;
import com.o2.agent.plugin.engine.AgentCallback;
import com.o2.agent.plugin.engine.ChatHistoryStore;
import com.o2.agent.plugin.engine.CommandRunner;
import com.o2.agent.plugin.engine.ContextManager;
import com.o2.agent.plugin.engine.LlmClient;
import com.o2.agent.plugin.engine.OpenAiClient;
import com.o2.agent.plugin.engine.StandaloneCodingAgent;
import com.o2.agent.plugin.engine.WebUiAuthClient;
import com.o2.agent.plugin.engine.WebUiLlmClient;
import com.o2.agent.plugin.engine.WorkspaceFileService;
import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ProjectRootManager;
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

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JScrollBar;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SizeRequirements;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.CompoundBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.BoxView;
import javax.swing.text.ComponentView;
import javax.swing.text.DefaultStyledDocument;
import javax.swing.text.Element;
import javax.swing.text.IconView;
import javax.swing.text.LabelView;
import javax.swing.text.ParagraphView;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.StyledEditorKit;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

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
    private final JButton accountBtn;
    private final JBLabel modeBadgeLabel;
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
    private LiveStreamCard activeStreamCard;
    private Component activeStreamCardSpacer;
    private final JPanel approvalBanner;
    private final JBLabel approvalTitleLabel;
    private final JBTextArea approvalCommandArea;
    private final JBScrollPane approvalCommandScroll;
    private final JBLabel approvalReasonLabel;
    private final JBCheckBox approvalAutoApproveCheckBox;
    private final JButton viewDiffButton;
    private final JButton approveButton;
    private final JButton rejectButton;

    private final JButton optionsButton;
    private final JPopupMenu optionsPopup;
    private final Map<StandaloneCodingAgent.AgentMode, JRadioButtonMenuItem> modeMenuItems = new LinkedHashMap<>();
    private final Map<LlmClient.ReasoningEffort, JRadioButtonMenuItem> effortMenuItems = new LinkedHashMap<>();
    private final JCheckBoxMenuItem autoEditsMenuItem;
    private final JCheckBoxMenuItem autoCmdsMenuItem;
    private volatile StandaloneCodingAgent.AgentMode selectedAgentMode;
    private volatile LlmClient.ReasoningEffort selectedReasoningEffort;
    private final RoundedPanel statusPill;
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

    private volatile LlmClient cachedClient;
    private volatile String cachedClientKey = "";
    private final AtomicLong modelLoadSeq = new AtomicLong(0L);
    private volatile boolean webSessionExpired = false;
    private String lastAuthFingerprint = "";
    private final Timer sessionKeepAliveTimer;
    private volatile CompletableFuture<Boolean> pendingApproval;
    private volatile ApprovalKind pendingApprovalKind = ApprovalKind.NONE;
    private volatile Runnable currentDiffAction;

    public AgentPanel(@NotNull Project project) {
        super(new BorderLayout());
        this.project = project;
        String basePath = project.getBasePath();
        this.projectRoot = basePath != null ? Path.of(basePath) : Path.of(System.getProperty("user.home"));
        this.fileService = new WorkspaceFileService();
        this.agent = new StandaloneCodingAgent(
                projectRoot,
                this.fileService,
                new ContextManager(),
                new CommandRunner(this::resolveIdeCommandEnvironment),
                new IntelliJIdeBridge(project, projectRoot));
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
        populateDefaultModels(true);

        JPanel topRightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        topRightButtons.setOpaque(false);

        accountBtn = iconButton(AllIcons.General.User, "Sign in with Web Browser (Open WebUI / SSO)");
        accountBtn.addActionListener(e -> onOpenWebLoginDialog());

        JButton refreshModelsBtn = iconButton(AllIcons.Actions.Refresh, "Refresh available models from server");
        refreshModelsBtn.addActionListener(e -> loadModelsAsync());

        JButton historyBtn = iconButton(AllIcons.Vcs.History, "Chats (switch, rename, delete older chats)");
        historyBtn.addActionListener(e -> toggleHistoryView());

        JButton newChatBtn = iconButton(AllIcons.General.Add, "New Chat");
        newChatBtn.addActionListener(e -> onNewChat());

        JButton settingsBtn = iconButton(AllIcons.General.Settings, "O2 Settings");
        settingsBtn.addActionListener(e -> {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
            onSettingsChanged();
        });

        topRightButtons.add(accountBtn);
        topRightButtons.add(refreshModelsBtn);
        topRightButtons.add(historyBtn);
        topRightButtons.add(newChatBtn);
        topRightButtons.add(settingsBtn);

        topBar.add(modelCombo, BorderLayout.CENTER);
        topBar.add(topRightButtons, BorderLayout.EAST);

        // Active chat title strip (click title to open chat history; mode badge, plugin version & switcher on right)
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

        JPanel titleRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        titleRight.setOpaque(false);

        modeBadgeLabel = new JBLabel();
        modeBadgeLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        modeBadgeLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        modeBadgeLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (AgentSettings.getInstance().isWebBrowserMode()) {
                    onOpenWebLoginDialog();
                } else {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
                    onSettingsChanged();
                }
            }
        });

        String pluginVersion = AgentSettings.getPluginVersion();
        JBLabel versionLabel = new JBLabel("v" + pluginVersion);
        versionLabel.setForeground(MUTED_TEXT);
        versionLabel.setFont(getChatSmallFont());
        versionLabel.setToolTipText("O2 Plugin v" + pluginVersion);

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

        titleRight.add(modeBadgeLabel);
        titleRight.add(new JBLabel("·") {{
            setForeground(MUTED_TEXT);
        }});
        titleRight.add(versionLabel);
        titleRight.add(new JBLabel("·") {{
            setForeground(MUTED_TEXT);
        }});
        titleRight.add(switchHint);

        titleStrip.add(chatTitleLabel, BorderLayout.CENTER);
        titleStrip.add(titleRight, BorderLayout.EAST);

        headerContainer.add(topBar);
        headerContainer.add(titleStrip);
        add(headerContainer, BorderLayout.NORTH);
        lastAuthFingerprint = computeAuthFingerprint(AgentSettings.getInstance());
        updateAuthIndicators();
        AgentSettings.getInstance().addChangeListener(this, this::onSettingsChanged);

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
                invalidateSubtree(transcriptPanel);
                transcriptPanel.revalidate();
                transcriptPanel.repaint();
            }
        });

        statusLabel = new JBLabel("Ready");
        statusLabel.setFont(getChatBodyFont(Font.BOLD).deriveFont((float) Math.max(11, chatFontSize - 1)));
        statusLabel.setIconTextGap(JBUI.scale(7));

        statusPill = new RoundedPanel(new BorderLayout(8, 0), TOOL_BG, CARD_BORDER, 10);
        statusPill.setBorder(JBUI.Borders.empty(6, 10));
        statusPill.add(statusLabel, BorderLayout.CENTER);
        setStatusMessage("Ready");

        JPanel chatStatusWrapper = new JPanel(new BorderLayout());
        chatStatusWrapper.setBackground(UIUtil.getPanelBackground());
        chatStatusWrapper.setBorder(JBUI.Borders.empty(4, 10, 8, 10));
        chatStatusWrapper.add(statusPill, BorderLayout.CENTER);

        JPanel chatBoxArea = new JPanel(new BorderLayout());
        chatBoxArea.setBackground(UIUtil.getPanelBackground());
        chatBoxArea.add(transcriptScroll, BorderLayout.CENTER);
        chatBoxArea.add(chatStatusWrapper, BorderLayout.SOUTH);
        chatViewPanel.add(chatBoxArea, BorderLayout.CENTER);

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

        AgentSettings.State initialSettings = AgentSettings.getInstance().getState();
        selectedAgentMode = StandaloneCodingAgent.AgentMode.fromValue(initialSettings.agentMode);
        selectedReasoningEffort = LlmClient.ReasoningEffort.fromValue(initialSettings.reasoningEffort);
        autoApproveEdits.set(initialSettings.autoApproveEdits);
        autoApproveCommands.set(initialSettings.autoApproveCommands);

        optionsPopup = new JPopupMenu();

        JBLabel modeHeader = new JBLabel("Mode");
        modeHeader.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        modeHeader.setForeground(MUTED_TEXT);
        modeHeader.setBorder(JBUI.Borders.empty(4, 10, 2, 10));
        optionsPopup.add(modeHeader);

        ButtonGroup modeGroup = new ButtonGroup();
        for (StandaloneCodingAgent.AgentMode mode : StandaloneCodingAgent.AgentMode.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(mode.displayName(), mode == selectedAgentMode);
            item.setToolTipText(mode.isReadOnly()
                    ? "Read-only inspection and analysis (file edits and shell commands are disabled)"
                    : "Full agent mode (can read, edit files, and run commands with approval)");
            item.addActionListener(e -> {
                selectedAgentMode = mode;
                AgentSettings.getInstance().getState().agentMode = mode.id();
                updateOptionsButtonSummary();
            });
            modeGroup.add(item);
            modeMenuItems.put(mode, item);
            optionsPopup.add(item);
        }

        optionsPopup.addSeparator();

        JBLabel effortHeader = new JBLabel("Reasoning Effort");
        effortHeader.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        effortHeader.setForeground(MUTED_TEXT);
        effortHeader.setBorder(JBUI.Borders.empty(4, 10, 2, 10));
        optionsPopup.add(effortHeader);

        ButtonGroup effortGroup = new ButtonGroup();
        for (LlmClient.ReasoningEffort effort : LlmClient.ReasoningEffort.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(effort.displayName(), effort == selectedReasoningEffort);
            item.addActionListener(e -> {
                selectedReasoningEffort = effort;
                AgentSettings.getInstance().getState().reasoningEffort = effort.apiValue();
                updateOptionsButtonSummary();
            });
            effortGroup.add(item);
            effortMenuItems.put(effort, item);
            optionsPopup.add(item);
        }

        optionsPopup.addSeparator();

        JBLabel autoHeader = new JBLabel("Auto-Approve");
        autoHeader.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        autoHeader.setForeground(MUTED_TEXT);
        autoHeader.setBorder(JBUI.Borders.empty(4, 10, 2, 10));
        optionsPopup.add(autoHeader);

        autoEditsMenuItem = new JCheckBoxMenuItem("Auto-edits (file changes)", initialSettings.autoApproveEdits);
        autoEditsMenuItem.setToolTipText("Automatically approve file edits without asking");
        autoEditsMenuItem.addActionListener(e -> {
            autoApproveEdits.set(autoEditsMenuItem.isSelected());
            updateOptionsButtonSummary();
        });
        optionsPopup.add(autoEditsMenuItem);

        autoCmdsMenuItem = new JCheckBoxMenuItem("Auto-cmds (shell commands)", initialSettings.autoApproveCommands);
        autoCmdsMenuItem.setToolTipText("Automatically approve shell commands (git, powershell, mvn, etc.) without asking");
        autoCmdsMenuItem.addActionListener(e -> {
            autoApproveCommands.set(autoCmdsMenuItem.isSelected());
            updateOptionsButtonSummary();
        });
        optionsPopup.add(autoCmdsMenuItem);

        optionsButton = new JButton();
        optionsButton.setFocusable(false);
        optionsButton.setFont(getChatSmallFont());
        optionsButton.addActionListener(e -> {
            if (optionsPopup.isVisible()) {
                optionsPopup.setVisible(false);
                return;
            }
            Dimension pref = optionsPopup.getPreferredSize();
            optionsPopup.show(optionsButton, 0, -pref.height - JBUI.scale(2));
        });
        updateOptionsButtonSummary();

        JPanel controlsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        controlsRow.add(optionsButton);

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
        inputArea.getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK),
                "o2-insert-newline");
        inputArea.getActionMap().put("o2-insert-newline", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                inputArea.replaceSelection("\n");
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

        composer.add(controlsRow, BorderLayout.NORTH);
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

        // Background keep-alive every 10 minutes to prevent Web Browser idle session timeouts
        sessionKeepAliveTimer = new Timer(10 * 60 * 1000, e -> runBackgroundSessionKeepAlive());
        sessionKeepAliveTimer.setRepeats(true);
        sessionKeepAliveTimer.start();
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
        clearActiveStreamCard();
        currentSession = ChatHistoryStore.ChatSession.createNew(getSelectedModel());
        agent.reset();
        transcriptPanel.removeAll();
        addWelcomeCard();
        transcriptPanel.revalidate();
        transcriptPanel.repaint();
        updateChatTitleHeader();
        setStatusMessage("Ready");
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
        clearActiveStreamCard();
        hideMentionPopup();
        currentSession = session;
        agent.restoreState(session.llmMessages, session.readFiles);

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
        setStatusMessage("Ready");
        showChatView();
    }

    private void renderTranscriptItem(ChatHistoryStore.TranscriptItem item) {
        switch (item.kind()) {
            case USER -> addMessageCard("You", item.text(), USER_BG, USER_ACCENT, false);
            case ASSISTANT -> addMessageCard("O2", item.text(), ASSISTANT_BG, ACCENT_BLUE, true);
            case THOUGHT -> {
                if (item.title() != null && !item.title().isBlank()) {
                    addReasoningCard(item.title(), item.text());
                } else {
                    addThoughtNote(item.text());
                }
            }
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
        AgentSettings settings = AgentSettings.getInstance();
        if (!settings.isConfigured()) {
            String msg = "**Welcome to O2!**\n\nConnect using an **OpenAI-compatible API key** in Settings, or click **Sign In with Browser** to log into any Open WebUI / SSO portal.";
            RoundedPanel card = new RoundedPanel(new BorderLayout(0, 8), ASSISTANT_BG, CARD_BORDER, 10);
            card.setBorder(JBUI.Borders.empty(10, 12));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);

            JBLabel senderLabel = new JBLabel("O2");
            senderLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
            senderLabel.setForeground(ACCENT_BLUE);

            JButton browserSignInBtn = new JButton("Sign In with Browser", AllIcons.General.User);
            browserSignInBtn.putClientProperty("JButton.buttonType", "default");
            browserSignInBtn.addActionListener(e -> onOpenWebLoginDialog());

            JButton configureKeyBtn = new JButton("Configure API Key", AllIcons.General.Settings);
            configureKeyBtn.addActionListener(e -> {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
                onSettingsChanged();
            });

            JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            btnRow.setOpaque(false);
            btnRow.add(browserSignInBtn);
            btnRow.add(configureKeyBtn);

            card.add(senderLabel, BorderLayout.NORTH);
            card.add(createNativeMessageBody(msg, ASSISTANT_BG), BorderLayout.CENTER);
            card.add(btnRow, BorderLayout.SOUTH);
            appendCard(card);
        } else {
            String authInfo;
            if (settings.isWebBrowserMode()) {
                WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
                authInfo = saved != null
                        ? "\n\nSigned in via browser as **" + saved.displayIdentity() + "** (`" + saved.portalUrl() + "`)."
                        : "";
            } else {
                String baseUrl = settings.getState().baseUrl;
                authInfo = (baseUrl != null && !baseUrl.isBlank())
                        ? "\n\nConnected via API key (`" + baseUrl + "`)."
                        : "";
            }
            String msg = "**Ready to help** with `" + project.getName() + "`." + authInfo
                    + "\n\n- Type `@` to attach project files\n- Switch between **API Key** and **Web Browser Login** anytime in **Settings**\n- Click **Chats ▾** to switch between saved conversations";
            addMessageCard("O2", msg, ASSISTANT_BG, ACCENT_BLUE, false);
        }
    }

    private void refreshWelcomeCardIfEmpty() {
        if (currentSession != null && currentSession.transcript.isEmpty()) {
            transcriptPanel.removeAll();
            addWelcomeCard();
            transcriptPanel.revalidate();
            transcriptPanel.repaint();
        }
    }

    private void onOpenWebLoginDialog() {
        AgentSettings settings = AgentSettings.getInstance();
        WebUiLoginDialog dialog = new WebUiLoginDialog(project, settings.getState().portalUrl, false);
        if (!dialog.showAndGet()) {
            return;
        }
        webSessionExpired = false;
        WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
        WebUiAuthClient.AuthSession authedSession = dialog.getAuthenticatedSession();
        if (authedSession != null && saved != null) {
            cachedClient = createManagedWebClient(settings, authedSession);
            cachedClientKey = buildWebClientCacheKey(settings, saved);
        }
        lastAuthFingerprint = computeAuthFingerprint(settings);
        List<String> models = dialog.getDiscoveredModels();
        applyDiscoveredModels(settings, models, true);
        updateAuthIndicators();
        refreshWelcomeCardIfEmpty();
        WebUiAuthClient.AuthSession session = dialog.getAuthenticatedSession();
        String identity = session != null ? session.displayIdentity() : settings.getState().signedInUserDisplay;
        setStatusMessage("Signed in as " + identity + " (" + models.size() + " models)");
    }

    private void onSettingsChanged() {
        Runnable update = () -> {
            AgentSettings settings = AgentSettings.getInstance();
            syncSettingsToUi();

            String newFingerprint = computeAuthFingerprint(settings);
            boolean authChanged = !newFingerprint.equals(lastAuthFingerprint);
            if (authChanged) {
                lastAuthFingerprint = newFingerprint;
                webSessionExpired = false;
                String expectedKey = computeExpectedClientCacheKey(settings);
                if (!expectedKey.equals(cachedClientKey)) {
                    cachedClient = null;
                    cachedClientKey = "";
                }
                populateDefaultModels(true);
                refreshWelcomeCardIfEmpty();
                if (settings.isConfigured()) {
                    loadModelsAsync();
                } else {
                    setStatusMessage(settings.isWebBrowserMode() ? "Signed out" : "API key not configured");
                }
            }
            updateAuthIndicators();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

    private String computeAuthFingerprint(AgentSettings settings) {
        AgentSettings.State s = settings.getState();
        if (settings.isWebBrowserMode()) {
            WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
            if (saved == null || !saved.hasAuthMaterial()) {
                return "WEB|NONE|" + (s.portalUrl == null ? "" : s.portalUrl.trim());
            }
            return "WEB|" + saved.portalUrl() + "|" + saved.authenticatedAtMs() + "|" + saved.bearerToken().hashCode();
        }
        String apiKey = settings.getApiKey();
        return "API|" + (s.baseUrl == null ? "" : s.baseUrl.trim()) + "|" + (apiKey.isEmpty() ? "NONE" : apiKey.hashCode());
    }

    private String computeExpectedClientCacheKey(AgentSettings settings) {
        AgentSettings.State s = settings.getState();
        if (settings.isWebBrowserMode()) {
            WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
            if (saved == null || !saved.hasAuthMaterial()) {
                return "";
            }
            return buildWebClientCacheKey(settings, saved);
        }
        String apiKey = settings.getApiKey();
        if (apiKey.isEmpty()) {
            return "";
        }
        return "API|" + s.baseUrl + "|" + s.defaultModel + "|" + s.timeoutSeconds + "|" + apiKey.hashCode();
    }

    private void updateAuthIndicators() {
        AgentSettings settings = AgentSettings.getInstance();
        Color dotColor;
        if (settings.isWebBrowserMode()) {
            WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
            if (saved != null && saved.hasAuthMaterial() && !webSessionExpired) {
                dotColor = SUCCESS_COLOR;
                String shortUser = saved.userName() != null && !saved.userName().isBlank()
                        ? saved.userName()
                        : saved.displayIdentity();
                if (shortUser.length() > 16) {
                    shortUser = shortUser.substring(0, 15) + "…";
                }
                modeBadgeLabel.setText("● Web · " + shortUser);
                modeBadgeLabel.setForeground(SUCCESS_COLOR);
                String tip = "Web Browser mode: signed in as " + saved.displayIdentity()
                        + " (" + saved.portalUrl() + ") — click to re-authenticate or switch account";
                modeBadgeLabel.setToolTipText(tip);
                accountBtn.setToolTipText(tip);
            } else if (webSessionExpired) {
                dotColor = APPROVAL_BORDER;
                modeBadgeLabel.setText("○ Session expired");
                modeBadgeLabel.setForeground(APPROVAL_BORDER);
                String tip = "Web Browser session expired — click to sign in again";
                modeBadgeLabel.setToolTipText(tip);
                accountBtn.setToolTipText(tip);
            } else {
                dotColor = APPROVAL_BORDER;
                modeBadgeLabel.setText("○ Web · Sign in");
                modeBadgeLabel.setForeground(APPROVAL_BORDER);
                String tip = "Web Browser mode: not signed in — click to sign in";
                modeBadgeLabel.setToolTipText(tip);
                accountBtn.setToolTipText(tip);
            }
        } else {
            String apiKey = settings.getApiKey();
            if (!apiKey.isEmpty()) {
                dotColor = USER_ACCENT;
                modeBadgeLabel.setText("● API Key");
                modeBadgeLabel.setForeground(USER_ACCENT);
                String baseUrl = settings.getState().baseUrl;
                modeBadgeLabel.setToolTipText("API Key mode active (" + baseUrl + ") — click to open Settings");
                accountBtn.setToolTipText("API Key mode active (" + baseUrl + ") — click to sign in via Web Browser instead");
            } else {
                dotColor = MUTED_TEXT;
                modeBadgeLabel.setText("○ Not configured");
                modeBadgeLabel.setForeground(MUTED_TEXT);
                modeBadgeLabel.setToolTipText("Not configured — click to open Settings");
                accountBtn.setToolTipText("Sign in with Web Browser (Open WebUI / SSO)");
            }
        }
        accountBtn.setIcon(new StatusDotIcon(AllIcons.General.User, dotColor));
        accountBtn.revalidate();
        accountBtn.repaint();
        modeBadgeLabel.revalidate();
        modeBadgeLabel.repaint();
    }

    private CommandRunner.EnvironmentConfig resolveIdeCommandEnvironment() {
        Path ideHome = null;
        try {
            String homeStr = PathManager.getHomePath();
            if (homeStr != null && !homeStr.isBlank()) {
                ideHome = Path.of(homeStr);
            }
        } catch (Exception ignored) {
        }

        Path projectJdk = null;
        try {
            Sdk sdk = ProjectRootManager.getInstance(project).getProjectSdk();
            if (sdk != null && sdk.getHomePath() != null && !sdk.getHomePath().isBlank()) {
                projectJdk = Path.of(sdk.getHomePath());
            }
        } catch (Exception ignored) {
        }

        Path fallbackJava = null;
        try {
            String jh = System.getProperty("java.home");
            if (jh != null && !jh.isBlank()) {
                fallbackJava = Path.of(jh);
            }
        } catch (Exception ignored) {
        }

        return new CommandRunner.EnvironmentConfig(ideHome, projectJdk, fallbackJava);
    }

    private void onNewChat() {
        activeTurnId.incrementAndGet();
        if (running.getAndSet(false)) {
            onStop();
            updateRunningUi(false);
        }
        hideApprovalBanner();
        clearActiveToolCard();
        clearActiveStreamCard();
        hideMentionPopup();
        startFreshSession();
    }

    private void onSendPrompt() {
        String prompt = inputArea.getText().trim();
        if (prompt.isEmpty()) {
            return;
        }

        AgentSettings settings = AgentSettings.getInstance();
        LlmClient client = resolveActiveClient(settings, true);
        if (client == null) {
            if (settings.isWebBrowserMode()) {
                addErrorCard("You are not signed in yet. Click 'Sign In with Browser' or switch to API Key mode in Settings.");
            } else {
                addErrorCard("API key is not configured yet. Click 'Open Settings' to enter your API key, or click 'Sign In with Browser'.");
            }
            return;
        }

        String selectedModel = getSelectedModel();
        if (selectedModel.isEmpty()) {
            selectedModel = settings.getState().defaultModel;
        }
        if (selectedModel == null || selectedModel.isBlank()) {
            addErrorCard("No model selected yet. Click Refresh, Sign In with Browser, or configure a default model in Settings.");
            return;
        }

        inputArea.setText("");
        hideMentionPopup();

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

        addMessageCard("You", prompt, USER_BG, USER_ACCENT, false);
        scrollToBottom();
        recordAndPersist(ChatHistoryStore.ItemKind.USER, "You", prompt, true);

        String effectiveModel = selectedModel;
        String effectiveEffort = getSelectedReasoningEffort().apiValue();
        StandaloneCodingAgent.AgentMode effectiveMode = getSelectedAgentMode();

        long turnId = activeTurnId.incrementAndGet();
        running.set(true);
        cancelled.set(false);
        updateRunningUi(true);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                agent.runTurn(client, effectiveModel, prompt, Collections.emptyList(), effectiveEffort, effectiveMode, new UiAgentCallback(turnId));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (activeTurnId.get() == turnId) {
                        running.set(false);
                        clearActiveToolCard();
                        clearActiveStreamCard();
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
        setStatusMessage("Stopping...");
    }

    private void updateRunningUi(boolean isRunning) {
        if (isRunning) {
            sendOrStopButton.setText("Stop");
            sendOrStopButton.setIcon(AllIcons.Actions.Suspend);
            setStatusMessage(StandaloneCodingAgent.nextThinkingStatus(1));
        } else {
            sendOrStopButton.setText("Send");
            sendOrStopButton.setIcon(AllIcons.Actions.Execute);
            String cur = statusLabel.getText();
            String lower = cur == null ? "" : cur.toLowerCase();
            if (lower.contains("cancelled") || lower.contains("expired") || lower.contains("signed out")) {
                setStatusMessage(cur);
            } else {
                setStatusMessage("Ready");
            }
        }
    }

    private void setStatusMessage(String text) {
        String normalized = (text == null || text.isBlank()) ? "Ready" : text.trim();
        statusLabel.setText(normalized);
        String lower = normalized.toLowerCase();
        if (running.get()) {
            statusLabel.setIcon(AnimatedIcon.Default.INSTANCE);
            statusLabel.setForeground(USER_ACCENT);
            statusPill.setColors(USER_BG, USER_BORDER);
        } else if (lower.contains("expired") || lower.contains("signed out") || lower.contains("not configured")
                || lower.contains("cancelled") || lower.contains("outside") || lower.contains("no active")
                || lower.contains("error") || lower.contains("failed")) {
            statusLabel.setIcon(AllIcons.General.Warning);
            statusLabel.setForeground(UIUtil.getLabelForeground());
            statusPill.setColors(APPROVAL_BG, APPROVAL_BORDER);
        } else {
            statusLabel.setIcon(new CircleDotIcon(SUCCESS_COLOR, 8));
            statusLabel.setForeground(UIUtil.getLabelForeground());
            statusPill.setColors(TOOL_BG, CARD_BORDER);
        }
        statusPill.revalidate();
        statusPill.repaint();
    }

    private String buildWebClientCacheKey(AgentSettings settings, WebUiAuthClient.SavedSession savedSession) {
        AgentSettings.State s = settings.getState();
        return "WEB|" + savedSession.portalUrl() + "|"
                + savedSession.authenticatedAtMs() + "|"
                + (s.defaultModel == null ? "" : s.defaultModel.trim()) + "|"
                + s.timeoutSeconds + "|"
                + savedSession.bearerToken().hashCode();
    }

    private WebUiLlmClient createManagedWebClient(AgentSettings settings, WebUiAuthClient.AuthSession authSession) {
        AgentSettings.State s = settings.getState();
        return new WebUiLlmClient(
                authSession,
                s.defaultModel,
                s.timeoutSeconds,
                saved -> AgentSettings.getInstance().updateSavedWebSessionSilently(saved),
                this::promptInteractiveSessionRefresh);
    }

    private WebUiAuthClient.AuthSession promptInteractiveSessionRefresh(String portalUrl, BooleanSupplier isCancelled) {
        if (isCancelled != null && isCancelled.getAsBoolean()) {
            return null;
        }
        CompletableFuture<WebUiAuthClient.AuthSession> future = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                future.complete(null);
                return;
            }
            webSessionExpired = true;
            updateAuthIndicators();
            setStatusMessage("Session expired — sign in to continue...");
            WebUiLoginDialog dialog = new WebUiLoginDialog(
                    project,
                    portalUrl,
                    false,
                    "Session Expired — Sign In to Continue");
            if (dialog.showAndGet() && dialog.getAuthenticatedSession() != null) {
                webSessionExpired = false;
                AgentSettings settings = AgentSettings.getInstance();
                lastAuthFingerprint = computeAuthFingerprint(settings);
                updateAuthIndicators();
                setStatusMessage("Session refreshed — resuming...");
                future.complete(dialog.getAuthenticatedSession());
            } else {
                future.complete(null);
            }
        });

        while (true) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                return null;
            }
            try {
                return future.get(150, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
            } catch (Exception e) {
                return null;
            }
        }
    }

    private void runBackgroundSessionKeepAlive() {
        AgentSettings settings = AgentSettings.getInstance();
        if (!settings.isWebBrowserMode() || running.get() || !settings.hasSavedWebSession()) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            LlmClient client = resolveActiveClient(settings, false);
            if (client instanceof WebUiLlmClient webClient) {
                boolean alive = webClient.keepAliveAndSilentRefresh();
                SwingUtilities.invokeLater(() -> {
                    webSessionExpired = !alive;
                    updateAuthIndicators();
                    if (!alive && !running.get()) {
                        setStatusMessage("Session expired — click Sign In");
                    }
                });
            }
        });
    }

    private LlmClient resolveActiveClient(AgentSettings settings, boolean allowInteractiveBrowserPrompt) {
        AgentSettings.State s = settings.getState();
        if (settings.isWebBrowserMode()) {
            WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
            if ((saved == null || !saved.hasAuthMaterial()) && allowInteractiveBrowserPrompt) {
                onOpenWebLoginDialog();
                saved = settings.getSavedWebSession();
            }
            if (saved == null || !saved.hasAuthMaterial()) {
                return null;
            }
            String key = buildWebClientCacheKey(settings, saved);
            if (cachedClient == null || !key.equals(cachedClientKey)) {
                WebUiAuthClient.AuthSession restored = WebUiAuthClient.restoreSession(saved);
                cachedClient = createManagedWebClient(settings, restored);
                cachedClientKey = key;
            }
            return cachedClient;
        }

        String apiKey = settings.getApiKey();
        if (apiKey.isEmpty()) {
            return null;
        }
        String key = "API|" + s.baseUrl + "|" + s.defaultModel + "|" + s.timeoutSeconds + "|" + apiKey.hashCode();
        if (cachedClient == null || !key.equals(cachedClientKey)) {
            cachedClient = new OpenAiClient(s.baseUrl, s.defaultModel, apiKey, s.timeoutSeconds);
            cachedClientKey = key;
        }
        return cachedClient;
    }

    private void populateDefaultModels(boolean resetSelection) {
        AgentSettings settings = AgentSettings.getInstance();
        AgentSettings.State s = settings.getState();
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
        if (!settings.isWebBrowserMode()) {
            items.add("gpt-4o");
            items.add("gpt-4o-mini");
        }

        String current = resetSelection ? "" : getSelectedModel();
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        for (String item : items) {
            model.addElement(item);
        }
        modelCombo.setModel(model);
        String select = !current.isEmpty() ? current
                : (s.defaultModel != null && !s.defaultModel.isBlank() ? s.defaultModel : (items.isEmpty() ? "" : items.iterator().next()));
        modelCombo.setSelectedItem(select);
        modelCombo.getEditor().setItem(select);
    }

    private void applyDiscoveredModels(AgentSettings settings, List<String> discovered, boolean preferDiscoveredIfCurrentMissing) {
        if (discovered == null || discovered.isEmpty()) {
            return;
        }
        String current = getSelectedModel();
        Set<String> all = new LinkedHashSet<>();
        String defaultM = settings.getState().defaultModel;
        if (defaultM != null && !defaultM.isBlank() && (!preferDiscoveredIfCurrentMissing || discovered.contains(defaultM.trim()))) {
            all.add(defaultM.trim());
        }
        if (settings.getState().extraModels != null && !settings.getState().extraModels.isBlank()) {
            for (String m : settings.getState().extraModels.split(",")) {
                if (!m.trim().isEmpty()) {
                    all.add(m.trim());
                }
            }
        }
        all.addAll(discovered);
        DefaultComboBoxModel<String> comboModel = new DefaultComboBoxModel<>();
        for (String m : all) {
            comboModel.addElement(m);
        }
        modelCombo.setModel(comboModel);
        String select;
        if (!current.isEmpty() && (!preferDiscoveredIfCurrentMissing || all.contains(current))) {
            select = current;
        } else {
            select = all.iterator().next();
        }
        modelCombo.setSelectedItem(select);
        modelCombo.getEditor().setItem(select);
    }

    private void loadModelsAsync() {
        AgentSettings settings = AgentSettings.getInstance();
        if (!settings.isConfigured()) {
            updateAuthIndicators();
            return;
        }
        long reqId = modelLoadSeq.incrementAndGet();
        boolean requestedWebMode = settings.isWebBrowserMode();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                LlmClient client = resolveActiveClient(settings, false);
                if (client == null) {
                    return;
                }
                List<String> discovered = client.listAvailableModels();
                SwingUtilities.invokeLater(() -> {
                    if (modelLoadSeq.get() != reqId) {
                        return;
                    }
                    if (requestedWebMode) {
                        webSessionExpired = false;
                    }
                    updateAuthIndicators();
                    if (!discovered.isEmpty()) {
                        applyDiscoveredModels(settings, discovered, true);
                    }
                });
            } catch (WebUiAuthClient.AuthenticationException authEx) {
                SwingUtilities.invokeLater(() -> {
                    if (modelLoadSeq.get() != reqId) {
                        return;
                    }
                    webSessionExpired = true;
                    updateAuthIndicators();
                    setStatusMessage("Session expired — click Sign In");
                });
            } catch (Exception ignored) {
            }
        });
    }

    private String getSelectedModel() {
        Object item = modelCombo.getEditor().getItem();
        return item != null ? item.toString().trim() : "";
    }

    private StandaloneCodingAgent.AgentMode getSelectedAgentMode() {
        StandaloneCodingAgent.AgentMode mode = selectedAgentMode;
        return mode != null ? mode : StandaloneCodingAgent.AgentMode.AGENT;
    }

    private LlmClient.ReasoningEffort getSelectedReasoningEffort() {
        LlmClient.ReasoningEffort effort = selectedReasoningEffort;
        return effort != null ? effort : LlmClient.ReasoningEffort.DEFAULT;
    }

    private void updateOptionsButtonSummary() {
        StandaloneCodingAgent.AgentMode mode = getSelectedAgentMode();
        LlmClient.ReasoningEffort effort = getSelectedReasoningEffort();
        boolean readOnly = mode.isReadOnly();
        boolean edits = autoApproveEdits.get();
        boolean cmds = autoApproveCommands.get();

        autoEditsMenuItem.setEnabled(!readOnly);
        autoCmdsMenuItem.setEnabled(!readOnly);

        StringBuilder label = new StringBuilder(mode.displayName())
                .append(" · ")
                .append(effort.compactLabel());
        if (!readOnly && edits) {
            label.append(" · Auto-edits");
        }
        if (!readOnly && cmds) {
            label.append(" · Auto-cmds");
        }
        label.append(" ▾");
        optionsButton.setText(label.toString());
        optionsButton.setToolTipText(
                "Mode: " + mode.displayName()
                        + " | Reasoning effort: " + effort.displayName()
                        + (readOnly
                                ? " | File edits & shell commands disabled"
                                : " | Auto-edits: " + (edits ? "On" : "Off")
                                        + " | Auto-cmds: " + (cmds ? "On" : "Off"))
                        + " (click to change)");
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
                : createNativeMessageBody(text, bg);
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

    private void addReasoningCard(String title, String reasoning) {
        if (reasoning == null || reasoning.isBlank()) {
            return;
        }
        String displayTitle = (title == null || title.isBlank()) ? "Reasoning" : title;
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 4), THOUGHT_BG, CARD_BORDER, 8);
        card.setBorder(JBUI.Borders.empty(7, 10));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout(6, 0));
        header.setOpaque(false);

        JBLabel titleLbl = new JBLabel("▸ " + displayTitle);
        titleLbl.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        titleLbl.setForeground(MUTED_TEXT);
        header.add(titleLbl, BorderLayout.CENTER);

        JBLabel toggleLbl = new JBLabel("Show");
        toggleLbl.setFont(getChatSmallFont());
        toggleLbl.setForeground(MUTED_TEXT);
        header.add(toggleLbl, BorderLayout.EAST);
        header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        header.setToolTipText("Click to expand or collapse model reasoning");

        JPanel bodyWrap = new JPanel(new BorderLayout());
        bodyWrap.setOpaque(false);
        bodyWrap.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, CARD_BORDER),
                JBUI.Borders.empty(6, 2, 2, 2)
        ));
        JBTextArea area = createReadOnlyArea(reasoning, THOUGHT_BG, false);
        area.setForeground(MUTED_TEXT);
        area.setFont(getChatBodyFont(Font.PLAIN).deriveFont((float) Math.max(11, chatFontSize - 1)));
        bodyWrap.add(area, BorderLayout.CENTER);
        bodyWrap.setVisible(false);

        header.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                boolean next = !bodyWrap.isVisible();
                bodyWrap.setVisible(next);
                titleLbl.setText((next ? "▾ " : "▸ ") + displayTitle);
                toggleLbl.setText(next ? "Hide" : "Show");
                card.revalidate();
                card.repaint();
                transcriptPanel.revalidate();
            }
        });

        card.add(header, BorderLayout.NORTH);
        card.add(bodyWrap, BorderLayout.CENTER);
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

        String lowerErr = errorMessage == null ? "" : errorMessage.toLowerCase();
        if (lowerErr.contains("api key") || lowerErr.contains("sign in") || lowerErr.contains("signed in")
                || lowerErr.contains("401") || lowerErr.contains("unauthorized") || lowerErr.contains("session")) {
            JButton signInBtn = new JButton("Sign In with Browser", AllIcons.General.User);
            signInBtn.addActionListener(e -> onOpenWebLoginDialog());
            JButton openSettings = new JButton("Open Settings", AllIcons.General.Settings);
            openSettings.addActionListener(e -> {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, AgentConfigurable.class);
                onSettingsChanged();
            });
            JPanel btnWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            btnWrap.setOpaque(false);
            btnWrap.add(signInBtn);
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
        LlmClient client = resolveActiveClient(settings, false);
        if (client == null) {
            addErrorCard(settings.isWebBrowserMode()
                    ? "You are not signed in yet. Click 'Sign In with Browser' to continue."
                    : "API key is not configured yet.");
            return;
        }
        addThoughtNote("Switched model to " + onPremModel + " (on-premises) and retrying...");

        long turnId = activeTurnId.incrementAndGet();
        running.set(true);
        cancelled.set(false);
        updateRunningUi(true);

        String effectiveEffort = getSelectedReasoningEffort().apiValue();
        StandaloneCodingAgent.AgentMode effectiveMode = getSelectedAgentMode();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                agent.retryCurrentTurn(client, onPremModel, effectiveEffort, effectiveMode, new UiAgentCallback(turnId));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (activeTurnId.get() == turnId) {
                        running.set(false);
                        clearActiveToolCard();
                        clearActiveStreamCard();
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

    private static final String LINK_HREF_ATTR = "o2.link.href";

    private int computeCardContentWidth() {
        int viewportWidth = transcriptScroll != null && transcriptScroll.getViewport() != null
                ? transcriptScroll.getViewport().getWidth()
                : 0;
        if (viewportWidth <= 0) {
            viewportWidth = getWidth();
        }
        int available = viewportWidth - JBUI.scale(48);
        return Math.max(JBUI.scale(140), available);
    }

    private static void invalidateSubtree(Component component) {
        component.invalidate();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                invalidateSubtree(child);
            }
        }
    }

    /**
     * Renders assistant responses as native, narrow-sidebar-friendly Swing components:
     * crisp styled text panes for prose/lists/quotes, horizontally scrollable code cards with copy buttons,
     * and stacked key-value row cards for tables.
     */
    private JPanel createNativeMessageBody(String rawText, Color bg) {
        JPanel container = new JPanel() {
            @Override
            public Dimension getMinimumSize() {
                Dimension min = super.getMinimumSize();
                return new Dimension(0, min != null ? min.height : 0);
            }
        };
        container.setLayout(new BoxLayout(container, BoxLayout.Y_AXIS));
        container.setOpaque(false);

        List<ChatContentBlocks.Block> blocks = ChatContentBlocks.parseBlocks(rawText);
        if (blocks.isEmpty()) {
            JTextPane pane = createStyledTextPane(bg, 0);
            appendInlineSpans(pane.getStyledDocument(), ChatContentBlocks.parseInline(rawText),
                    getChatBodyFont(Font.PLAIN), UIUtil.getLabelForeground(), false);
            attachLinkHandler(pane, rawText);
            container.add(pane);
            return container;
        }

        for (int i = 0; i < blocks.size(); i++) {
            if (i > 0) {
                container.add(Box.createVerticalStrut(JBUI.scale(6)));
            }
            ChatContentBlocks.Block block = blocks.get(i);
            Component comp = renderBlock(block, rawText, bg);
            if (comp instanceof JComponent jc) {
                jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
            container.add(comp);
        }
        return container;
    }

    private Component renderBlock(ChatContentBlocks.Block block, String fullMessageContext, Color bg) {
        if (block instanceof ChatContentBlocks.Heading h) {
            JTextPane pane = createStyledTextPane(bg, 0);
            float sizeDelta = h.level() == 1 ? 2f : (h.level() == 2 ? 1f : 0f);
            Font headingFont = getChatBodyFont(Font.BOLD).deriveFont(getChatBodyFont(Font.BOLD).getSize2D() + sizeDelta);
            appendInlineSpans(pane.getStyledDocument(), ChatContentBlocks.parseInline(h.text()),
                    headingFont, UIUtil.getLabelForeground(), true);
            attachLinkHandler(pane, fullMessageContext);
            return pane;
        }
        if (block instanceof ChatContentBlocks.Paragraph p) {
            JTextPane pane = createStyledTextPane(bg, 0);
            appendInlineSpans(pane.getStyledDocument(), ChatContentBlocks.parseInline(p.text()),
                    getChatBodyFont(Font.PLAIN), UIUtil.getLabelForeground(), false);
            attachLinkHandler(pane, fullMessageContext);
            return pane;
        }
        if (block instanceof ChatContentBlocks.BulletList list) {
            JTextPane pane = createStyledTextPane(bg, 0);
            StyledDocument doc = pane.getStyledDocument();
            Font bodyFont = getChatBodyFont(Font.PLAIN);
            Color fg = UIUtil.getLabelForeground();
            SimpleAttributeSet paraAttr = new SimpleAttributeSet();
            float indent = JBUI.scale(12);
            StyleConstants.setLeftIndent(paraAttr, indent);
            StyleConstants.setFirstLineIndent(paraAttr, -indent);
            StyleConstants.setSpaceBelow(paraAttr, JBUI.scale(3));

            for (int idx = 0; idx < list.items().size(); idx++) {
                int startOffset = doc.getLength();
                String prefix = list.ordered() ? (idx + 1) + ". " : "• ";
                SimpleAttributeSet prefixAttr = baseTextAttrs(bodyFont, MUTED_TEXT, true);
                try {
                    doc.insertString(doc.getLength(), prefix, prefixAttr);
                } catch (BadLocationException ignored) {
                }
                appendInlineSpans(doc, ChatContentBlocks.parseInline(list.items().get(idx)), bodyFont, fg, false);
                if (idx < list.items().size() - 1) {
                    try {
                        doc.insertString(doc.getLength(), "\n", baseTextAttrs(bodyFont, fg, false));
                    } catch (BadLocationException ignored) {
                    }
                }
                doc.setParagraphAttributes(startOffset, Math.max(1, doc.getLength() - startOffset), paraAttr, false);
            }
            attachLinkHandler(pane, fullMessageContext);
            return pane;
        }
        if (block instanceof ChatContentBlocks.Quote q) {
            JPanel quoteWrap = new JPanel(new BorderLayout()) {
                @Override
                public Dimension getMinimumSize() {
                    Dimension min = super.getMinimumSize();
                    return new Dimension(0, min != null ? min.height : 0);
                }

                @Override
                public Dimension getMaximumSize() {
                    Dimension pref = getPreferredSize();
                    return new Dimension(Integer.MAX_VALUE, pref.height);
                }
            };
            quoteWrap.setOpaque(false);
            quoteWrap.setBorder(new CompoundBorder(
                    BorderFactory.createMatteBorder(0, JBUI.scale(3), 0, 0, ACCENT_BLUE),
                    JBUI.Borders.empty(2, 8, 2, 0)
            ));
            JTextPane pane = createStyledTextPane(bg, JBUI.scale(14));
            appendInlineSpans(pane.getStyledDocument(), ChatContentBlocks.parseInline(q.text()),
                    getChatBodyFont(Font.PLAIN), MUTED_TEXT, false);
            attachLinkHandler(pane, fullMessageContext);
            quoteWrap.add(pane, BorderLayout.CENTER);
            return quoteWrap;
        }
        if (block instanceof ChatContentBlocks.CodeBlock cb) {
            return createNativeCodeCard(cb.language(), cb.code());
        }
        if (block instanceof ChatContentBlocks.Table table) {
            return createNativeTableCards(table, fullMessageContext);
        }
        // Divider
        JPanel rule = new JPanel();
        rule.setBackground(CARD_BORDER);
        rule.setPreferredSize(new Dimension(10, 1));
        rule.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        return rule;
    }

    private JPanel createNativeCodeCard(String language, String code) {
        RoundedPanel card = new RoundedPanel(new BorderLayout(0, 0), CODE_BG, CODE_BORDER, 8);
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.setOpaque(false);
        top.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, CODE_BORDER),
                JBUI.Borders.empty(3, 8)
        ));
        String langLabel = (language == null || language.isBlank()) ? "code" : language;
        JBLabel lang = new JBLabel(langLabel);
        lang.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        lang.setForeground(MUTED_TEXT);

        JButton copyBtn = iconButton(AllIcons.Actions.Copy, "Copy code block");
        copyBtn.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(code), null);
            copyBtn.setIcon(AllIcons.Actions.Checked);
            copyBtn.setToolTipText("Copied!");
            Timer t = new Timer(1500, evt -> {
                copyBtn.setIcon(AllIcons.Actions.Copy);
                copyBtn.setToolTipText("Copy code block");
            });
            t.setRepeats(false);
            t.start();
        });

        top.add(lang, BorderLayout.WEST);
        top.add(copyBtn, BorderLayout.EAST);

        JBTextArea codeArea = new JBTextArea(code);
        codeArea.setEditable(false);
        codeArea.setLineWrap(false);
        codeArea.setFont(getMonoFont());
        codeArea.setBackground(CODE_BG);
        codeArea.setForeground(UIUtil.getLabelForeground());
        codeArea.setBorder(JBUI.Borders.empty(6, 8));

        int lineCount = Math.max(1, code.split("\n", -1).length);
        int visibleLines = Math.min(14, lineCount);
        int lineHeight = codeArea.getFontMetrics(codeArea.getFont()).getHeight();
        int prefH = visibleLines * lineHeight + JBUI.scale(18);

        JBScrollPane scroll = new JBScrollPane(
                codeArea,
                lineCount > 14 ? ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED : ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        );
        scroll.setBorder(JBUI.Borders.empty());
        scroll.setBackground(CODE_BG);
        scroll.getViewport().setBackground(CODE_BG);
        scroll.setPreferredSize(new Dimension(JBUI.scale(120), prefH));
        scroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, prefH + JBUI.scale(16)));

        card.add(top, BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    private JPanel createNativeTableCards(ChatContentBlocks.Table table, String fullMessageContext) {
        JPanel stack = new JPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setOpaque(false);

        List<String> headers = table.headers();
        List<List<String>> rows = table.rows();
        if (rows.isEmpty()) {
            JTextPane pane = createStyledTextPane(ASSISTANT_BG, 0);
            appendInlineSpans(pane.getStyledDocument(),
                    ChatContentBlocks.parseInline(String.join(" · ", headers)),
                    getChatSmallFont().deriveFont(Font.BOLD), MUTED_TEXT, true);
            attachLinkHandler(pane, fullMessageContext);
            stack.add(pane);
            return stack;
        }

        for (int r = 0; r < rows.size(); r++) {
            if (r > 0) {
                stack.add(Box.createVerticalStrut(JBUI.scale(4)));
            }
            RoundedPanel rowCard = new RoundedPanel(new BorderLayout(), TOOL_BG, CARD_BORDER, 6);
            rowCard.setBorder(JBUI.Borders.empty(6, 8));
            rowCard.setAlignmentX(Component.LEFT_ALIGNMENT);

            JTextPane rowPane = createStyledTextPane(TOOL_BG, JBUI.scale(18));
            StyledDocument doc = rowPane.getStyledDocument();
            List<String> cells = rows.get(r);
            int cols = Math.max(headers.size(), cells.size());
            Font smallBold = getChatSmallFont().deriveFont(Font.BOLD);
            Font bodyFont = getChatBodyFont(Font.PLAIN);
            Color fg = UIUtil.getLabelForeground();

            boolean firstLine = true;
            for (int c = 0; c < cols; c++) {
                String header = c < headers.size() ? headers.get(c) : "";
                String val = c < cells.size() ? cells.get(c) : "";
                if (header.isEmpty() && val.isEmpty()) {
                    continue;
                }
                if (!firstLine) {
                    try {
                        doc.insertString(doc.getLength(), "\n", baseTextAttrs(bodyFont, fg, false));
                    } catch (BadLocationException ignored) {
                    }
                }
                firstLine = false;
                if (!header.isEmpty()) {
                    try {
                        doc.insertString(doc.getLength(), header + ": ", baseTextAttrs(smallBold, MUTED_TEXT, true));
                    } catch (BadLocationException ignored) {
                    }
                }
                appendInlineSpans(doc, ChatContentBlocks.parseInline(val), bodyFont, fg, false);
            }
            attachLinkHandler(rowPane, fullMessageContext);
            rowCard.add(rowPane, BorderLayout.CENTER);
            stack.add(rowCard);
        }
        return stack;
    }

    private JTextPane createStyledTextPane(Color bg, int extraHorizontalInset) {
        JTextPane pane = new JTextPane() {
            @Override
            public boolean getScrollableTracksViewportWidth() {
                return true;
            }

            @Override
            public Dimension getMinimumSize() {
                Dimension min = super.getMinimumSize();
                return new Dimension(0, min != null ? min.height : 0);
            }

            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, pref.height);
            }

            @Override
            public Dimension getPreferredSize() {
                int targetWidth = Math.max(JBUI.scale(100), computeCardContentWidth() - extraHorizontalInset);
                if (getParent() != null && getParent().getWidth() > JBUI.scale(80)) {
                    Insets parentInsets = getParent().getInsets();
                    int parentAvail = getParent().getWidth() - parentInsets.left - parentInsets.right;
                    if (parentAvail > JBUI.scale(80)) {
                        targetWidth = parentAvail;
                    }
                }
                Insets insets = getInsets();
                int innerWidth = Math.max(JBUI.scale(80), targetWidth - insets.left - insets.right);
                View rootView = getUI().getRootView(this);
                if (rootView != null) {
                    rootView.setSize(innerWidth, Float.MAX_VALUE);
                    int height = (int) Math.ceil(rootView.getPreferredSpan(View.Y_AXIS))
                            + insets.top + insets.bottom + JBUI.scale(2);
                    return new Dimension(targetWidth, Math.max(height, JBUI.scale(16)));
                }
                Dimension d = super.getPreferredSize();
                return new Dimension(targetWidth, d.height);
            }
        };
        pane.setEditorKit(new WrappingStyledEditorKit());
        pane.setDocument(new DefaultStyledDocument());
        pane.setEditable(false);
        pane.setOpaque(false);
        pane.setBackground(bg);
        pane.setBorder(JBUI.Borders.empty());
        pane.setFont(getChatBodyFont(Font.PLAIN));
        pane.setForeground(UIUtil.getLabelForeground());
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        return pane;
    }

    private SimpleAttributeSet baseTextAttrs(Font font, Color fg, boolean bold) {
        SimpleAttributeSet attr = new SimpleAttributeSet();
        StyleConstants.setFontFamily(attr, font.getFamily());
        StyleConstants.setFontSize(attr, font.getSize());
        StyleConstants.setBold(attr, bold || font.isBold());
        StyleConstants.setForeground(attr, fg);
        return attr;
    }

    private void appendInlineSpans(
            StyledDocument doc,
            List<ChatContentBlocks.InlineSpan> spans,
            Font baseFont,
            Color baseFg,
            boolean forceBold) {
        Font mono = getMonoFont();
        for (ChatContentBlocks.InlineSpan span : spans) {
            SimpleAttributeSet attr = new SimpleAttributeSet();
            if (span.code()) {
                StyleConstants.setFontFamily(attr, mono.getFamily());
                StyleConstants.setFontSize(attr, mono.getSize());
                StyleConstants.setBackground(attr, INLINE_CODE_BG);
                StyleConstants.setForeground(attr, INLINE_CODE_FG);
            } else {
                StyleConstants.setFontFamily(attr, baseFont.getFamily());
                StyleConstants.setFontSize(attr, baseFont.getSize());
                StyleConstants.setForeground(attr, baseFg);
            }
            StyleConstants.setBold(attr, forceBold || span.bold() || baseFont.isBold());
            StyleConstants.setItalic(attr, span.italic());
            StyleConstants.setStrikeThrough(attr, span.strike());

            String displayText = span.code() ? (" " + span.text() + " ") : span.text();
            if (span.linkHref() != null && !span.linkHref().isBlank()) {
                attr.addAttribute(LINK_HREF_ATTR, span.linkHref());
                StyleConstants.setUnderline(attr, true);
                if (!span.code()) {
                    StyleConstants.setForeground(attr, USER_ACCENT);
                }
            }
            try {
                doc.insertString(doc.getLength(), displayText, attr);
            } catch (BadLocationException ignored) {
            }
        }
    }

    private void attachLinkHandler(JTextPane pane, String messageContext) {
        MouseAdapter handler = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                String href = findLinkAtPoint(pane, e.getPoint());
                if (href != null) {
                    pane.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    if (href.startsWith(MarkdownHtmlRenderer.NAV_SCHEME)) {
                        String target = URLDecoder.decode(
                                href.substring(MarkdownHtmlRenderer.NAV_SCHEME.length()), StandardCharsets.UTF_8);
                        pane.setToolTipText("Click to open " + target);
                    } else {
                        pane.setToolTipText("Click to open " + href);
                    }
                } else {
                    pane.setCursor(Cursor.getDefaultCursor());
                    pane.setToolTipText(null);
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                pane.setCursor(Cursor.getDefaultCursor());
                pane.setToolTipText(null);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getButton() != MouseEvent.BUTTON1) {
                    return;
                }
                String href = findLinkAtPoint(pane, e.getPoint());
                if (href == null) {
                    return;
                }
                if (href.startsWith(MarkdownHtmlRenderer.NAV_SCHEME)) {
                    String rawRef = URLDecoder.decode(
                            href.substring(MarkdownHtmlRenderer.NAV_SCHEME.length()), StandardCharsets.UTF_8);
                    navigateToCodeReference(rawRef, messageContext);
                } else if (href.startsWith("http://") || href.startsWith("https://")) {
                    BrowserUtil.browse(href);
                }
            }
        };
        pane.addMouseListener(handler);
        pane.addMouseMotionListener(handler);
    }

    private static String findLinkAtPoint(JTextPane pane, Point pt) {
        StyledDocument doc = pane.getStyledDocument();
        if (doc.getLength() == 0) {
            return null;
        }
        int pos = pane.viewToModel2D(pt);
        if (pos < 0 || pos >= doc.getLength()) {
            return null;
        }
        try {
            Rectangle2D r = pane.modelToView2D(pos);
            if (r == null || pt.y < r.getY() - 2 || pt.y > r.getY() + r.getHeight() + 2
                    || pt.x < r.getX() - 4 || pt.x > r.getX() + Math.max(18, r.getWidth() + 10)) {
                return null;
            }
        } catch (BadLocationException ignored) {
            return null;
        }
        Object attr = doc.getCharacterElement(pos).getAttributes().getAttribute(LINK_HREF_ATTR);
        return attr instanceof String s && !s.isBlank() ? s : null;
    }

    private void navigateToCodeReference(String rawRef, String messageContextMarkdown) {
        Set<String> openFiles = getOpenEditorRelativePaths();
        List<String> filesSnapshot = cachedProjectFiles;
        IdeCodeNavigator.navigateAsync(
                project,
                projectRoot,
                rawRef,
                filesSnapshot,
                openFiles,
                messageContextMarkdown,
                openedLabel -> {
                    if (!running.get()) {
                        setStatusMessage("Opened " + openedLabel);
                    }
                },
                () -> {
                    if (!running.get()) {
                        setStatusMessage("Could not locate '" + rawRef + "' in project");
                    }
                }
        );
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

    private void syncSettingsToUi() {
        AgentSettings.State s = AgentSettings.getInstance().getState();
        selectedAgentMode = StandaloneCodingAgent.AgentMode.fromValue(s.agentMode);
        JRadioButtonMenuItem selectedModeItem = modeMenuItems.get(selectedAgentMode);
        if (selectedModeItem != null) {
            selectedModeItem.setSelected(true);
        }
        selectedReasoningEffort = LlmClient.ReasoningEffort.fromValue(s.reasoningEffort);
        JRadioButtonMenuItem selectedItem = effortMenuItems.get(selectedReasoningEffort);
        if (selectedItem != null) {
            selectedItem.setSelected(true);
        }
        autoApproveEdits.set(s.autoApproveEdits);
        autoEditsMenuItem.setSelected(s.autoApproveEdits);
        autoApproveCommands.set(s.autoApproveCommands);
        autoCmdsMenuItem.setSelected(s.autoApproveCommands);
        updateOptionsButtonSummary();

        int configuredSize = clampFontSize(s.chatFontSize);
        if (configuredSize != chatFontSize) {
            chatFontSize = configuredSize;
            applyTypographyUpdates();
        }
    }

    private void applyTypographyUpdates() {
        inputArea.setFont(getChatBodyFont(Font.PLAIN));
        optionsButton.setFont(getChatSmallFont());
        approvalTitleLabel.setFont(getChatBodyFont(Font.BOLD));
        approvalCommandArea.setFont(getMonoFont());
        approvalReasonLabel.setFont(getChatSmallFont());
        approvalAutoApproveCheckBox.setFont(getChatSmallFont());
        modeBadgeLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
        statusLabel.setFont(getChatBodyFont(Font.BOLD).deriveFont((float) Math.max(11, chatFontSize - 1)));

        // Re-render current transcript with updated font size
        clearActiveToolCard();
        clearActiveStreamCard();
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

    private LiveStreamCard ensureActiveStreamCard() {
        if (activeStreamCard == null) {
            boolean shouldScroll = isNearBottom();
            LiveStreamCard card = new LiveStreamCard();
            Component spacer = Box.createVerticalStrut(10);
            activeStreamCard = card;
            activeStreamCardSpacer = spacer;
            transcriptPanel.add(card);
            transcriptPanel.add(spacer);
            transcriptPanel.revalidate();
            transcriptPanel.repaint();
            if (shouldScroll) {
                scrollToBottom();
            }
        }
        return activeStreamCard;
    }

    private void clearActiveStreamCard() {
        Runnable clear = () -> {
            if (activeStreamCard != null) {
                activeStreamCard.stopTimer();
                transcriptPanel.remove(activeStreamCard);
                activeStreamCard = null;
            }
            if (activeStreamCardSpacer != null) {
                transcriptPanel.remove(activeStreamCardSpacer);
                activeStreamCardSpacer = null;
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
                autoCmdsMenuItem.setSelected(true);
                updateOptionsButtonSummary();
            } else if (kind == ApprovalKind.FILE_EDIT) {
                autoApproveEdits.set(true);
                autoEditsMenuItem.setSelected(true);
                updateOptionsButtonSummary();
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
        private Color fillColor;
        private Color borderColor;
        private final int arc;

        RoundedPanel(BorderLayout layout, Color fillColor, Color borderColor, int arc) {
            super(layout);
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.arc = arc;
            setOpaque(false);
        }

        void setColors(Color fillColor, Color borderColor) {
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            repaint();
        }

        @Override
        public Dimension getMinimumSize() {
            Dimension min = super.getMinimumSize();
            return new Dimension(0, min != null ? min.height : 0);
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

    private final class LiveStreamCard extends RoundedPanel {
        private static final int MAX_LIVE_REASONING_CHARS = 12_000;

        private final long startedAtMs;
        private final Timer elapsedTimer;

        private final JPanel reasoningSection;
        private final JBLabel reasoningHeaderLabel;
        private final JBLabel reasoningToggleLabel;
        private final JBTextArea reasoningArea;
        private final JBScrollPane reasoningScroll;
        private final StringBuilder reasoningBuffer = new StringBuilder();
        private boolean reasoningCollapsedByUser = false;
        private boolean reasoningFinished = false;

        private final JPanel contentSection;
        private final JBTextArea contentArea;
        private final StringBuilder contentBuffer = new StringBuilder();

        LiveStreamCard() {
            super(new BorderLayout(0, 6), ASSISTANT_BG, CARD_BORDER, 10);
            this.startedAtMs = System.currentTimeMillis();
            setBorder(JBUI.Borders.empty(10, 12));
            setAlignmentX(Component.LEFT_ALIGNMENT);

            // Live reasoning section (shown once reasoning tokens arrive)
            reasoningSection = new JPanel(new BorderLayout(0, 4));
            reasoningSection.setOpaque(false);
            reasoningSection.setVisible(false);

            JPanel reasoningHeader = new JPanel(new BorderLayout(6, 0));
            reasoningHeader.setOpaque(false);
            reasoningHeader.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            reasoningHeader.setToolTipText("Click to hide or show live reasoning");

            reasoningHeaderLabel = new JBLabel("Thinking · 0s", AnimatedIcon.Default.INSTANCE, JBLabel.LEFT);
            reasoningHeaderLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
            reasoningHeaderLabel.setForeground(MUTED_TEXT);

            reasoningToggleLabel = new JBLabel("▾ Hide");
            reasoningToggleLabel.setFont(getChatSmallFont());
            reasoningToggleLabel.setForeground(MUTED_TEXT);

            reasoningHeader.add(reasoningHeaderLabel, BorderLayout.CENTER);
            reasoningHeader.add(reasoningToggleLabel, BorderLayout.EAST);

            reasoningArea = new JBTextArea();
            reasoningArea.setEditable(false);
            reasoningArea.setLineWrap(true);
            reasoningArea.setWrapStyleWord(true);
            reasoningArea.setFont(getChatBodyFont(Font.PLAIN).deriveFont((float) Math.max(11, chatFontSize - 1)));
            reasoningArea.setBackground(THOUGHT_BG);
            reasoningArea.setForeground(MUTED_TEXT);
            reasoningArea.setBorder(JBUI.Borders.empty(6, 8));

            reasoningScroll = new JBScrollPane(
                    reasoningArea,
                    ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            );
            reasoningScroll.setBorder(BorderFactory.createLineBorder(CARD_BORDER));
            reasoningScroll.setPreferredSize(new Dimension(240, JBUI.scale(96)));
            reasoningScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, JBUI.scale(130)));

            reasoningHeader.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    boolean next = !reasoningScroll.isVisible();
                    reasoningCollapsedByUser = !next;
                    reasoningScroll.setVisible(next);
                    reasoningToggleLabel.setText(next ? "▾ Hide" : "▸ Show");
                    revalidate();
                    transcriptPanel.revalidate();
                }
            });

            reasoningSection.add(reasoningHeader, BorderLayout.NORTH);
            reasoningSection.add(reasoningScroll, BorderLayout.CENTER);

            // Live assistant content section (shown once visible text tokens arrive)
            contentSection = new JPanel(new BorderLayout(0, 6));
            contentSection.setOpaque(false);
            contentSection.setVisible(false);

            JBLabel senderLabel = new JBLabel("O2", AnimatedIcon.Default.INSTANCE, JBLabel.LEFT);
            senderLabel.setFont(getChatSmallFont().deriveFont(Font.BOLD));
            senderLabel.setForeground(ACCENT_BLUE);

            contentArea = new JBTextArea();
            contentArea.setEditable(false);
            contentArea.setLineWrap(true);
            contentArea.setWrapStyleWord(true);
            contentArea.setFont(getChatBodyFont(Font.PLAIN));
            contentArea.setBackground(ASSISTANT_BG);
            contentArea.setForeground(UIUtil.getLabelForeground());
            contentArea.setBorder(JBUI.Borders.empty());

            contentSection.add(senderLabel, BorderLayout.NORTH);
            contentSection.add(contentArea, BorderLayout.CENTER);

            add(reasoningSection, BorderLayout.NORTH);
            add(contentSection, BorderLayout.CENTER);

            elapsedTimer = new Timer(1000, e -> {
                if (!reasoningFinished && reasoningSection.isVisible()) {
                    long sec = Math.max(0L, (System.currentTimeMillis() - startedAtMs) / 1000L);
                    reasoningHeaderLabel.setText("Thinking · " + sec + "s");
                }
            });
            elapsedTimer.setRepeats(true);
            elapsedTimer.start();
        }

        void appendReasoning(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            reasoningBuffer.append(chunk);
            if (reasoningBuffer.length() > MAX_LIVE_REASONING_CHARS) {
                reasoningBuffer.delete(0, reasoningBuffer.length() - MAX_LIVE_REASONING_CHARS);
            }
            boolean revealed = !reasoningSection.isVisible();
            if (revealed) {
                reasoningSection.setVisible(true);
            }
            reasoningArea.setText(reasoningBuffer.toString());
            reasoningArea.setCaretPosition(reasoningArea.getDocument().getLength());
            if (revealed) {
                revalidate();
                transcriptPanel.revalidate();
            }
        }

        void appendContent(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            boolean needsRevalidate = false;
            if (reasoningSection.isVisible() && !reasoningFinished) {
                reasoningFinished = true;
                long sec = Math.max(1L, (System.currentTimeMillis() - startedAtMs) / 1000L);
                reasoningHeaderLabel.setIcon(null);
                reasoningHeaderLabel.setText("▸ Thought · " + sec + "s");
                if (!reasoningCollapsedByUser) {
                    reasoningScroll.setVisible(false);
                    reasoningToggleLabel.setText("▸ Show");
                    needsRevalidate = true;
                }
            }
            if (!contentSection.isVisible()) {
                contentSection.setVisible(true);
                needsRevalidate = true;
            }
            contentBuffer.append(chunk);
            contentArea.setText(contentBuffer.toString());
            if (needsRevalidate) {
                revalidate();
            }
            transcriptPanel.revalidate();
        }

        void stopTimer() {
            elapsedTimer.stop();
        }
    }

    @Override
    public void dispose() {
        sessionKeepAliveTimer.stop();
        activeTurnId.incrementAndGet();
        cancelled.set(true);
        clearActiveToolCard();
        clearActiveStreamCard();
        resolveApproval(false);
    }

    private final class UiAgentCallback implements AgentCallback {

        private final long turnId;
        private final Object outputLock = new Object();
        private final StringBuilder pendingOutput = new StringBuilder();
        private final AtomicBoolean outputFlushScheduled = new AtomicBoolean(false);
        private final Object streamLock = new Object();
        private final StringBuilder pendingReasoning = new StringBuilder();
        private final StringBuilder pendingContent = new StringBuilder();
        private final AtomicBoolean streamFlushScheduled = new AtomicBoolean(false);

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
                    setStatusMessage(status);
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
        public void onStreamStarted() {
            synchronized (streamLock) {
                pendingReasoning.setLength(0);
                pendingContent.setLength(0);
            }
        }

        @Override
        public void onReasoningDelta(String delta) {
            if (delta == null || delta.isEmpty() || isStale()) {
                return;
            }
            synchronized (streamLock) {
                pendingReasoning.append(delta);
            }
            scheduleStreamFlush();
        }

        @Override
        public void onContentDelta(String delta) {
            if (delta == null || delta.isEmpty() || isStale()) {
                return;
            }
            synchronized (streamLock) {
                pendingContent.append(delta);
            }
            scheduleStreamFlush();
        }

        private void scheduleStreamFlush() {
            if (streamFlushScheduled.compareAndSet(false, true)) {
                SwingUtilities.invokeLater(() -> {
                    streamFlushScheduled.set(false);
                    String rBatch;
                    String cBatch;
                    synchronized (streamLock) {
                        rBatch = pendingReasoning.toString();
                        cBatch = pendingContent.toString();
                        pendingReasoning.setLength(0);
                        pendingContent.setLength(0);
                    }
                    if (isStale() || (rBatch.isEmpty() && cBatch.isEmpty())) {
                        return;
                    }
                    boolean shouldScroll = isNearBottom();
                    LiveStreamCard card = ensureActiveStreamCard();
                    if (!rBatch.isEmpty()) {
                        card.appendReasoning(rBatch);
                    }
                    if (!cBatch.isEmpty()) {
                        card.appendContent(cBatch);
                    }
                    if (shouldScroll) {
                        scrollToBottom();
                    }
                });
            }
        }

        @Override
        public void onReasoningComplete(String reasoning, long durationMs) {
            if (reasoning == null || reasoning.isBlank()) {
                return;
            }
            String title = durationMs >= 1000L
                    ? "Reasoning (" + (durationMs / 1000L) + "s)"
                    : "Reasoning";
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    clearActiveStreamCard();
                    addReasoningCard(title, reasoning);
                    recordAndPersist(ChatHistoryStore.ItemKind.THOUGHT, title, reasoning, true);
                }
            });
        }

        @Override
        public void onStreamFinished() {
            synchronized (streamLock) {
                pendingReasoning.setLength(0);
                pendingContent.setLength(0);
            }
            SwingUtilities.invokeLater(() -> {
                if (!isStale()) {
                    clearActiveStreamCard();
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
                    if (errorMessage != null && errorMessage.contains("401") && AgentSettings.getInstance().isWebBrowserMode()) {
                        webSessionExpired = true;
                        updateAuthIndicators();
                    }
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

    private static final class StatusDotIcon implements Icon {
        private final Icon base;
        private final Color dotColor;

        private StatusDotIcon(Icon base, Color dotColor) {
            this.base = base;
            this.dotColor = dotColor;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            base.paintIcon(c, g, x, y);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int d = JBUI.scale(6);
                int dx = x + getIconWidth() - d;
                int dy = y + getIconHeight() - d;
                g2.setColor(UIUtil.getPanelBackground());
                g2.fillOval(dx - 1, dy - 1, d + 2, d + 2);
                g2.setColor(dotColor);
                g2.fillOval(dx, dy, d, d);
            } finally {
                g2.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return base.getIconWidth();
        }

        @Override
        public int getIconHeight() {
            return base.getIconHeight();
        }
    }

    private static final class CircleDotIcon implements Icon {
        private final Color color;
        private final int diameter;

        private CircleDotIcon(Color color, int diameter) {
            this.color = color;
            this.diameter = JBUI.scale(diameter);
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.fillOval(x, y, diameter, diameter);
            } finally {
                g2.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return diameter;
        }

        @Override
        public int getIconHeight() {
            return diameter;
        }
    }

    /**
     * Native StyledEditorKit subclass that wraps long unbroken tokens (file paths, URLs, long symbols)
     * cleanly at any narrow sidebar width without HTML 3.2 rendering quirks.
     */
    private static final class WrappingStyledEditorKit extends StyledEditorKit {
        private final ViewFactory factory = new ViewFactory() {
            @Override
            public View create(Element elem) {
                String kind = elem.getName();
                if (kind != null) {
                    return switch (kind) {
                        case javax.swing.text.AbstractDocument.ContentElementName -> new LabelView(elem) {
                            @Override
                            public float getMinimumSpan(int axis) {
                                return axis == View.X_AXIS ? 0f : super.getMinimumSpan(axis);
                            }
                        };
                        case javax.swing.text.AbstractDocument.ParagraphElementName -> new ParagraphView(elem) {
                            @Override
                            protected SizeRequirements calculateMinorAxisRequirements(int axis, SizeRequirements r) {
                                SizeRequirements req = super.calculateMinorAxisRequirements(axis, r);
                                if (axis == View.X_AXIS) {
                                    req.minimum = 0;
                                }
                                return req;
                            }
                        };
                        case javax.swing.text.AbstractDocument.SectionElementName -> new BoxView(elem, View.Y_AXIS);
                        case StyleConstants.ComponentElementName -> new ComponentView(elem);
                        case StyleConstants.IconElementName -> new IconView(elem);
                        default -> new LabelView(elem);
                    };
                }
                return new LabelView(elem);
            }
        };

        @Override
        public ViewFactory getViewFactory() {
            return factory;
        }
    }
}
