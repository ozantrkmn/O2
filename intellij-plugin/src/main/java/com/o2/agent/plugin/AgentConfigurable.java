package com.o2.agent.plugin;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.JBColor;
import com.intellij.ui.JBIntSpinner;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.o2.agent.plugin.engine.LlmClient;
import com.o2.agent.plugin.engine.OpenAiClient;
import com.o2.agent.plugin.engine.WebUiAuthClient;
import com.o2.agent.plugin.engine.WebUiLlmClient;
import com.o2.agent.plugin.ui.WebUiLoginDialog;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;

public final class AgentConfigurable implements SearchableConfigurable {

    public static final String ID = "com.o2.agent.plugin.settings";

    private static final String MODE_LABEL_API_KEY = "API Key (OpenAI-compatible)";
    private static final String MODE_LABEL_WEB_BROWSER = "Web Browser Login (Open WebUI / SSO)";

    private ComboBox<String> authModeCombo;
    private CardLayout authModeCards;
    private JPanel authModeCardPanel;

    // API Key mode fields
    private JBTextField baseUrlField;
    private JBPasswordField apiKeyField;

    // Web Browser mode fields
    private JBTextField portalUrlField;
    private JBLabel webSessionStatusLabel;

    // Shared fields
    private ComboBox<String> defaultModelCombo;
    private JBTextField extraModelsField;
    private ComboBox<LlmClient.ReasoningEffort> reasoningEffortCombo;
    private JBIntSpinner timeoutSpinner;
    private JBIntSpinner chatFontSizeSpinner;
    private JBCheckBox autoApproveEditsCheckBox;
    private JBCheckBox autoApproveCommandsCheckBox;
    private JBLabel statusLabel;

    private String loadedApiKey = "";

    @Override
    public @NotNull String getId() {
        return ID;
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Title) String getDisplayName() {
        return "O2";
    }

    @Override
    public @Nullable JComponent createComponent() {
        authModeCombo = new ComboBox<>(new DefaultComboBoxModel<>(new String[]{
                MODE_LABEL_API_KEY,
                MODE_LABEL_WEB_BROWSER
        }));
        authModeCombo.addActionListener(e -> updateAuthCardVisibility());

        // --- API Key Card ---
        baseUrlField = new JBTextField();
        apiKeyField = new JBPasswordField();

        JButton testApiButton = new JButton("Test Connection & Load Models");
        testApiButton.addActionListener(e -> onTestApiKeyConnection(testApiButton));

        JPanel apiButtonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        apiButtonRow.setBorder(JBUI.Borders.emptyTop(4));
        apiButtonRow.add(testApiButton);

        JPanel apiKeyPanel = FormBuilder.createFormBuilder()
                .addLabeledComponent(new JBLabel("API Base URL:"), baseUrlField, 1, false)
                .addLabeledComponent(new JBLabel("API Key:"), apiKeyField, 1, false)
                .addComponent(apiButtonRow, 4)
                .getPanel();

        // --- Web Browser Login Card ---
        portalUrlField = new JBTextField();
        portalUrlField.getEmptyText().setText("https://your-openwebui-host.example.com (or SSO login URL)");
        webSessionStatusLabel = new JBLabel("Not signed in");

        JButton signInBrowserButton = new JButton("Sign In with Browser...");
        signInBrowserButton.addActionListener(e -> onSignInWithBrowser());

        JButton loadWebModelsButton = new JButton("Load Models");
        loadWebModelsButton.addActionListener(e -> onLoadWebModels(loadWebModelsButton));

        JButton signOutButton = new JButton("Sign Out");
        signOutButton.addActionListener(e -> onSignOutWeb());

        JPanel webButtonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        webButtonRow.setBorder(JBUI.Borders.emptyTop(4));
        webButtonRow.add(signInBrowserButton);
        webButtonRow.add(loadWebModelsButton);
        webButtonRow.add(signOutButton);

        JPanel webBrowserPanel = FormBuilder.createFormBuilder()
                .addLabeledComponent(new JBLabel("Portal / Login URL:"), portalUrlField, 1, false)
                .addLabeledComponent(new JBLabel("Browser session:"), webSessionStatusLabel, 1, false)
                .addComponent(webButtonRow, 4)
                .getPanel();

        authModeCards = new CardLayout();
        authModeCardPanel = new JPanel(authModeCards);
        authModeCardPanel.add(apiKeyPanel, AgentSettings.AUTH_MODE_API_KEY);
        authModeCardPanel.add(webBrowserPanel, AgentSettings.AUTH_MODE_WEB_BROWSER);

        // --- Shared Settings ---
        defaultModelCombo = new ComboBox<>(new DefaultComboBoxModel<>(new String[]{
                "gpt-4o",
                "gpt-4o-mini"
        }));
        defaultModelCombo.setEditable(true);
        extraModelsField = new JBTextField();
        extraModelsField.getEmptyText().setText("Optional comma-separated extra models (e.g. model-a,model-b)");
        reasoningEffortCombo = new ComboBox<>(new DefaultComboBoxModel<>(LlmClient.ReasoningEffort.values()));
        reasoningEffortCombo.setToolTipText("Reasoning effort sent to models that support it (Default omits reasoning_effort)");
        timeoutSpinner = new JBIntSpinner(AgentSettings.DEFAULT_TIMEOUT_SECONDS, 30, 3600, 30);
        chatFontSizeSpinner = new JBIntSpinner(
                AgentSettings.DEFAULT_CHAT_FONT_SIZE,
                AgentSettings.MIN_CHAT_FONT_SIZE,
                AgentSettings.MAX_CHAT_FONT_SIZE,
                1);
        autoApproveEditsCheckBox = new JBCheckBox("Auto-approve file edits by default", false);
        autoApproveCommandsCheckBox = new JBCheckBox("Auto-approve shell commands (git, powershell, mvn, etc.) by default", false);
        statusLabel = new JBLabel(" ");

        JBLabel versionValue = new JBLabel("v" + AgentSettings.getPluginVersion());
        versionValue.setForeground(JBColor.GRAY);

        JPanel form = FormBuilder.createFormBuilder()
                .addLabeledComponent(new JBLabel("Plugin version:"), versionValue, 1, false)
                .addLabeledComponent(new JBLabel("Authentication mode:"), authModeCombo, 1, false)
                .addComponent(authModeCardPanel, 6)
                .addSeparator(8)
                .addLabeledComponent(new JBLabel("Default model:"), defaultModelCombo, 1, false)
                .addLabeledComponent(new JBLabel("Extra models:"), extraModelsField, 1, false)
                .addLabeledComponent(new JBLabel("Reasoning effort:"), reasoningEffortCombo, 1, false)
                .addLabeledComponent(new JBLabel("Timeout (seconds):"), timeoutSpinner, 1, false)
                .addLabeledComponent(new JBLabel("Chat font size (pt):"), chatFontSizeSpinner, 1, false)
                .addComponent(autoApproveEditsCheckBox, 6)
                .addComponent(autoApproveCommandsCheckBox, 4)
                .addComponent(statusLabel, 8)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();

        JPanel root = new JPanel(new BorderLayout());
        root.add(form, BorderLayout.NORTH);

        reset();
        return root;
    }

    @Override
    public boolean isModified() {
        AgentSettings.State s = AgentSettings.getInstance().getState();
        String savedMode = s.authMode != null && !s.authMode.isBlank()
                ? s.authMode
                : AgentSettings.AUTH_MODE_API_KEY;
        String currentPortal = WebUiAuthClient.extractPortalUrl(portalUrlField.getText());
        String savedPortal = WebUiAuthClient.extractPortalUrl(s.portalUrl);

        return !Objects.equals(savedMode, getSelectedAuthMode())
                || !Objects.equals(s.baseUrl, baseUrlField.getText().trim())
                || !Objects.equals(loadedApiKey, getEnteredApiKey())
                || !Objects.equals(savedPortal, currentPortal)
                || !Objects.equals(s.defaultModel, getSelectedModel())
                || !Objects.equals(s.extraModels, extraModelsField.getText().trim())
                || !Objects.equals(LlmClient.ReasoningEffort.fromValue(s.reasoningEffort).apiValue(), getSelectedReasoningEffort().apiValue())
                || s.timeoutSeconds != timeoutSpinner.getNumber()
                || s.chatFontSize != chatFontSizeSpinner.getNumber()
                || s.autoApproveEdits != autoApproveEditsCheckBox.isSelected()
                || s.autoApproveCommands != autoApproveCommandsCheckBox.isSelected();
    }

    @Override
    public void apply() throws ConfigurationException {
        String selectedMode = getSelectedAuthMode();
        String baseUrl = baseUrlField.getText().trim();
        String apiKey = getEnteredApiKey();
        String rawPortal = portalUrlField.getText().trim();
        String portalUrl = rawPortal.isEmpty() ? "" : WebUiAuthClient.extractPortalUrl(rawPortal);
        String model = getSelectedModel();

        if (AgentSettings.AUTH_MODE_API_KEY.equals(selectedMode)) {
            if (baseUrl.isEmpty() || (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://"))) {
                throw new ConfigurationException("API Base URL must start with http:// or https://");
            }
            if (model.isEmpty()) {
                throw new ConfigurationException("Default model cannot be empty.");
            }
        } else {
            if (!portalUrl.isEmpty() && !portalUrl.startsWith("http://") && !portalUrl.startsWith("https://")) {
                throw new ConfigurationException("Portal / Login URL must start with http:// or https://");
            }
        }

        AgentSettings settings = AgentSettings.getInstance();
        AgentSettings.State s = settings.getState();
        s.authMode = selectedMode;
        if (!baseUrl.isEmpty()) {
            s.baseUrl = baseUrl.replaceAll("/+$", "");
        }
        s.portalUrl = portalUrl;
        s.defaultModel = model;
        s.extraModels = extraModelsField.getText().trim();
        s.reasoningEffort = getSelectedReasoningEffort().apiValue();
        s.timeoutSeconds = timeoutSpinner.getNumber();
        s.chatFontSize = chatFontSizeSpinner.getNumber();
        s.autoApproveEdits = autoApproveEditsCheckBox.isSelected();
        s.autoApproveCommands = autoApproveCommandsCheckBox.isSelected();

        settings.setApiKey(apiKey);
        loadedApiKey = apiKey;
        portalUrlField.setText(portalUrl);
        settings.notifyChanged();
        setStatus("Settings saved.", false);
    }

    @Override
    public void reset() {
        AgentSettings settings = AgentSettings.getInstance();
        AgentSettings.State s = settings.getState();
        loadedApiKey = settings.getApiKey();

        boolean webMode = settings.isWebBrowserMode();
        authModeCombo.setSelectedItem(webMode ? MODE_LABEL_WEB_BROWSER : MODE_LABEL_API_KEY);
        updateAuthCardVisibility();

        baseUrlField.setText(s.baseUrl != null ? s.baseUrl : AgentSettings.DEFAULT_BASE_URL);
        apiKeyField.setText(loadedApiKey);
        portalUrlField.setText(s.portalUrl != null ? s.portalUrl : "");
        setSelectedModel(s.defaultModel != null ? s.defaultModel : AgentSettings.DEFAULT_MODEL);
        extraModelsField.setText(s.extraModels != null ? s.extraModels : "");
        reasoningEffortCombo.setSelectedItem(LlmClient.ReasoningEffort.fromValue(s.reasoningEffort));
        timeoutSpinner.setNumber(s.timeoutSeconds > 0 ? s.timeoutSeconds : AgentSettings.DEFAULT_TIMEOUT_SECONDS);
        int fontSize = s.chatFontSize >= AgentSettings.MIN_CHAT_FONT_SIZE && s.chatFontSize <= AgentSettings.MAX_CHAT_FONT_SIZE
                ? s.chatFontSize
                : AgentSettings.DEFAULT_CHAT_FONT_SIZE;
        chatFontSizeSpinner.setNumber(fontSize);
        autoApproveEditsCheckBox.setSelected(s.autoApproveEdits);
        autoApproveCommandsCheckBox.setSelected(s.autoApproveCommands);

        refreshWebSessionStatusLabel();
        statusLabel.setText(" ");
    }

    private void updateAuthCardVisibility() {
        authModeCards.show(authModeCardPanel, getSelectedAuthMode());
    }

    private String getSelectedAuthMode() {
        Object item = authModeCombo.getSelectedItem();
        return MODE_LABEL_WEB_BROWSER.equals(item)
                ? AgentSettings.AUTH_MODE_WEB_BROWSER
                : AgentSettings.AUTH_MODE_API_KEY;
    }

    private void onTestApiKeyConnection(JButton button) {
        String baseUrl = baseUrlField.getText().trim();
        String apiKey = getEnteredApiKey();
        if (baseUrl.isEmpty()) {
            setStatus("Please enter an API Base URL first.", true);
            return;
        }
        button.setEnabled(false);
        setStatus("Connecting to " + baseUrl + "/models ...", false);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                OpenAiClient client = new OpenAiClient(baseUrl, getSelectedModel(), apiKey, timeoutSpinner.getNumber());
                List<String> models = client.listAvailableModels();
                ApplicationManager.getApplication().invokeLater(() -> {
                    button.setEnabled(true);
                    populateModelCombo(models);
                    setStatus("Connected! Discovered " + models.size()
                            + " model(s): " + String.join(", ", models), false);
                });
            } catch (Exception ex) {
                ApplicationManager.getApplication().invokeLater(() -> {
                    button.setEnabled(true);
                    setStatus("Connection failed: " + ex.getMessage(), true);
                });
            }
        });
    }

    private void onSignInWithBrowser() {
        String enteredUrl = portalUrlField.getText().trim();
        WebUiLoginDialog dialog = new WebUiLoginDialog(null, enteredUrl, false);
        if (!dialog.showAndGet()) {
            return;
        }
        AgentSettings settings = AgentSettings.getInstance();
        authModeCombo.setSelectedItem(MODE_LABEL_WEB_BROWSER);
        updateAuthCardVisibility();
        if (settings.getState().portalUrl != null && !settings.getState().portalUrl.isBlank()) {
            portalUrlField.setText(settings.getState().portalUrl);
        }
        refreshWebSessionStatusLabel();
        List<String> models = dialog.getDiscoveredModels();
        populateModelCombo(models);
        if (!models.isEmpty() && settings.getState().defaultModel != null && !settings.getState().defaultModel.isBlank()) {
            setSelectedModel(settings.getState().defaultModel);
        }
        WebUiAuthClient.AuthSession session = dialog.getAuthenticatedSession();
        String identity = session != null ? session.displayIdentity() : "your portal";
        setStatus("Signed in as " + identity + "! Discovered " + models.size() + " model(s).", false);
    }

    private void onLoadWebModels(JButton button) {
        AgentSettings settings = AgentSettings.getInstance();
        WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
        if (saved == null || !saved.hasAuthMaterial()) {
            setStatus("Not signed in yet. Click 'Sign In with Browser...' first.", true);
            return;
        }
        button.setEnabled(false);
        setStatus("Loading models from " + saved.portalUrl() + "/api/models ...", false);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                WebUiAuthClient.AuthSession session = WebUiAuthClient.restoreSession(saved);
                WebUiLlmClient client = new WebUiLlmClient(session, getSelectedModel(), timeoutSpinner.getNumber());
                List<String> models = client.listAvailableModels();
                ApplicationManager.getApplication().invokeLater(() -> {
                    button.setEnabled(true);
                    populateModelCombo(models);
                    setStatus("Loaded " + models.size() + " model(s).", false);
                });
            } catch (Exception ex) {
                ApplicationManager.getApplication().invokeLater(() -> {
                    button.setEnabled(true);
                    setStatus("Failed to load models: " + ex.getMessage(), true);
                });
            }
        });
    }

    private void onSignOutWeb() {
        AgentSettings settings = AgentSettings.getInstance();
        WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
        settings.clearWebSession();
        refreshWebSessionStatusLabel();
        setStatus("Signed out from Web Browser session.", false);

        if (saved != null && saved.hasAuthMaterial()) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                WebUiAuthClient.AuthSession session = WebUiAuthClient.restoreSession(saved);
                if (session != null) {
                    new WebUiLlmClient(session, "", 30).signOut();
                }
            });
        }
    }

    private void populateModelCombo(List<String> models) {
        String current = getSelectedModel();
        DefaultComboBoxModel<String> comboModel = new DefaultComboBoxModel<>();
        for (String m : models) {
            comboModel.addElement(m);
        }
        if (!current.isEmpty() && comboModel.getIndexOf(current) < 0) {
            comboModel.addElement(current);
        }
        defaultModelCombo.setModel(comboModel);
        if (!current.isEmpty() && (models.isEmpty() || models.contains(current))) {
            setSelectedModel(current);
        } else if (!models.isEmpty()) {
            setSelectedModel(models.get(0));
        }
    }

    private void refreshWebSessionStatusLabel() {
        AgentSettings settings = AgentSettings.getInstance();
        WebUiAuthClient.SavedSession saved = settings.getSavedWebSession();
        if (saved != null && saved.hasAuthMaterial()) {
            webSessionStatusLabel.setForeground(new JBColor(0x1B7F3A, 0x62C462));
            webSessionStatusLabel.setText("Signed in as " + saved.displayIdentity() + " (" + saved.portalUrl() + ")");
        } else {
            webSessionStatusLabel.setForeground(JBColor.GRAY);
            webSessionStatusLabel.setText("Not signed in");
        }
    }

    private void setStatus(String message, boolean isError) {
        statusLabel.setForeground(isError ? JBColor.RED : new JBColor(0x1B7F3A, 0x62C462));
        statusLabel.setText(message);
    }

    private String getEnteredApiKey() {
        return new String(apiKeyField.getPassword()).trim();
    }

    private String getSelectedModel() {
        Object item = defaultModelCombo.getEditor().getItem();
        return item != null ? item.toString().trim() : "";
    }

    private void setSelectedModel(String model) {
        defaultModelCombo.setSelectedItem(model);
        defaultModelCombo.getEditor().setItem(model);
    }

    private LlmClient.ReasoningEffort getSelectedReasoningEffort() {
        Object item = reasoningEffortCombo.getSelectedItem();
        return item instanceof LlmClient.ReasoningEffort effort ? effort : LlmClient.ReasoningEffort.DEFAULT;
    }
}
