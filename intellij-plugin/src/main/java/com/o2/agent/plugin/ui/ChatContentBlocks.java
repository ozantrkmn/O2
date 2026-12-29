package com.o2.agent.plugin.ui;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses LLM responses into structured UI blocks (headings, paragraphs, lists, quotes,
 * fenced code blocks, tables, dividers) and rich inline spans (bold, italic, inline code,
 * clickable code/file references, external links) for native Swing rendering in narrow sidebars.
 */
public final class ChatContentBlocks {

    public sealed interface Block permits Heading, Paragraph, BulletList, Quote, CodeBlock, Table, Divider {
    }

    public record Heading(int level, String text) implements Block {
    }

    public record Paragraph(String text) implements Block {
    }

    public record BulletList(boolean ordered, List<String> items) implements Block {
    }

    public record Quote(String text) implements Block {
    }

    public record CodeBlock(String language, String code) implements Block {
    }

    public record Table(List<String> headers, List<List<String>> rows) implements Block {
    }

    public record Divider() implements Block {
    }

    public record InlineSpan(
            String text,
            boolean bold,
            boolean italic,
            boolean strike,
            boolean code,
            String linkHref) {
    }

    private static final Pattern HEADING = Pattern.compile("^(#{1,4})\\s+(.*)$");
    private static final Pattern ORDERED_LIST = Pattern.compile("^\\s*\\d+\\.\\s+(.*)$");
    private static final Pattern UNORDERED_LIST = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern HORIZONTAL_RULE = Pattern.compile("^\\s*([-*_])\\1{2,}\\s*$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?(?:\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?\\s*$");

    private static final Pattern INLINE_TOKEN = Pattern.compile(
            "`([^`]+)`"
                    + "|\\[([^\\]]+)\\]\\(([^)\\s]+)\\)"
                    + "|\\*\\*([^*]+?)\\*\\*"
                    + "|__([^_]+?)__"
                    + "|~~([^~]+?)~~"
                    + "|(?<!\\*)\\*([^*\\s][^*]*?)\\*(?!\\*)"
                    + "|(?<![A-Za-z0-9_./\\\\:-])([A-Za-z0-9_./\\\\-]+\\.(?:java|kt|kts|xml|json|yml|yaml|md|properties|gradle|py|ts|tsx|js|jsx|html|css|sql|go|rs|cs|cpp|c|h|sh|ps1)(?::\\d+(?:-\\d+)?|#L\\d+(?:-L?\\d+)?))"
    );

    private ChatContentBlocks() {
    }

    public static List<Block> parseBlocks(String raw) {
        String source = raw == null ? "" : raw.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = source.split("\n", -1);
        List<Block> blocks = new ArrayList<>();

        List<String> paragraphLines = new ArrayList<>();
        List<String> listItems = new ArrayList<>();
        boolean listOrdered = false;
        List<String> quoteLines = new ArrayList<>();

        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // Fenced code block
            if (trimmed.startsWith("```")) {
                flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
                String lang = trimmed.substring(3).trim();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    if (code.length() > 0) {
                        code.append('\n');
                    }
                    code.append(lines[i]);
                    i++;
                }
                if (i < lines.length) {
                    i++; // skip closing fence
                }
                blocks.add(new CodeBlock(lang, code.toString()));
                continue;
            }

            // Markdown table (header row followed by separator row)
            if (trimmed.contains("|") && i + 1 < lines.length && TABLE_SEPARATOR.matcher(lines[i + 1]).matches()) {
                flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
                List<String> headers = splitTableRow(line);
                List<List<String>> rows = new ArrayList<>();
                i += 2;
                while (i < lines.length) {
                    String rowLine = lines[i].trim();
                    if (rowLine.isEmpty() || !rowLine.contains("|")) {
                        break;
                    }
                    rows.add(splitTableRow(lines[i]));
                    i++;
                }
                if (!headers.isEmpty()) {
                    blocks.add(new Table(headers, rows));
                }
                continue;
            }

            if (trimmed.isEmpty()) {
                flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
                i++;
                continue;
            }

            if (HORIZONTAL_RULE.matcher(line).matches()) {
                flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
                blocks.add(new Divider());
                i++;
                continue;
            }

            Matcher headingMatcher = HEADING.matcher(trimmed);
            if (headingMatcher.matches()) {
                flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
                blocks.add(new Heading(Math.min(3, headingMatcher.group(1).length()), headingMatcher.group(2).trim()));
                i++;
                continue;
            }

            if (trimmed.startsWith(">")) {
                flushParagraph(blocks, paragraphLines);
                flushList(blocks, listItems, listOrdered);
                quoteLines.add(trimmed.substring(1).trim());
                i++;
                continue;
            }

            Matcher ul = UNORDERED_LIST.matcher(line);
            if (ul.matches()) {
                flushParagraph(blocks, paragraphLines);
                flushQuote(blocks, quoteLines);
                if (!listItems.isEmpty() && listOrdered) {
                    flushList(blocks, listItems, true);
                }
                listOrdered = false;
                listItems.add(ul.group(1).trim());
                i++;
                continue;
            }

            Matcher ol = ORDERED_LIST.matcher(line);
            if (ol.matches()) {
                flushParagraph(blocks, paragraphLines);
                flushQuote(blocks, quoteLines);
                if (!listItems.isEmpty() && !listOrdered) {
                    flushList(blocks, listItems, false);
                }
                listOrdered = true;
                listItems.add(ol.group(1).trim());
                i++;
                continue;
            }

            flushList(blocks, listItems, listOrdered);
            flushQuote(blocks, quoteLines);
            paragraphLines.add(line);
            i++;
        }

        flushAll(blocks, paragraphLines, listItems, listOrdered, quoteLines);
        return blocks;
    }

    public static List<InlineSpan> parseInline(String text) {
        List<InlineSpan> spans = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return spans;
        }
        Matcher m = INLINE_TOKEN.matcher(text);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) {
                spans.add(new InlineSpan(text.substring(last, m.start()), false, false, false, false, null));
            }
            if (m.group(1) != null) {
                // `inline code`
                String code = m.group(1);
                String href = CodeReferenceNavigator.isNavigableCodeToken(code)
                        ? MarkdownHtmlRenderer.NAV_SCHEME + URLEncoder.encode(code.trim(), StandardCharsets.UTF_8)
                        : null;
                spans.add(new InlineSpan(code, false, false, false, true, href));
            } else if (m.group(2) != null && m.group(3) != null) {
                // [label](target)
                String label = m.group(2);
                String target = m.group(3).trim();
                String href = (target.startsWith("http://") || target.startsWith("https://"))
                        ? target
                        : MarkdownHtmlRenderer.NAV_SCHEME + URLEncoder.encode(target, StandardCharsets.UTF_8);
                spans.add(new InlineSpan(label, false, false, false, false, href));
            } else if (m.group(4) != null) {
                // **bold**
                parseNestedBoldOrItalic(m.group(4), true, false, spans);
            } else if (m.group(5) != null) {
                // __bold__
                parseNestedBoldOrItalic(m.group(5), true, false, spans);
            } else if (m.group(6) != null) {
                // ~~strike~~
                spans.add(new InlineSpan(m.group(6), false, false, true, false, null));
            } else if (m.group(7) != null) {
                // *italic*
                parseNestedBoldOrItalic(m.group(7), false, true, spans);
            } else if (m.group(8) != null) {
                // bare file:line
                String ref = m.group(8);
                String href = MarkdownHtmlRenderer.NAV_SCHEME + URLEncoder.encode(ref, StandardCharsets.UTF_8);
                spans.add(new InlineSpan(ref, false, false, false, true, href));
            }
            last = m.end();
        }
        if (last < text.length()) {
            spans.add(new InlineSpan(text.substring(last), false, false, false, false, null));
        }
        return spans;
    }

    private static void parseNestedBoldOrItalic(String inner, boolean bold, boolean italic, List<InlineSpan> out) {
        // Allow inline code spans nested inside **bold** (e.g. **`AgentPanel.java`**)
        int idx = 0;
        int len = inner.length();
        while (idx < len) {
            int tick = inner.indexOf('`', idx);
            if (tick < 0) {
                out.add(new InlineSpan(inner.substring(idx), bold, italic, false, false, null));
                return;
            }
            int end = inner.indexOf('`', tick + 1);
            if (end < 0) {
                out.add(new InlineSpan(inner.substring(idx), bold, italic, false, false, null));
                return;
            }
            if (tick > idx) {
                out.add(new InlineSpan(inner.substring(idx, tick), bold, italic, false, false, null));
            }
            String code = inner.substring(tick + 1, end);
            String href = CodeReferenceNavigator.isNavigableCodeToken(code)
                    ? MarkdownHtmlRenderer.NAV_SCHEME + URLEncoder.encode(code.trim(), StandardCharsets.UTF_8)
                    : null;
            out.add(new InlineSpan(code, bold, italic, false, true, href));
            idx = end + 1;
        }
    }

    private static List<String> splitTableRow(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("|")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("|")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String[] parts = trimmed.split("\\|", -1);
        List<String> cells = new ArrayList<>(parts.length);
        for (String p : parts) {
            cells.add(p.trim());
        }
        return cells;
    }

    private static void flushAll(
            List<Block> blocks,
            List<String> paragraphLines,
            List<String> listItems,
            boolean listOrdered,
            List<String> quoteLines) {
        flushParagraph(blocks, paragraphLines);
        flushList(blocks, listItems, listOrdered);
        flushQuote(blocks, quoteLines);
    }

    private static void flushParagraph(List<Block> blocks, List<String> paragraphLines) {
        if (!paragraphLines.isEmpty()) {
            blocks.add(new Paragraph(String.join("\n", paragraphLines)));
            paragraphLines.clear();
        }
    }

    private static void flushList(List<Block> blocks, List<String> listItems, boolean ordered) {
        if (!listItems.isEmpty()) {
            blocks.add(new BulletList(ordered, new ArrayList<>(listItems)));
            listItems.clear();
        }
    }

    private static void flushQuote(List<Block> blocks, List<String> quoteLines) {
        if (!quoteLines.isEmpty()) {
            blocks.add(new Quote(String.join("\n", quoteLines)));
            quoteLines.clear();
        }
    }
}
