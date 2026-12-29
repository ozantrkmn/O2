package com.o2.agent.plugin.ui;

import com.o2.agent.plugin.engine.WorkspaceFileService;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses and resolves file, line, class, and function/method references mentioned in chat responses
 * into concrete workspace file paths and 1-based line numbers (also serves as the fallback when
 * IntelliJ's PSI symbol index is unavailable or indexing in dumb mode).
 */
public final class CodeReferenceNavigator {

    private static final Set<String> KNOWN_EXTENSIONS = Set.of(
            "java", "kt", "kts", "groovy", "scala",
            "xml", "json", "yml", "yaml", "toml", "properties", "ini", "cfg", "conf", "env",
            "md", "txt", "adoc", "rst",
            "js", "jsx", "ts", "tsx", "mjs", "cjs", "vue", "svelte",
            "html", "htm", "css", "scss", "sass", "less",
            "py", "rb", "php", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "swift",
            "sql", "graphql", "proto", "gradle", "sh", "bash", "zsh", "ps1", "bat", "cmd"
    );

    private static final Set<String> EXTENSIONLESS_FILES = Set.of(
            "dockerfile", "makefile", "jenkinsfile", "procfile", "gemfile", "rakefile",
            "vagrantfile", "gradlew", "mvnw", ".gitignore", ".dockerignore", ".editorconfig"
    );

    private static final Set<String> IGNORED_COMMON_TYPES = Set.of(
            "String", "Object", "Integer", "Long", "Double", "Float", "Boolean", "Short", "Byte", "Character", "Void",
            "Number", "Class", "Enum", "Record", "Thread", "Runnable", "Callable", "Future", "CompletableFuture",
            "List", "ArrayList", "LinkedList", "Set", "HashSet", "LinkedHashSet", "Map", "HashMap", "LinkedHashMap",
            "Collection", "Iterable", "Iterator", "Stream", "Optional", "Queue", "Deque", "Arrays", "Collections",
            "Exception", "RuntimeException", "IOException", "IllegalArgumentException", "IllegalStateException",
            "NullPointerException", "Throwable", "Error", "System", "Math", "StringBuilder", "StringBuffer",
            "Path", "Paths", "Files", "File", "URI", "URL", "InputStream", "OutputStream", "Reader", "Writer",
            "Pattern", "Matcher", "Duration", "Instant", "LocalDate", "LocalDateTime", "Color", "Font", "Icon",
            "JSON", "HTTP", "HTTPS", "HTML", "CSS", "SQL", "XML", "YAML", "REST", "SOAP", "OIDC", "OAUTH",
            "SSO", "JWT", "UUID", "API", "IDE", "JCEF", "VFS", "EDT", "UI", "UX", "CLI", "SDK",
            "JDK", "JRE", "JVM", "JBR", "UTF", "EOF", "TODO", "FIXME", "NOTE", "README", "LICENSE"
    );

    private static final Set<String> IGNORED_LOWER_WORDS = Set.of(
            "true", "false", "null", "void", "this", "super", "return", "throw", "throws",
            "public", "private", "protected", "static", "final", "class", "interface", "enum", "record",
            "import", "package", "extends", "implements", "const", "async", "await", "function",
            "main", "test", "build", "clean", "status", "diff", "commit", "push", "pull", "clone",
            "localhost", "http", "https", "utf-8", "json", "text/html", "application/json"
    );

    private static final Pattern FILE_LINE_SUFFIX = Pattern.compile(
            "^(.*?)(?::(\\d+)(?:-\\d+)?|#L(\\d+)(?:-L?\\d+)?)$");
    private static final Pattern CLASS_MEMBER_PATTERN = Pattern.compile(
            "^([A-Za-z_][A-Za-z0-9_.$]*)\\s*(?:#|::|\\.)\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*(?:\\([^)]*\\))?$");
    private static final Pattern STANDALONE_METHOD_PATTERN = Pattern.compile(
            "^([A-Za-z_][A-Za-z0-9_]*)\\s*\\([^)]*\\)$");
    private static final Pattern FQN_CLASS_PATTERN = Pattern.compile(
            "^[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+\\.([A-Z][A-Za-z0-9_]*)(?:\\.([A-Z][A-Za-z0-9_]*))?$");
    private static final Pattern SIMPLE_CLASS_PATTERN = Pattern.compile(
            "^[A-Z][A-Za-z0-9_]{2,}$");
    private static final Pattern CAMEL_OR_SNAKE_SYMBOL_PATTERN = Pattern.compile(
            "^(?:[a-z][a-z0-9]*[A-Z][A-Za-z0-9]*|[a-z][a-z0-9]*_[a-z0-9_]+)$");
    private static final Pattern INLINE_FILE_MENTION = Pattern.compile(
            "([A-Za-z0-9_./\\\\-]+\\.(?:java|kt|kts|xml|json|yml|yaml|md|properties|gradle|py|ts|tsx|js|jsx|html|css|sql|go|rs|cs|cpp|c|h|sh|ps1))");
    private static final Pattern INLINE_CLASS_MENTION = Pattern.compile(
            "\\b([A-Z][a-z0-9]+[A-Z][A-Za-z0-9_]*)\\b");
    private static final Pattern CALL_PREFIX_DISQUALIFIER = Pattern.compile(
            "(?:\\.|->|::|\\b(?:new|return|throw|if|else|while|for|switch|catch|case|assert|yield|await)\\s+)$");

    public record ParsedRef(
            String raw,
            String filePath,
            int lineNumber,
            String className,
            String qualifiedClassName,
            String memberName) {
    }

    public record NavigationTarget(
            Path file,
            int lineNumber,
            String displayLabel) {
    }

    private CodeReferenceNavigator() {
    }

    /**
     * Returns {@code true} if an inline code snippet looks like a navigable file path,
     * file:line reference, class/type name, Class.method() reference, or function/method name.
     */
    public static boolean isNavigableCodeToken(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim();
        if (s.length() < 3 || s.length() > 260) {
            return false;
        }
        if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("-") || s.startsWith("@")) {
            return false;
        }
        if (s.contains("\t") || s.contains("\n") || s.contains("=") || s.contains(";")) {
            return false;
        }
        // Allow spaces only inside method parameter lists like `processOrder(String id)`
        String withoutParens = stripBalancedParens(s);
        if (withoutParens.contains(" ") || withoutParens.contains("<") || withoutParens.contains(">")) {
            // Allow generics only when paired with Class<T>.member
            String strippedGenerics = stripSimpleGenerics(withoutParens);
            if (strippedGenerics.contains(" ") || strippedGenerics.contains("<") || strippedGenerics.contains(">")) {
                return false;
            }
            if (!CLASS_MEMBER_PATTERN.matcher(strippedGenerics).matches()) {
                return false;
            }
        }

        ParsedRef ref = parseReference(s);
        if (ref.filePath() != null) {
            return true;
        }
        if (ref.memberName() != null) {
            return !IGNORED_LOWER_WORDS.contains(ref.memberName().toLowerCase(Locale.ROOT));
        }
        if (ref.className() != null) {
            return !IGNORED_COMMON_TYPES.contains(ref.className())
                    && !ref.className().equals(ref.className().toUpperCase(Locale.ROOT));
        }
        return false;
    }

    public static ParsedRef parseReference(String rawInput) {
        String s = rawInput == null ? "" : rawInput.trim();
        if (s.startsWith("`") && s.endsWith("`") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.startsWith("file://")) {
            try {
                URI uri = URI.create(s);
                String fragment = uri.getFragment();
                int line = 0;
                if (fragment != null) {
                    Matcher lm = Pattern.compile("^L?(\\d+)").matcher(fragment);
                    if (lm.find()) {
                        line = parsePositiveInt(lm.group(1));
                    }
                }
                Path p = Path.of(new URI(uri.getScheme(), uri.getAuthority(), uri.getPath(), null, null));
                return new ParsedRef(rawInput, p.toString(), line, null, null, null);
            } catch (Exception ignored) {
            }
        }

        // Check file[:line] or file[#Lline]
        int line = 0;
        String base = s;
        Matcher lineMatcher = FILE_LINE_SUFFIX.matcher(s);
        if (lineMatcher.matches()) {
            base = lineMatcher.group(1);
            String g2 = lineMatcher.group(2);
            String g3 = lineMatcher.group(3);
            line = parsePositiveInt(g2 != null ? g2 : g3);
        }

        if (looksLikeFilePath(base)) {
            return new ParsedRef(rawInput, base.replace('\\', '/'), line, null, null, null);
        }

        String normalizedSymbol = stripSimpleGenerics(s);

        // Check standalone method with parentheses: fooBar() or fooBar(String id)
        Matcher standaloneMethod = STANDALONE_METHOD_PATTERN.matcher(normalizedSymbol);
        if (standaloneMethod.matches()) {
            String name = standaloneMethod.group(1);
            if (!IGNORED_LOWER_WORDS.contains(name.toLowerCase(Locale.ROOT))) {
                return new ParsedRef(rawInput, null, 0, null, null, name);
            }
        }

        // Check FQN class: com.o2.agent.plugin.AgentSettings (before Class.member so package dots aren't mistaken for methods)
        Matcher fqnClass = FQN_CLASS_PATTERN.matcher(normalizedSymbol);
        if (fqnClass.matches()) {
            String outer = fqnClass.group(1);
            String inner = fqnClass.group(2);
            String className = inner != null ? inner : outer;
            return new ParsedRef(rawInput, null, 0, className, normalizedSymbol, null);
        }

        // Check Class.member(), Class#member, Class::member, pkg.Class.member(args)
        Matcher classMember = CLASS_MEMBER_PATTERN.matcher(normalizedSymbol);
        if (classMember.matches()) {
            String lhs = classMember.group(1);
            String rhs = classMember.group(2);
            String lastSegment = lhs.contains(".") ? lhs.substring(lhs.lastIndexOf('.') + 1) : lhs;
            if (!lastSegment.isEmpty() && Character.isUpperCase(lastSegment.charAt(0))) {
                String qcn = lhs.contains(".") ? lhs : null;
                return new ParsedRef(rawInput, null, 0, lastSegment, qcn, rhs);
            }
        }

        // Check simple CamelCase class/type name
        if (SIMPLE_CLASS_PATTERN.matcher(normalizedSymbol).matches()
                && !normalizedSymbol.equals(normalizedSymbol.toUpperCase(Locale.ROOT))) {
            return new ParsedRef(rawInput, null, 0, normalizedSymbol, null, null);
        }

        // Check standalone camelCase or snake_case function/method name without parentheses (e.g. onSendPrompt)
        if (normalizedSymbol.length() >= 4
                && CAMEL_OR_SNAKE_SYMBOL_PATTERN.matcher(normalizedSymbol).matches()
                && !IGNORED_LOWER_WORDS.contains(normalizedSymbol.toLowerCase(Locale.ROOT))) {
            return new ParsedRef(rawInput, null, 0, null, null, normalizedSymbol);
        }

        return new ParsedRef(rawInput, null, 0, null, null, null);
    }

    static boolean looksLikeFilePath(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String norm = candidate.replace('\\', '/').trim();
        if (norm.startsWith("http://") || norm.startsWith("https://")) {
            return false;
        }
        String fileName = norm.contains("/") ? norm.substring(norm.lastIndexOf('/') + 1) : norm;
        if (fileName.isEmpty()) {
            return false;
        }
        if (EXTENSIONLESS_FILES.contains(fileName.toLowerCase(Locale.ROOT))) {
            return true;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot > 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            return KNOWN_EXTENSIONS.contains(ext);
        }
        return false;
    }

    /**
     * Extracts file basenames and CamelCase class names mentioned anywhere in the surrounding chat message
     * to help disambiguate overloaded or common method names.
     */
    public static Set<String> extractContextHints(String messageContextMarkdown) {
        Set<String> hints = new LinkedHashSet<>();
        if (messageContextMarkdown == null || messageContextMarkdown.isBlank()) {
            return hints;
        }
        Matcher fm = INLINE_FILE_MENTION.matcher(messageContextMarkdown);
        while (fm.find()) {
            String raw = fm.group(1).replace('\\', '/');
            hints.add(raw.toLowerCase(Locale.ROOT));
            String base = raw.contains("/") ? raw.substring(raw.lastIndexOf('/') + 1) : raw;
            hints.add(base.toLowerCase(Locale.ROOT));
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                hints.add(base.substring(0, dot).toLowerCase(Locale.ROOT));
            }
        }
        Matcher cm = INLINE_CLASS_MENTION.matcher(messageContextMarkdown);
        while (cm.find()) {
            String cls = cm.group(1);
            if (!IGNORED_COMMON_TYPES.contains(cls)) {
                hints.add(cls.toLowerCase(Locale.ROOT));
            }
        }
        return hints;
    }

    /**
     * Resolves a clicked reference against workspace files on disk, prioritizing files mentioned
     * in the same chat message and currently open editor files.
     */
    public static NavigationTarget resolve(
            Path projectRoot,
            String rawRef,
            List<String> projectFiles,
            Set<String> openEditorRelativePaths,
            String messageContextMarkdown) {

        if (projectRoot == null || rawRef == null || rawRef.isBlank()) {
            return null;
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        ParsedRef parsed = parseReference(rawRef);

        List<String> files = (projectFiles != null && !projectFiles.isEmpty())
                ? projectFiles
                : new WorkspaceFileService().collectProjectFiles(root, 50_000);
        Set<String> openSet = openEditorRelativePaths != null ? openEditorRelativePaths : Set.of();

        // 1. Direct file path (with optional line number)
        if (parsed.filePath() != null) {
            Path resolved = resolveFilePath(root, parsed.filePath(), files, openSet);
            if (resolved != null && Files.isRegularFile(resolved)) {
                int line = Math.max(1, parsed.lineNumber());
                return new NavigationTarget(resolved, line, formatLabel(root, resolved, parsed.lineNumber()));
            }
            return null;
        }

        // 2. Class (optionally with member/method)
        if (parsed.className() != null) {
            Path classFile = resolveClassFile(root, parsed.className(), parsed.qualifiedClassName(), files, openSet);
            if (classFile != null && Files.isRegularFile(classFile)) {
                if (parsed.memberName() != null) {
                    int memberLine = findMemberLineInFile(classFile, parsed.memberName());
                    if (memberLine > 0) {
                        return new NavigationTarget(classFile, memberLine, formatLabel(root, classFile, memberLine));
                    }
                }
                int classLine = findClassDeclarationLineInFile(classFile, parsed.className());
                return new NavigationTarget(classFile, Math.max(1, classLine), formatLabel(root, classFile, classLine));
            }

            // Fallback for inner classes / non-filename-matching types: scan candidate source files
            List<Path> ordered = buildPrioritizedSearchOrder(root, files, openSet, messageContextMarkdown);
            for (Path candidate : ordered) {
                int classLine = findClassDeclarationLineInFile(candidate, parsed.className());
                if (classLine > 0) {
                    if (parsed.memberName() != null) {
                        int memberLine = findMemberLineInFile(candidate, parsed.memberName());
                        if (memberLine > 0) {
                            return new NavigationTarget(candidate, memberLine, formatLabel(root, candidate, memberLine));
                        }
                    }
                    return new NavigationTarget(candidate, classLine, formatLabel(root, candidate, classLine));
                }
            }

            // If ClassName itself wasn't found (e.g. superclass/variable alias), still try finding memberName
            if (parsed.memberName() != null) {
                for (Path candidate : ordered) {
                    int memberLine = findMemberLineInFile(candidate, parsed.memberName());
                    if (memberLine > 0) {
                        return new NavigationTarget(candidate, memberLine, formatLabel(root, candidate, memberLine));
                    }
                }
            }
            return null;
        }

        // 3. Standalone method/function: check files mentioned in the same message first, then open files, then project
        if (parsed.memberName() != null) {
            List<Path> ordered = buildPrioritizedSearchOrder(root, files, openSet, messageContextMarkdown);
            for (Path candidate : ordered) {
                int memberLine = findMemberLineInFile(candidate, parsed.memberName());
                if (memberLine > 0) {
                    return new NavigationTarget(candidate, memberLine, formatLabel(root, candidate, memberLine));
                }
            }
        }

        return null;
    }

    private static Path resolveFilePath(
            Path root,
            String rawPath,
            List<String> projectFiles,
            Set<String> openSet) {
        String clean = rawPath.replace('\\', '/').trim();
        while (clean.startsWith("./")) {
            clean = clean.substring(2);
        }
        try {
            Path p = Path.of(rawPath);
            if (p.isAbsolute()) {
                Path norm = p.normalize();
                if (norm.startsWith(root) && Files.isRegularFile(norm)) {
                    return norm;
                }
                return null;
            }
        } catch (Exception ignored) {
        }

        try {
            Path direct = root.resolve(clean).normalize();
            if (Files.isRegularFile(direct)) {
                return direct;
            }
        } catch (Exception ignored) {
        }

        String lowerClean = clean.toLowerCase(Locale.ROOT);
        String suffixWithSlash = "/" + lowerClean;
        String fileNameOnly = lowerClean.contains("/") ? lowerClean.substring(lowerClean.lastIndexOf('/') + 1) : lowerClean;

        Path best = null;
        int bestScore = Integer.MIN_VALUE;

        for (String rel : projectFiles) {
            String lowerRel = rel.toLowerCase(Locale.ROOT);
            int score = Integer.MIN_VALUE;
            if (lowerRel.equals(lowerClean)) {
                score = 1000;
            } else if (lowerRel.endsWith(suffixWithSlash)) {
                score = 800 - rel.length();
            } else {
                String relName = lowerRel.contains("/") ? lowerRel.substring(lowerRel.lastIndexOf('/') + 1) : lowerRel;
                if (relName.equals(fileNameOnly)) {
                    score = 500 - rel.length();
                }
            }
            if (score > Integer.MIN_VALUE) {
                if (openSet.contains(rel)) {
                    score += 150;
                }
                if (score > bestScore) {
                    Path candidate = root.resolve(rel).normalize();
                    if (Files.isRegularFile(candidate)) {
                        bestScore = score;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static Path resolveClassFile(
            Path root,
            String className,
            String qualifiedClassName,
            List<String> projectFiles,
            Set<String> openSet) {

        String qcnPathPrefix = null;
        if (qualifiedClassName != null && !qualifiedClassName.isBlank()) {
            String[] parts = qualifiedClassName.split("\\.");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    sb.append('/');
                }
                sb.append(parts[i]);
                if (Character.isUpperCase(parts[i].charAt(0))) {
                    break;
                }
            }
            qcnPathPrefix = sb.toString().toLowerCase(Locale.ROOT) + ".";
        }

        String lowerClassPrefix = className.toLowerCase(Locale.ROOT) + ".";
        Path best = null;
        int bestScore = Integer.MIN_VALUE;

        for (String rel : projectFiles) {
            String lowerRel = rel.toLowerCase(Locale.ROOT);
            int slash = lowerRel.lastIndexOf('/');
            String fileName = slash >= 0 ? lowerRel.substring(slash + 1) : lowerRel;

            int score = Integer.MIN_VALUE;
            if (qcnPathPrefix != null && (lowerRel.contains("/" + qcnPathPrefix) || lowerRel.startsWith(qcnPathPrefix))) {
                score = 1000 - rel.length();
            } else if (fileName.startsWith(lowerClassPrefix)) {
                String ext = fileName.substring(lowerClassPrefix.length());
                if (KNOWN_EXTENSIONS.contains(ext)) {
                    score = 700 - rel.length();
                }
            }
            if (score > Integer.MIN_VALUE) {
                if (openSet.contains(rel)) {
                    score += 150;
                }
                if (score > bestScore) {
                    Path candidate = root.resolve(rel).normalize();
                    if (Files.isRegularFile(candidate)) {
                        bestScore = score;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static List<Path> buildPrioritizedSearchOrder(
            Path root,
            List<String> projectFiles,
            Set<String> openSet,
            String messageContextMarkdown) {
        Set<Path> ordered = new LinkedHashSet<>();

        // Priority 1: files and class names explicitly mentioned in the same assistant message
        if (messageContextMarkdown != null && !messageContextMarkdown.isBlank()) {
            Matcher fm = INLINE_FILE_MENTION.matcher(messageContextMarkdown);
            while (fm.find()) {
                Path p = resolveFilePath(root, fm.group(1), projectFiles, openSet);
                if (p != null && Files.isRegularFile(p)) {
                    ordered.add(p);
                }
            }
            Matcher cm = INLINE_CLASS_MENTION.matcher(messageContextMarkdown);
            while (cm.find()) {
                String cls = cm.group(1);
                if (!IGNORED_COMMON_TYPES.contains(cls)) {
                    Path p = resolveClassFile(root, cls, null, projectFiles, openSet);
                    if (p != null && Files.isRegularFile(p)) {
                        ordered.add(p);
                    }
                }
            }
        }

        // Priority 2: currently open editor files
        for (String openRel : openSet) {
            Path p = root.resolve(openRel).normalize();
            if (Files.isRegularFile(p)) {
                ordered.add(p);
            }
        }

        // Priority 3: all remaining code source files in workspace
        for (String rel : projectFiles) {
            if (isCodeSourceFile(rel)) {
                Path p = root.resolve(rel).normalize();
                if (Files.isRegularFile(p)) {
                    ordered.add(p);
                }
            }
        }
        return new ArrayList<>(ordered);
    }

    private static boolean isCodeSourceFile(String relPath) {
        int dot = relPath.lastIndexOf('.');
        if (dot <= 0 || dot >= relPath.length() - 1) {
            return false;
        }
        String ext = relPath.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "java", "kt", "kts", "groovy", "scala", "ts", "tsx", "js", "jsx",
                    "py", "go", "rs", "cs", "cpp", "c", "h", "hpp", "rb", "php", "swift" -> true;
            default -> false;
        };
    }

    public static int findClassDeclarationLineInFile(Path file, String className) {
        Pattern decl = Pattern.compile(
                "\\b(?:class|interface|enum|record|object|struct|trait|type)\\s+"
                        + Pattern.quote(className) + "\\b");
        return findFirstMatchingLine(file, decl);
    }

    /**
     * Locates the 1-based declaration line of a method, constructor, function, or field in {@code file},
     * supporting multi-line parameter lists, generic return types, annotations, interface methods,
     * Kotlin/Python/JS/TS/Go/Rust declarations, and fields.
     */
    public static int findMemberLineInFile(Path file, String memberName) {
        if (file == null || memberName == null || memberName.isBlank()) {
            return 0;
        }
        try {
            if (Files.size(file) > 2_000_000L) {
                return 0;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            Pattern nameParen = Pattern.compile("\\b" + Pattern.quote(memberName) + "\\s*\\(");

            int fallbackLine = 0;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                    continue;
                }
                Matcher m = nameParen.matcher(line);
                if (!m.find()) {
                    continue;
                }
                String prefix = line.substring(0, m.start());
                if (CALL_PREFIX_DISQUALIFIER.matcher(prefix).find()) {
                    continue;
                }
                // Avoid assignments like `x = foo(...)` or argument lists like `bar(foo(...))`
                if (prefix.contains("=") || prefix.contains("(") || prefix.contains(",")) {
                    continue;
                }
                // Check if this looks like a real declaration (ends with `{`, `(`, `,`, `;`, `)`, `throws ...`, `->`, `:`, or has declaration keywords)
                String after = line.substring(m.start()).trim();
                boolean endsLikeCallStmt = after.endsWith(";") && prefix.trim().isEmpty();
                if (endsLikeCallStmt) {
                    continue;
                }
                if (fallbackLine == 0) {
                    fallbackLine = i + 1;
                }
                // Prefer lines with explicit modifiers/keywords or opening brace / multi-line param start
                String trimmedPrefix = prefix.trim();
                if (!trimmedPrefix.isEmpty()
                        || after.endsWith("{")
                        || after.endsWith("(")
                        || after.endsWith(",")
                        || after.endsWith(":")
                        || after.contains(") {")
                        || after.contains("){")) {
                    return i + 1;
                }
            }
            if (fallbackLine > 0) {
                return fallbackLine;
            }

            // Fallback: field / property / arrow-function declaration
            Pattern fieldDecl = Pattern.compile(
                    "^\\s*(?:(?:public|private|protected|static|final|volatile|const|let|var|val|readonly)\\s+)*[A-Za-z0-9_<>\\[\\],.?\\s]+?\\b"
                            + Pattern.quote(memberName) + "\\s*(?:=|;|\\()");
            return findFirstMatchingLine(file, fieldDecl);
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static int findFirstMatchingLine(Path file, Pattern pattern) {
        try {
            if (Files.size(file) > 2_000_000L) {
                return 0;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String trimmed = line.trim();
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                    continue;
                }
                if (pattern.matcher(line).find()) {
                    return i + 1;
                }
            }
        } catch (IOException ignored) {
        }
        return 0;
    }

    private static String stripBalancedParens(String s) {
        int open = s.indexOf('(');
        int close = s.lastIndexOf(')');
        if (open >= 0 && close > open) {
            return s.substring(0, open) + s.substring(close + 1);
        }
        return s;
    }

    private static String stripSimpleGenerics(String s) {
        return s.replaceAll("<[^<>]*>", "");
    }

    private static String formatLabel(Path root, Path file, int line) {
        String rel;
        try {
            rel = file.startsWith(root)
                    ? root.relativize(file).toString().replace('\\', '/')
                    : file.getFileName().toString();
        } catch (Exception e) {
            rel = file.getFileName().toString();
        }
        return line > 0 ? rel + ":" + line : rel;
    }

    private static int parsePositiveInt(String s) {
        if (s == null || s.isBlank()) {
            return 0;
        }
        try {
            int n = Integer.parseInt(s.trim());
            return Math.max(0, n);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
