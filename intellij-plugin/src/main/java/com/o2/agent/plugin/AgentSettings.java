package com.o2.agent.plugin;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.extensions.PluginId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@Service(Service.Level.APP)
@State(
        name = "AgentSettings",
        storages = @Storage("o2-agent.xml")
)
public final class AgentSettings implements PersistentStateComponent<AgentSettings.State> {

    public static final String PLUGIN_ID = "com.o2.coding-agent";
    public static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
    public static final String DEFAULT_MODEL = "gpt-4o";
    public static final int DEFAULT_TIMEOUT_SECONDS = 1200;
    public static final int DEFAULT_CHAT_FONT_SIZE = 14;
    public static final int MIN_CHAT_FONT_SIZE = 11;
    public static final int MAX_CHAT_FONT_SIZE = 22;

    private static final String CREDENTIAL_SERVICE_NAME =
            CredentialAttributesKt.generateServiceName("O2", "api-key");
    private static final String CREDENTIAL_USER = "o2-api-key";

    public static final class State {
        public String baseUrl = DEFAULT_BASE_URL;
        public String defaultModel = DEFAULT_MODEL;
        public String extraModels = "";
        public int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        public boolean autoApproveEdits = false;
        public boolean autoApproveCommands = false;
        public int chatFontSize = DEFAULT_CHAT_FONT_SIZE;
    }

    private State state = new State();

    public static AgentSettings getInstance() {
        return ApplicationManager.getApplication().getService(AgentSettings.class);
    }

    @Override
    public @NotNull State getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull State loaded) {
        this.state = loaded;
    }

    public String getApiKey() {
        String password = PasswordSafe.getInstance().getPassword(credentialAttributes());
        return password != null ? password.trim() : "";
    }

    public void setApiKey(@Nullable String apiKey) {
        String normalized = apiKey == null ? "" : apiKey.trim();
        PasswordSafe.getInstance().setPassword(
                credentialAttributes(),
                normalized.isEmpty() ? null : normalized
        );
    }

    public static String getPluginVersion() {
        try {
            IdeaPluginDescriptor descriptor = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID));
            if (descriptor != null && descriptor.getVersion() != null && !descriptor.getVersion().isBlank()) {
                return descriptor.getVersion().trim();
            }
        } catch (Exception ignored) {
        }
        return "dev";
    }

    private static CredentialAttributes credentialAttributes() {
        return new CredentialAttributes(CREDENTIAL_SERVICE_NAME, CREDENTIAL_USER);
    }
}
