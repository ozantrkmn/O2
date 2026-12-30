package com.o2.agent.plugin;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.util.Disposer;
import com.o2.agent.plugin.engine.LlmClient;
import com.o2.agent.plugin.engine.StandaloneCodingAgent;
import com.o2.agent.plugin.engine.WebUiAuthClient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service(Service.Level.APP)
@State(
        name = "AgentSettings",
        storages = @Storage("o2-agent.xml")
)
public final class AgentSettings implements PersistentStateComponent<AgentSettings.State> {

    public static final String PLUGIN_ID = "com.o2.coding-agent";
    public static final String AUTH_MODE_API_KEY = "API_KEY";
    public static final String AUTH_MODE_WEB_BROWSER = "WEB_BROWSER";

    public static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
    public static final String DEFAULT_PORTAL_URL = "";
    public static final String DEFAULT_MODEL = "gpt-4o";
    public static final String DEFAULT_REASONING_EFFORT = "";
    public static final String DEFAULT_AGENT_MODE = "agent";
    public static final int DEFAULT_TIMEOUT_SECONDS = 1200;
    public static final int DEFAULT_CHAT_FONT_SIZE = 14;
    public static final int MIN_CHAT_FONT_SIZE = 11;
    public static final int MAX_CHAT_FONT_SIZE = 22;

    private static final String CREDENTIAL_SERVICE_NAME =
            CredentialAttributesKt.generateServiceName("O2", "api-key");
    private static final String CREDENTIAL_USER = "o2-api-key";

    private static final String WEB_SESSION_SERVICE_NAME =
            CredentialAttributesKt.generateServiceName("O2", "web-browser-session");
    private static final String WEB_SESSION_USER = "o2-web-session";

    public static final class State {
        public String authMode = AUTH_MODE_API_KEY;
        public String baseUrl = DEFAULT_BASE_URL;
        public String portalUrl = DEFAULT_PORTAL_URL;
        public String signedInUserDisplay = "";
        public String defaultModel = DEFAULT_MODEL;
        public String extraModels = "";
        public String reasoningEffort = DEFAULT_REASONING_EFFORT;
        public String agentMode = DEFAULT_AGENT_MODE;
        public int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        public boolean autoApproveEdits = false;
        public boolean autoApproveCommands = false;
        public int chatFontSize = DEFAULT_CHAT_FONT_SIZE;
    }

    private State state = new State();
    private final CopyOnWriteArrayList<Runnable> changeListeners = new CopyOnWriteArrayList<>();

    public static AgentSettings getInstance() {
        return ApplicationManager.getApplication().getService(AgentSettings.class);
    }

    public void addChangeListener(@NotNull Disposable parentDisposable, @NotNull Runnable listener) {
        changeListeners.add(listener);
        Disposer.register(parentDisposable, () -> changeListeners.remove(listener));
    }

    public void notifyChanged() {
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public @NotNull State getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull State loaded) {
        this.state = loaded;
        if (this.state.authMode == null || this.state.authMode.isBlank()) {
            this.state.authMode = AUTH_MODE_API_KEY;
        }
        if (this.state.baseUrl == null || this.state.baseUrl.isBlank()) {
            this.state.baseUrl = DEFAULT_BASE_URL;
        }
        if (this.state.portalUrl == null) {
            this.state.portalUrl = DEFAULT_PORTAL_URL;
        }
        if (this.state.signedInUserDisplay == null) {
            this.state.signedInUserDisplay = "";
        }
        this.state.reasoningEffort = LlmClient.ReasoningEffort.fromValue(this.state.reasoningEffort).apiValue();
        this.state.agentMode = StandaloneCodingAgent.AgentMode.fromValue(this.state.agentMode).id();
    }

    public boolean isWebBrowserMode() {
        return AUTH_MODE_WEB_BROWSER.equalsIgnoreCase(state.authMode);
    }

    public boolean isConfigured() {
        if (isWebBrowserMode()) {
            return hasSavedWebSession();
        }
        return !getApiKey().isEmpty();
    }

    public String getApiKey() {
        String password = PasswordSafe.getInstance().getPassword(apiKeyAttributes());
        return password != null ? password.trim() : "";
    }

    public void setApiKey(@Nullable String apiKey) {
        String normalized = apiKey == null ? "" : apiKey.trim();
        PasswordSafe.getInstance().setPassword(
                apiKeyAttributes(),
                normalized.isEmpty() ? null : normalized
        );
    }

    public @Nullable WebUiAuthClient.SavedSession getSavedWebSession() {
        String raw = PasswordSafe.getInstance().getPassword(webSessionAttributes());
        return WebUiAuthClient.SavedSession.fromJson(raw);
    }

    public void setSavedWebSession(@Nullable WebUiAuthClient.SavedSession session) {
        updateSavedWebSessionSilently(session);
        notifyChanged();
    }

    public void updateSavedWebSessionSilently(@Nullable WebUiAuthClient.SavedSession session) {
        if (session == null || !session.hasAuthMaterial()) {
            PasswordSafe.getInstance().setPassword(webSessionAttributes(), null);
            state.signedInUserDisplay = "";
            return;
        }
        PasswordSafe.getInstance().setPassword(webSessionAttributes(), session.toJson());
        state.signedInUserDisplay = session.displayIdentity();
    }

    public boolean hasSavedWebSession() {
        WebUiAuthClient.SavedSession saved = getSavedWebSession();
        return saved != null && saved.hasAuthMaterial();
    }

    public void clearWebSession() {
        setSavedWebSession(null);
    }

    private static final Pattern PLUGIN_VERSION_PATTERN = Pattern.compile("<version>([^<]+)</version>");
    private static volatile String cachedPluginVersion;

    public static String getPluginVersion() {
        String cached = cachedPluginVersion;
        if (cached != null) {
            return cached;
        }
        String resolved = resolvePluginVersionFromDescriptor();
        cachedPluginVersion = resolved;
        return resolved;
    }

    private static String resolvePluginVersionFromDescriptor() {
        try {
            ClassLoader cl = AgentSettings.class.getClassLoader();
            if (cl != null) {
                Enumeration<URL> resources = cl.getResources("META-INF/plugin.xml");
                while (resources.hasMoreElements()) {
                    URL url = resources.nextElement();
                    try (InputStream is = url.openStream()) {
                        String xml = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                        if (!xml.contains("<id>" + PLUGIN_ID + "</id>")) {
                            continue;
                        }
                        Matcher m = PLUGIN_VERSION_PATTERN.matcher(xml);
                        if (m.find()) {
                            String v = m.group(1).trim();
                            if (!v.isEmpty()) {
                                return v;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "dev";
    }

    private static CredentialAttributes apiKeyAttributes() {
        return new CredentialAttributes(CREDENTIAL_SERVICE_NAME, CREDENTIAL_USER);
    }

    private static CredentialAttributes webSessionAttributes() {
        return new CredentialAttributes(WEB_SESSION_SERVICE_NAME, WEB_SESSION_USER);
    }
}
