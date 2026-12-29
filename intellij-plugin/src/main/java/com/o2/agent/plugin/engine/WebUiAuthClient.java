package com.o2.agent.plugin.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages Open WebUI / SSO browser-captured sessions:
 * normalizing user-provided portal or SSO login URLs, discovering the appropriate fresh login start URL,
 * verifying captured browser cookies &amp; Bearer tokens against {@code /api/v1/auths/},
 * and persisting/restoring sessions securely.
 */
public final class WebUiAuthClient {

    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) O2-Plugin/1.1";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern OAUTH_LOGIN_PATH = Pattern.compile("^/oauth/([A-Za-z0-9_-]+)/login/?$", Pattern.CASE_INSENSITIVE);

    public static final class AuthenticationException extends IOException {
        public AuthenticationException(String message) {
            super(message);
        }

        public AuthenticationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record SavedCookie(
            String name,
            String value,
            String domain,
            String path,
            boolean secure,
            boolean httpOnly) {
    }

    public record SavedSession(
            String portalUrl,
            String bearerToken,
            List<SavedCookie> cookies,
            String userName,
            String userEmail,
            String userRole,
            long authenticatedAtMs) {

        public String toJson() {
            return GSON.toJson(this);
        }

        public static SavedSession fromJson(String json) {
            if (json == null || json.isBlank()) {
                return null;
            }
            try {
                SavedSession s = GSON.fromJson(json, SavedSession.class);
                if (s == null || s.portalUrl == null || s.portalUrl.isBlank()) {
                    return null;
                }
                List<SavedCookie> safeCookies = s.cookies != null ? s.cookies : List.of();
                return new SavedSession(
                        extractPortalUrl(s.portalUrl),
                        s.bearerToken == null ? "" : s.bearerToken.trim(),
                        safeCookies,
                        s.userName == null ? "" : s.userName.trim(),
                        s.userEmail == null ? "" : s.userEmail.trim(),
                        s.userRole == null ? "" : s.userRole.trim(),
                        s.authenticatedAtMs);
            } catch (Exception ignored) {
                return null;
            }
        }

        public boolean hasAuthMaterial() {
            if (bearerToken != null && !bearerToken.isBlank()) {
                return true;
            }
            return cookies != null && !cookies.isEmpty();
        }

        public String displayIdentity() {
            return formatIdentity(userName, userEmail);
        }
    }

    public static final class AuthSession {
        private final String portalUrl;
        private final String portalOrigin;
        private final HttpClient httpClient;
        private final Map<String, String> cookies = new ConcurrentHashMap<>();
        private volatile String bearerToken;
        private final String userName;
        private final String userEmail;
        private final String userRole;
        private final long authenticatedAtMs;

        public AuthSession(
                String portalUrl,
                String bearerToken,
                Map<String, String> initialCookies,
                String userName,
                String userEmail,
                String userRole,
                long authenticatedAtMs) {
            this.portalUrl = extractPortalUrl(portalUrl);
            this.portalOrigin = this.portalUrl.isEmpty() ? "" : extractOrigin(URI.create(this.portalUrl));
            this.bearerToken = bearerToken == null ? "" : bearerToken.trim();
            if (initialCookies != null) {
                for (Map.Entry<String, String> e : initialCookies.entrySet()) {
                    if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                        this.cookies.put(e.getKey().trim(), e.getValue());
                    }
                }
            }
            this.userName = userName == null ? "" : userName.trim();
            this.userEmail = userEmail == null ? "" : userEmail.trim();
            this.userRole = userRole == null ? "" : userRole.trim();
            this.authenticatedAtMs = authenticatedAtMs;
            this.httpClient = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(20))
                    .build();
        }

        public String portalUrl() {
            return portalUrl;
        }

        public String portalOrigin() {
            return portalOrigin;
        }

        public HttpClient httpClient() {
            return httpClient;
        }

        public String bearerToken() {
            return bearerToken;
        }

        public String userName() {
            return userName;
        }

        public String userEmail() {
            return userEmail;
        }

        public String userRole() {
            return userRole;
        }

        public long authenticatedAtMs() {
            return authenticatedAtMs;
        }

        public String displayIdentity() {
            return formatIdentity(userName, userEmail);
        }

        public String buildCookieHeader() {
            if (cookies.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : cookies.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return sb.toString();
        }

        public void applyResponseCookies(HttpResponse<?> response) {
            if (response == null) {
                return;
            }
            List<String> setCookies = response.headers().allValues("Set-Cookie");
            for (String header : setCookies) {
                if (header == null || header.isBlank()) {
                    continue;
                }
                String[] parts = header.split(";");
                if (parts.length == 0) {
                    continue;
                }
                String nameVal = parts[0].trim();
                int eq = nameVal.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = nameVal.substring(0, eq).trim();
                String value = nameVal.substring(eq + 1).trim();
                boolean expired = false;
                for (int i = 1; i < parts.length; i++) {
                    String attr = parts[i].trim().toLowerCase(Locale.ROOT);
                    if (attr.startsWith("max-age=")) {
                        try {
                            if (Long.parseLong(attr.substring("max-age=".length()).trim()) <= 0) {
                                expired = true;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                if (expired || value.isEmpty()) {
                    cookies.remove(name);
                } else {
                    cookies.put(name, value);
                    if ("token".equals(name) && !value.isBlank()) {
                        this.bearerToken = value;
                    }
                }
            }
        }

        public SavedSession toSavedSession() {
            URI uri = URI.create(portalUrl);
            String host = uri.getHost() != null ? uri.getHost() : "";
            boolean isHttps = "https".equalsIgnoreCase(uri.getScheme());
            List<SavedCookie> savedCookies = new ArrayList<>();
            for (Map.Entry<String, String> entry : cookies.entrySet()) {
                savedCookies.add(new SavedCookie(entry.getKey(), entry.getValue(), host, "/", isHttps, true));
            }
            return new SavedSession(
                    portalUrl,
                    bearerToken,
                    savedCookies,
                    userName,
                    userEmail,
                    userRole,
                    authenticatedAtMs
            );
        }
    }

    /**
     * Normalizes any user-provided Open WebUI URL (portal root, {@code /api}, {@code /oauth/<provider>/login},
     * or a copied SSO/OIDC authorize URL containing {@code redirect_uri=...}) into the portal base origin.
     */
    public static String extractPortalUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return trimmed.replaceAll("/+$", "");
            }
            String redirectUri = extractQueryParam(uri, "redirect_uri");
            if (redirectUri != null && !redirectUri.isBlank()) {
                try {
                    URI target = URI.create(redirectUri);
                    if (target.getScheme() != null && target.getHost() != null) {
                        return extractOrigin(target);
                    }
                } catch (Exception ignored) {
                }
            }
            return extractOrigin(uri);
        } catch (Exception ignored) {
            String fallback = trimmed.replaceAll("/+$", "");
            if (fallback.endsWith("/api/v1")) {
                fallback = fallback.substring(0, fallback.length() - "/api/v1".length());
            } else if (fallback.endsWith("/api")) {
                fallback = fallback.substring(0, fallback.length() - "/api".length());
            }
            return fallback.replaceAll("/+$", "");
        }
    }

    /**
     * Resolves a fresh browser login start URL for the user's Open WebUI portal.
     * Inspects {@code GET <portalUrl>/api/config} to jump straight to SSO when a single OAuth/OIDC provider
     * is configured with form login disabled, or opens {@code <portalUrl>/auth} otherwise.
     */
    public String resolveLoginStartUrl(String rawUserUrl) {
        String portalUrl = extractPortalUrl(rawUserUrl);
        if (portalUrl.isEmpty()) {
            return "";
        }

        String explicitOAuthProvider = extractExplicitOAuthProvider(rawUserUrl);

        try {
            HttpClient client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(6))
                    .build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(portalUrl + "/api/config"))
                    .timeout(Duration.ofSeconds(6))
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonElement el = JsonParser.parseString(resp.body());
                if (el.isJsonObject()) {
                    JsonObject cfg = el.getAsJsonObject();
                    JsonObject providers = cfg.has("oauth") && cfg.get("oauth").isJsonObject()
                            && cfg.getAsJsonObject("oauth").has("providers")
                            && cfg.getAsJsonObject("oauth").get("providers").isJsonObject()
                            ? cfg.getAsJsonObject("oauth").getAsJsonObject("providers")
                            : null;
                    boolean loginFormEnabled = cfg.has("features") && cfg.get("features").isJsonObject()
                            && cfg.getAsJsonObject("features").has("enable_login_form")
                            && cfg.getAsJsonObject("features").get("enable_login_form").getAsBoolean();

                    if (explicitOAuthProvider != null && providers != null && providers.has(explicitOAuthProvider)) {
                        return portalUrl + "/oauth/" + explicitOAuthProvider + "/login";
                    }
                    if (!loginFormEnabled && providers != null && providers.size() == 1) {
                        String onlyProvider = providers.keySet().iterator().next();
                        return portalUrl + "/oauth/" + onlyProvider + "/login";
                    }
                    return portalUrl + "/auth";
                }
            }
        } catch (Exception ignored) {
            // Fall through to heuristic below
        }

        if (explicitOAuthProvider != null) {
            return portalUrl + "/oauth/" + explicitOAuthProvider + "/login";
        }
        String lower = rawUserUrl == null ? "" : rawUserUrl.toLowerCase(Locale.ROOT);
        if (lower.contains("openid-connect") || lower.contains("/oauth/oidc/")) {
            return portalUrl + "/oauth/oidc/login";
        }
        return portalUrl + "/auth";
    }

    static String extractExplicitOAuthProvider(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String path = uri.getPath();
            if (path != null) {
                Matcher m = OAUTH_LOGIN_PATH.matcher(path);
                if (m.matches()) {
                    return m.group(1);
                }
            }
            String redirectUri = extractQueryParam(uri, "redirect_uri");
            if (redirectUri != null && !redirectUri.isBlank()) {
                URI target = URI.create(redirectUri);
                String tPath = target.getPath();
                if (tPath != null) {
                    Matcher cb = Pattern.compile("^/oauth/([A-Za-z0-9_-]+)/callback/?$", Pattern.CASE_INSENSITIVE)
                            .matcher(tPath);
                    if (cb.matches()) {
                        return cb.group(1);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Checks whether the browser has returned to the authenticated Open WebUI application
     * (same host as {@code portalUrl}, and no longer on {@code /auth}, {@code /auth/...}, or {@code /oauth/...}).
     */
    public static boolean isAuthenticatedPortalUrl(String currentUrl, String rawPortalUrl) {
        if (currentUrl == null || currentUrl.isBlank() || rawPortalUrl == null || rawPortalUrl.isBlank()) {
            return false;
        }
        try {
            URI current = URI.create(currentUrl.trim());
            URI portal = URI.create(extractPortalUrl(rawPortalUrl));
            if (current.getHost() == null || portal.getHost() == null) {
                return false;
            }
            if (!current.getHost().equalsIgnoreCase(portal.getHost())) {
                return false;
            }
            String path = current.getPath() == null ? "" : current.getPath().toLowerCase(Locale.ROOT);
            if (path.equals("/auth") || path.startsWith("/auth/") || path.startsWith("/oauth/")) {
                return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Verifies cookies and/or a localStorage Bearer token captured from the embedded JCEF browser
     * against {@code GET <portalUrl>/api/v1/auths/} and returns an active {@link AuthSession}.
     */
    public AuthSession verifyBrowserCapture(
            String rawPortalUrl,
            String localStorageToken,
            List<SavedCookie> capturedCookies) throws IOException, InterruptedException {

        String portalUrl = extractPortalUrl(rawPortalUrl);
        if (portalUrl.isEmpty() || (!portalUrl.startsWith("http://") && !portalUrl.startsWith("https://"))) {
            throw new AuthenticationException("Portal URL must start with http:// or https://");
        }

        URI portalUri = URI.create(portalUrl);
        String portalHost = portalUri.getHost() != null ? portalUri.getHost().toLowerCase(Locale.ROOT) : "";
        String portalOrigin = extractOrigin(portalUri);

        Map<String, String> cookieMap = new LinkedHashMap<>();
        String cookieToken = "";
        if (capturedCookies != null) {
            for (SavedCookie c : capturedCookies) {
                if (c == null || c.name() == null || c.name().isBlank() || c.value() == null) {
                    continue;
                }
                if (!cookieDomainMatches(c.domain(), portalHost)) {
                    continue;
                }
                cookieMap.put(c.name().trim(), c.value());
                if ("token".equals(c.name().trim()) && !c.value().isBlank()) {
                    cookieToken = c.value().trim();
                }
            }
        }

        String candidateToken = firstNonBlank(localStorageToken, cookieToken);
        if (candidateToken.isEmpty() && cookieMap.isEmpty()) {
            throw new AuthenticationException("No authentication cookies or token found in browser yet.");
        }

        AuthSession probe = new AuthSession(portalUrl, candidateToken, cookieMap, "", "", "", System.currentTimeMillis());
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(portalUrl + "/api/v1/auths/"))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("Origin", portalOrigin)
                .header("Referer", portalUrl + "/")
                .header("User-Agent", USER_AGENT)
                .GET();

        String cookieHeader = probe.buildCookieHeader();
        if (!cookieHeader.isEmpty()) {
            reqBuilder.header("Cookie", cookieHeader);
        }
        if (!candidateToken.isEmpty()) {
            reqBuilder.header("Authorization", "Bearer " + candidateToken);
        }

        HttpResponse<String> resp = probe.httpClient().send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        probe.applyResponseCookies(resp);

        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new AuthenticationException(
                    "Browser session is not authenticated yet (HTTP " + resp.statusCode() + ").");
        }

        String name = "";
        String email = "";
        String role = "";
        String jsonToken = "";
        try {
            JsonElement parsed = JsonParser.parseString(resp.body());
            if (parsed.isJsonObject()) {
                JsonObject obj = parsed.getAsJsonObject();
                jsonToken = OpenAiClient.getString(obj, "token");
                name = OpenAiClient.getString(obj, "name");
                email = OpenAiClient.getString(obj, "email");
                role = OpenAiClient.getString(obj, "role");
            }
        } catch (Exception ignored) {
        }

        String finalToken = firstNonBlank(jsonToken, candidateToken);
        return new AuthSession(
                portalUrl,
                finalToken,
                probe.cookies,
                name,
                email,
                role,
                System.currentTimeMillis()
        );
    }

    /**
     * Reconstructs an {@link AuthSession} from a persisted {@link SavedSession}.
     */
    public static AuthSession restoreSession(SavedSession saved) {
        if (saved == null || !saved.hasAuthMaterial()) {
            return null;
        }
        Map<String, String> map = new LinkedHashMap<>();
        if (saved.cookies() != null) {
            for (SavedCookie c : saved.cookies()) {
                if (c != null && c.name() != null && !c.name().isBlank() && c.value() != null) {
                    map.put(c.name().trim(), c.value());
                }
            }
        }
        return new AuthSession(
                saved.portalUrl(),
                saved.bearerToken(),
                map,
                saved.userName(),
                saved.userEmail(),
                saved.userRole(),
                saved.authenticatedAtMs()
        );
    }

    static boolean cookieDomainMatches(String cookieDomain, String host) {
        if (cookieDomain == null || cookieDomain.isBlank() || host == null || host.isBlank()) {
            return true;
        }
        String d = cookieDomain.trim().toLowerCase(Locale.ROOT);
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith(".")) {
            String bare = d.substring(1);
            return h.equals(bare) || h.endsWith(d);
        }
        return h.equals(d);
    }

    private static String extractQueryParam(URI uri, String key) {
        if (uri == null || uri.getRawQuery() == null || uri.getRawQuery().isEmpty()) {
            return null;
        }
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8).trim();
            }
        }
        return null;
    }

    static String extractOrigin(URI uri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        boolean defaultPort = port < 0
                || ("https".equalsIgnoreCase(scheme) && port == 443)
                || ("http".equalsIgnoreCase(scheme) && port == 80);
        return defaultPort ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }

    static String formatIdentity(String userName, String userEmail) {
        boolean hasName = userName != null && !userName.isBlank();
        boolean hasEmail = userEmail != null && !userEmail.isBlank();
        if (hasName && hasEmail && !userName.equalsIgnoreCase(userEmail)) {
            return userName + " (" + userEmail + ")";
        }
        if (hasName) {
            return userName;
        }
        if (hasEmail) {
            return userEmail;
        }
        return "Signed in";
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        return b == null ? "" : b.trim();
    }
}
