package com.angelokimhui.hyperios;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hyper iOS: a OneOS-style iOS handoff page for the Xiaomi 15 (dada), powered by iDroid's iKernel.
 * No Samsung OneOS boot stack, no GSI flashing and no partition writes.
 */
public class MainActivity extends Activity {
    private static final int COL_BG = Color.parseColor("#090A0F");
    private static final int COL_CARD = Color.parseColor("#141720");
    private static final int COL_CARD_STROKE = Color.parseColor("#252B3B");
    private static final int COL_TEXT = Color.parseColor("#F5F7FA");
    private static final int COL_TEXT_2 = Color.parseColor("#A7ADBD");
    private static final int COL_TEXT_3 = Color.parseColor("#7E879B");
    private static final int COL_DIVIDER = Color.parseColor("#222736");
    private static final int COL_GREEN = Color.parseColor("#5BD17B");
    private static final int COL_AMBER = Color.parseColor("#F2B24A");
    private static final int COL_BLUE = Color.parseColor("#6CB6FF");
    private static final int COL_IOS = Color.parseColor("#5AB0FF");
    private static final int COL_ORANGE = Color.parseColor("#FF9A5C");

    private static final String FONT = "sans-serif";
    private static final String FONT_MEDIUM = "sans-serif-medium";
    private static final String FONT_MONO = "monospace";
    private static final int REQUEST_RUNTIME = 4102;
    private static final long MAX_RUNTIME_BYTES = 256L * 1024L * 1024L;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout page;
    private LinearLayout footer;
    private ScrollView terminalScroll;
    private TextView terminal;
    private TextView stageBadge;
    private Button probeButton;
    private Button checkButton;
    private Button switchButton;
    private Button stageButton;
    private Button importButton;
    private Button returnButton;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();

        DeviceFacts facts = DeviceFacts.collect(this);
        setContentView(buildRoot(facts));

        String last = ScriptStore.readReport(this, "probe-latest.txt");
        if (!last.isEmpty()) {
            setTerminal("$ sh hyperios-ctl.sh probe\n\n" + last);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ window

    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(COL_BG);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        } else {
            //noinspection deprecation
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(COL_BG);
    }

    // ------------------------------------------------------------------ ui helpers

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView textView(String text, float sizeSp, int color, String family) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(family, Typeface.NORMAL));
        view.setLineSpacing(0, 1.12f);
        return view;
    }

    private GradientDrawable rounded(int fill, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0 && strokeDp > 0) {
            drawable.setStroke(dp(strokeDp), strokeColor);
        }
        return drawable;
    }

    private TextView chip(String label, int color) {
        TextView view = textView(label.toUpperCase(Locale.US), 9.5f, color, FONT_MEDIUM);
        view.setLetterSpacing(0.06f);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), dp(4), dp(8), dp(4));
        view.setBackground(rounded(withAlpha(color, 0.14f), 999, withAlpha(color, 0.28f), 1));
        view.setSingleLine(true);
        return view;
    }

    private int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color));
    }

    private LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private LinearLayout.LayoutParams lpMargins(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private Button button(String label, float sizeSp, int textColor, GradientDrawable background) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        button.setTextColor(textColor);
        button.setTypeface(Typeface.create(FONT_MEDIUM, Typeface.NORMAL));
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setBackground(background);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setStateListAnimator(null);
        return button;
    }

    private LinearLayout newCard() {
        return newCard(COL_CARD, COL_CARD_STROKE);
    }

    private LinearLayout newCard(int fill, int stroke) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(fill, 24, stroke, 1));
        card.setPadding(dp(16), dp(15), dp(16), dp(8));
        card.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));
        return card;
    }

    private void addCardHeader(LinearLayout card, String title, String trailingText, int trailingColor) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 4));

        TextView titleView = textView(title, 15.5f, COL_TEXT, FONT_MEDIUM);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(titleView);

        if (trailingText != null) {
            header.addView(chip(trailingText, trailingColor));
        }
        card.addView(header);
    }

    private void addDivider(LinearLayout card) {
        View divider = new View(this);
        divider.setBackgroundColor(COL_DIVIDER);
        card.addView(divider, lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(1), 0, 0, 0, 0));
    }

    private void addRow(LinearLayout card, String label, String value, String badge, int badgeColor, boolean last) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView labelView = textView(label, 12f, Color.parseColor("#8E96A8"), FONT);
        left.addView(labelView);

        TextView valueView = textView(value, 13.5f, COL_TEXT, FONT);
        valueView.setLineSpacing(0, 1.1f);
        LinearLayout.LayoutParams valueLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueLp.topMargin = dp(2);
        left.addView(valueView, valueLp);
        row.addView(left);

        if (badge != null) {
            TextView badgeView = chip(badge, badgeColor);
            LinearLayout.LayoutParams badgeLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.leftMargin = dp(10);
            row.addView(badgeView, badgeLp);
        }
        card.addView(row);
        if (!last) {
            addDivider(card);
        }
    }

    // ------------------------------------------------------------------ root layout

    private View buildRoot(DeviceFacts facts) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COL_BG);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(12), dp(18), dp(8));
        scroll.addView(page, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        column.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(COL_BG);
        footer.setPadding(dp(18), dp(8), dp(18), dp(12));

        TextView footerCaption = textView("Stage-only  ·  no system writes  ·  locked bootloader safe", 11f, COL_TEXT_3, FONT);
        footerCaption.setGravity(Gravity.CENTER);
        footerCaption.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 8));
        footer.addView(footerCaption);

        switchButton = button("Switch to iOS", 16f, Color.WHITE,
                new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{Color.parseColor("#0A84FF"), Color.parseColor("#5AC8FA")}));
        GradientDrawable switchBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#0A84FF"), Color.parseColor("#5AC8FA")});
        switchBg.setCornerRadius(dp(18));
        switchButton.setBackground(switchBg);
        switchButton.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        switchButton.setOnClickListener(v -> onSwitchTapped());
        footer.addView(switchButton);

        column.addView(footer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(column);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                //noinspection deprecation
                top = insets.getSystemWindowInsetTop();
                //noinspection deprecation
                bottom = insets.getSystemWindowInsetBottom();
            }
            page.setPadding(dp(18), top + dp(10), dp(18), dp(8));
            footer.setPadding(dp(18), dp(8), dp(18), bottom + dp(12));
            return insets;
        });

        addHeader();
        addHero();
        addHandoffCard();
        addRuntimeCard();
        addHardwareCard();
        addDeviceCard(facts);
        addSafetyCard();
        addTerminalCard();
        return root;
    }

    private void addHeader() {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 0));

        TextView overline = textView("HYPER iOS  ·  DADA", 11f, COL_ORANGE, FONT_MEDIUM);
        overline.setLetterSpacing(0.14f);
        overline.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(overline);
        top.addView(chip("v0.2.2", COL_BLUE));
        page.addView(top);

        TextView title = textView("Hyper iOS", 34f, COL_TEXT, FONT_MEDIUM);
        title.setLetterSpacing(-0.01f);
        title.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 0));
        page.addView(title);

        TextView subtitle = textView(
                "A clean OneOS-style iOS handoff for Xiaomi 15, powered by iDroid's iKernel — no Samsung boot stack, no GSI flashing, no partition writes.",
                13.5f, COL_TEXT_2, FONT);
        subtitle.setLineSpacing(0, 1.15f);
        subtitle.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 16));
        page.addView(subtitle);
    }

    private void addHero() {
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#181D35"), Color.parseColor("#0F1425")});
        background.setCornerRadius(dp(28));
        background.setStroke(dp(1), Color.parseColor("#2A3352"));
        hero.setBackground(background);
        hero.setPadding(dp(14), dp(14), dp(14), dp(16));
        hero.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 14));

        HeroArtworkView art = new HeroArtworkView(this);
        hero.addView(art, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(168)));

        TextView title = textView("iOS on HyperOS", 23f, COL_TEXT, FONT_MEDIUM);
        title.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 4, 14, 4, 0));
        hero.addView(title);

        TextView copy = textView(
                "Port the OneiOS idea to Xiaomi 15 without the Samsung OneOS app or Android GSI boot stack. A OneOS-style handoff runs iDroid's iKernel in a stage folder beside HyperOS; Wi-Fi, mobile data, Bluetooth and the rest bridge to the guest once staged.",
                13f, Color.parseColor("#C3CADB"), FONT);
        copy.setLineSpacing(0, 1.14f);
        copy.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 4, 6, 4, 0));
        hero.addView(copy);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 4, 12, 4, 0));
        chips.addView(chip("Read-only", COL_GREEN));
        LinearLayout.LayoutParams gap1 = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap1.leftMargin = dp(6);
        TextView noFlash = chip("No flashing", COL_BLUE);
        chips.addView(noFlash, gap1);
        stageBadge = chip("Stage pending", COL_AMBER);
        LinearLayout.LayoutParams gap2 = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap2.leftMargin = dp(6);
        chips.addView(stageBadge, gap2);
        hero.addView(chips);

        page.addView(hero);
    }

    private void addHandoffCard() {
        LinearLayout card = newCard();
        addCardHeader(card, "Handoff", "Hosted", COL_BLUE);
        addRow(card, "Device profile", "xiaomi-15-dada · SM8750 · sun", "Target", COL_IOS, false);
        addRow(card, "Runtime", "iKernel (iDroid-based) — not staged", "Pending", COL_AMBER, false);
        addRow(card, "iOS image", "Not downloaded — no Apple files in this repo", "Pending", COL_AMBER, false);
        addRow(card, "Session mode", "iKernel in userspace · no Gunyah, no XNU kernel, no hypervisor", "No flash", COL_GREEN, false);
        addRow(card, "Way back", "Volume Up + Volume Down, with a SIGTERM return hook", "Planned", COL_BLUE, false);
        addRow(card, "Write scope", "Stage-only at /data/local/tmp/hyperios", "Policy", COL_GREEN, true);
        page.addView(card);
    }

    private void addRuntimeCard() {
        LinearLayout card = newCard();
        addCardHeader(card, "Runtime & session", "iKernel", COL_IOS);
        addRow(card, "Stage", "/data/local/tmp/hyperios — bin, runtime, config, image, logs, reports", "Stage only", COL_GREEN, false);
        addRow(card, "iKernel runtime", "Import a Hyper iOS iKernel .tar.gz built from iDroid; verified by manifest + sha256", "Import", COL_BLUE, false);
        addRow(card, "iOS image", "Expected at image/root + image/manifest.json; never bundled", "Pending", COL_AMBER, false);
        addRow(card, "Way back", "SIGTERM to the recorded iKernel PID; side keys are never grabbed", "Safe", COL_BLUE, true);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));

        stageButton = button("Initialize stage", 13f, Color.parseColor("#E6ECF7"),
                rounded(Color.parseColor("#1B2030"), 14, Color.parseColor("#303952"), 1));
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        stageLp.rightMargin = dp(5);
        stageButton.setLayoutParams(stageLp);
        stageButton.setOnClickListener(v -> confirmInitializeStage());
        row.addView(stageButton);

        GradientDrawable importBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#0A84FF"), Color.parseColor("#2E9BFF")});
        importBg.setCornerRadius(dp(14));
        importButton = button("Import runtime", 13f, Color.WHITE, importBg);
        LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        importLp.leftMargin = dp(5);
        importButton.setLayoutParams(importLp);
        importButton.setOnClickListener(v -> pickRuntimePackage());
        row.addView(importButton);
        card.addView(row);

        returnButton = button("Return to HyperOS", 12.5f, COL_ORANGE,
                rounded(Color.parseColor("#1D1813"), 14, Color.parseColor("#4B3825"), 1));
        returnButton.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(40), 0, 8, 0, 8));
        returnButton.setOnClickListener(v -> confirmReturn());
        card.addView(returnButton);

        page.addView(card);
    }

    private void addHardwareCard() {
        LinearLayout card = newCard();
        addCardHeader(card, "Hardware bridges", "Xiaomi 15", COL_ORANGE);
        addRow(card, "Display", "1200×2670 · 120 Hz · DRM/KMS + SDE scanout", "Node found", COL_GREEN, false);
        addRow(card, "GPU", "Adreno 830 v2 · KGSL · Turnip + metal2vulkan", "Node found", COL_GREEN, false);
        addRow(card, "Touch", "Xiaomi_Touch_Input_0 · evdev · event7", "Node found", COL_GREEN, false);
        addRow(card, "Side keys", "gpio-keys · pmic_pwrkey · pmic_resin", "Never grabbed", COL_BLUE, false);
        addRow(card, "Wi-Fi", "wlan0 · cnss_pci · 17CB:110E · /dev/wlan", "Bridge pending", COL_AMBER, false);
        addRow(card, "Mobile data", "rmnet_data0 · QRTR/QMI · AIDL radio slot1/slot2", "Bridge pending", COL_AMBER, false);
        addRow(card, "Bluetooth", "IBluetoothHci AIDL · rfkill bt_power", "Bridge pending", COL_AMBER, false);
        addRow(card, "Audio", "sun-mtp-snd-card · AAudio / TinyALSA", "Bridge pending", COL_AMBER, false);
        addRow(card, "Camera", "ICameraProvider AIDL · 4 video nodes", "Bridge pending", COL_AMBER, false);
        addRow(card, "Sensors & battery", "ISensors AIDL · power_supply battery", "Bridge pending", COL_AMBER, false);
        addRow(card, "Haptics", "qcom-hv-haptics · event6", "Bridge pending", COL_AMBER, true);
        page.addView(card);
    }

    private void addDeviceCard(DeviceFacts f) {
        LinearLayout card = newCard();
        addCardHeader(card, "This device", "Measured", COL_GREEN);
        addRow(card, "Model", f.model + " · " + f.product, null, 0, false);
        addRow(card, "SoC", "Snapdragon 8 Elite · " + f.soc + " · " + f.platform, null, 0, false);
        addRow(card, "CPU", f.cpuSummary + " · Qualcomm Oryon", null, 0, false);
        addRow(card, "GPU", f.gpuModel + " · " + f.gpuClock + " · 64 MiB udmabuf", null, 0, false);
        addRow(card, "Display", f.resolution + " · " + f.refresh + " Hz · " + f.density + " dpi", null, 0, false);
        addRow(card, "Memory", f.memTotal + " RAM · 12 GiB zram swap", null, 0, false);
        addRow(card, "Firmware", "Android " + f.android + " (SDK " + f.sdk + ") · HyperOS " + f.hyperos, null, 0, false);
        addRow(card, "Kernel", f.kernel + " · GKI · 4 KiB pages", null, 0, false);
        addRow(card, "Root & boot", "KernelSU temporary root · " + f.bootState, null, 0, false);
        addRow(card, "Engine target", "iKernel (iDroid-based, userspace) · /dev/udmabuf present", null, 0, false);
        addRow(card, "Upstream", "OneiOS ideas + OneOS-style UI + iDroid iKernel + HakiOS dada facts", null, 0, true);
        page.addView(card);
    }

    private void addSafetyCard() {
        LinearLayout card = newCard(Color.parseColor("#15141A"), Color.parseColor("#4B3825"));
        addCardHeader(card, "Locked-bootloader contract", "Enforced", COL_ORANGE);

        TextView copy = textView(
                "Temporary root can disappear on reboot, so nothing here depends on persistence. Hyper iOS never flashes, remounts or writes /system, /vendor, /odm, /product, boot images or block devices. Every script write stays in the stage folder or app-private storage.",
                12.5f, Color.parseColor("#D8D1C7"), FONT);
        copy.setLineSpacing(0, 1.16f);
        copy.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 4));
        card.addView(copy);

        addRow(card, "No flashing", "No fastboot, Odin, dd or block-device writes anywhere in this tree.", "Rule", COL_AMBER, false);
        addRow(card, "Stage only", "/data/local/tmp/hyperios/{bin,runtime,config,image,logs,reports}.", "Enforced", COL_GREEN, false);
        addRow(card, "No Apple files", "IPSWs, cryptexes and kernelcaches are never committed or bundled.", "Rule", COL_AMBER, false);
        addRow(card, "Way back", "Runtime never grabs side keys; return uses the volume chord plus a SIGTERM backstop.", "Planned", COL_BLUE, true);
        page.addView(card);
    }

    private void addTerminalCard() {
        LinearLayout card = newCard();
        addCardHeader(card, "Terminal", "Read-only", COL_BLUE);

        terminalScroll = new ScrollView(this);
        terminalScroll.setBackground(rounded(Color.parseColor("#0B0D13"), 14, Color.parseColor("#1E2330"), 1));
        terminalScroll.setFillViewport(true);
        terminalScroll.setVerticalScrollBarEnabled(false);
        terminalScroll.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(214), 0, 6, 0, 0));

        terminal = textView("", 10.5f, Color.parseColor("#C7D2E6"), FONT_MONO);
        terminal.setLineSpacing(0, 1.12f);
        terminal.setPadding(dp(12), dp(12), dp(12), dp(12));
        terminal.setTextIsSelectable(true);
        terminalScroll.addView(terminal, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(terminalScroll);

        setTerminal("Hyper iOS 0.2.2\n"
                + "Xiaomi 15 · dada · SM8750\n"
                + "Locked bootloader / temporary root\n\n"
                + "Nothing is running yet.\n"
                + "Initialize the stage, import an iKernel runtime, run the\n"
                + "read-only probe, or check readiness for the switch gate.");

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setLayoutParams(lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 8));

        checkButton = button("Check readiness", 13f, Color.parseColor("#E6ECF7"),
                rounded(Color.parseColor("#1B2030"), 14, Color.parseColor("#303952"), 1));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        leftLp.rightMargin = dp(5);
        checkButton.setLayoutParams(leftLp);
        checkButton.setOnClickListener(v -> onCheckTapped());
        buttons.addView(checkButton);

        GradientDrawable probeBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#0A84FF"), Color.parseColor("#2E9BFF")});
        probeBg.setCornerRadius(dp(14));
        probeButton = button("Run read-only probe", 13f, Color.WHITE, probeBg);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        rightLp.leftMargin = dp(5);
        probeButton.setLayoutParams(rightLp);
        probeButton.setOnClickListener(v -> onProbeTapped());
        buttons.addView(probeButton);

        card.addView(buttons);
        page.addView(card);
    }

    // ------------------------------------------------------------------ behaviour

    private void setTerminal(String text) {
        if (terminal == null) {
            return;
        }
        String shown = text == null ? "" : text;
        if (shown.length() > 14000) {
            shown = "… (trimmed)\n" + shown.substring(shown.length() - 14000);
        }
        terminal.setText(shown);
        terminalScroll.post(() -> terminalScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void setStageBadge(boolean ready) {
        if (stageBadge == null) {
            return;
        }
        int color = ready ? COL_GREEN : COL_AMBER;
        stageBadge.setText(ready ? "STAGE READY" : "STAGE PENDING");
        stageBadge.setTextColor(color);
        stageBadge.setBackground(rounded(withAlpha(color, 0.14f), 999, withAlpha(color, 0.28f), 1));
    }

    private void setBusy(boolean nowBusy, String action) {
        busy = nowBusy;
        if (checkButton != null) {
            checkButton.setEnabled(!nowBusy);
            checkButton.setAlpha(nowBusy ? 0.5f : 1f);
            checkButton.setText("probe".equals(action) && nowBusy ? "Check readiness" : (nowBusy ? "Checking…" : "Check readiness"));
        }
        if (probeButton != null) {
            probeButton.setEnabled(!nowBusy);
            probeButton.setAlpha(nowBusy ? 0.5f : 1f);
            probeButton.setText(nowBusy && "probe".equals(action) ? "Probing…" : "Run read-only probe");
        }
        if (switchButton != null) {
            switchButton.setEnabled(!nowBusy);
            switchButton.setAlpha(nowBusy ? 0.55f : 1f);
        }
        if (stageButton != null) {
            stageButton.setEnabled(!nowBusy);
            stageButton.setAlpha(nowBusy ? 0.5f : 1f);
            stageButton.setText(nowBusy && "stage".equals(action) ? "Initializing…" : "Initialize stage");
        }
        if (importButton != null) {
            importButton.setEnabled(!nowBusy);
            importButton.setAlpha(nowBusy ? 0.5f : 1f);
            importButton.setText(nowBusy && "import".equals(action) ? "Importing…" : "Import runtime");
        }
        if (returnButton != null) {
            returnButton.setEnabled(!nowBusy);
            returnButton.setAlpha(nowBusy ? 0.5f : 1f);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showDialog(String title, String message) {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .create();
        dialog.show();
        android.util.Log.i("HyperIOS", "dialog shown: " + title);
    }

    private void onProbeTapped() {
        if (busy) {
            return;
        }
        setBusy(true, "probe");
        setTerminal("$ sh hyperios-ctl.sh probe\n\nRunning read-only probe…");
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "probe", true, 30);
            ui.post(() -> {
                setBusy(false, "probe");
                String header = "$ sh hyperios-ctl.sh probe\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output + "\n\nSaved: reports/probe-latest.txt");
                toast(result.exitCode == 0 ? "Probe finished" : "Probe failed — see terminal");
            });
        });
    }

    private void onCheckTapped() {
        if (busy) {
            return;
        }
        runCheck(true, false);
    }

    // ------------------------------------------------------------------ stage / runtime / return

    private void confirmInitializeStage() {
        if (busy) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Initialize stage?")
                .setMessage("Creates only these directories under /data/local/tmp/hyperios:\n\n"
                        + "bin, runtime, config, image, logs, reports\n\n"
                        + "No system, vendor, boot or block device is touched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Initialize", (dialog, which) -> runInitializeStage())
                .show();
    }

    private void runInitializeStage() {
        setBusy(true, "stage");
        setTerminal("$ sh hyperios-ctl.sh stage\n\nInitializing stage directories…");
        io.execute(() -> {
            RootShell.Result stageResult = ScriptStore.runScript(this, "stage", true, 20);
            RootShell.Result checkResult = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !checkResult.timedOut && checkResult.exitCode == 0
                    && checkResult.output.contains("verdict=ready");
            ui.post(() -> {
                setBusy(false, "stage");
                String combined = "$ sh hyperios-ctl.sh stage\n"
                        + "(exit " + stageResult.exitCode + ", " + (stageResult.usedRoot ? "root" : "no root") + ")\n\n"
                        + stageResult.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + checkResult.exitCode + ", " + (checkResult.usedRoot ? "root" : "no root") + ")\n\n"
                        + checkResult.output;
                setTerminal(combined);
                setStageBadge(ready);
                showDialog(stageResult.exitCode == 0 ? "Stage initialized" : "Stage initialization failed",
                        stageResult.output + "\n\n--- readiness ---\n" + checkResult.output);
            });
        });
    }

    private void pickRuntimePackage() {
        if (busy) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_RUNTIME);
        } catch (Exception e) {
            showDialog("No document picker", "No system document picker is available: " + e.getMessage());
        }
    }

    private String runtimeDisplayName(Uri uri) {
        String name = null;
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    name = cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
            // Fall back to a generic label.
        }
        return name == null || name.trim().isEmpty() ? "selected package" : name;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_RUNTIME || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        final String name = runtimeDisplayName(uri);
        new AlertDialog.Builder(this)
                .setTitle("Import iKernel runtime?")
                .setMessage("Package: " + name + "\n\n"
                        + "Hyper iOS will copy the selected .tar.gz into app-private storage, verify "
                        + "runtime.manifest and the iKernel sha256, then install it into "
                        + "/data/local/tmp/hyperios/runtime and /data/local/tmp/hyperios/bin/hyperios-launch.\n\n"
                        + "Only the stage folder is written. No system, boot or block device is touched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Import", (dialog, which) -> runRuntimeImport(uri, name))
                .show();
    }

    private void runRuntimeImport(Uri uri, String displayName) {
        setBusy(true, "import");
        setTerminal("Importing " + displayName + "…\n\nCopying selected package into app-private storage.");
        final Uri importUri = uri;
        io.execute(() -> {
            File dest = ScriptStore.importFile(this);
            String copyError = null;
            try (InputStream in = getContentResolver().openInputStream(importUri);
                 OutputStream out = new FileOutputStream(dest)) {
                if (in == null) {
                    throw new IOException("could not open the selected file");
                }
                byte[] buffer = new byte[16384];
                long total = 0;
                int read;
                while ((read = in.read(buffer)) > 0) {
                    total += read;
                    if (total > MAX_RUNTIME_BYTES) {
                        throw new IOException("package exceeds the 256 MiB safety limit");
                    }
                    out.write(buffer, 0, read);
                }
            } catch (Exception e) {
                copyError = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (copyError != null) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                final String message = copyError;
                ui.post(() -> {
                    setBusy(false, "import");
                    setTerminal("Import failed:\n\n" + message);
                    showDialog("Import failed", message);
                });
                return;
            }

            RootShell.Result install = ScriptStore.runScript(
                    this, "install-runtime " + ScriptStore.shellQuote(dest.getAbsolutePath()), true, 120);
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            RootShell.Result check = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !check.timedOut && check.exitCode == 0
                    && check.output.contains("verdict=ready");
            ui.post(() -> {
                setBusy(false, "import");
                String combined = "$ sh hyperios-ctl.sh install-runtime <package>\n"
                        + "(exit " + install.exitCode + ", " + (install.usedRoot ? "root" : "no root") + ")\n\n"
                        + install.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + check.exitCode + ", " + (check.usedRoot ? "root" : "no root") + ")\n\n"
                        + check.output;
                setTerminal(combined);
                setStageBadge(ready);
                showDialog(install.exitCode == 0 ? "Runtime imported" : "Runtime import failed",
                        install.output + "\n\n--- readiness ---\n" + check.output);
            });
        });
    }

    private void confirmReturn() {
        if (busy) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Return to HyperOS?")
                .setMessage("Sends SIGTERM only to the iKernel PID recorded in "
                        + "/data/local/tmp/hyperios/logs/session.pid. If no session is active, nothing happens.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Return", (dialog, which) -> runReturn())
                .show();
    }

    private void runReturn() {
        setBusy(true, "return");
        setTerminal("$ sh hyperios-ctl.sh return\n\nChecking the recorded session pid…");
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "return", true, 15);
            ui.post(() -> {
                setBusy(false, "return");
                String header = "$ sh hyperios-ctl.sh return\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output);
                showDialog("Return to HyperOS", result.output);
            });
        });
    }

    private void onSwitchTapped() {
        if (busy) {
            return;
        }
        runCheck(true, true);
    }

    private void runCheck(boolean showResultDialog, boolean switchIntent) {
        setBusy(true, "check");
        setTerminal("$ sh hyperios-ctl.sh check\n\nChecking device profile, root, stage, runtime and image…");
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !result.timedOut && result.exitCode == 0 && result.output.contains("verdict=ready");
            ui.post(() -> {
                setBusy(false, "check");
                String header = "$ sh hyperios-ctl.sh check\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output);
                setStageBadge(ready);

                if (!showResultDialog) {
                    return;
                }
                String title;
                String body;
                if (switchIntent) {
                    if (ready) {
                        title = "Ready to switch";
                        body = result.output
                                + "\n\nRuntime and image passed preflight. The app does not launch iKernel from "
                                + "the background yet; from Termux run:\n\n"
                                + "su -c 'HYPERIOS_ENABLE_SWITCH=1 sh scripts/hyperios-ctl.sh switch'\n\n"
                                + "Nothing was changed and no system partition is written.";
                    } else {
                        title = "Not ready to switch";
                        body = result.output
                                + "\n\nNothing was changed. Initialize the stage, import the iDroid iKernel runtime "
                                + "and prepare image/root + image/manifest.json first (see docs/architecture.md).";
                    }
                } else {
                    title = ready ? "Stage is ready" : "Readiness check";
                    body = result.output;
                }
                showDialog(title, body);
            });
        });
    }
}
