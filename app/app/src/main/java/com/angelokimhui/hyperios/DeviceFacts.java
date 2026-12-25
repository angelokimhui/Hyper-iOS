package com.angelokimhui.hyperios;

import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight device facts for the UI. Reads only public Build fields, getprop
 * and named /proc and /sys files. Falls back to the measured Xiaomi 15 baseline
 * when a node is unavailable.
 */
final class DeviceFacts {
    String model = "24129PN74G";
    String codename = "dada";
    String product = "dada_global";
    String android = "17";
    String sdk = "37";
    String hyperos = "OS4.0.1.0.XOCMIXM";
    String soc = "SM8750";
    String platform = "sun";
    String kernel = "6.6.118-android15";
    String gpuModel = "Adreno830v2";
    String gpuClock = "1.10 GHz";
    String cpuSummary = "8 cores · up to 4.32 GHz";
    String resolution = "1200×2670";
    String refresh = "120";
    String density = "520";
    String memTotal = "10.9 GiB";
    String bootState = "Locked · slot _b";

    private DeviceFacts() {}

    static DeviceFacts collect(Context context) {
        DeviceFacts f = new DeviceFacts();

        f.model = nonEmpty(Build.MODEL, f.model);
        f.codename = nonEmpty(Build.DEVICE, f.codename);
        f.product = nonEmpty(Build.PRODUCT, f.product);
        f.android = nonEmpty(Build.VERSION.RELEASE, f.android);
        f.sdk = String.valueOf(Build.VERSION.SDK_INT);

        String[] props = readProps(
                "ro.mi.os.version.incremental",
                "ro.soc.model",
                "ro.board.platform",
                "ro.boot.flash.locked",
                "ro.boot.vbmeta.device_state",
                "ro.boot.slot_suffix"
        );
        f.hyperos = nonEmpty(props[0], f.hyperos);
        String buildSoc = f.sdkInt() >= 31 ? nonEmpty(Build.SOC_MODEL, "") : "";
        f.soc = nonEmpty(buildSoc, nonEmpty(props[1], f.soc));
        f.platform = nonEmpty(props[2], f.platform);

        boolean locked = "1".equals(props[3]) || "locked".equals(props[4]);
        String slot = nonEmpty(props[5], "_b");
        f.bootState = (locked ? "Locked" : "Unlocked") + " · slot " + slot;

        String osVersion = System.getProperty("os.version");
        if (osVersion != null && !osVersion.isEmpty()) {
            f.kernel = osVersion;
        }

        String gpu = readFirstLine("/sys/class/kgsl/kgsl-3d0/gpu_model");
        if (!gpu.isEmpty()) {
            f.gpuModel = gpu;
        }
        String maxClk = readFirstLine("/sys/class/kgsl/kgsl-3d0/max_gpuclk");
        try {
            long hz = Long.parseLong(maxClk.trim());
            if (hz > 0) {
                f.gpuClock = String.format(Locale.US, "%.2f GHz", hz / 1_000_000_000.0);
            }
        } catch (Exception ignored) {
            // Keep the measured baseline.
        }

        int cores = countCpuCores();
        long maxKhz = maxCpuKhz();
        if (cores > 0) {
            if (maxKhz > 0) {
                f.cpuSummary = cores + " cores · up to " + trimGb(maxKhz / 1_000_000.0) + " GHz";
            } else {
                f.cpuSummary = cores + " cores · up to 4.32 GHz";
            }
        }

        String mode = readFirstLine("/sys/class/drm/card0-DSI-1/modes");
        if (!mode.isEmpty()) {
            Matcher m = Pattern.compile("^(\\d+)x(\\d+)(?:x(\\d+))?").matcher(mode.trim());
            if (m.find()) {
                f.resolution = m.group(1) + "×" + m.group(2);
                if (m.group(3) != null) {
                    f.refresh = m.group(3);
                }
            }
        }
        f.density = String.valueOf(context.getResources().getDisplayMetrics().densityDpi);

        String memKb = readMemTotalKb();
        try {
            long kb = Long.parseLong(memKb.trim());
            if (kb > 0) {
                f.memTotal = String.format(Locale.US, "%.1f GiB", kb / 1048576.0);
            }
        } catch (Exception ignored) {
            // Keep the measured baseline.
        }
        return f;
    }

    private int sdkInt() {
        return Build.VERSION.SDK_INT;
    }

    private static String nonEmpty(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private static String trimGb(double value) {
        String s = String.format(Locale.US, "%.2f", value);
        if (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String[] readProps(String... keys) {
        String[] result = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            result[i] = getProp(keys[i]);
        }
        return result;
    }

    private static String getProp(String key) {
        Process process = null;
        try {
            process = new ProcessBuilder("getprop", key).redirectErrorStream(true).start();
            try {
                process.getOutputStream().close();
            } catch (Exception ignored) {
                // Ignore.
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                process.destroy();
                return "";
            }
            return sb.toString().trim();
        } catch (Exception ignored) {
            return "";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroy();
            }
        }
    }

    private static String readFirstLine(String path) {
        File file = new File(path);
        if (!file.canRead()) {
            return "";
        }
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line = br.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static int countCpuCores() {
        File cpuRoot = new File("/sys/devices/system/cpu");
        File[] entries = cpuRoot.listFiles();
        int count = 0;
        if (entries != null) {
            for (File entry : entries) {
                if (entry.getName().matches("cpu[0-9]+")) {
                    count++;
                }
            }
        }
        return count > 0 ? count : Runtime.getRuntime().availableProcessors();
    }

    private static long maxCpuKhz() {
        long max = 0;
        File cpuRoot = new File("/sys/devices/system/cpu");
        File[] entries = cpuRoot.listFiles();
        if (entries == null) {
            return 0;
        }
        for (File entry : entries) {
            if (!entry.getName().matches("cpu[0-9]+")) {
                continue;
            }
            String value = readFirstLine(new File(entry, "cpufreq/cpuinfo_max_freq").getAbsolutePath());
            try {
                long khz = Long.parseLong(value.trim());
                if (khz > max) {
                    max = khz;
                }
            } catch (Exception ignored) {
                // Try the next CPU.
            }
        }
        return max;
    }

    private static String readMemTotalKb() {
        File file = new File("/proc/meminfo");
        if (!file.canRead()) {
            return "";
        }
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) {
                    String[] parts = line.trim().split("\\s+");
                    return parts.length >= 2 ? parts[1] : "";
                }
            }
        } catch (Exception ignored) {
            // Fall through.
        }
        return "";
    }
}
