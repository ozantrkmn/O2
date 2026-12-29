package com.example.agent.plugin.engine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class CommandRunner {

    private static final int DEFAULT_TIMEOUT_SECONDS = 120;
    private static final int MAX_TIMEOUT_SECONDS = 600;
    private static final int MAX_OUTPUT_CHARS = 24_000;
    private static final long MAX_BUFFER_BYTES = 131_072L;

    public record ExecutionOutcome(int exitCode, String output, boolean timedOut) {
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
