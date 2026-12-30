package com.o2.agent.plugin.ui;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefBrowserBase;
import com.intellij.ui.jcef.JBCefCookie;
import com.intellij.ui.jcef.JBCefJSQuery;
import com.intellij.util.ui.JBUI;
import com.o2.agent.plugin.AgentSettings;
import com.o2.agent.plugin.engine.WebUiAuthClient;
import com.o2.agent.plugin.engine.WebUiLlmClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefDisplayHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Embedded IntelliJ Chromium (JCEF) browser dialog for signing into any Open WebUI / SSO portal.
 * The user provides their portal or SSO login URL; the dialog starts a fresh browser login flow,
 * automatically captures session cookies (including HttpOnly) and Bearer token upon sign-in,
 * verifies them against {@code /api/v1/auths/}, stores the session in PasswordSafe, and closes.
 */
public final class WebUiLoginDialog extends DialogWrapper {

    private final JBTextField urlField;
    private final JBLabel statusLabel;
    private final JBCefBrowser browser;
    private final JBCefJSQuery tokenQuery;
    private final Timer pollTimer;
    private final boolean clearCookiesFirst;

    private volatile String activePortalUrl = "";

    private final AtomicBoolean checkingSession = new AtomicBoolean(false);
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private volatile String capturedLocalStorageToken = "";

    private WebUiLlmClient authenticatedClient;
    private WebUiAuthClient.AuthSession authenticatedSession;
    private List<String> discoveredModels = Collections.emptyList();

    public WebUiLoginDialog(@Nullable Project project, @Nullable String initialUrl, boolean clearCookiesFirst) {
        this(project, initialUrl, clearCookiesFirst, "Sign In with Web Browser");
    }

    public WebUiLoginDialog(
            @Nullable Project project,
            @Nullable String initialUrl,
            boolean clearCookiesFirst,
            @Nullable String customTitle) {
        super(project, true);
        String configured = initialUrl != null && !initialUrl.isBlank()
                ? initialUrl.trim()
                : AgentSettings.getInstance().getState().portalUrl;
        if (configured == null) {
            configured = "";
        }
        String trimmedInitial = configured.trim();
        this.activePortalUrl = WebUiAuthClient.extractPortalUrl(trimmedInitial);
        this.clearCookiesFirst = clearCookiesFirst;

        setTitle(customTitle != null && !customTitle.isBlank() ? customTitle : "Sign In with Web Browser");
        setOKButtonText("Use Current Session");
        setCancelButtonText("Cancel");

        urlField = new JBTextField(trimmedInitial);
        urlField.getEmptyText().setText("Enter your Open WebUI or SSO login URL (e.g. https://ai.example.com)");
        urlField.addActionListener(e -> onNavigateToEnteredUrl(false));

        statusLabel = new JBLabel(this.activePortalUrl.isEmpty()
                ? "Enter your Open WebUI or SSO login URL above and click Open."
                : "Sign in below. This window will close automatically once signed in.");
        statusLabel.setForeground(JBColor.GRAY);

        if (JBCefApp.isSupported()) {
            this.browser = new JBCefBrowser();
            this.tokenQuery = JBCefJSQuery.create((JBCefBrowserBase) this.browser);
            this.tokenQuery.addHandler(token -> {
                if (token != null && !token.isBlank()) {
                    capturedLocalStorageToken = token.trim();
                    attemptCaptureSession(false);
                }
                return null;
            });

            this.browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
                @Override
                public void onLoadEnd(CefBrowser cefBrowser, CefFrame frame, int httpStatusCode) {
                    if (frame != null && frame.isMain()) {
                        handlePotentialPortalReturn(cefBrowser, cefBrowser.getURL());
                    }
                }
            }, this.browser.getCefBrowser());

            this.browser.getJBCefClient().addDisplayHandler(new CefDisplayHandlerAdapter() {
                @Override
                public void onAddressChange(CefBrowser cefBrowser, CefFrame frame, String url) {
                    if (frame != null && frame.isMain()) {
                        handlePotentialPortalReturn(cefBrowser, url);
                    }
                }
            }, this.browser.getCefBrowser());

            this.pollTimer = new Timer(1500, e -> {
                if (completed.get() || activePortalUrl.isEmpty()) {
                    return;
                }
                String currentUrl = browser.getCefBrowser().getURL();
                if (WebUiAuthClient.isAuthenticatedPortalUrl(currentUrl, activePortalUrl)) {
                    readLocalStorageToken(browser.getCefBrowser());
                    attemptCaptureSession(false);
                }
            });
            this.pollTimer.setRepeats(true);
        } else {
            this.browser = null;
            this.tokenQuery = null;
            this.pollTimer = null;
        }

        init();

        if (this.browser != null) {
            this.pollTimer.start();
            if (!this.activePortalUrl.isEmpty()) {
                onNavigateToEnteredUrl(this.clearCookiesFirst);
            }
        }
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setPreferredSize(new Dimension(JBUI.scale(600), JBUI.scale(700)));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()));

        JPanel urlRow = new JPanel(new BorderLayout(6, 0));
        urlRow.setBorder(JBUI.Borders.emptyBottom(6));
        urlRow.add(new JBLabel("Login URL:"), BorderLayout.WEST);
        urlRow.add(urlField, BorderLayout.CENTER);

        JPanel urlButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        urlButtons.setOpaque(false);

        JButton openBtn = new JButton("Open", AllIcons.Actions.Execute);
        openBtn.setEnabled(browser != null);
        openBtn.addActionListener(e -> onNavigateToEnteredUrl(false));

        JButton switchAccountBtn = new JButton("Switch Account", AllIcons.General.User);
        switchAccountBtn.setToolTipText("Clear browser cookies for this portal and sign in with another account");
        switchAccountBtn.setEnabled(browser != null);
        switchAccountBtn.addActionListener(e -> onNavigateToEnteredUrl(true));

        urlButtons.add(openBtn);
        urlButtons.add(switchAccountBtn);
        urlRow.add(urlButtons, BorderLayout.EAST);

        JPanel statusRow = new JPanel(new BorderLayout());
        statusRow.setBorder(JBUI.Borders.emptyBottom(6));
        statusRow.add(statusLabel, BorderLayout.CENTER);

        header.add(urlRow);
        header.add(statusRow);

        root.add(header, BorderLayout.NORTH);

        if (browser != null) {
            root.add(browser.getComponent(), BorderLayout.CENTER);
        } else {
            JBLabel unsupported = new JBLabel(
                    "<html><body style='padding:16px'>Embedded IntelliJ web browser (JCEF) is not available in this IDE runtime.<br/>"
                            + "You can still use <b>API Key</b> mode in O2 Settings, or run IntelliJ IDEA with the bundled JetBrains Runtime (JBR) that includes JCEF.</body></html>");
            unsupported.setForeground(JBColor.RED);
            root.add(unsupported, BorderLayout.CENTER);
            setOKActionEnabled(false);
        }

        return root;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return activePortalUrl.isEmpty() ? urlField : null;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getOKAction(), getCancelAction()};
    }

    @Override
    protected void doOKAction() {
        if (browser == null || completed.get()) {
            return;
        }
        String entered = urlField.getText().trim();
        if (!entered.isEmpty()) {
            String extracted = WebUiAuthClient.extractPortalUrl(entered);
            if (!extracted.isEmpty()) {
                activePortalUrl = extracted;
            }
        }
        if (activePortalUrl.isEmpty()) {
            setStatus("Please enter a valid http:// or https:// login URL first.", true);
            return;
        }
        setStatus("Checking browser session...", false);
        readLocalStorageToken(browser.getCefBrowser());
        attemptCaptureSession(true);
    }

    private void onNavigateToEnteredUrl(boolean clearCookies) {
        if (browser == null) {
            return;
        }
        String raw = urlField.getText().trim();
        if (raw.isEmpty() || (!raw.startsWith("http://") && !raw.startsWith("https://"))) {
            setStatus("Login URL must start with http:// or https://", true);
            return;
        }
        String portal = WebUiAuthClient.extractPortalUrl(raw);
        if (portal.isEmpty()) {
            setStatus("Could not parse a valid host from the URL.", true);
            return;
        }

        activePortalUrl = portal;
        capturedLocalStorageToken = "";
        setStatus(clearCookies ? "Clearing previous session cookies..." : "Opening login page for " + portal + " ...", false);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (clearCookies) {
                try {
                    browser.getJBCefCookieManager().deleteCookies(portal, null).get(5, TimeUnit.SECONDS);
                    browser.getJBCefCookieManager().deleteCookies(portal + "/auth", null).get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
            String startUrl = new WebUiAuthClient().resolveLoginStartUrl(raw);
            SwingUtilities.invokeLater(() -> {
                if (!completed.get() && !isDisposed()) {
                    setStatus("Sign in below. This window will close automatically once signed in.", false);
                    browser.loadURL(startUrl);
                }
            });
        });
    }

    private void handlePotentialPortalReturn(CefBrowser cefBrowser, String url) {
        if (completed.get() || activePortalUrl.isEmpty() || url == null || url.isBlank()) {
            return;
        }
        if (WebUiAuthClient.isAuthenticatedPortalUrl(url, activePortalUrl)) {
            readLocalStorageToken(cefBrowser);
            attemptCaptureSession(false);
        }
    }

    private void readLocalStorageToken(CefBrowser cefBrowser) {
        if (cefBrowser == null || tokenQuery == null || completed.get()) {
            return;
        }
        try {
            String js = "try { var t = (window.localStorage && window.localStorage.getItem('token')) || ''; "
                    + tokenQuery.inject("t") + "; } catch (e) {}";
            cefBrowser.executeJavaScript(js, cefBrowser.getURL(), 0);
        } catch (Exception ignored) {
        }
    }

    private void attemptCaptureSession(boolean manual) {
        String portal = activePortalUrl;
        if (browser == null || completed.get() || portal.isEmpty()) {
            return;
        }
        if (!checkingSession.compareAndSet(false, true)) {
            return;
        }

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                List<WebUiAuthClient.SavedCookie> capturedCookies = readBrowserCookies(portal);
                String lsToken = capturedLocalStorageToken;

                WebUiAuthClient authClient = new WebUiAuthClient();
                WebUiAuthClient.AuthSession session = authClient.verifyBrowserCapture(
                        portal, lsToken, capturedCookies);

                AgentSettings settings = AgentSettings.getInstance();
                int timeout = settings.getState().timeoutSeconds > 0
                        ? settings.getState().timeoutSeconds
                        : AgentSettings.DEFAULT_TIMEOUT_SECONDS;
                WebUiLlmClient client = new WebUiLlmClient(session, settings.getState().defaultModel, timeout);

                List<String> models = Collections.emptyList();
                try {
                    models = client.listAvailableModels();
                } catch (Exception ignored) {
                }

                List<String> finalModels = models;
                if (completed.compareAndSet(false, true)) {
                    SwingUtilities.invokeLater(() -> {
                        if (pollTimer != null) {
                            pollTimer.stop();
                        }
                        AgentSettings.State state = settings.getState();
                        state.authMode = AgentSettings.AUTH_MODE_WEB_BROWSER;
                        state.portalUrl = portal;
                        if (!finalModels.isEmpty()
                                && (state.defaultModel == null || state.defaultModel.isBlank()
                                || !finalModels.contains(state.defaultModel))) {
                            state.defaultModel = finalModels.get(0);
                        }
                        settings.setSavedWebSession(session.toSavedSession());

                        authenticatedClient = client;
                        authenticatedSession = session;
                        discoveredModels = finalModels;

                        if (!isDisposed()) {
                            close(OK_EXIT_CODE);
                        }
                    });
                }
            } catch (Exception ex) {
                if (manual) {
                    SwingUtilities.invokeLater(() -> {
                        if (!completed.get() && !isDisposed()) {
                            String msg = ex.getMessage() != null ? ex.getMessage() : "Not signed in yet.";
                            setStatus("Not signed in yet: " + msg, true);
                        }
                    });
                }
            } finally {
                checkingSession.set(false);
            }
        });
    }

    private List<WebUiAuthClient.SavedCookie> readBrowserCookies(String portal) {
        List<WebUiAuthClient.SavedCookie> result = new ArrayList<>();
        if (browser == null) {
            return result;
        }
        java.util.Map<String, WebUiAuthClient.SavedCookie> dedup = new java.util.LinkedHashMap<>();
        List<String> urlsToQuery = List.of(portal, portal + "/auth");
        for (String u : urlsToQuery) {
            try {
                List<JBCefCookie> batch = browser.getJBCefCookieManager().getCookies(u, true).get(5, TimeUnit.SECONDS);
                addCookiesToMap(dedup, batch);
            } catch (Exception ignored) {
            }
        }
        if (dedup.isEmpty()) {
            try {
                addCookiesToMap(dedup, browser.getJBCefCookieManager().getCookies(null, true).get(5, TimeUnit.SECONDS));
            } catch (Exception ignored) {
            }
        }
        result.addAll(dedup.values());
        return result;
    }

    private static void addCookiesToMap(
            java.util.Map<String, WebUiAuthClient.SavedCookie> target,
            List<JBCefCookie> rawCookies) {
        if (rawCookies == null) {
            return;
        }
        for (JBCefCookie c : rawCookies) {
            if (c == null || c.getName() == null || c.getName().isBlank()) {
                continue;
            }
            String path = (c.getPath() == null || c.getPath().isBlank()) ? "/" : c.getPath();
            String key = c.getName() + "@" + path;
            target.put(key, new WebUiAuthClient.SavedCookie(
                    c.getName(),
                    c.getValue() != null ? c.getValue() : "",
                    c.getDomain() != null ? c.getDomain() : "",
                    path,
                    c.isSecure(),
                    c.isHttpOnly()
            ));
        }
    }

    private void setStatus(String message, boolean isError) {
        statusLabel.setForeground(isError ? JBColor.RED : JBColor.GRAY);
        statusLabel.setText(message);
    }

    @Override
    protected void dispose() {
        completed.set(true);
        if (pollTimer != null) {
            pollTimer.stop();
        }
        if (tokenQuery != null) {
            try {
                tokenQuery.dispose();
            } catch (Exception ignored) {
            }
        }
        if (browser != null) {
            try {
                browser.dispose();
            } catch (Exception ignored) {
            }
        }
        super.dispose();
    }

    public @Nullable WebUiLlmClient getAuthenticatedClient() {
        return authenticatedClient;
    }

    public @Nullable WebUiAuthClient.AuthSession getAuthenticatedSession() {
        return authenticatedSession;
    }

    public List<String> getDiscoveredModels() {
        return discoveredModels;
    }
}
