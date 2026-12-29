package com.o2.agent.plugin.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class CommandRunner {

    private static final int DEFAULT_TIMEOUT_SECONDS = 120;
    private static final int MAX_TIMEOUT_SECONDS = 600;
    private static final int MAX_OUTPUT_CHARS = 24_000;
    private static final long MAX_BUFFER_BYTES = 131_072L;

    public record ExecutionOutcome(int exitCode, String output, boolean timedOut) {
    }

    public record EnvironmentConfig(
            Path ideHomeDir,
            Path projectJdkHome,
            Path fallbackJavaHome) {
    }

    private final Supplier<EnvironmentConfig> envConfigSupplier;

    public CommandRunner() {
        this(null);
    }

    public CommandRunner(Supplier<EnvironmentConfig> envConfigSupplier) {
        this.envConfigSupplier = envConfigSupplier;
    }

    public ExecutionOutcome run(
            Path workingDir,
            String commandLine,
            int requestedTimeoutSeconds,
            BooleanSupplier isCancelled) throws IOException, InterruptedException {
        return run(workingDir, commandLine, requestedTimeoutSeconds, isCancelled, null);
    }

    public ExecutionOutcome run(
            Path workingDir,
            String commandLine,
            int requestedTimeoutSeconds,
            BooleanSupplier isCancelled,
            Consumer<String> onOutputChunk) throws IOException, InterruptedException {

        if (commandLine == null || commandLine.isBlank()) {
            throw new IllegalArgumentException("Command cannot be empty.");
        }
        if (!Files.exists(workingDir) || !Files.isDirectory(workingDir)) {
            throw new IllegalArgumentException("Working directory does not exist: " + workingDir);
        }

        int timeoutSeconds = requestedTimeoutSeconds <= 0
                ? DEFAULT_TIMEOUT_SECONDS
                : Math.min(requestedTimeoutSeconds, MAX_TIMEOUT_SECONDS);

        boolean isWindows = System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT)
                .contains("win");

        ProcessBuilder pb = isWindows
                ? new ProcessBuilder("cmd.exe", "/c", commandLine)
                : new ProcessBuilder("sh", "-c", commandLine);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);

        if (envConfigSupplier != null) {
            try {
                EnvironmentConfig cfg = envConfigSupplier.get();
                if (cfg != null) {
                    applyEnvironment(pb.environment(), cfg, isWindows);
                }
            } catch (Exception ignored) {
            }
        }

        Process process = pb.start();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread readerThread = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (buffer.size() < MAX_BUFFER_BYTES) {
                        buffer.write(chunk, 0, n);
                    }
                    if (onOutputChunk != null) {
                        try {
                            onOutputChunk.accept(new String(chunk, 0, n, StandardCharsets.UTF_8));
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }, "o2-cmd-reader");
        readerThread.setDaemon(true);
        readerThread.start();

        long deadlineMs = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (true) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                destroyTree(process);
                readerThread.join(1500);
                throw new CancellationException("Command cancelled by user.");
            }
            if (process.waitFor(150, TimeUnit.MILLISECONDS)) {
                break;
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                destroyTree(process);
                readerThread.join(2000);
                String partial = truncateOutput(buffer.toString(StandardCharsets.UTF_8));
                return new ExecutionOutcome(-1, partial + "\n[Command timed out after " + timeoutSeconds + "s]", true);
            }
        }

        readerThread.join(2000);
        String trimmed = truncateOutput(buffer.toString(StandardCharsets.UTF_8));
        return new ExecutionOutcome(process.exitValue(), trimmed, false);
    }

    /**
     * Enriches subprocess environment so IntelliJ IDEA's bundled Maven 3 (and project/IDE JDK)
     * are available to {@code mvn} and build commands even when not installed globally on PATH.
     */
    static void applyEnvironment(Map<String, String> env, EnvironmentConfig cfg, boolean isWindows) {
        if (env == null || cfg == null) {
            return;
        }

        String pathKey = findKeyIgnoreCase(env, "PATH");
        if (pathKey == null) {
            pathKey = isWindows ? "Path" : "PATH";
        }
        String currentPath = env.getOrDefault(pathKey, "");

        List<Path> extraPathDirs = new ArrayList<>();

        // 1. Ensure JAVA_HOME is valid (prefer existing valid JAVA_HOME, then IntelliJ Project SDK, then IDE JBR)
        String javaHomeKey = findKeyIgnoreCase(env, "JAVA_HOME");
        String existingJavaHome = javaHomeKey != null ? env.get(javaHomeKey) : null;
        boolean hasValidJavaHome = existingJavaHome != null
                && !existingJavaHome.isBlank()
                && isValidJavaHome(Path.of(existingJavaHome.trim()), isWindows);

        if (!hasValidJavaHome) {
            Path chosenJavaHome = null;
            if (isValidJavaHome(cfg.projectJdkHome(), isWindows)) {
                chosenJavaHome = cfg.projectJdkHome().toAbsolutePath().normalize();
            } else if (isValidJavaHome(cfg.fallbackJavaHome(), isWindows)) {
                chosenJavaHome = cfg.fallbackJavaHome().toAbsolutePath().normalize();
            }
            if (chosenJavaHome != null) {
                env.put(javaHomeKey != null ? javaHomeKey : "JAVA_HOME", chosenJavaHome.toString());
                extraPathDirs.add(chosenJavaHome.resolve("bin"));
            }
        }

        // 2. Append IntelliJ IDEA bundled Maven 3 (or 4) bin directory to PATH if present
        List<Path> bundledMavenBins = detectBundledMavenBinDirs(cfg.ideHomeDir(), isWindows);
        if (!bundledMavenBins.isEmpty()) {
            extraPathDirs.addAll(bundledMavenBins);
            String mavenHomeKey = findKeyIgnoreCase(env, "MAVEN_HOME");
            String m2HomeKey = findKeyIgnoreCase(env, "M2_HOME");
            boolean hasMavenHome = (mavenHomeKey != null && !env.getOrDefault(mavenHomeKey, "").isBlank())
                    || (m2HomeKey != null && !env.getOrDefault(m2HomeKey, "").isBlank());
            if (!hasMavenHome) {
                Path mavenHome = bundledMavenBins.get(0).getParent();
                if (mavenHome != null) {
                    env.put("MAVEN_HOME", mavenHome.toString());
                }
            }
        }

        if (!extraPathDirs.isEmpty()) {
            String sep = File.pathSeparator;
            StringBuilder updated = new StringBuilder(currentPath);
            for (Path dir : extraPathDirs) {
                String dirStr = dir.toAbsolutePath().normalize().toString();
                if (!containsPathEntry(updated.toString(), dirStr, isWindows)) {
                    if (updated.length() > 0 && !updated.toString().endsWith(sep)) {
                        updated.append(sep);
                    }
                    updated.append(dirStr);
                }
            }
            env.put(pathKey, updated.toString());
        }
    }

    static List<Path> detectBundledMavenBinDirs(Path ideHomeDir, boolean isWindows) {
        List<Path> found = new ArrayList<>();
        if (ideHomeDir == null || !Files.isDirectory(ideHomeDir)) {
            return found;
        }
        String exeName = isWindows ? "mvn.cmd" : "mvn";
        List<Path> candidates = List.of(
                ideHomeDir.resolve("plugins").resolve("maven-plugin").resolve("lib").resolve("maven3").resolve("bin"),
                ideHomeDir.resolve("plugins").resolve("maven").resolve("lib").resolve("maven3").resolve("bin"),
                ideHomeDir.resolve("plugins").resolve("maven-plugin").resolve("lib").resolve("maven4").resolve("bin"),
                ideHomeDir.resolve("plugins").resolve("maven").resolve("lib").resolve("maven4").resolve("bin")
        );
        for (Path bin : candidates) {
            if (Files.isRegularFile(bin.resolve(exeName))) {
                found.add(bin.toAbsolutePath().normalize());
            }
        }
        return found;
    }

    private static boolean isValidJavaHome(Path dir, boolean isWindows) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        Path javaExe = dir.resolve("bin").resolve(isWindows ? "java.exe" : "java");
        return Files.isRegularFile(javaExe);
    }

    private static String findKeyIgnoreCase(Map<String, String> env, String target) {
        for (String k : env.keySet()) {
            if (k != null && k.equalsIgnoreCase(target)) {
                return k;
            }
        }
        return null;
    }

    private static boolean containsPathEntry(String pathValue, String entry, boolean ignoreCase) {
        if (pathValue == null || pathValue.isEmpty()) {
            return false;
        }
        String normalizedEntry = entry.replaceAll("[/\\\\]+$", "");
        for (String part : pathValue.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            String p = part.trim().replaceAll("[/\\\\]+$", "");
            if (ignoreCase ? p.equalsIgnoreCase(normalizedEntry) : p.equals(normalizedEntry)) {
                return true;
            }
        }
        return false;
    }

    private void destroyTree(Process process) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        } catch (Exception ignored) {
        }
    }

    private String truncateOutput(String output) {
        if (output.length() <= MAX_OUTPUT_CHARS) {
            return output;
        }
        int head = MAX_OUTPUT_CHARS / 2;
        int tail = MAX_OUTPUT_CHARS - head;
        return output.substring(0, head)
                + "\n\n... [" + (output.length() - MAX_OUTPUT_CHARS) + " chars truncated] ...\n\n"
                + output.substring(output.length() - tail);
    }
}
