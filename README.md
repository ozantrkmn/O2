<p align="center">
  <img src="assets/o2-banner.svg" alt="O2 — Standalone IntelliJ IDEA Coding Agent Plugin" width="100%" />
</p>

# O2 — Standalone IntelliJ IDEA Coding Agent Plugin

**O2** is a standalone agentic coding assistant plugin for **IntelliJ IDEA 2026.2+ / 2026.3.2+** supporting **both OpenAI-compatible API keys and embedded Web Browser SSO login** (Open WebUI / OIDC), with its own dedicated **O2** sidebar tool window and icon — completely independent of JetBrains AI Chat / Agents.

---

## Features

- **Exclusive Sidebar Tool Window (`O2`):** Dedicated right-sidebar tool window with custom light/dark icons.
- **Dual Authentication Modes (Switch Anytime):**
  - **API Key (OpenAI-compatible):** Connect to any OpenAI-compatible endpoint URL with an API key.
  - **Web Browser Login (Open WebUI / SSO):** Paste your Open WebUI portal or SSO login URL, sign in via IntelliJ's embedded Chromium browser (**JCEF**) — supporting OIDC/Keycloak/OAuth/MFA without ever storing your password.
- **Autonomous Multi-Step Coding Tools:**
  - `search_files` — Fast text/regex search across the workspace.
  - `list_files` — Directory listing.
  - `read_file` — Line-numbered file reading with optional line ranges.
  - `edit_file` — Targeted block edits with fuzzy indentation matching and multi-change support.
  - `write_file` — File creation and full-file writes.
  - `run_command` — Workspace command execution (e.g., `mvn test`, `git status`) with user approval.
  - `finish` — Summarizes completed changes.
- **Native IntelliJ Diff & Inline Approval:** Review proposed file changes with IntelliJ's side-by-side **View Diff** before clicking **Approve** or **Reject** (plus an optional **Auto-approve edits** toggle).
- **Live Editor Context & VFS Sync:** Attach the active editor file via **@ Active File** (or type `@FileName.java` in prompts). Approved edits automatically refresh IntelliJ's VFS and open editors.
- **Live Model Discovery:** Auto-discovers available models from `GET <baseUrl>/models` (API Key mode) or `GET <portalUrl>/api/models` (Web Browser mode) and supports switching models mid-session.
- **Chat History & Context Protection:** Persists chat sessions per project with automatic tool-history flattening and context-budget management.
- **Secure Credential & Session Storage:** Stores your API key or captured browser session in IntelliJ `PasswordSafe` under **Settings → Tools → O2**.

---

## Project Structure

```text
O2/
├── README.md
├── .gitignore
└── intellij-plugin/
    ├── build.gradle.kts          # Gradle build (IntelliJ Platform Plugin, Java 25)
    ├── gradle.properties         # Plugin & target IntelliJ platform versions
    ├── settings.gradle.kts       # Plugin artifact name (o2-plugin)
    ├── gradlew / gradlew.bat     # Gradle wrapper
    └── src/
        ├── main/
        │   ├── java/com/o2/agent/plugin/
        │   │   ├── AgentConfigurable.java            # Settings UI
        │   │   ├── AgentSettings.java                # Persistent settings & PasswordSafe
        │   │   ├── OpenSettingsAction.java           # Tools menu action
        │   │   ├── OpenToolWindowAction.java         # Tools menu action
        │   │   ├── engine/                           # Agent loop, LLM client, tools, history
        │   │   └── ui/                               # Sidebar tool window & panel
        │   └── resources/
        │       ├── META-INF/plugin.xml               # Plugin descriptor
        │       ├── META-INF/pluginIcon.svg           # Plugin icon
        │       └── icons/                            # Light & dark sidebar icons
        └── test/
            └── java/com/o2/agent/plugin/engine/ # JUnit 5 tests
```

---

## Prerequisites

- **JDK 25** (or the JetBrains Runtime bundled with IntelliJ IDEA 2026.2+ / 2026.3.2+, located under `<IntelliJ Install Dir>/jbr`)
- **IntelliJ IDEA 2026.2+** (build `262+`, tested with `2026.3.2`)
- Either an **OpenAI-compatible LLM endpoint** URL + API key, **or** access to an **Open WebUI / SSO** portal

---

## Building from Source

From the `intellij-plugin/` directory:

**Windows (PowerShell):**
```powershell
cd intellij-plugin
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA 2026.3.2\jbr"
.\gradlew.bat clean test buildPlugin
```

**macOS / Linux:**
```bash
cd intellij-plugin
export JAVA_HOME="/path/to/jdk-25-or-intellij-jbr"
./gradlew clean test buildPlugin
```

- **Output ZIP:** `intellij-plugin/build/distributions/o2-plugin-1.1.0.zip`

### Optional: Using a Local IntelliJ Installation for Faster Builds

By default, `build.gradle.kts` checks common Windows installation paths for IntelliJ IDEA (`2026.3.2`, `2026.2.3`, or `Ultimate`) and falls back to downloading the IntelliJ Platform SDK (`platformVersion=2026.3.2`).

To explicitly point Gradle at your local IntelliJ IDEA installation:

```powershell
# Via environment variable
$env:IDEA_LOCAL_PATH = "C:\Path\To\IntelliJ IDEA 2026.3.2"
.\gradlew.bat clean test buildPlugin

# Or via Gradle property
.\gradlew.bat clean test buildPlugin -PideaLocalPath="C:\Path\To\IntelliJ IDEA 2026.3.2"
```

---

## Installation & Auto-Updates

### Option A: Install & Auto-Update Directly from GitHub (Recommended)

IntelliJ IDEA can install **O2** and automatically notify you whenever a new release is published to GitHub:

1. Open **IntelliJ IDEA** (2026.2+ / 2026.3.2+).
2. Go to **Settings → Plugins → ⚙️ (gear icon) → Manage Plugin Repositories...**
3. Click **+** and add the custom repository URL:
   ```text
   https://github.com/ozantrkmn/O2/releases/latest/download/updatePlugins.xml
   ```
4. Click **OK**.
5. Switch to the **Marketplace** tab, search for **O2**, and click **Install**.
6. Restart IntelliJ IDEA if prompted.
7. Click the **O2** icon on the right sidebar (or **Tools → O2 → Open O2**).
8. Choose your authentication mode:
   - **API Key:** Click **Settings (⚙️)** (or **Settings → Tools → O2**), select **API Key (OpenAI-compatible)**, enter your **Base URL** and **API Key**, click **Test Connection & Load Models**, select a default model, and click **Apply**.
   - **Web Browser Login:** Click **Sign In with Browser** (from the welcome card, top toolbar user icon, or **Settings → Tools → O2**), paste your Open WebUI portal or SSO login URL, click **Open**, and sign in — models are loaded automatically.

From now on, whenever a new release is published to GitHub, IntelliJ IDEA will offer one-click updates in **Settings → Plugins**.

### Option B: Install from Disk (Local Build)

1. Build the plugin ZIP (see [Building from Source](#building-from-source)).
2. Go to **Settings → Plugins → ⚙️ → Install Plugin from Disk...**
3. Select `intellij-plugin/build/distributions/o2-plugin-1.0.0.zip`.
4. Restart IntelliJ IDEA and configure your endpoint and API key as above.

---

## Releasing a New Version

Releases are automated via [GitHub Actions](.github/workflows/release.yml):

1. Bump `pluginVersion` in `intellij-plugin/gradle.properties` (e.g., `1.0.1`).
2. Commit and push to `main`:
   ```powershell
   git add intellij-plugin/gradle.properties
   git commit -m "Release v1.0.1"
   git push origin main
   ```
3. Create and push a version tag:
   ```powershell
   git tag v1.0.1
   git push origin v1.0.1
   ```

GitHub Actions will automatically run tests, build `o2-plugin-1.0.1.zip`, generate `updatePlugins.xml`, and publish both to the GitHub Release — making the update immediately available inside IntelliJ IDEA.

---

## Running Tests & Sandbox IDE

**Run unit tests:**
```powershell
cd intellij-plugin
.\gradlew.bat test
```

**Launch a sandboxed IntelliJ IDEA instance with the plugin installed:**
```powershell
cd intellij-plugin
.\gradlew.bat runIde
```

---

## Troubleshooting

- **Java version error during build:** Ensure `JAVA_HOME` points to JDK 25 or the `jbr` directory inside IntelliJ IDEA 2026.2+ / 2026.3.2+.
- **Plugin compatibility error on install:** The plugin targets IntelliJ Platform `sinceBuild = 262` (IntelliJ IDEA 2026.2+). Adjust `platformVersion` and `pluginSinceBuild` in `intellij-plugin/gradle.properties` if targeting a different IDE version.
- **API key security:** Never commit API keys to Git. O2 stores your API key in IntelliJ's `PasswordSafe`.
