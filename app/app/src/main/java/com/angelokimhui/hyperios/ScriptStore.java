package com.angelokimhui.hyperios;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Installs the canonical repository scripts from the APK assets into app-private
 * storage, then runs them. Nothing here writes outside the app's files directory
 * (and the scripts themselves only read the phone).
 */
final class ScriptStore {
    private static final String[] SCRIPTS = {
            "hyperios-ctl.sh", "probe-device.sh", "install-runtime.sh", "init-image.sh", "hyperios-launch",
            "hyperios-takeover.sh"
    };

    private ScriptStore() {}

    static File scriptsDir(Context context) {
        File dir = new File(context.getFilesDir(), "scripts");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("Could not create " + dir);
        }
        return dir;
    }

    static synchronized void install(Context context) throws IOException {
        File dir = scriptsDir(context);
        for (String name : SCRIPTS) {
            File dest = new File(dir, name);
            File temp = new File(dir, name + ".tmp");
            try (InputStream in = context.getAssets().open("scripts/" + name);
                 OutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                }
            }
            if (dest.exists() && !dest.delete()) {
                // Rename below will replace it on Linux; keep going.
            }
            if (!temp.renameTo(dest)) {
                try (InputStream in = new FileInputStream(temp);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        out.write(buffer, 0, n);
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            dest.setExecutable(true, true);
            //noinspection ResultOfMethodCallIgnored
            dest.setReadable(true, true);
        }
    }

    static RootShell.Result runScript(Context context, String args, boolean preferRoot, long timeoutSeconds) {
        return runScriptStreaming(context, args, preferRoot, timeoutSeconds, null);
    }

    static RootShell.Result runScriptStreaming(Context context, String args, boolean preferRoot,
                                              long timeoutSeconds, RootShell.LineListener listener) {
        try {
            install(context);
            File script = new File(scriptsDir(context), "hyperios-ctl.sh");
            String command = "sh " + shellQuote(script.getAbsolutePath()) + " " + args;
            RootShell.Result result = RootShell.run(command, preferRoot, timeoutSeconds, listener);
            if (args.startsWith("probe") && result.exitCode == 0 && !result.timedOut) {
                saveReport(context, "probe-latest.txt", result.output);
            }
            return result;
        } catch (Exception e) {
            return new RootShell.Result(-1, "Could not prepare bundled scripts: " + e.getMessage(), false, false);
        }
    }

    static File importFile(Context context) {
        File dir = new File(context.getFilesDir(), "import");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, "runtime-package.tgz");
    }

    static void saveReport(Context context, String name, String text) {
        File reports = new File(context.getFilesDir(), "reports");
        if (!reports.exists() && !reports.mkdirs()) {
            return;
        }
        File dest = new File(reports, name);
        try (FileOutputStream out = new FileOutputStream(dest)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Reports are a convenience; a failure does not affect the probe output.
        }
    }

    static String readReport(Context context, String name) {
        File file = new File(new File(context.getFilesDir(), "reports"), name);
        if (!file.isFile()) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            return "";
        }
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
