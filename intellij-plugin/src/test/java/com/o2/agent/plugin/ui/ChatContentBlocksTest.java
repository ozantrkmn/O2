package com.o2.agent.plugin.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatContentBlocksTest {

    @Test
    void parsesHeadingsListsCodeBlocksTablesQuotesAndDividers() {
        String text = """
                ## Changes Made

                Updated `AgentPanel.java:42` and `AgentSettings`.

                - Fixed **narrow sidebar** wrapping
                - Added `CodeReferenceNavigator.resolve()`

                | File | Change |
                | --- | --- |
                | `AgentPanel.java` | Native block renderer |
                | `WebUiLlmClient.java` | Auto session recovery |

                > Note: Press `Shift+Enter` for a newline.

                ```java
                public void hello() {
                    System.out.println("hi");
                }
                ```

                ---
                """;

        List<ChatContentBlocks.Block> blocks = ChatContentBlocks.parseBlocks(text);
        assertEquals(7, blocks.size());

        assertInstanceOf(ChatContentBlocks.Heading.class, blocks.get(0));
        assertEquals("Changes Made", ((ChatContentBlocks.Heading) blocks.get(0)).text());

        assertInstanceOf(ChatContentBlocks.Paragraph.class, blocks.get(1));

        ChatContentBlocks.BulletList list = assertInstanceOf(ChatContentBlocks.BulletList.class, blocks.get(2));
        assertFalse(list.ordered());
        assertEquals(2, list.items().size());

        ChatContentBlocks.Table table = assertInstanceOf(ChatContentBlocks.Table.class, blocks.get(3));
        assertEquals(List.of("File", "Change"), table.headers());
        assertEquals(2, table.rows().size());
        assertEquals("`AgentPanel.java`", table.rows().get(0).get(0));

        ChatContentBlocks.Quote quote = assertInstanceOf(ChatContentBlocks.Quote.class, blocks.get(4));
        assertTrue(quote.text().contains("Shift+Enter"));

        ChatContentBlocks.CodeBlock code = assertInstanceOf(ChatContentBlocks.CodeBlock.class, blocks.get(5));
        assertEquals("java", code.language());
        assertTrue(code.code().contains("public void hello()"));

        assertInstanceOf(ChatContentBlocks.Divider.class, blocks.get(6));
    }

    @Test
    void parsesInlineSpansWithClickableCodeLinksAndNestedBoldCode() {
        List<ChatContentBlocks.InlineSpan> spans = ChatContentBlocks.parseInline(
                "See **`AgentPanel.java:142`**, `git`, and [Docs](https://example.com).");

        assertTrue(spans.stream().anyMatch(s ->
                s.code() && s.bold() && "AgentPanel.java:142".equals(s.text())
                        && "o2nav:AgentPanel.java%3A142".equals(s.linkHref())));
        assertTrue(spans.stream().anyMatch(s ->
                s.code() && "git".equals(s.text()) && s.linkHref() == null));
        assertTrue(spans.stream().anyMatch(s ->
                !s.code() && "Docs".equals(s.text()) && "https://example.com".equals(s.linkHref())));
    }
}
