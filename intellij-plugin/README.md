# O2 — Standalone IntelliJ IDEA Coding Agent Plugin

Standalone IntelliJ IDEA plugin (compatible with **IntelliJ IDEA 2026.2+ / 2026.3.2+**) with its own exclusive **O2** sidebar Tool Window and icon — completely independent of JetBrains AI Chat / Agents.

## Features
- **Exclusive Sidebar Tool Window (`O2`):** Dedicated right-sidebar tool window with live mode/account indicators, status-dot account icon, and state-colored in-chatbox status pill.
- **Dual Authentication Modes:** Use either an **OpenAI-compatible API key** or **Web Browser Login** (embedded IntelliJ JCEF Chromium browser for any Open WebUI / OIDC SSO portal), with background session keep-alive, silent OIDC refresh, and mid-operation pause-and-resume recovery on 401.
- **Clickable Code & Symbol Navigation:** Click any mentioned file, `file:line` range, class, inner class, or method/function in O2's responses to jump straight to it using IntelliJ's native PSI Go-to-Symbol / Class / File indexes.
- **Autonomous Multi-Step Coding Tools:** `search_files`, `list_files`, `read_file`, `edit_file` (with fuzzy indentation matching & multi-block edits), `write_file`, and OS-aware `run_command` (with automatic IntelliJ bundled Maven 3 & Project SDK / JBR detection).
- **Native IntelliJ Diff & Inline Approval:** Review proposed file changes with a side-by-side IntelliJ **View Diff** before clicking **Approve** or **Reject** (plus **Auto-edits** and **Auto-cmds** toggles).
- **Live Editor Sync & Context:** Attach the active editor file with **@ File** (or type `@` for fuzzy project file autocomplete), press `Shift+Enter` for multiline prompts, and get automatic VFS refresh after approved edits.
- **Live Model Picker & Chat History:** Auto-discovers available models from `/models` or `/api/models`, persists per-project chat history, and protects context budgets with automatic tool-history flattening.
- **Secure Storage (`Settings → Tools → O2`):** Stores API keys and captured browser sessions exclusively in IntelliJ `PasswordSafe` with symlink-safe workspace path confinement.

## Installing in IntelliJ IDEA
1. Open **Settings → Plugins → ⚙️ → Install Plugin from Disk...**
2. Select `intellij-plugin/build/distributions/o2-plugin-<version>.zip`.
3. Restart IntelliJ IDEA if prompted.
4. Click the **O2** icon on the right sidebar (or **Tools → O2 → Open O2**).
5. Either click **Sign In with Browser** and enter your Open WebUI / SSO login URL, or open **Settings (⚙️)** to configure an OpenAI-compatible Base URL and API key.

## Building from Source
```powershell
cd intellij-plugin
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA 2026.3.2\jbr"
.\gradlew.bat clean test buildPlugin
```

Output ZIP: `intellij-plugin/build/distributions/o2-plugin-<version>.zip`
