package com.o2.agent.plugin.ui;

import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownHtmlRendererTest {

    private static MarkdownHtmlRenderer.Theme sampleTheme() {
        return new MarkdownHtmlRenderer.Theme(
                "Inter",
                "JetBrains Mono",
                14,
                new Color(0xE2, 0xE8, 0xF0),
                new Color(0x94, 0xA3, 0xB8),
                new Color(0xE8, 0x5D, 0x60),
                new Color(0x1B, 0x1E, 0x24),
                new Color(0x34, 0x39, 0x44),
                new Color(0x32, 0x37, 0x43),
                new Color(0xFC, 0xA5, 0xA5),
                new Color(0xE8, 0x5D, 0x60)
        );
    }

    @Test
    void rendersHeadingsListsInlineCodeAndBoldCleanly() {
        String md = """
                ## Summary
                Updated **AgentPanel** to support `git` and `powershell` auto-approval.

                - First item with *emphasis*
                - Second item with `List<String>`
                """;

        String html = MarkdownHtmlRenderer.renderMarkdown(md, sampleTheme());
        assertTrue(html.contains("<h2>Summary</h2>"));
        assertTrue(html.contains("<b>AgentPanel</b>"));
        assertTrue(html.contains("<code class=\"inline\">&nbsp;git&nbsp;</code>"));
        assertTrue(html.contains("<i>emphasis</i>"));
        assertTrue(html.contains("List&lt;String&gt;"));
        assertTrue(html.contains("<ul><li>First item"));
        assertTrue(html.contains("font-size: 14px"));
        assertTrue(html.contains("'JetBrains Mono', monospace"));
    }

    @Test
    void rendersFencedCodeBlockPreservingIndentationAndEscapingHtml() {
        String md = """
                ```java
                if (a < b && c > d) {
                    System.out.println("**not bold**");
                }
                ```
                """;

        String html = MarkdownHtmlRenderer.renderMarkdown(md, sampleTheme());
        assertTrue(html.contains("<div class=\"code-lang\">java</div>"));
        assertTrue(html.contains("if (a &lt; b &amp;&amp; c &gt; d) {"));
        assertTrue(html.contains("&nbsp;&nbsp;&nbsp;&nbsp;System.out.println(&quot;**not bold**&quot;);"));
        assertFalse(html.contains("<b>not bold</b>"));
    }

    @Test
    void rendersOrderedListsAndBlockquotes() {
        String md = """
                > Important note with `mvn clean install`

                1. Step one
                2. Step two
                """;

        String html = MarkdownHtmlRenderer.renderMarkdown(md, sampleTheme());
        assertTrue(html.contains("<div class=\"quote\">Important note with <code class=\"inline\">&nbsp;mvn clean install&nbsp;</code></div>"));
        assertTrue(html.contains("<ol><li>Step one</li><li>Step two</li></ol>"));
    }

    @Test
    void linkifiesFilesClassesFunctionsAndMarkdownLinksWhileLeavingCommandsPlain() {
        String md = """
                Check `AgentPanel.java:142`, `AgentSettings`, `AgentPanel.onSendPrompt()`, and `resolveActiveClient()`.
                Also see src/main/java/Demo.java:18 and [README](README.md#L10) or [Docs](https://example.com).
                Keep `git` and `--no-daemon` plain.
                """;

        String html = MarkdownHtmlRenderer.renderMarkdown(md, sampleTheme());
        assertTrue(html.contains("href=\"o2nav:AgentPanel.java%3A142\""));
        assertTrue(html.contains("href=\"o2nav:AgentSettings\""));
        assertTrue(html.contains("href=\"o2nav:AgentPanel.onSendPrompt%28%29\""));
        assertTrue(html.contains("href=\"o2nav:resolveActiveClient%28%29\""));
        assertTrue(html.contains("href=\"o2nav:src%2Fmain%2Fjava%2FDemo.java%3A18\""));
        assertTrue(html.contains("href=\"o2nav:README.md%23L10\""));
        assertTrue(html.contains("href=\"https://example.com\""));
        assertFalse(html.contains("href=\"o2nav:git\""));
        assertFalse(html.contains("href=\"o2nav:--no-daemon\""));
    }
}
