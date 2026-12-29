package com.o2.agent.plugin;

import com.o2.agent.plugin.engine.OpenAiClient;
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
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;

public final class AgentConfigurable implements SearchableConfigurable {

    public static final String ID = "com.o2.agent.plugin.settings";

    private JBTextField baseUrlField;
    private JBPasswordField apiKeyField;
    private ComboBox<String> defaultModelCombo;
    private JBTextField extraModelsField;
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
        baseUrlField = new JBTextField();
        apiKeyField = new JBPasswordField();
        defaultModelCombo = new ComboBox<>(new DefaultComboBoxModel<>(new String[]{
                "gpt-4o",
                "gpt-4o-mini"
        }));
        defaultModelCombo.setEditable(true);
        extraModelsField = new JBTextField();
        extraModelsField.getEmptyText().setText("Optional comma-separated extra models (e.g. model-a,model-b)");
        timeoutSpinner = new JBIntSpinner(AgentSettings.DEFAULT_TIMEOUT_SECONDS, 30, 3600, 30);
        chatFontSizeSpinner = new JBIntSpinner(
                AgentSettings.DEFAULT_CHAT_FONT_SIZE,
                AgentSettings.MIN_CHAT_FONT_SIZE,
                AgentSettings.MAX_CHAT_FONT_SIZE,
                1);
        autoApproveEditsCheckBox = new JBCheckBox("Auto-approve file edits by default", false);
        autoApproveCommandsCheckBox = new JBCheckBox("Auto-approve shell commands (git, powershell, mvn, etc.) by default", false);
        statusLabel = new JBLabel(" ");

        JButton testButton = new JButton("Test Connection & Load Models");
        testButton.addActionListener(e -> onTestConnection(testButton));

        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttonRow.setBorder(JBUI.Borders.emptyTop(6));
        buttonRow.add(testButton);

        JBLabel versionValue = new JBLabel("v" + AgentSettings.getPluginVersion());
        versionValue.setForeground(JBColor.GRAY);

        JPanel form = FormBuilder.createFormBuilder()
                .addLabeledComponent(new JBLabel("Plugin version:"), versionValue, 1, false)
                .addLabeledComponent(new JBLabel("API Base URL:"), baseUrlField, 1, false)
                .addLabeledComponent(new JBLabel("API Key:"), apiKeyField, 1, false)
                .addLabeledComponent(new JBLabel("Default model:"), defaultModelCombo, 1, false)
                .addLabeledComponent(new JBLabel("Extra models:"), extraModelsField, 1, false)
                .addLabeledComponent(new JBLabel("Timeout (seconds):"), timeoutSpinner, 1, false)
                .addLabeledComponent(new JBLabel("Chat font size (pt):"), chatFontSizeSpinner, 1, false)
                .addComponent(autoApproveEditsCheckBox, 6)
                .addComponent(autoApproveCommandsCheckBox, 4)
                .addComponent(buttonRow, 6)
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
        return !Objects.equals(s.baseUrl, baseUrlField.getText().trim())
                || !Objects.equals(loadedApiKey, getEnteredApiKey())
                || !Objects.equals(s.defaultModel, getSelectedModel())
                || !Objects.equals(s.extraModels, extraModelsField.getText().trim())
                || s.timeoutSeconds != timeoutSpinner.getNumber()
                || s.chatFontSize != chatFontSizeSpinner.getNumber()
                || s.autoApproveEdits != autoApproveEditsCheckBox.isSelected()
                || s.autoApproveCommands != autoApproveCommandsCheckBox.isSelected();
    }

    @Override
    public void apply() throws ConfigurationException {
        String baseUrl = baseUrlField.getText().trim();
        String apiKey = getEnteredApiKey();
        String model = getSelectedModel();

        if (baseUrl.isEmpty() || (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://"))) {
            throw new ConfigurationException("API Base URL must start with http:// or https://");
        }
        if (model.isEmpty()) {
            throw new ConfigurationException("Default model cannot be empty.");
        }

        AgentSettings settings = AgentSettings.getInstance();
        AgentSettings.State s = settings.getState();
        s.baseUrl = baseUrl.replaceAll("/+$", "");
        s.defaultModel = model;
        s.extraModels = extraModelsField.getText().trim();
        s.timeoutSeconds = timeoutSpinner.getNumber();
        s.chatFontSize = chatFontSizeSpinner.getNumber();
        s.autoApproveEdits = autoApproveEditsCheckBox.isSelected();
        s.autoApproveCommands = autoApproveCommandsCheckBox.isSelected();

        settings.setApiKey(apiKey);
        loadedApiKey = apiKey;
        setStatus("Settings saved.", false);
    }

    @Override
    public void reset() {
        AgentSettings settings = AgentSettings.getInstance();
        AgentSettings.State s = settings.getState();
        loadedApiKey = settings.getApiKey();

        baseUrlField.setText(s.baseUrl != null ? s.baseUrl : AgentSettings.DEFAULT_BASE_URL);
        apiKeyField.setText(loadedApiKey);
        setSelectedModel(s.defaultModel != null ? s.defaultModel : AgentSettings.DEFAULT_MODEL);
        extraModelsField.setText(s.extraModels != null ? s.extraModels : "");
        timeoutSpinner.setNumber(s.timeoutSeconds > 0 ? s.timeoutSeconds : AgentSettings.DEFAULT_TIMEOUT_SECONDS);
        int fontSize = s.chatFontSize >= AgentSettings.MIN_CHAT_FONT_SIZE && s.chatFontSize <= AgentSettings.MAX_CHAT_FONT_SIZE
                ? s.chatFontSize
                : AgentSettings.DEFAULT_CHAT_FONT_SIZE;
        chatFontSizeSpinner.setNumber(fontSize);
        autoApproveEditsCheckBox.setSelected(s.autoApproveEdits);
        autoApproveCommandsCheckBox.setSelected(s.autoApproveCommands);
        statusLabel.setText(" ");
    }

    private void onTestConnection(JButton button) {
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
                    String current = getSelectedModel();
                    DefaultComboBoxModel<String> comboModel = new DefaultComboBoxModel<>();
                    for (String m : models) {
                        comboModel.addElement(m);
                    }
                    if (!current.isEmpty() && comboModel.getIndexOf(current) < 0) {
                        comboModel.addElement(current);
                    }
                    defaultModelCombo.setModel(comboModel);
                    if (!current.isEmpty()) {
                        defaultModelCombo.setSelectedItem(current);
                    } else if (!models.isEmpty()) {
                        defaultModelCombo.setSelectedItem(models.get(0));
                    }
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
}
