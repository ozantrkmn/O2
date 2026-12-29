package com.o2.agent.plugin.ui;

import java.awt.Color;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts Markdown chat responses into clean, high-contrast Swing-compatible HTML
 * with readable typography, styled inline code, clickable file/symbol links, and soft-wrapping fenced code blocks.
 */
public final class MarkdownHtmlRenderer {

    public static final String NAV_SCHEME = "o2nav:";

    private static final Pattern ORDERED_LIST = Pattern.compile("^\\s*\\d+\\.\\s+(.*)$");
    private static final Pattern UNORDERED_LIST = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,4})\\s+(.*)$");
    private static final Pattern HORIZONTAL_RULE = Pattern.compile("^\\s*([-*_])\\1{2,}\\s*$");
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)\\]\\(([^)\\s]+)\\)");
    private static final Pattern BARE_FILE_LINE_REF = Pattern.compile(
            "(?<![A-Za-z0-9_./\\\\:-])([A-Za-z0-9_./\\\\-]+\\.(?:java|kt|kts|xml|json|yml|yaml|md|properties|gradle|py|ts|tsx|js|jsx|html|css|sql|go|rs|cs|cpp|c|h|sh|ps1)(?::\\d+(?:-\\d+)?|#L\\d+(?:-L?\\d+)?))");

    public record Theme(
            String uiFontFamily,
            String monoFontFamily,
            int fontSizePx,
            Color textColor,
            Color mutedColor,
            Color accentColor,
            Color codeBgColor,
            Color codeBorderColor,
            Color inlineCodeBgColor,
            Color inlineCodeFgColor,
            Color quoteBorderColor) {
    }

    private MarkdownHtmlRenderer() {
    }

    public static String renderMarkdown(String markdown, Theme theme) {
        String source = markdown == null ? "" : markdown.replace("\r\n", "\n").replace("\r", "\n");
        String bodyHtml = markdownToBodyHtml(source);
        return wrapHtml(bodyHtml, theme);
    }

    public static String renderPlainText(String text, Theme theme) {
        String source = text == null ? "" : text.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = source.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        sb.append("<p>");
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append("<br>");
            }
            sb.append(escapeHtml(lines[i]));
        }
        sb.append("</p>");
        return wrapHtml(sb.toString(), theme);
    }

    static String markdownToBodyHtml(String markdown) {
        String[] lines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder();

        boolean inCodeBlock = false;
        String codeLang = "";
        List<String> codeLines = new ArrayList<>();

        boolean inUl = false;
        boolean inOl = false;
        List<String> paragraphLines = new ArrayList<>();

        for (String line : lines) {
            String trimmed = line.trim();

            if (inCodeBlock) {
                if (trimmed.startsWith("```")) {
                    appendCodeBlock(out, codeLang, codeLines);
                    inCodeBlock = false;
                    codeLang = "";
                    codeLines.clear();
                } else {
                    codeLines.add(line);
                }
                continue;
            }

            if (trimmed.startsWith("```")) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                inCodeBlock = true;
                codeLang = trimmed.substring(3).trim();
                codeLines.clear();
                continue;
            }

            if (trimmed.isEmpty()) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                continue;
            }

            if (HORIZONTAL_RULE.matcher(line).matches()) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                out.append("<hr>");
                continue;
            }

            Matcher headingMatcher = HEADING.matcher(trimmed);
            if (headingMatcher.matches()) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                int level = Math.min(3, headingMatcher.group(1).length());
                out.append("<h").append(level).append(">")
                        .append(formatInline(headingMatcher.group(2)))
                        .append("</h").append(level).append(">");
                continue;
            }

            if (trimmed.startsWith(">")) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                String quoteText = trimmed.substring(1).trim();
                out.append("<div class=\"quote\">").append(formatInline(quoteText)).append("</div>");
                continue;
            }

            Matcher ulMatcher = UNORDERED_LIST.matcher(line);
            if (ulMatcher.matches()) {
                flushParagraph(out, paragraphLines);
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                if (!inUl) {
                    out.append("<ul>");
                    inUl = true;
                }
                out.append("<li>").append(formatInline(ulMatcher.group(1))).append("</li>");
                continue;
            }

            Matcher olMatcher = ORDERED_LIST.matcher(line);
            if (olMatcher.matches()) {
                flushParagraph(out, paragraphLines);
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (!inOl) {
                    out.append("<ol>");
                    inOl = true;
                }
                out.append("<li>").append(formatInline(olMatcher.group(1))).append("</li>");
                continue;
            }

            if (inUl) {
                out.append("</ul>");
                inUl = false;
            }
            if (inOl) {
                out.append("</ol>");
                inOl = false;
            }
            paragraphLines.add(line);
        }

        if (inCodeBlock) {
            appendCodeBlock(out, codeLang, codeLines);
        }
        flushParagraph(out, paragraphLines);
        if (inUl) {
            out.append("</ul>");
        }
        if (inOl) {
            out.append("</ol>");
        }
        return out.toString();
    }

    private static void flushParagraph(StringBuilder out, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        out.append("<p>");
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                out.append("<br>");
            }
            out.append(formatInline(lines.get(i)));
        }
        out.append("</p>");
        lines.clear();
    }

    private static void appendCodeBlock(StringBuilder out, String lang, List<String> codeLines) {
        out.append("<div class=\"code-block\">");
        if (lang != null && !lang.isBlank()) {
            out.append("<div class=\"code-lang\">").append(escapeHtml(lang)).append("</div>");
        }
        out.append("<div class=\"code-body\">");
        for (int i = 0; i < codeLines.size(); i++) {
            if (i > 0) {
                out.append("<br>");
            }
            out.append(escapeCodeLine(codeLines.get(i)));
        }
        out.append("</div></div>");
    }

    static String formatInline(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        // Split around inline code spans (`...`) so markdown symbols inside code stay literal
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        int len = text.length();
        while (idx < len) {
            int tickStart = text.indexOf('`', idx);
            if (tickStart < 0) {
                sb.append(formatEmphasis(escapeHtml(text.substring(idx))));
                break;
            }
            int tickEnd = text.indexOf('`', tickStart + 1);
            if (tickEnd < 0) {
                sb.append(formatEmphasis(escapeHtml(text.substring(idx))));
                break;
            }
            if (tickStart > idx) {
                sb.append(formatEmphasis(escapeHtml(text.substring(idx, tickStart))));
            }
            String code = text.substring(tickStart + 1, tickEnd);
            if (CodeReferenceNavigator.isNavigableCodeToken(code)) {
                String href = NAV_SCHEME + URLEncoder.encode(code.trim(), StandardCharsets.UTF_8);
                sb.append("<a class=\"code-link\" href=\"").append(href).append("\"><code class=\"inline\">&nbsp;")
                        .append(escapeHtml(code)).append("&nbsp;</code></a>");
            } else {
                sb.append("<code class=\"inline\">&nbsp;").append(escapeHtml(code)).append("&nbsp;</code>");
            }
            idx = tickEnd + 1;
        }
        return sb.toString();
    }

    private static String formatEmphasis(String escaped) {
        // Bold (**text** or __text__)
        String s = escaped.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        s = s.replaceAll("__(.+?)__", "<b>$1</b>");
        // Strikethrough (~~text~~)
        s = s.replaceAll("~~(.+?)~~", "<s>$1</s>");
        // Italic (*text*) - avoid matching mid-word asterisks
        s = s.replaceAll("(?<!\\*)\\*([^*\\s][^*]*?)\\*(?!\\*)", "<i>$1</i>");
        // Markdown links [label](url or file path)
        s = replaceMarkdownLinks(s);
        // Bare file:line references outside HTML tags/anchors
        s = linkifyBareFileRefs(s);
        return s;
    }

    private static String replaceMarkdownLinks(String htmlFragment) {
        Matcher m = MARKDOWN_LINK.matcher(htmlFragment);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String label = m.group(1);
            String target = m.group(2).replace("&amp;", "&");
            String replacement;
            if (target.startsWith("http://") || target.startsWith("https://")) {
                replacement = "<a class=\"ext-link\" href=\"" + escapeHtml(target) + "\">" + label + "</a>";
            } else {
                String href = NAV_SCHEME + URLEncoder.encode(target, StandardCharsets.UTF_8);
                replacement = "<a class=\"code-link\" href=\"" + href + "\">" + label + "</a>";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String linkifyBareFileRefs(String htmlFragment) {
        // Split around existing HTML tags (and skip anything already inside an <a>...</a>)
        StringBuilder out = new StringBuilder(htmlFragment.length() + 32);
        int i = 0;
        int len = htmlFragment.length();
        boolean insideAnchor = false;
        while (i < len) {
            int tagStart = htmlFragment.indexOf('<', i);
            int textEnd = tagStart >= 0 ? tagStart : len;
            if (textEnd > i) {
                String chunk = htmlFragment.substring(i, textEnd);
                if (insideAnchor) {
                    out.append(chunk);
                } else {
                    Matcher m = BARE_FILE_LINE_REF.matcher(chunk);
                    StringBuilder chunkBuf = new StringBuilder();
                    while (m.find()) {
                        String ref = m.group(1);
                        String href = NAV_SCHEME + URLEncoder.encode(ref, StandardCharsets.UTF_8);
                        m.appendReplacement(chunkBuf, Matcher.quoteReplacement(
                                "<a class=\"code-link\" href=\"" + href + "\">" + ref + "</a>"));
                    }
                    m.appendTail(chunkBuf);
                    out.append(chunkBuf);
                }
            }
            if (tagStart < 0) {
                break;
            }
            int tagEnd = htmlFragment.indexOf('>', tagStart);
            if (tagEnd < 0) {
                out.append(htmlFragment.substring(tagStart));
                break;
            }
            String tag = htmlFragment.substring(tagStart, tagEnd + 1);
            String lowerTag = tag.toLowerCase();
            if (lowerTag.startsWith("<a ")) {
                insideAnchor = true;
            } else if (lowerTag.startsWith("</a")) {
                insideAnchor = false;
            }
            out.append(tag);
            i = tagEnd + 1;
        }
        return out.toString();
    }

    private static String escapeCodeLine(String line) {
        if (line.isEmpty()) {
            return "&nbsp;";
        }
        StringBuilder sb = new StringBuilder(line.length() + 16);
        boolean leading = true;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                if (leading || (i + 1 < line.length() && line.charAt(i + 1) == ' ')) {
                    sb.append("&nbsp;");
                } else {
                    sb.append(' ');
                }
            } else if (c == '\t') {
                sb.append("&nbsp;&nbsp;&nbsp;&nbsp;");
            } else {
                leading = false;
                appendEscapedChar(sb, c);
            }
        }
        return sb.toString();
    }

    private static String escapeHtml(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            appendEscapedChar(sb, text.charAt(i));
        }
        return sb.toString();
    }

    private static void appendEscapedChar(StringBuilder sb, char c) {
        switch (c) {
            case '&' -> sb.append("&amp;");
            case '<' -> sb.append("&lt;");
            case '>' -> sb.append("&gt;");
            case '"' -> sb.append("&quot;");
            default -> sb.append(c);
        }
    }

    private static String wrapHtml(String bodyHtml, Theme t) {
        int bodyPx = Math.max(11, t.fontSizePx());
        int monoPx = Math.max(10, bodyPx - 1);
        int h1Px = bodyPx + 3;
        int h2Px = bodyPx + 2;
        int h3Px = bodyPx + 1;

        String uiFont = escapeCssFont(t.uiFontFamily(), "sans-serif");
        String monoFont = escapeCssFont(t.monoFontFamily(), "monospace");

        return "<html><head><style>"
                + "body { font-family: " + uiFont + "; font-size: " + bodyPx + "px; color: " + toHex(t.textColor()) + "; margin: 0; padding: 0; }"
                + "p { margin-top: 0; margin-bottom: 7px; }"
                + "h1 { font-size: " + h1Px + "px; font-weight: bold; margin-top: 8px; margin-bottom: 5px; color: " + toHex(t.textColor()) + "; }"
                + "h2 { font-size: " + h2Px + "px; font-weight: bold; margin-top: 7px; margin-bottom: 4px; color: " + toHex(t.textColor()) + "; }"
                + "h3 { font-size: " + h3Px + "px; font-weight: bold; margin-top: 6px; margin-bottom: 4px; color: " + toHex(t.textColor()) + "; }"
                + "ul, ol { margin-top: 2px; margin-bottom: 7px; margin-left: 18px; padding-left: 0; }"
                + "li { margin-bottom: 4px; }"
                + "code.inline { font-family: " + monoFont + "; font-size: " + monoPx + "px; background-color: " + toHex(t.inlineCodeBgColor()) + "; color: " + toHex(t.inlineCodeFgColor()) + "; }"
                + "a.code-link { color: " + toHex(t.inlineCodeFgColor()) + "; text-decoration: underline; }"
                + "a.ext-link { color: " + toHex(t.accentColor()) + "; text-decoration: underline; }"
                + ".code-block { background-color: " + toHex(t.codeBgColor()) + "; border: 1px solid " + toHex(t.codeBorderColor()) + "; margin-top: 5px; margin-bottom: 8px; padding: 7px 9px; }"
                + ".code-lang { font-family: " + uiFont + "; font-size: " + Math.max(10, bodyPx - 3) + "px; font-weight: bold; color: " + toHex(t.mutedColor()) + "; margin-bottom: 4px; }"
                + ".code-body { font-family: " + monoFont + "; font-size: " + monoPx + "px; color: " + toHex(t.textColor()) + "; }"
                + ".quote { border-left: 3px solid " + toHex(t.quoteBorderColor()) + "; padding-left: 8px; color: " + toHex(t.mutedColor()) + "; margin-top: 4px; margin-bottom: 7px; }"
                + "hr { border: 0; border-top: 1px solid " + toHex(t.codeBorderColor()) + "; margin-top: 6px; margin-bottom: 6px; }"
                + "</style></head><body>"
                + bodyHtml
                + "</body></html>";
    }

    private static String escapeCssFont(String family, String fallback) {
        if (family == null || family.isBlank()) {
            return fallback;
        }
        String safe = family.replace("\"", "").replace("'", "").trim();
        return "'" + safe + "', " + fallback;
    }

    static String toHex(Color c) {
        return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }
}
