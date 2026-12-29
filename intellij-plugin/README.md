# O2 — Standalone IntelliJ IDEA Coding Agent Plugin

Standalone IntelliJ IDEA plugin (compatible with **IntelliJ IDEA 2026.2+ / 2026.3.2**) with its own exclusive **O2** sidebar Tool Window and icon — completely independent of JetBrains AI Chat / Agents.

## Features
- **Exclusive Sidebar Tool Window (`O2`)** with a dedicated custom icon on the right tool window bar.
- **Autonomous multi-step coding tools:** `search_files`, `list_files`, `read_file`, `edit_file` (with fuzzy indentation matching & multi-block edits), `write_file`, and `run_command`.
- **Native IntelliJ Diff & Inline Approval:** Review proposed file changes with a side-by-side IntelliJ **View Diff** before clicking **Approve** or **Reject** (plus an optional **Auto-approve edits** toggle).
- **Live Editor Sync & Context:** Attach the active editor file with **@ Active File** (or type `@FileName.java` in prompts); approved edits automatically refresh IntelliJ's VFS & open editors.
- **Live Model Picker:** Auto-discovers available models from `GET <baseUrl>/models` and includes automatic tool-history flattening + 180 KB context budget protection.
- **Secure Settings (`Settings → Tools → O2`):** Stores your API key in IntelliJ `PasswordSafe`.

## Installing in IntelliJ IDEA 2026.3.2
1. Open **Settings → Plugins → ⚙️ → Install Plugin from Disk...**
2. Select `intellij-plugin/build/distributions/o2-plugin-1.0.0.zip`.
3. Restart IntelliJ IDEA if prompted.
4. Click the **O2** icon on the right sidebar (or **Tools → O2 → Open O2**).
5. Click the **Settings (⚙️)** button inside the O2 panel, enter your Base URL and API key, click **Test Connection & Load Models**, and click **Apply**.

## Building from Source
```powershell
cd intellij-plugin
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA 2026.3.2\jbr"
.\gradlew.bat clean test buildPlugin
```

Output ZIP: `intellij-plugin/build/distributions/o2-plugin-1.0.0.zip`
