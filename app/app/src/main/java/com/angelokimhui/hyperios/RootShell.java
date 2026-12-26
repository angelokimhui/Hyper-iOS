package com.angelokimhui.hyperios;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Small command runner for the bundled scripts. root is only used to run the
 * read-only probe/check; the app itself never touches partitions.
 */
final class RootShell {
    static final class Result {
        final int exitCode;
        final String output;
        final boolean timedOut;
        final boolean usedRoot;

        Result(int exitCode, String output, boolean timedOut, boolean usedRoot) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
            this.usedRoot = usedRoot;
        }
    }

    private RootShell() {}

    static boolean canRoot() {
        Process process = null;
        try {
            final Process p = new ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start();
            process = p;
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
                // Already closed.
            }
            final StringBuilder out = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (InputStream in = p.getInputStream();
                     BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        out.append(line);
                    }
                } catch (IOException ignored) {
                    // Nothing else to read.
                }
            });
            reader.setDaemon(true);
            reader.start();
            boolean finished = p.waitFor(5, TimeUnit.SECONDS);
            if (!finished) {
                p.destroy();
                return false;
            }
            reader.join(500);
            return p.exitValue() == 0 && "0".equals(out.toString().trim());
        } catch (Exception ignored) {
            return false;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroy();
            }
        }
    }

    interface LineListener {
        void onLine(String line);
    }

    static Result run(String command, boolean preferRoot, long timeoutSeconds) {
        return run(command, preferRoot, timeoutSeconds, null);
    }

    static Result run(String command, boolean preferRoot, long timeoutSeconds, LineListener listener) {
        boolean useRoot = preferRoot && canRoot();
        Process process = null;
        try {
            ProcessBuilder pb = useRoot
                    ? new ProcessBuilder("su", "-c", command)
                    : new ProcessBuilder("sh", "-c", command);
            pb.redirectErrorStream(true);
            process = pb.start();
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // Already closed.
            }

            final InputStream in = process.getInputStream();
            final StringBuffer buffer = new StringBuffer();
            final IOException[] readError = new IOException[1];
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        buffer.append(line).append('\n');
                        if (listener != null) {
                            try {
                                listener.onLine(line);
                            } catch (RuntimeException ignored) {
                                // A listener problem must not stop draining the process output.
                            }
                        }
                    }
                } catch (IOException e) {
                    readError[0] = e;
                }
            });
            reader.setDaemon(true);
            reader.start();

            final Process p = process;
            boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            boolean timedOut = false;
            if (!finished) {
                timedOut = true;
                p.destroy();
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            }
            reader.join(1500);
            int code = timedOut ? -1 : p.exitValue();
            String output = buffer.toString();
            if (timedOut) {
                output += "\n[timed out after " + timeoutSeconds + "s]";
            }
            if (readError[0] != null && output.isEmpty()) {
                output = readError[0].toString();
            }
            return new Result(code, output.trim(), timedOut, useRoot);
        } catch (Exception e) {
            return new Result(-1, "Could not run command: " + e.getMessage(), false, useRoot);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroy();
            }
        }
    }
}
