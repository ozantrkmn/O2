# O2 — Standalone IntelliJ IDEA Coding Agent Plugin

Standalone IntelliJ IDEA plugin (compatible with **IntelliJ IDEA 2026.2+ / 2026.3.2**) with its own exclusive **O2** sidebar Tool Window and icon — completely independent of JetBrains AI Chat / Agents.

## Features
- **Exclusive Sidebar Tool Window (`O2`)** with a dedicated custom icon on the right tool window bar.
- **Autonomous multi-step coding tools:** `search_files`, `list_files`, `read_file`, `edit_file` (with fuzzy indentation matching & multi-block edits), `write_file`, and `run_command`.
- **Native IntelliJ Diff & Inline Approval:** Review proposed file changes with a side-by-side IntelliJ **View Diff** before clicking **Approve** or **Reject** (plus an optional **Auto-approve edits** toggle).
- **Live Editor Sync & Context:** Attach the active editor file with **@ Active File** (or type `@FileName.java` in prompts); approved edits automatically refresh IntelliJ's VFS & open editors.
- **Dual Authentication Modes:** Use either an **OpenAI-compatible API key** or **Web Browser Login** (embedded IntelliJ JCEF browser for any Open WebUI / OIDC SSO portal).
- **Live Model Picker:** Auto-discovers available models from `/models` or `/api/models` and includes automatic tool-history flattening + 180 KB context budget protection.
- **Secure Settings (`Settings → Tools → O2`):** Stores your API key or browser session securely in IntelliJ `PasswordSafe`.

## Installing in IntelliJ IDEA 2026.3.2
1. Open **Settings → Plugins → ⚙️ → Install Plugin from Disk...**
2. Select `intellij-plugin/build/distributions/o2-plugin-1.1.0.zip`.
3. Restart IntelliJ IDEA if prompted.
4. Click the **O2** icon on the right sidebar (or **Tools → O2 → Open O2**).
5. Either click **Sign In with Browser** and enter your Open WebUI / SSO login URL, or open **Settings (⚙️)** to configure an OpenAI-compatible Base URL and API key.

## Building from Source
```powershell
cd intellij-plugin
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA 2026.3.2\jbr"
.\gradlew.bat clean test buildPlugin
```

Output ZIP: `intellij-plugin/build/distributions/o2-plugin-1.1.0.zip`
