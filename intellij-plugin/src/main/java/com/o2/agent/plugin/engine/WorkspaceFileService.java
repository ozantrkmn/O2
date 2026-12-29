package com.o2.agent.plugin.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class WorkspaceFileService {

    private static final int MAX_WALK_DEPTH = 15;
    private static final int MAX_SEARCH_MATCHES = 80;
    private static final int MAX_SEARCH_LINE_CHARS = 300;
    private static final int MAX_SEARCH_OUTPUT_CHARS = 24_000;
    private static final int MAX_LIST_FILES = 200;
    private static final int MAX_LIST_OUTPUT_CHARS = 24_000;
    private static final long MAX_SEARCH_FILE_BYTES = 2_000_000L;
    private static final int MAX_FULL_FILE_LINES = 500;
    private static final int MAX_FILE_LINE_CHARS = 2_000;
    private static final int MAX_FILE_OUTPUT_CHARS = 48_000;

    private static final Set<String> EXCLUDED_DIRS = Set.of(
            ".git", ".idea", "target", "build", "node_modules", "dist", ".mvn", "out", ".gradle"
    );

    private static final Set<String> BINARY_EXTENSIONS = Set.of(
            ".jar", ".class", ".png", ".jpg", ".jpeg", ".gif", ".ico", ".zip", ".tar", ".gz",
            ".pdf", ".exe", ".dll", ".so", ".dylib", ".woff", ".woff2", ".ttf", ".eot", ".mp3", ".mp4",
            ".min.js", ".min.css", ".map"
    );

    public record ReplaceResult(Status status, String updatedContent, int matchCount) {
        public enum Status { OK, NOT_FOUND, AMBIGUOUS }

        public static ReplaceResult ok(String updatedContent) {
            return new ReplaceResult(Status.OK, updatedContent, 1);
        }

        public static ReplaceResult notFound() {
            return new ReplaceResult(Status.NOT_FOUND, null, 0);
        }

        public static ReplaceResult ambiguous(int count) {
            return new ReplaceResult(Status.AMBIGUOUS, null, count);
        }
    }

    public String formatFileForContext(String content, int startLine, int endLine) {
        String[] lines = content.split("\r?\n", -1);
        if (startLine > 0 && endLine >= startLine) {
            return sliceLinesWithNumbers(lines, startLine, endLine, MAX_FILE_OUTPUT_CHARS);
        }
        if (lines.length <= MAX_FULL_FILE_LINES) {
            return sliceLinesWithNumbers(lines, 1, lines.length, MAX_FILE_OUTPUT_CHARS);
        }
        int headBudget = (MAX_FILE_OUTPUT_CHARS * 3) / 4;
        int tailBudget = MAX_FILE_OUTPUT_CHARS - headBudget;
        StringBuilder sb = new StringBuilder();
        sb.append("[File has ").append(lines.length)
                .append(" lines. Showing lines 1..400 and ")
                .append(lines.length - 99).append("..").append(lines.length)
                .append(". Use read_file with \"start_line\" and \"end_line\" to view lines 401..")
                .append(lines.length - 100).append("]\n\n");
        sb.append(sliceLinesWithNumbers(lines, 1, 400, headBudget));
        sb.append("\n... [lines 401..").append(lines.length - 100).append(" omitted] ...\n\n");
        sb.append(sliceLinesWithNumbers(lines, lines.length - 99, lines.length, tailBudget));
        return sb.toString();
    }

    private String sliceLinesWithNumbers(String[] lines, int startLine, int endLine, int maxChars) {
        int from = Math.max(1, startLine);
        int to = Math.min(lines.length, endLine);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to; i++) {
            String rawLine = lines[i - 1];
            String line = rawLine.length() > MAX_FILE_LINE_CHARS
                    ? rawLine.substring(0, MAX_FILE_LINE_CHARS) + "... [line truncated: " + rawLine.length() + " chars total]"
                    : rawLine;
            if (sb.length() + line.length() + 16 > maxChars && i > from) {
                sb.append("\n... [Output truncated at ").append(maxChars)
                        .append(" chars (stopped at line ").append(i - 1).append(" of ").append(to)
                        .append("). Use read_file with a narrower start_line/end_line range.]\n");
                break;
            }
            sb.append(i).append(" | ").append(line).append("\n");
        }
        return sb.toString();
    }

    public ReplaceResult replaceSnippet(String content, String oldText, String newText) {
        if (oldText == null || oldText.isEmpty()) {
            return ReplaceResult.notFound();
        }
        String replacement = newText == null ? "" : newText;

        int exactCount = countOccurrences(content, oldText);
        if (exactCount == 1) {
            return ReplaceResult.ok(content.replaceFirst(Pattern.quote(oldText), Matcher.quoteReplacement(replacement)));
        }
        if (exactCount > 1) {
            return ReplaceResult.ambiguous(exactCount);
        }

        boolean usesCrLf = content.contains("\r\n");
        String lineSep = usesCrLf ? "\r\n" : "\n";

        String normalizedContent = content.replace("\r\n", "\n");
        String normalizedOld = oldText.replace("\r\n", "\n");
        String normalizedNew = replacement.replace("\r\n", "\n");
        int normCount = countOccurrences(normalizedContent, normalizedOld);
        if (normCount == 1) {
            String replaced = normalizedContent.replaceFirst(
                    Pattern.quote(normalizedOld),
                    Matcher.quoteReplacement(normalizedNew));
            return ReplaceResult.ok(usesCrLf ? replaced.replace("\n", "\r\n") : replaced);
        }
        if (normCount > 1) {
            return ReplaceResult.ambiguous(normCount);
        }

        // Line-trimmed fuzzy match (handles tab vs space indentation differences)
        String[] contentLines = normalizedContent.split("\n", -1);
        String[] oldLines = normalizedOld.strip().split("\n", -1);
        if (oldLines.length == 0 || (oldLines.length == 1 && oldLines[0].isEmpty())) {
            return ReplaceResult.notFound();
        }

        List<Integer> matchIndices = new ArrayList<>();
        for (int i = 0; i <= contentLines.length - oldLines.length; i++) {
            boolean match = true;
            for (int j = 0; j < oldLines.length; j++) {
                if (!contentLines[i + j].trim().equals(oldLines[j].trim())) {
                    match = false;
                    break;
                }
            }
            if (match) {
                matchIndices.add(i);
            }
        }

        if (matchIndices.isEmpty()) {
            return ReplaceResult.notFound();
        }
        if (matchIndices.size() > 1) {
            return ReplaceResult.ambiguous(matchIndices.size());
        }

        int matchStart = matchIndices.get(0);
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < matchStart; k++) {
            out.append(contentLines[k]).append(lineSep);
        }
        String[] newLines = normalizedNew.split("\n", -1);
        for (int k = 0; k < newLines.length; k++) {
            out.append(newLines[k]);
            if (k < newLines.length - 1 || matchStart + oldLines.length < contentLines.length) {
                out.append(lineSep);
            }
        }
        for (int k = matchStart + oldLines.length; k < contentLines.length; k++) {
            out.append(contentLines[k]);
            if (k < contentLines.length - 1) {
                out.append(lineSep);
            }
        }
        return ReplaceResult.ok(out.toString());
    }

    public String searchProjectText(Path root, Path dir, String query) throws IOException {
        if (!Files.exists(dir) || !Files.isDirectory(dir)) {
            return "Directory does not exist: " + root.relativize(dir);
        }
        Pattern regex = null;
        try {
            regex = Pattern.compile(query);
        } catch (Exception ignored) {
        }
        Pattern compiledRegex = regex;

        List<String> results = new ArrayList<>();
        int[] totalChars = {0};
        boolean[] truncatedByChars = {false};
        Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), MAX_WALK_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (!d.equals(dir) && isExcludedDir(d)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (results.size() >= MAX_SEARCH_MATCHES || totalChars[0] >= MAX_SEARCH_OUTPUT_CHARS) {
                    return FileVisitResult.TERMINATE;
                }
                if (!attrs.isRegularFile() || attrs.size() > MAX_SEARCH_FILE_BYTES || isBinaryFile(file)) {
                    return FileVisitResult.CONTINUE;
                }
                try {
                    List<String> lines = readLinesLenient(file);
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        boolean matched = line.contains(query)
                                || (compiledRegex != null && compiledRegex.matcher(line).find());
                        if (matched) {
                            StringBuilder snippet = new StringBuilder();
                            snippet.append(rel).append(":").append(i + 1).append(":\n");
                            int startCtx = Math.max(0, i - 1);
                            int endCtx = Math.min(lines.size() - 1, i + 1);
                            for (int k = startCtx; k <= endCtx; k++) {
                                String ctxLine = lines.get(k);
                                if (ctxLine.length() > MAX_SEARCH_LINE_CHARS) {
                                    ctxLine = ctxLine.substring(0, MAX_SEARCH_LINE_CHARS) + "... [truncated]";
                                }
                                snippet.append("  ").append(k + 1).append(" | ").append(ctxLine).append("\n");
                            }
                            String formatted = snippet.toString().stripTrailing();
                            if (totalChars[0] + formatted.length() > MAX_SEARCH_OUTPUT_CHARS && !results.isEmpty()) {
                                truncatedByChars[0] = true;
                                return FileVisitResult.TERMINATE;
                            }
                            results.add(formatted);
                            totalChars[0] += formatted.length() + 1;
                            if (results.size() >= MAX_SEARCH_MATCHES || totalChars[0] >= MAX_SEARCH_OUTPUT_CHARS) {
                                truncatedByChars[0] = totalChars[0] >= MAX_SEARCH_OUTPUT_CHARS;
                                return FileVisitResult.TERMINATE;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        if (results.isEmpty()) {
            return "(no matches found for '" + query + "')";
        }
        String joined = String.join("\n", results);
        if (truncatedByChars[0]) {
            joined += "\n\n[Truncated at " + MAX_SEARCH_OUTPUT_CHARS + " chars. Narrow your query or 'path' to see more.]";
        } else if (results.size() >= MAX_SEARCH_MATCHES) {
            joined += "\n\n[Truncated at " + MAX_SEARCH_MATCHES + " matches. Narrow your query or 'path' to see more.]";
        }
        return joined;
    }

    public String listProjectFiles(Path root, Path dir) throws IOException {
        if (!Files.exists(dir) || !Files.isDirectory(dir)) {
            return "Directory does not exist: " + root.relativize(dir);
        }
        List<String> files = new ArrayList<>();
        int[] totalChars = {0};
        Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), MAX_WALK_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (!d.equals(dir) && isExcludedDir(d)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (files.size() >= MAX_LIST_FILES || totalChars[0] >= MAX_LIST_OUTPUT_CHARS) {
                    return FileVisitResult.TERMINATE;
                }
                if (attrs.isRegularFile() && !isBinaryFile(file)) {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    files.add(rel);
                    totalChars[0] += rel.length() + 1;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        if (files.isEmpty()) {
            return "(no files found)";
        }
        String joined = String.join("\n", files);
        if (files.size() >= MAX_LIST_FILES || totalChars[0] >= MAX_LIST_OUTPUT_CHARS) {
            joined += "\n\n[Truncated. Specify a subdirectory in 'path' to narrow results.]";
        }
        return joined;
    }

    public String listTopLevelEntries(Path root) {
        try (Stream<Path> stream = Files.list(root)) {
            return stream
                    .filter(p -> !isExcludedDir(p))
                    .map(p -> {
                        String name = p.getFileName().toString();
                        return Files.isDirectory(p) ? name + "/" : name;
                    })
                    .sorted()
                    .collect(Collectors.joining(", "));
        } catch (IOException e) {
            return "(unavailable)";
        }
    }

    public List<String> collectProjectFiles(Path root, int maxFiles) {
        List<String> result = new ArrayList<>();
        if (root == null || !Files.exists(root) || !Files.isDirectory(root)) {
            return result;
        }
        int cap = Math.max(100, maxFiles);
        try {
            Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), MAX_WALK_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    if (!d.equals(root) && isExcludedDir(d)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (result.size() >= cap) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.isRegularFile() && !isBinaryFile(file)) {
                        result.add(root.relativize(file).toString().replace('\\', '/'));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return result;
    }

    public static List<String> rankFileSuggestions(
            List<String> allFiles,
            Set<String> openFiles,
            String rawQuery,
            int limit) {

        String query = rawQuery == null ? "" : rawQuery.trim().replace('\\', '/').toLowerCase();
        int maxResults = Math.max(1, limit);

        record Scored(String path, int score) {
        }

        List<Scored> scored = new ArrayList<>();
        for (String path : allFiles) {
            boolean isOpen = openFiles != null && openFiles.contains(path);
            if (query.isEmpty()) {
                scored.add(new Scored(path, isOpen ? 0 : 10));
                continue;
            }
            int score = computeFileMatchScore(path, query);
            if (score >= 0) {
                scored.add(new Scored(path, isOpen ? Math.max(0, score - 5) : score));
            }
        }

        scored.sort((a, b) -> {
            int cmp = Integer.compare(a.score(), b.score());
            if (cmp != 0) {
                return cmp;
            }
            int lenCmp = Integer.compare(a.path().length(), b.path().length());
            return lenCmp != 0 ? lenCmp : a.path().compareToIgnoreCase(b.path());
        });

        List<String> top = new ArrayList<>(Math.min(maxResults, scored.size()));
        for (int i = 0; i < scored.size() && i < maxResults; i++) {
            top.add(scored.get(i).path());
        }
        return top;
    }

    private static int computeFileMatchScore(String path, String lowerQuery) {
        String lowerPath = path.toLowerCase();
        int slash = lowerPath.lastIndexOf('/');
        String lowerName = slash >= 0 ? lowerPath.substring(slash + 1) : lowerPath;

        if (lowerName.equals(lowerQuery)) {
            return 10;
        }
        if (lowerName.startsWith(lowerQuery)) {
            return 20;
        }
        if (lowerName.contains(lowerQuery)) {
            return 30;
        }
        if (lowerPath.contains(lowerQuery)) {
            return 40;
        }
        if (isSubsequence(lowerQuery, lowerName)) {
            return 55;
        }
        if (isSubsequence(lowerQuery, lowerPath)) {
            return 70;
        }
        return -1;
    }

    private static boolean isSubsequence(String needle, String haystack) {
        int ni = 0;
        for (int hi = 0; hi < haystack.length() && ni < needle.length(); hi++) {
            if (haystack.charAt(hi) == needle.charAt(ni)) {
                ni++;
            }
        }
        return ni == needle.length();
    }

    public Path resolveExistingPath(Path root, String relativePath) {
        Path resolved = resolvePath(root, relativePath);
        if (Files.exists(resolved)) {
            return resolved;
        }
        String fileName = resolved.getFileName() != null ? resolved.getFileName().toString() : "";
        if (!fileName.isEmpty()) {
            List<Path> matches = new ArrayList<>();
            try {
                Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), MAX_WALK_DEPTH, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                        if (!d.equals(root) && isExcludedDir(d)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile()
                                && file.getFileName().toString().equals(fileName)
                                && !isBinaryFile(file)) {
                            matches.add(file);
                            if (matches.size() > 1) {
                                return FileVisitResult.TERMINATE;
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });
                if (matches.size() == 1) {
                    return matches.get(0);
                }
            } catch (IOException ignored) {
            }
        }
        return resolved;
    }

    public Path resolvePath(Path root, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("Empty file path.");
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path requested = Path.of(relativePath);
        Path resolved;
        if (requested.isAbsolute()) {
            resolved = requested.normalize();
            if (!resolved.startsWith(normalizedRoot)) {
                throw new SecurityException("Absolute paths outside the project directory are not permitted.");
            }
        } else {
            resolved = normalizedRoot.resolve(requested).normalize();
            if (!resolved.startsWith(normalizedRoot)) {
                throw new SecurityException("Access outside project directory denied.");
            }
        }

        // Verify symlinks cannot escape the project root
        try {
            Path realRoot = Files.exists(normalizedRoot) ? normalizedRoot.toRealPath() : normalizedRoot;
            Path check = resolved;
            while (check != null && !Files.exists(check)) {
                check = check.getParent();
            }
            if (check != null) {
                Path realCheck = check.toRealPath();
                if (!realCheck.startsWith(realRoot)) {
                    throw new SecurityException("Symlink target outside project directory is not permitted.");
                }
            }
        } catch (SecurityException se) {
            throw se;
        } catch (IOException ignored) {
        }

        return resolved;
    }

    private boolean isExcludedDir(Path dir) {
        Path fileName = dir.getFileName();
        return fileName != null && EXCLUDED_DIRS.contains(fileName.toString());
    }

    private boolean isBinaryFile(Path p) {
        Path fileName = p.getFileName();
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toString().toLowerCase();
        for (String ext : BINARY_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private List<String> readLinesLenient(Path file) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        List<String> lines = new ArrayList<>();
        try (InputStream is = Files.newInputStream(file);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, decoder))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private int countOccurrences(String text, String sub) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(sub, idx)) != -1) {
            count++;
            idx += sub.length();
        }
        return count;
    }
}
