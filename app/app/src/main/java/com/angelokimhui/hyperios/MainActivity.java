package com.angelokimhui.hyperios;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Hyper iOS: a Material 3 Expressive-style handoff app for the Xiaomi 15 (dada),
 * powered by iDroid's iKernel. Three compact tabs (iOS, Device, Terminal) replace the
 * long single page. No Samsung OneOS boot stack, no GSI flashing, no partition writes.
 */
public class MainActivity extends Activity {
    // Material 3 color roles. Values are loaded from applyPalette() for dark or light theme.
    private int COL_BG;
    private int COL_SURFACE;
    private int COL_SURFACE_HIGH;
    private int COL_SURFACE_HIGHEST;
    private int COL_OUTLINE_VARIANT;
    private int COL_ON_SURFACE;
    private int COL_ON_SURFACE_VARIANT;
    private int COL_ON_SURFACE_MUTED;
    private int COL_PRIMARY;
    private int COL_ON_PRIMARY;
    private int COL_PRIMARY_CONTAINER;
    private int COL_ON_PRIMARY_CONTAINER;
    private int COL_SECONDARY_CONTAINER;
    private int COL_ON_SECONDARY_CONTAINER;
    private int COL_TERTIARY;
    private int COL_TERTIARY_CONTAINER;
    private int COL_ON_TERTIARY_CONTAINER;
    private int COL_GREEN;
    private int COL_AMBER;
    private int COL_ORANGE;
    private int COL_ERROR;
    private int COL_FIELD_BG;
    private int COL_RIPPLE;
    private int COL_HERO_TEXT;
    private int COL_HERO_SUB;
    private int COL_HERO_GREEN;
    private int COL_HERO_AMBER;

    private static final int COL_TERMINAL_BG = Color.parseColor("#080C11");
    private static final int COL_TERMINAL_TEXT = Color.parseColor("#C9D6EA");
    private static final int COL_TERMINAL_STROKE = Color.parseColor("#303B49");

    private static final String FONT = "sans-serif";
    private static final String FONT_MEDIUM = "sans-serif-medium";
    private static final String FONT_HEAVY = "sans-serif-black";
    private static final String FONT_MONO = "monospace";

    private static final String PREFS_APP = "hyper_ios_prefs";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_TAB = "last_tab";
    private static final int TAB_IOS = 0;
    private static final int TAB_DEVICE = 1;
    private static final int TAB_LOGS = 2;
    private static final int TAB_SETTINGS = 3;
    private static final int REQUEST_RUNTIME = 4102;
    private static final long MAX_RUNTIME_BYTES = 256L * 1024L * 1024L;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService aux = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean sessionRunning;

    private FrameLayout contentHost;
    private ScrollView iosScroll;
    private ScrollView deviceScroll;
    private ScrollView terminalScroll;
    private ScrollView terminalOutputScroll;
    private ScrollView settingsScroll;
    private LinearLayout iosPage;
    private LinearLayout devicePage;
    private LinearLayout terminalPage;
    private LinearLayout settingsPage;
    private LinearLayout bottomNav;
    private final NavItem[] navItems = new NavItem[4];
    private int currentTab = 0;

    private TextView terminal;
    private TextView stageBadge;
    private TextView ipswStatus;
    private ProgressBar ipswProgress;
    private Button switchButton;
    private Button checkButton;
    private Button ipswButton;
    private Button ipswSecondary;
    private Button initButton;
    private Button resetButton;
    private Button runtimeButton;
    private Button stageButton;
    private Button importButton;
    private Button probeButton;
    private Button returnButton;

    // Settings / integration config
    private String themeMode = "system";
    private boolean darkTheme = true;
    private final LinkedHashMap<String, EditText> configFields = new LinkedHashMap<>();
    private Segmented segDynamicIsland;
    private Segmented segHomeCores;
    private Segmented segTakeover;
    private Segmented segTheme;
    private TextView configStatus;
    private Button saveConfigButton;
    private Button reloadConfigButton;
    private boolean configLoaded;
    private boolean configLoading;

    private static final class Segmented {
        final String[] values;
        final Button[] buttons;
        String selected;

        Segmented(String[] values, Button[] buttons, String selected) {
            this.values = values;
            this.buttons = buttons;
            this.selected = selected;
        }
    }

    private boolean actionBusy;
    private boolean resumed;
    private boolean destroyed;

    // IPSW state machine: checking / none / downloading / verifying / ready / incomplete / invalid / error
    private String ipswState = "checking";
    private String ipswMessage = "Checking Downloads…";
    private Uri ipswUri;
    private long ipswDownloaded;
    private long ipswTotal = IpswManager.SIZE_BYTES;
    private long downloadId = -1;
    private boolean verifying;
    private int verifyToken;
    private long lastPollBytes;
    private long lastPollTime;
    private double ipswSpeed;
    private boolean ipswRootProbeInFlight;
    private int ipswRootProbeToken;

    private static final class NavItem {
        final FrameLayout pill;
        final ImageView icon;
        final TextView label;

        NavItem(FrameLayout pill, ImageView icon, TextView label) {
            this.pill = pill;
            this.icon = icon;
            this.label = label;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences prefs = getSharedPreferences(PREFS_APP, MODE_PRIVATE);
        themeMode = prefs.getString(KEY_THEME, "system");
        if (!"light".equals(themeMode) && !"dark".equals(themeMode) && !"system".equals(themeMode)) {
            themeMode = "system";
        }
        darkTheme = resolveDarkTheme(themeMode);
        applyPalette(darkTheme);
        DeviceFacts facts = DeviceFacts.collect(this);
        setContentView(buildRoot(facts));
        configureWindow();

        String last = ScriptStore.readReport(this, "probe-latest.txt");
        if (!last.isEmpty()) {
            setTerminal("$ sh hyperios-ctl.sh probe\n\n" + last);
        } else {
            setTerminal("Hyper iOS 0.5.1\n"
                    + "Xiaomi 15 · dada · SM8750\n"
                    + "Locked bootloader / temporary root\n\n"
                    + "Nothing is running yet.\n"
                    + "Download the IPSW, get the latest iKernel, or run a read-only probe.");
        }
    }

    private boolean resolveDarkTheme(String mode) {
        if ("light".equals(mode)) {
            return false;
        }
        if ("dark".equals(mode)) {
            return true;
        }
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    private void applyPalette(boolean dark) {
        COL_HERO_TEXT = Color.WHITE;
        COL_HERO_SUB = Color.parseColor("#D3E0F2");
        COL_HERO_GREEN = Color.parseColor("#8BDBA0");
        COL_HERO_AMBER = Color.parseColor("#F5C26B");
        if (dark) {
            COL_BG = Color.parseColor("#0C1015");
            COL_SURFACE = Color.parseColor("#131920");
            COL_SURFACE_HIGH = Color.parseColor("#1B232D");
            COL_SURFACE_HIGHEST = Color.parseColor("#26303D");
            COL_OUTLINE_VARIANT = Color.parseColor("#303B49");
            COL_ON_SURFACE = Color.parseColor("#E7ECF3");
            COL_ON_SURFACE_VARIANT = Color.parseColor("#A9B4C4");
            COL_ON_SURFACE_MUTED = Color.parseColor("#7C8798");
            COL_PRIMARY = Color.parseColor("#A8C7FA");
            COL_ON_PRIMARY = Color.parseColor("#0B2E5B");
            COL_PRIMARY_CONTAINER = Color.parseColor("#16406F");
            COL_ON_PRIMARY_CONTAINER = Color.parseColor("#D6E4FF");
            COL_SECONDARY_CONTAINER = Color.parseColor("#27384D");
            COL_ON_SECONDARY_CONTAINER = Color.parseColor("#D3E2F7");
            COL_TERTIARY = Color.parseColor("#FFB68E");
            COL_TERTIARY_CONTAINER = Color.parseColor("#5A2C12");
            COL_ON_TERTIARY_CONTAINER = Color.parseColor("#FFDBC8");
            COL_GREEN = Color.parseColor("#8BDBA0");
            COL_AMBER = Color.parseColor("#F5C26B");
            COL_ORANGE = Color.parseColor("#FFB68E");
            COL_ERROR = Color.parseColor("#FFB4AB");
            COL_FIELD_BG = Color.parseColor("#1B232D");
            COL_RIPPLE = 0x33FFFFFF;
        } else {
            COL_BG = Color.parseColor("#F1F4FA");
            COL_SURFACE = Color.parseColor("#FFFFFF");
            COL_SURFACE_HIGH = Color.parseColor("#E7EDF6");
            COL_SURFACE_HIGHEST = Color.parseColor("#D7E1EF");
            COL_OUTLINE_VARIANT = Color.parseColor("#C0CBDA");
            COL_ON_SURFACE = Color.parseColor("#121820");
            COL_ON_SURFACE_VARIANT = Color.parseColor("#45505F");
            COL_ON_SURFACE_MUTED = Color.parseColor("#687485");
            COL_PRIMARY = Color.parseColor("#0B57D0");
            COL_ON_PRIMARY = Color.WHITE;
            COL_PRIMARY_CONTAINER = Color.parseColor("#D3E3FD");
            COL_ON_PRIMARY_CONTAINER = Color.parseColor("#041E49");
            COL_SECONDARY_CONTAINER = Color.parseColor("#DCE7F8");
            COL_ON_SECONDARY_CONTAINER = Color.parseColor("#1A2B42");
            COL_TERTIARY = Color.parseColor("#9A4600");
            COL_TERTIARY_CONTAINER = Color.parseColor("#FFDBC8");
            COL_ON_TERTIARY_CONTAINER = Color.parseColor("#3A1500");
            COL_GREEN = Color.parseColor("#1E7A3C");
            COL_AMBER = Color.parseColor("#8A5A00");
            COL_ORANGE = Color.parseColor("#A23F00");
            COL_ERROR = Color.parseColor("#BA1A1A");
            COL_FIELD_BG = Color.parseColor("#EAF0F8");
            COL_RIPPLE = 0x22000000;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (downloadId < 0) {
            downloadId = IpswManager.savedDownloadId(this);
        }
        refreshIpswState(false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(pollDownloadRunnable);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        sessionRunning = false;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        aux.shutdownNow();
    }

    // ------------------------------------------------------------------ window

    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }
        window.setBackgroundDrawable(new ColorDrawable(COL_BG));
        View decor = window.getDecorView();
        if (decor == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = decor.getWindowInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(darkTheme ? 0 : mask, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!darkTheme) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            //noinspection deprecation
            decor.setSystemUiVisibility(flags);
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
        view.setLineSpacing(0, 1.1f);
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

    private GradientDrawable gradient(int[] colors, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private Drawable ripple(GradientDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(COL_RIPPLE), content, null);
    }

    private int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color));
    }

    private LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private LinearLayout.LayoutParams margins(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private TextView chip(String label, int color) {
        TextView view = textView(label.toUpperCase(Locale.US), 9.5f, color, FONT_MEDIUM);
        view.setLetterSpacing(0.06f);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(9), dp(4), dp(9), dp(4));
        view.setBackground(rounded(withAlpha(color, 0.16f), 999, 0, 0));
        view.setSingleLine(true);
        return view;
    }

    private Button button(String label, float sizeSp, int textColor, GradientDrawable background) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        button.setTextColor(textColor);
        button.setTypeface(Typeface.create(FONT_MEDIUM, Typeface.NORMAL));
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setBackground(ripple(background));
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setStateListAnimator(null);
        return button;
    }

    private Button filledButton(String label) {
        return button(label, 13.5f, COL_ON_PRIMARY, rounded(COL_PRIMARY, 999, 0, 0));
    }

    private Button tonalButton(String label) {
        return button(label, 13.5f, COL_ON_SECONDARY_CONTAINER, rounded(COL_SECONDARY_CONTAINER, 999, 0, 0));
    }

    private Button tertiaryButton(String label) {
        return button(label, 13f, COL_ON_TERTIARY_CONTAINER, rounded(COL_TERTIARY_CONTAINER, 999, 0, 0));
    }

    private Button textButton(String label) {
        return button(label, 12.5f, COL_PRIMARY, rounded(Color.TRANSPARENT, 999, 0, 0));
    }

    private EditText fieldEdit(String hint) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        edit.setTextColor(COL_ON_SURFACE);
        edit.setHintTextColor(COL_ON_SURFACE_MUTED);
        edit.setTypeface(Typeface.create(FONT_MONO, Typeface.NORMAL));
        edit.setBackground(rounded(COL_FIELD_BG, 14, 0, 0));
        edit.setPadding(dp(14), dp(11), dp(14), dp(11));
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setSelectAllOnFocus(true);
        edit.setMinHeight(dp(48));
        return edit;
    }

    private void addSettingField(LinearLayout card, String label, String key, String hint) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0));
        group.addView(textView(label, 11.5f, COL_ON_SURFACE_VARIANT, FONT));
        EditText edit = fieldEdit(hint);
        edit.setTag(key);
        LinearLayout.LayoutParams fieldLp = margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 0);
        group.addView(edit, fieldLp);
        configFields.put(key, edit);
        card.addView(group);
    }

    private void addSettingSegment(LinearLayout card, String label, String helper) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));
        group.addView(textView(label, 11.5f, COL_ON_SURFACE_VARIANT, FONT));
        TextView helperView = textView(helper, 11f, COL_ON_SURFACE_MUTED, FONT);
        group.addView(helperView, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        group.setTag("segment-host");
        card.addView(group);
    }

    private Segmented makeSegmented(String[] labels, String[] values, String initial, Consumer<String> onChange) {
        Button[] buttons = new Button[labels.length];
        Segmented seg = new Segmented(values, buttons, initial);
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            Button b = button(labels[i], 12.5f, COL_ON_SURFACE_VARIANT, rounded(COL_SURFACE_HIGH, 999, 0, 0));
            b.setOnClickListener(v -> selectSegmented(seg, values[index], onChange));
            buttons[i] = b;
        }
        styleSegmented(seg);
        return seg;
    }

    private void selectSegmented(Segmented seg, String value, Consumer<String> onChange) {
        seg.selected = value;
        styleSegmented(seg);
        if (onChange != null) {
            onChange.accept(value);
        }
    }

    private void styleSegmented(Segmented seg) {
        for (int i = 0; i < seg.buttons.length; i++) {
            boolean selected = seg.values[i].equals(seg.selected);
            Button b = seg.buttons[i];
            if (selected) {
                b.setBackground(ripple(rounded(COL_PRIMARY, 999, 0, 0)));
                b.setTextColor(COL_ON_PRIMARY);
            } else {
                b.setBackground(ripple(rounded(COL_SURFACE_HIGH, 999, 0, 0)));
                b.setTextColor(COL_ON_SURFACE_VARIANT);
            }
        }
    }

    private void addSegmentedRow(LinearLayout parent, Segmented seg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0));
        for (int i = 0; i < seg.buttons.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            if (i > 0) {
                lp.leftMargin = dp(6);
            }
            View parentView = (View) seg.buttons[i].getParent();
            if (parentView instanceof ViewGroup) {
                ((ViewGroup) parentView).removeView(seg.buttons[i]);
            }
            row.addView(seg.buttons[i], lp);
        }
        parent.addView(row);
    }

    private LinearLayout card(int fill) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(fill, 28, 0, 0));
        card.setPadding(dp(18), dp(16), dp(18), dp(14));
        card.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));
        return card;
    }

    private void cardHeader(LinearLayout card, String title, String badge, int badgeColor) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 4));

        TextView titleView = textView(title, 15.5f, COL_ON_SURFACE, FONT_MEDIUM);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(titleView);
        if (badge != null) {
            header.addView(chip(badge, badgeColor));
        }
        card.addView(header);
    }

    private void cardDivider(LinearLayout card) {
        View divider = new View(this);
        divider.setBackgroundColor(withAlpha(COL_OUTLINE_VARIANT, 0.55f));
        card.addView(divider, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private void row(LinearLayout card, String label, String value, String badge, int badgeColor, boolean last) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        left.addView(textView(label, 11.5f, COL_ON_SURFACE_MUTED, FONT));
        TextView valueView = textView(value, 13.5f, COL_ON_SURFACE, FONT);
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
            cardDivider(card);
        }
    }

    private ScrollView makeScroll() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVisibility(View.GONE);
        return scroll;
    }

    private LinearLayout makePage(ScrollView scroll) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(12), dp(18), dp(24));
        scroll.addView(page, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return page;
    }

    // ------------------------------------------------------------------ root layout

    private View buildRoot(DeviceFacts facts) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COL_BG);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        contentHost = new FrameLayout(this);
        iosScroll = makeScroll();
        deviceScroll = makeScroll();
        terminalScroll = makeScroll();
        settingsScroll = makeScroll();
        iosPage = makePage(iosScroll);
        devicePage = makePage(deviceScroll);
        terminalPage = makePage(terminalScroll);
        settingsPage = makePage(settingsScroll);
        contentHost.addView(iosScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(deviceScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(terminalScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(settingsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        column.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bottomNav = buildBottomNav();
        column.addView(bottomNav, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
            int left = dp(18);
            int pageTop = top + dp(14);
            iosPage.setPadding(left, pageTop, left, dp(24));
            devicePage.setPadding(left, pageTop, left, dp(24));
            terminalPage.setPadding(left, pageTop, left, dp(24));
            settingsPage.setPadding(left, pageTop, left, dp(24));
            bottomNav.setPadding(dp(12), dp(10), dp(12), bottom + dp(10));
            return insets;
        });

        buildIosPage(facts);
        buildDevicePage(facts);
        buildTerminalPage();
        buildSettingsPage();
        int savedTab = getSharedPreferences(PREFS_APP, MODE_PRIVATE).getInt(KEY_TAB, 0);
        if (savedTab < 0 || savedTab > TAB_SETTINGS) {
            savedTab = 0;
        }
        showTab(savedTab, false);
        root.requestApplyInsets();
        return root;
    }

    private LinearLayout buildBottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(COL_SURFACE);
        float r = dp(28);
        background.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        nav.setBackground(background);
        nav.setPadding(dp(12), dp(10), dp(12), dp(10));

        String[] labels = {"iOS", "Device", "Logs", "Settings"};
        int[] icons = {R.drawable.ic_nav_ios, R.drawable.ic_nav_device, R.drawable.ic_nav_terminal, R.drawable.ic_nav_settings};
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(2), 0, dp(2));

            FrameLayout pill = new FrameLayout(this);
            pill.setLayoutParams(new LinearLayout.LayoutParams(dp(60), dp(32)));
            ImageView icon = new ImageView(this);
            icon.setImageResource(icons[i]);
            pill.addView(icon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));

            TextView label = textView(labels[i], 11f, COL_ON_SURFACE_VARIANT, FONT_MEDIUM);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.topMargin = dp(2);
            item.addView(pill);
            item.addView(label, labelLp);
            item.setOnClickListener(v -> showTab(index, true));
            nav.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            navItems[i] = new NavItem(pill, icon, label);
        }
        return nav;
    }

    private void showTab(int index, boolean animate) {
        ScrollView[] scrolls = {iosScroll, deviceScroll, terminalScroll, settingsScroll};
        if (index < 0 || index >= scrolls.length) {
            return;
        }
        for (int i = 0; i < scrolls.length; i++) {
            scrolls[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            NavItem item = navItems[i];
            boolean selected = i == index;
            item.pill.setBackground(rounded(selected ? COL_PRIMARY_CONTAINER : Color.TRANSPARENT, 999, 0, 0));
            item.icon.setColorFilter(selected ? COL_ON_PRIMARY_CONTAINER : COL_ON_SURFACE_VARIANT);
            item.label.setTextColor(selected ? COL_ON_SURFACE : COL_ON_SURFACE_VARIANT);
            item.label.setTypeface(Typeface.create(selected ? FONT_MEDIUM : FONT, Typeface.NORMAL));
        }
        currentTab = index;
        getSharedPreferences(PREFS_APP, MODE_PRIVATE).edit().putInt(KEY_TAB, index).apply();
        if (index == TAB_SETTINGS && !configLoaded && !configLoading) {
            loadIntegrationConfig();
        }
        if (animate) {
            View target = scrolls[index];
            target.setAlpha(0f);
            target.setTranslationY(dp(10));
            target.animate().alpha(1f).translationY(0f).setDuration(170).start();
        }
    }

    // ------------------------------------------------------------------ iOS tab

    private void addTabHeader(LinearLayout page, String overline, String trailing, int trailingColor,
                              String title, String subtitle) {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));

        TextView over = textView(overline, 11f, COL_ORANGE, FONT_MEDIUM);
        over.setLetterSpacing(0.12f);
        over.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(over);
        top.addView(chip(trailing, trailingColor));
        page.addView(top);

        TextView titleView = textView(title, 36f, COL_ON_SURFACE, FONT_HEAVY);
        titleView.setLetterSpacing(-0.02f);
        titleView.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 0));
        page.addView(titleView);

        TextView subtitleView = textView(subtitle, 13f, COL_ON_SURFACE_VARIANT, FONT);
        subtitleView.setLineSpacing(0, 1.12f);
        subtitleView.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 14));
        page.addView(subtitleView);
    }

    private void buildIosPage(DeviceFacts f) {
        addTabHeader(iosPage, "HYPER iOS  ·  DADA", "v0.5.1", COL_PRIMARY,
                "Hyper iOS", "OneOS-style handoff · iDroid iKernel");

        // Expressive hero: compact, tonal gradient, small artwork beside the title.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(gradient(new int[]{
                Color.parseColor("#234C7D"), Color.parseColor("#172A41"), Color.parseColor("#111823")
        }, 32));
        hero.setPadding(dp(16), dp(16), dp(16), dp(14));
        hero.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView heroTitle = textView("iOS on\nHyperOS", 25f, COL_HERO_TEXT, FONT_HEAVY);
        heroTitle.setLineSpacing(0, 0.95f);
        left.addView(heroTitle);

        TextView heroSub = textView(
                "Stage-only iKernel beside HyperOS. Wi-Fi, data, Bluetooth and more once bridged.",
                11.5f, COL_HERO_SUB, FONT);
        heroSub.setLineSpacing(0, 1.12f);
        left.addView(heroSub, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 0));
        inner.addView(left);

        HeroArtworkView art = new HeroArtworkView(this);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(118), dp(122));
        artLp.leftMargin = dp(8);
        inner.addView(art, artLp);
        hero.addView(inner);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));
        stageBadge = chip("Stage pending", COL_AMBER);
        chips.addView(stageBadge);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = dp(6);
        chips.addView(chip("No flash", COL_GREEN), gap);
        hero.addView(chips);
        iosPage.addView(hero);

        // Primary actions: filled + tonal pills.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));
        switchButton = filledButton("Switch to iOS");
        LinearLayout.LayoutParams switchLp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        switchLp.rightMargin = dp(5);
        switchButton.setLayoutParams(switchLp);
        switchButton.setOnClickListener(v -> onSwitchTapped());
        actions.addView(switchButton);
        checkButton = tonalButton("Check");
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        checkLp.leftMargin = dp(5);
        checkButton.setLayoutParams(checkLp);
        checkButton.setOnClickListener(v -> onCheckTapped());
        actions.addView(checkButton);
        iosPage.addView(actions);

        // IPSW download card.
        LinearLayout ipsw = card(COL_SURFACE);
        cardHeader(ipsw, "iOS firmware", "iPhone 14", COL_TERTIARY);
        TextView ipswName = textView("iOS " + IpswManager.VERSION + " · " + IpswManager.BUILD,
                17f, COL_ON_SURFACE, FONT_MEDIUM);
        ipswName.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        ipsw.addView(ipswName);
        TextView ipswSub = textView(
                "10.6 GiB · saved in your normal Download folder · reused on reset",
                12f, COL_ON_SURFACE_VARIANT, FONT);
        ipswSub.setLineSpacing(0, 1.1f);
        ipswSub.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        ipsw.addView(ipswSub);

        ipswProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ipswProgress.setMax(1000);
        ipswProgress.setProgressTintList(ColorStateList.valueOf(COL_PRIMARY));
        ipswProgress.setProgressBackgroundTintList(ColorStateList.valueOf(COL_SURFACE_HIGHEST));
        ipswProgress.setIndeterminate(false);
        ipswProgress.setVisibility(View.GONE);
        ipsw.addView(ipswProgress, margins(ViewGroup.LayoutParams.MATCH_PARENT, dp(8), 0, 12, 0, 0));

        ipswStatus = textView(ipswMessage, 12.5f, COL_ON_SURFACE_VARIANT, FONT);
        ipswStatus.setLineSpacing(0, 1.12f);
        ipsw.addView(ipswStatus, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0));

        LinearLayout ipswRow = new LinearLayout(this);
        ipswRow.setOrientation(LinearLayout.HORIZONTAL);
        ipswRow.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));
        ipswButton = filledButton("Download IPSW");
        LinearLayout.LayoutParams ipswLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        ipswLp.rightMargin = dp(5);
        ipswButton.setLayoutParams(ipswLp);
        ipswButton.setOnClickListener(v -> onIpswPrimary());
        ipswRow.addView(ipswButton);
        ipswSecondary = tonalButton("Open Downloads");
        LinearLayout.LayoutParams ipswSecLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        ipswSecLp.leftMargin = dp(5);
        ipswSecondary.setLayoutParams(ipswSecLp);
        ipswSecondary.setOnClickListener(v -> onIpswSecondary());
        ipswRow.addView(ipswSecondary);
        ipsw.addView(ipswRow);

        // Spacing only (no divider): a full-width line directly under the pill buttons
        // read like an offset underline for the left button.
        TextView installLabel = textView("Installation", 12f, COL_ON_SURFACE_VARIANT, FONT);
        installLabel.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 18, 0, 0));
        ipsw.addView(installLabel);
        TextView installHint = textView(
                "Build image/root from the cached IPSW with iDroid fwprep. Run once before Switch; Reset rebuilds it.",
                12f, COL_ON_SURFACE_VARIANT, FONT);
        installHint.setLineSpacing(0, 1.1f);
        installHint.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        ipsw.addView(installHint);
        LinearLayout initRow = new LinearLayout(this);
        initRow.setOrientation(LinearLayout.HORIZONTAL);
        initRow.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));
        initButton = filledButton("Initialize iOS");
        LinearLayout.LayoutParams initLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        initLp.rightMargin = dp(5);
        initButton.setLayoutParams(initLp);
        initButton.setOnClickListener(v -> confirmInitImage(false));
        initRow.addView(initButton);
        resetButton = tonalButton("Reset");
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        resetLp.leftMargin = dp(5);
        resetButton.setLayoutParams(resetLp);
        resetButton.setOnClickListener(v -> confirmInitImage(true));
        initRow.addView(resetButton);
        ipsw.addView(initRow);
        iosPage.addView(ipsw);

        // Runtime card: fetch the latest iKernel release from GitHub, or import a local file.
        LinearLayout runtime = card(COL_SURFACE);
        cardHeader(runtime, "Runtime", "iKernel", COL_PRIMARY);
        TextView rtName = textView("iDroid iKernel", 17f, COL_ON_SURFACE, FONT_MEDIUM);
        rtName.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        runtime.addView(rtName);
        TextView rtSub = textView(
                "Fetch the latest runtime-ikernel-* release from this repo, validate it, and stage it at /data/local/tmp/hyperios.",
                12f, COL_ON_SURFACE_VARIANT, FONT);
        rtSub.setLineSpacing(0, 1.1f);
        rtSub.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        runtime.addView(rtSub);

        LinearLayout rtRow = new LinearLayout(this);
        rtRow.setOrientation(LinearLayout.HORIZONTAL);
        rtRow.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));
        runtimeButton = filledButton("Get latest iKernel");
        LinearLayout.LayoutParams runtimeLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        runtimeLp.rightMargin = dp(5);
        runtimeButton.setLayoutParams(runtimeLp);
        runtimeButton.setOnClickListener(v -> confirmGetLatestRuntime());
        rtRow.addView(runtimeButton);
        stageButton = tonalButton("Initialize stage");
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        stageLp.leftMargin = dp(5);
        stageButton.setLayoutParams(stageLp);
        stageButton.setOnClickListener(v -> confirmInitializeStage());
        rtRow.addView(stageButton);
        runtime.addView(rtRow);

        importButton = textButton("Import runtime file (.tar.gz)");
        LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        importLp.topMargin = dp(4);
        importButton.setLayoutParams(importLp);
        importButton.setOnClickListener(v -> pickRuntimePackage());
        runtime.addView(importButton);

        TextView rtNote = textView("Stage-only · never flashes or writes partitions", 11f, COL_ON_SURFACE_MUTED, FONT);
        runtime.addView(rtNote, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        iosPage.addView(runtime);
        updateIpswUi();
    }

    // ------------------------------------------------------------------ Device tab

    private void buildDevicePage(DeviceFacts f) {
        addTabHeader(devicePage, "XIAOMI 15  ·  SM8750", "Measured", COL_GREEN,
                "Device", "Probed read-only on this phone · 2026-12-26");

        LinearLayout device = card(COL_SURFACE);
        cardHeader(device, "This device", "dada", COL_PRIMARY);
        row(device, "Model", f.model + " · " + f.product, null, 0, false);
        row(device, "SoC", "Snapdragon 8 Elite · " + f.soc + " · " + f.platform, null, 0, false);
        row(device, "CPU", f.cpuSummary + " · Qualcomm Oryon", null, 0, false);
        row(device, "GPU", f.gpuModel + " · " + f.gpuClock + " · 64 MiB udmabuf", null, 0, false);
        row(device, "Display", f.resolution + " · " + f.refresh + " Hz · " + f.density + " dpi", null, 0, false);
        row(device, "Memory", f.memTotal + " RAM · 12 GiB zram swap", null, 0, false);
        row(device, "Firmware", "Android " + f.android + " · HyperOS " + f.hyperos, null, 0, false);
        row(device, "Kernel", f.kernel + " · GKI · 4 KiB pages", null, 0, false);
        row(device, "Root & boot", "KernelSU temporary root · " + f.bootState, null, 0, false);
        row(device, "Engine", "iKernel (iDroid-based) · userspace only", null, 0, true);
        devicePage.addView(device);

        LinearLayout bridges = card(COL_SURFACE);
        cardHeader(bridges, "Hardware bridges", "Xiaomi 15", COL_ORANGE);
        row(bridges, "Display & touch", "1200×2670@120 · Xiaomi_Touch_Input_0 · keys never grabbed", "Found", COL_GREEN, false);
        row(bridges, "GPU", "Adreno 830 v2 · /dev/kgsl-3d0 · /dev/udmabuf", "Found", COL_GREEN, false);
        row(bridges, "Wi-Fi", "wlan0 · IDWF/IDWS · network-v4/dns · idroid-dns", "Takeover", COL_GREEN, false);
        row(bridges, "Mobile data", "rmnet · network-v4/dns · IDCL dual-SIM status", "Takeover", COL_GREEN, false);
        row(bridges, "Sound", "sun-mtp-snd-card · AAudio IDAU/IDVL", "Takeover", COL_GREEN, false);
        row(bridges, "Camera", "Camera2 NDK · NV12 provider · zoom/flash", "Takeover", COL_GREEN, false);
        row(bridges, "Bluetooth", "cnss_pci · IBluetoothHci", "Pending", COL_AMBER, false);
        row(bridges, "Sensors, power & haptics", "ISensors · qcom-hv-haptics · battery", "Pending", COL_AMBER, true);
        TextView note = textView("A node or HAL service is not proof of a working bridge.", 11f, COL_ON_SURFACE_MUTED, FONT);
        bridges.addView(note, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 2));
        devicePage.addView(bridges);
    }

    // ------------------------------------------------------------------ Terminal tab

    private void buildTerminalPage() {
        addTabHeader(terminalPage, "OUTPUT  ·  READ-ONLY", "Logs", COL_PRIMARY,
                "Logs", "Check, probe, runtime and initialization output appears here.");

        LinearLayout card = card(COL_SURFACE);
        cardHeader(card, "Output", null, 0);

        terminalOutputScroll = new ScrollView(this);
        terminalOutputScroll.setBackground(rounded(COL_TERMINAL_BG, 18, COL_TERMINAL_STROKE, 1));
        terminalOutputScroll.setFillViewport(true);
        terminalOutputScroll.setNestedScrollingEnabled(true);
        terminalOutputScroll.setVerticalScrollBarEnabled(true);
        terminalOutputScroll.setScrollbarFadingEnabled(false);
        terminalOutputScroll.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, dp(360), 0, 6, 0, 0));
        // Let the log box scroll itself instead of the outer page stealing vertical drags.
        terminalOutputScroll.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            return false;
        });

        terminal = textView("", 11f, COL_TERMINAL_TEXT, FONT_MONO);
        terminal.setLineSpacing(0, 1.1f);
        terminal.setPadding(dp(14), dp(14), dp(14), dp(14));
        terminal.setTextIsSelectable(true);
        terminalOutputScroll.addView(terminal, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(terminalOutputScroll);

        setTerminal("Hyper iOS 0.5.1\n"
                + "Xiaomi 15 · dada · SM8750\n"
                + "Locked bootloader / temporary root\n\n"
                + "Nothing is running yet.\n"
                + "Download the IPSW, get the latest iKernel, or run a read-only probe.");

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));
        probeButton = filledButton("Run probe");
        LinearLayout.LayoutParams probeLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        probeLp.rightMargin = dp(5);
        probeButton.setLayoutParams(probeLp);
        probeButton.setOnClickListener(v -> onProbeTapped());
        buttons.addView(probeButton);
        returnButton = tertiaryButton("Return to HyperOS");
        LinearLayout.LayoutParams returnLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        returnLp.leftMargin = dp(5);
        returnButton.setLayoutParams(returnLp);
        returnButton.setOnClickListener(v -> confirmReturn());
        buttons.addView(returnButton);
        card.addView(buttons);
        terminalPage.addView(card);

        LinearLayout safety = new LinearLayout(this);
        safety.setOrientation(LinearLayout.VERTICAL);
        safety.setBackground(rounded(COL_SURFACE, 24, 0, 0));
        safety.setPadding(dp(16), dp(14), dp(16), dp(14));
        safety.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));
        safety.addView(textView("Locked-bootloader safety", 14f, COL_ON_SURFACE, FONT_MEDIUM));
        TextView safetyText = textView(
                "No flashing, remounts or partition writes. Side keys are never grabbed. Hosted Return sends SIGTERM only to a verified recorded iKernel PID. Takeover temporarily stops/starts HyperOS userspace services for the session and reboots as a last-resort restore. The IPSW stays in Downloads for resets.",
                12f, COL_ON_SURFACE_VARIANT, FONT);
        safetyText.setLineSpacing(0, 1.12f);
        safety.addView(safetyText, margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 0));
        terminalPage.addView(safety);
    }

    // ------------------------------------------------------------------ Settings tab

    private void buildSettingsPage() {
        addTabHeader(settingsPage, "PREFERENCES  ·  LOCAL", "Stage only", COL_PRIMARY,
                "Settings", "Theme and iKernel integration switches. Saved only inside the stage.");

        LinearLayout theme = card(COL_SURFACE);
        cardHeader(theme, "Theme", "M3 Expressive", COL_PRIMARY);
        addSettingSegment(theme, "Appearance", "System follows HyperOS light/dark mode; Light is white.");
        segTheme = makeSegmented(new String[]{"System", "Light", "Dark"},
                new String[]{"system", "light", "dark"}, themeMode, value -> {
                    if (value.equals(themeMode)) {
                        return;
                    }
                    getSharedPreferences(PREFS_APP, MODE_PRIVATE).edit().putString(KEY_THEME, value).apply();
                    themeMode = value;
                    recreate();
                });
        addSegmentedRow(theme, segTheme);
        settingsPage.addView(theme);

        LinearLayout display = card(COL_SURFACE);
        cardHeader(display, "Display & timing", "ikernel.conf", COL_TERTIARY);
        addSettingField(display, "Phone display", "phone_display", "1170x2604@3");
        addSettingField(display, "Panel", "panel", "1200x2670@520");
        addSettingField(display, "Refresh (Hz)", "refresh", "120");
        addSettingField(display, "Touch rotation (deg)", "touch_rotate", "0");
        addSettingSegment(display, "Dynamic Island", "activities = only when active; always = always on");
        segDynamicIsland = makeSegmented(new String[]{"activities", "always"},
                new String[]{"activities", "always"}, "activities", null);
        addSegmentedRow(display, segDynamicIsland);
        addSettingSegment(display, "Home cores", "Pass --home-cores to iKernel");
        segHomeCores = makeSegmented(new String[]{"On", "Off"},
                new String[]{"1", "0"}, "1", null);
        addSegmentedRow(display, segHomeCores);
        settingsPage.addView(display);

        LinearLayout runtime = card(COL_SURFACE);
        cardHeader(runtime, "Runtime", "iKernel", COL_PRIMARY);
        addSettingField(runtime, "Guest root (relative to stage)", "root", "image/root");
        addSettingField(runtime, "Log mask", "log", "trap,missing,load,vm,path");
        addSettingField(runtime, "Guest program", "guest_program", "/sbin/launchd");
        addSettingSegment(runtime, "Session mode",
                "Takeover (default) pauses HyperOS UI/services, presents iKernel directly via KMS + evdev + demura HFC and returns on Volume Up + Volume Down (or reboot). Hosted keeps HyperOS running in an in-app view.");
        segTakeover = makeSegmented(new String[]{"Hosted", "Takeover"},
                new String[]{"0", "1"}, "1", null);
        addSegmentedRow(runtime, segTakeover);
        settingsPage.addView(runtime);

        LinearLayout host = card(COL_SURFACE);
        cardHeader(host, "Hostlink bridges", "optional", COL_PRIMARY);
        addSettingField(host, "Panel port", "panel_port", "27042");
        addSettingField(host, "Panel socket", "panel_socket", "/data/local/tmp/hyperios/logs/panel.sock");
        addSettingField(host, "Audio socket", "audio_socket", "/data/local/tmp/hyperios/logs/audio.sock");
        addSettingField(host, "GPU socket", "gpu", "/data/local/tmp/hyperios/logs/gpu.sock");
        addSettingField(host, "Bluetooth socket", "bluetooth_socket", "/data/local/tmp/hyperios/logs/bt.sock");
        addSettingField(host, "Wi-Fi socket", "wifi_socket", "/data/local/tmp/hyperios/logs/wifi.sock");
        addSettingField(host, "Battery socket", "battery_socket", "/data/local/tmp/hyperios/logs/battery.sock");
        addSettingField(host, "Torch socket", "torch_socket", "/data/local/tmp/hyperios/logs/torch.sock");
        settingsPage.addView(host);

        LinearLayout saveCard = card(COL_SURFACE);
        configStatus = textView("Open Settings to load /data/local/tmp/hyperios/config/ikernel.conf.",
                12f, COL_ON_SURFACE_VARIANT, FONT);
        configStatus.setLineSpacing(0, 1.12f);
        saveCard.addView(configStatus);
        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setLayoutParams(margins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));
        saveConfigButton = filledButton("Save config");
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        saveLp.rightMargin = dp(5);
        saveConfigButton.setLayoutParams(saveLp);
        saveConfigButton.setEnabled(false);
        saveConfigButton.setAlpha(0.45f);
        saveConfigButton.setOnClickListener(v -> saveIntegrationConfig());
        saveRow.addView(saveConfigButton);
        reloadConfigButton = tonalButton("Reload");
        LinearLayout.LayoutParams reloadLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        reloadLp.leftMargin = dp(5);
        reloadConfigButton.setLayoutParams(reloadLp);
        reloadConfigButton.setOnClickListener(v -> loadIntegrationConfig());
        saveRow.addView(reloadConfigButton);
        saveCard.addView(saveRow);
        settingsPage.addView(saveCard);
    }

    private void loadIntegrationConfig() {
        if (configLoading || destroyed) {
            return;
        }
        configLoading = true;
        if (configStatus != null) {
            configStatus.setText("Loading /data/local/tmp/hyperios/config/ikernel.conf…");
        }
        if (saveConfigButton != null) {
            saveConfigButton.setEnabled(false);
            saveConfigButton.setAlpha(0.45f);
        }
        if (reloadConfigButton != null) {
            reloadConfigButton.setEnabled(false);
            reloadConfigButton.setAlpha(0.45f);
        }
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "config-get", true, 15);
            ui.post(() -> {
                configLoading = false;
                if (destroyed) {
                    return;
                }
                String source = "defaults";
                Map<String, String> values = new LinkedHashMap<>();
                for (String line : result.output.split("\n")) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    if (trimmed.startsWith("#")) {
                        if (trimmed.contains("source=file")) {
                            source = "file";
                        }
                        continue;
                    }
                    int eq = trimmed.indexOf('=');
                    if (eq > 0) {
                        values.put(trimmed.substring(0, eq), trimmed.substring(eq + 1));
                    }
                }
                for (Map.Entry<String, EditText> entry : configFields.entrySet()) {
                    String value = values.get(entry.getKey());
                    entry.getValue().setText(value == null ? "" : value);
                }
                String di = values.get("dynamic_island");
                if (!"always".equals(di)) {
                    di = "activities";
                }
                String hc = values.get("home_cores");
                if (!"0".equals(hc)) {
                    hc = "1";
                }
                String tk = values.get("takeover");
                if (!"0".equals(tk)) {
                    tk = "1";
                }
                if (segDynamicIsland != null) {
                    selectSegmented(segDynamicIsland, di, null);
                }
                if (segHomeCores != null) {
                    selectSegmented(segHomeCores, hc, null);
                }
                if (segTakeover != null) {
                    selectSegmented(segTakeover, tk, null);
                }
                configLoaded = true;
                if (saveConfigButton != null) {
                    saveConfigButton.setEnabled(!actionBusy);
                    saveConfigButton.setAlpha(actionBusy ? 0.45f : 1f);
                }
                if (reloadConfigButton != null) {
                    reloadConfigButton.setEnabled(!actionBusy);
                    reloadConfigButton.setAlpha(actionBusy ? 0.45f : 1f);
                }
                if (configStatus != null) {
                    if (result.exitCode != 0 && !result.output.isEmpty()) {
                        configStatus.setText("Could not read stage config; kept defaults.\n" + result.output);
                    } else if ("file".equals(source)) {
                        configStatus.setText("Loaded from /data/local/tmp/hyperios/config/ikernel.conf. Changes are saved only inside the stage.");
                    } else {
                        configStatus.setText("Using defaults"
                                + (result.usedRoot ? " (config/ikernel.conf not created yet)."
                                : " (root unavailable to read the stage).")
                                + " Saving creates config/ikernel.conf inside the stage.");
                    }
                }
            });
        });
    }

    private void saveIntegrationConfig() {
        if (actionBusy) {
            return;
        }
        if (!configLoaded) {
            toast("Config is still loading");
            return;
        }
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, EditText> entry : configFields.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue().getText().toString().trim();
            boolean required = "phone_display".equals(key) || "panel".equals(key)
                    || "refresh".equals(key) || "touch_rotate".equals(key)
                    || "root".equals(key) || "guest_program".equals(key);
            if (required && value.isEmpty()) {
                showDialog("Missing value", key + " cannot be empty.");
                return;
            }
            if (hasWhitespace(value)) {
                showDialog("Invalid value", key + " must not contain whitespace.");
                return;
            }
            if (!value.isEmpty()) {
                values.put(key, value);
            }
        }
        if (segDynamicIsland != null) {
            values.put("dynamic_island", segDynamicIsland.selected);
        }
        if (segHomeCores != null) {
            values.put("home_cores", segHomeCores.selected);
        }
        if (segTakeover != null) {
            values.put("takeover", segTakeover.selected);
        }
        if (!validPattern(values.get("phone_display"), "\\d+x\\d+@\\d+")) {
            showDialog("Invalid phone_display", "Use WIDTHxHEIGHT@SCALE, for example 1170x2604@3.");
            return;
        }
        if (!validPattern(values.get("panel"), "\\d+x\\d+(@\\d+)?")) {
            showDialog("Invalid panel", "Use WIDTHxHEIGHT or WIDTHxHEIGHT@PPI, for example 1200x2670@520.");
            return;
        }
        if (!validPattern(values.get("refresh"), "\\d+")) {
            showDialog("Invalid refresh", "Refresh must be a number in Hz, for example 120.");
            return;
        }
        if (!validPattern(values.get("touch_rotate"), "-?\\d+")) {
            showDialog("Invalid touch_rotate", "Touch rotation must be a whole number of degrees.");
            return;
        }
        if (values.containsKey("panel_port") && !validPattern(values.get("panel_port"), "\\d+")) {
            showDialog("Invalid panel_port", "Panel port must be numeric, for example 27042.");
            return;
        }

        StringBuilder args = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            args.append(' ').append(ScriptStore.shellQuote(entry.getKey() + "=" + entry.getValue()));
        }
        final String finalArgs = args.toString();
        setActionBusy(true, "config");
        if (configStatus != null) {
            configStatus.setText("Saving config/ikernel.conf inside the stage…");
        }
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "config-set" + finalArgs, true, 20);
            ui.post(() -> {
                setActionBusy(false, "config");
                if (destroyed) {
                    return;
                }
                if (result.exitCode == 0) {
                    if (configStatus != null) {
                        configStatus.setText("Saved to /data/local/tmp/hyperios/config/ikernel.conf. "
                                + "Only the stage was written.");
                    }
                    setTerminal("$ sh hyperios-ctl.sh config-set …\n\n" + result.output);
                    toast("Config saved");
                } else {
                    if (configStatus != null) {
                        configStatus.setText("Config was not saved:\n" + result.output);
                    }
                    showDialog("Config save failed", result.output);
                }
            });
        });
    }

    private static boolean hasWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean validPattern(String value, String regex) {
        return value != null && value.matches(regex);
    }

    // ------------------------------------------------------------------ latest iKernel runtime

    private void confirmGetLatestRuntime() {
        if (actionBusy) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Get latest iKernel?")
                .setMessage("Hyper iOS will ask GitHub for the newest runtime-ikernel-* prerelease of "
                        + RuntimeReleaseFetcher.REPO + ", download its .tar.gz into temporary app-private storage, "
                        + "validate runtime.manifest + sha256, and stage it at /data/local/tmp/hyperios.\n\n"
                        + "Only the stage and a temporary app-private file are written. No system, boot or block device is touched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download & stage", (dialog, which) -> runGetLatestRuntime())
                .show();
    }

    private void runGetLatestRuntime() {
        setActionBusy(true, "runtime");
        setTerminal("Fetching the latest iKernel runtime release from GitHub…");
        io.execute(() -> {
            File dest = ScriptStore.importFile(this);
            String error = null;
            RuntimeReleaseFetcher.Release release = null;
            try {
                release = RuntimeReleaseFetcher.latest();
                if (release == null) {
                    throw new IOException("No runtime-ikernel-* release with a hyper-ios-ikernel-*.tar.gz asset was found.");
                }
                final RuntimeReleaseFetcher.Release chosen = release;
                RuntimeReleaseFetcher.download(chosen, dest, (done, total) -> ui.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    setTerminal("Downloading " + chosen.assetName + " (" + chosen.tag + ")…\n"
                            + IpswManager.humanBytes(done) + " / " + IpswManager.humanBytes(total));
                }));
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (error != null) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                final String message = error;
                ui.post(() -> {
                    setActionBusy(false, "runtime");
                    if (destroyed) {
                        return;
                    }
                    setTerminal("Get latest iKernel failed:\n\n" + message);
                    showTab(TAB_LOGS, true);
                    toast("iKernel download failed — see Logs");
                });
                return;
            }

            final String releaseInfo = release.tag + " · " + release.assetName + " ("
                    + IpswManager.humanBytes(release.assetSize) + ")";
            RootShell.Result install = ScriptStore.runScript(
                    this, "install-runtime " + ScriptStore.shellQuote(dest.getAbsolutePath()), true, 120);
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            RootShell.Result check = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !check.timedOut && check.exitCode == 0
                    && check.output.contains("verdict=ready");
            ui.post(() -> {
                setActionBusy(false, "runtime");
                if (destroyed) {
                    return;
                }
                String combined = "$ get latest runtime-ikernel-* from " + RuntimeReleaseFetcher.REPO + "\n"
                        + "fetched: " + releaseInfo + "\n\n"
                        + "$ sh hyperios-ctl.sh install-runtime <package>\n"
                        + "(exit " + install.exitCode + ", " + (install.usedRoot ? "root" : "no root") + ")\n\n"
                        + install.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + check.exitCode + ", " + (check.usedRoot ? "root" : "no root") + ")\n\n"
                        + check.output;
                setTerminal(combined);
                setStageBadge(ready);
                showTab(TAB_LOGS, true);
                toast(install.exitCode == 0 ? "iKernel staged — see Logs"
                        : "iKernel staging failed — see Logs");
            });
        });
    }

    // ------------------------------------------------------------------ shared state / output

    private void setTerminal(String text) {
        if (terminal == null) {
            return;
        }
        String shown = text == null ? "" : text;
        if (shown.length() > 14000) {
            shown = "… (trimmed)\n" + shown.substring(shown.length() - 14000);
        }
        terminal.setText(shown);
        terminalOutputScroll.post(() -> terminalOutputScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void setStageBadge(boolean ready) {
        if (stageBadge == null) {
            return;
        }
        int color = ready ? COL_HERO_GREEN : COL_HERO_AMBER;
        stageBadge.setText(ready ? "STAGE READY" : "STAGE PENDING");
        stageBadge.setTextColor(color);
        stageBadge.setBackground(rounded(withAlpha(color, 0.18f), 999, 0, 0));
    }

    private void setActionBusy(boolean nowBusy, String action) {
        actionBusy = nowBusy;
        if (checkButton != null) {
            checkButton.setEnabled(!nowBusy);
            checkButton.setAlpha(nowBusy ? 0.45f : 1f);
            checkButton.setText(nowBusy && "check".equals(action) ? "Checking…" : "Check");
        }
        if (switchButton != null) {
            switchButton.setEnabled(!nowBusy);
            switchButton.setAlpha(nowBusy ? 0.45f : 1f);
        }
        if (probeButton != null) {
            probeButton.setEnabled(!nowBusy);
            probeButton.setAlpha(nowBusy ? 0.45f : 1f);
            probeButton.setText(nowBusy && "probe".equals(action) ? "Probing…" : "Run probe");
        }
        if (runtimeButton != null) {
            runtimeButton.setEnabled(!nowBusy);
            runtimeButton.setAlpha(nowBusy ? 0.45f : 1f);
            runtimeButton.setText(nowBusy && "runtime".equals(action) ? "Fetching…" : "Get latest iKernel");
        }
        if (stageButton != null) {
            stageButton.setEnabled(!nowBusy);
            stageButton.setAlpha(nowBusy ? 0.45f : 1f);
            stageButton.setText(nowBusy && "stage".equals(action) ? "Staging…" : "Initialize stage");
        }
        if (importButton != null) {
            importButton.setEnabled(!nowBusy);
            importButton.setAlpha(nowBusy ? 0.45f : 1f);
            importButton.setText(nowBusy && "import".equals(action) ? "Importing…" : "Import runtime file (.tar.gz)");
        }
        if (returnButton != null) {
            // Return must stay usable while an iKernel session is running.
            boolean returnEnabled = !nowBusy || "switch".equals(action) || sessionRunning;
            returnButton.setEnabled(returnEnabled);
            returnButton.setAlpha(returnEnabled ? 1f : 0.45f);
        }
        if (initButton != null) {
            initButton.setEnabled(!nowBusy);
            initButton.setAlpha(nowBusy ? 0.45f : 1f);
            boolean initBusy = nowBusy && ("init-image".equals(action) || "reset-image".equals(action));
            initButton.setText(initBusy && "reset-image".equals(action) ? "Resetting…"
                    : (initBusy ? "Initializing…" : "Initialize iOS"));
        }
        if (resetButton != null) {
            resetButton.setEnabled(!nowBusy);
            resetButton.setAlpha(nowBusy ? 0.45f : 1f);
        }
        if (saveConfigButton != null) {
            boolean enabled = !nowBusy && configLoaded && !configLoading;
            saveConfigButton.setEnabled(enabled);
            saveConfigButton.setAlpha(enabled ? 1f : 0.45f);
            saveConfigButton.setText(nowBusy && "config".equals(action) ? "Saving…" : "Save config");
        }
        if (reloadConfigButton != null) {
            boolean enabled = !nowBusy && !configLoading;
            reloadConfigButton.setEnabled(enabled);
            reloadConfigButton.setAlpha(enabled ? 1f : 0.45f);
        }
        updateIpswUi();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showDialog(String title, String message) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    // ------------------------------------------------------------------ IPSW download / verify

    private void updateIpswUi() {
        if (ipswStatus == null || ipswButton == null || ipswSecondary == null) {
            return;
        }
        ipswStatus.setText(ipswMessage);
        int progressColor = COL_PRIMARY;
        switch (ipswState) {
            case "downloading":
                ipswStatus.setTextColor(COL_ON_SURFACE_VARIANT);
                showIpswProgress(ipswTotal > 0 ? (int) Math.min(1000, (1000L * ipswDownloaded) / ipswTotal) : 0, progressColor);
                ipswButton.setText("Downloading…");
                ipswButton.setEnabled(false);
                ipswButton.setAlpha(0.55f);
                ipswSecondary.setText("Cancel");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "verifying":
                ipswStatus.setTextColor(COL_ON_SURFACE_VARIANT);
                showIpswProgress(ipswTotal > 0 ? (int) Math.min(1000, (1000L * ipswDownloaded) / ipswTotal) : 0, progressColor);
                ipswButton.setText("Verifying…");
                ipswButton.setEnabled(false);
                ipswButton.setAlpha(0.55f);
                ipswSecondary.setText("Open Downloads");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "ready":
                ipswStatus.setTextColor(COL_GREEN);
                hideIpswProgress();
                ipswButton.setText("IPSW ready");
                ipswButton.setEnabled(false);
                ipswButton.setAlpha(0.55f);
                ipswSecondary.setText("Open Downloads");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "cached_root":
                ipswStatus.setTextColor(COL_GREEN);
                hideIpswProgress();
                ipswButton.setText("IPSW in Downloads");
                ipswButton.setEnabled(false);
                ipswButton.setAlpha(0.55f);
                ipswSecondary.setText("Open Downloads");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "incomplete":
            case "invalid":
            case "error":
                ipswStatus.setTextColor(COL_ERROR);
                hideIpswProgress();
                ipswButton.setText("Open Downloads");
                ipswButton.setEnabled(true);
                ipswButton.setAlpha(1f);
                ipswSecondary.setText("Check again");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "checking":
                ipswStatus.setTextColor(COL_ON_SURFACE_VARIANT);
                hideIpswProgress();
                ipswButton.setText("Checking…");
                ipswButton.setEnabled(false);
                ipswButton.setAlpha(0.55f);
                ipswSecondary.setText("Open Downloads");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
            case "none":
            default:
                ipswStatus.setTextColor(COL_ON_SURFACE_VARIANT);
                hideIpswProgress();
                ipswButton.setText("Download IPSW");
                ipswButton.setEnabled(!actionBusy);
                ipswButton.setAlpha(1f);
                ipswSecondary.setText("Open Downloads");
                ipswSecondary.setEnabled(true);
                ipswSecondary.setAlpha(1f);
                break;
        }
    }

    private void showIpswProgress(int value, int color) {
        ipswProgress.setProgress(value);
        ipswProgress.setProgressTintList(ColorStateList.valueOf(color));
        ipswProgress.setVisibility(View.VISIBLE);
    }

    private void hideIpswProgress() {
        ipswProgress.setVisibility(View.GONE);
    }

    private void refreshIpswState(boolean forceVerify) {
        if (destroyed) {
            return;
        }
        ui.removeCallbacks(pollDownloadRunnable);

        long saved = downloadId >= 0 ? downloadId : IpswManager.savedDownloadId(this);
        if (saved >= 0) {
            downloadId = saved;
            IpswManager.DownloadStatus status = IpswManager.queryDownload(this, downloadId);
            if (status.state == IpswManager.State.ACTIVE) {
                setIpswDownloading(status.downloaded, status.total);
                schedulePoll();
                return;
            }
            if (status.state == IpswManager.State.SUCCESS) {
                IpswManager.clearDownloadId(this);
                downloadId = -1;
                ipswState = "verifying";
                ipswMessage = "Download finished · checking Downloads…";
                verifying = false;
                ipswDownloaded = 0;
                updateIpswUi();
                ui.postDelayed(() -> {
                    if (!destroyed && resumed) {
                        refreshIpswState(true);
                    }
                }, 900);
                return;
            }
            if (status.state == IpswManager.State.FAILED) {
                IpswManager.clearDownloadId(this);
                downloadId = -1;
                setIpswError(IpswManager.failureText(status.reason));
                return;
            }
            IpswManager.clearDownloadId(this);
            downloadId = -1;
        }

        IpswManager.Cached cached = IpswManager.findCached(this);
        if (cached == null) {
            // MediaStore.Downloads may not expose a file created by another app/DownloadManager
            // to this app; fall back to a root size check of the shared Download path.
            probeIpswViaRoot();
            return;
        }
        ipswUri = cached.uri;
        if (!cached.sizeMatches()) {
            ipswState = "incomplete";
            ipswMessage = "Found a different-sized file in Downloads ("
                    + IpswManager.humanBytes(cached.size) + "). Delete or rename "
                    + IpswManager.FILE_NAME + " in Downloads, then check again.";
            updateIpswUi();
            return;
        }
        if (!forceVerify && verifying && cached.uri.equals(ipswUri)) {
            ipswState = "verifying";
            updateIpswUi();
            return;
        }
        if (!forceVerify && IpswManager.isVerified(this, cached.uri)) {
            ipswState = "ready";
            ipswMessage = "Cached in Downloads · SHA-256 verified · reused on reset";
            updateIpswUi();
            return;
        }
        startIpswVerify(cached.uri);
    }

    private void probeIpswViaRoot() {
        if (ipswRootProbeInFlight || destroyed) {
            return;
        }
        ipswRootProbeInFlight = true;
        final int token = ++ipswRootProbeToken;
        ipswState = "checking";
        ipswMessage = "Checking the cached IPSW in Downloads…";
        updateIpswUi();
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "init-image --status-only", true, 15);
            ui.post(() -> {
                ipswRootProbeInFlight = false;
                if (destroyed || token != ipswRootProbeToken) {
                    return;
                }
                if (!"checking".equals(ipswState) && !"none".equals(ipswState)) {
                    return;
                }
                boolean present = !result.timedOut && result.exitCode == 0
                        && result.output.contains("ipsw_present=yes")
                        && result.output.contains("ipsw_size_match=yes");
                if (present) {
                    ipswUri = null;
                    ipswState = "cached_root";
                    ipswMessage = "Cached in Downloads · size matches · Initialize iOS verifies SHA-256 before use";
                } else {
                    ipswUri = null;
                    ipswState = "none";
                    ipswMessage = "Not in Downloads yet. " + IpswManager.humanBytes(IpswManager.SIZE_BYTES)
                            + " · saved to your normal Download folder and reused on reset.";
                }
                updateIpswUi();
            });
        });
    }

    private void startIpswVerify(Uri uri) {
        final int token = ++verifyToken;
        verifying = true;
        ipswState = "verifying";
        ipswDownloaded = 0;
        ipswTotal = IpswManager.SIZE_BYTES;
        ipswMessage = "Verifying SHA-256 in Downloads…";
        updateIpswUi();
        io.execute(() -> {
            IpswManager.VerifyResult result = IpswManager.verify(this, uri, (done, total) -> ui.post(() -> {
                if (destroyed || token != verifyToken) {
                    return;
                }
                ipswDownloaded = done;
                ipswTotal = total;
                ipswMessage = "Verifying SHA-256 · " + IpswManager.humanBytes(done) + " / "
                        + IpswManager.humanBytes(total);
                updateIpswUi();
            }));
            ui.post(() -> {
                if (destroyed || token != verifyToken) {
                    return;
                }
                verifying = false;
                if (result.error != null) {
                    IpswManager.setVerified(this, uri, false);
                    ipswState = "error";
                    ipswMessage = "Could not verify the IPSW: " + result.error;
                } else if (result.ok) {
                    IpswManager.setVerified(this, uri, true);
                    ipswState = "ready";
                    ipswMessage = "Cached in Downloads · SHA-256 verified · reused on reset";
                } else {
                    IpswManager.setVerified(this, uri, false);
                    ipswState = "invalid";
                    String actual = result.actual == null || result.actual.length() < 12
                            ? "?" : result.actual.substring(0, 12);
                    ipswMessage = "SHA-256 mismatch (got " + actual + "…). Delete or rename "
                            + IpswManager.FILE_NAME + " in Downloads, then download again.";
                }
                updateIpswUi();
            });
        });
    }

    private void setIpswError(String message) {
        ipswState = "error";
        ipswMessage = message;
        verifying = false;
        updateIpswUi();
    }

    private void setIpswDownloading(long downloaded, long total) {
        long now = System.currentTimeMillis();
        if (total <= 0) {
            total = IpswManager.SIZE_BYTES;
        }
        if (lastPollTime > 0 && downloaded >= lastPollBytes) {
            double dt = (now - lastPollTime) / 1000.0;
            if (dt > 0.2) {
                double instant = (downloaded - lastPollBytes) / dt;
                ipswSpeed = ipswSpeed <= 0 ? instant : ipswSpeed * 0.7 + instant * 0.3;
            }
        }
        lastPollBytes = downloaded;
        lastPollTime = now;
        ipswState = "downloading";
        ipswDownloaded = downloaded;
        ipswTotal = total;
        int percent = (int) Math.min(100, (100L * downloaded) / total);
        StringBuilder text = new StringBuilder();
        text.append("Downloading to Downloads · ").append(percent).append("% · ")
                .append(IpswManager.humanBytes(downloaded)).append(" / ")
                .append(IpswManager.humanBytes(total));
        if (ipswSpeed > 0) {
            text.append(" · ").append(IpswManager.humanBytes((long) ipswSpeed)).append("/s");
        }
        ipswMessage = text.toString();
        updateIpswUi();
    }

    private final Runnable pollDownloadRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !resumed || downloadId < 0) {
                return;
            }
            IpswManager.DownloadStatus status = IpswManager.queryDownload(MainActivity.this, downloadId);
            if (status.state == IpswManager.State.ACTIVE) {
                setIpswDownloading(status.downloaded, status.total);
                ui.postDelayed(this, 750);
            } else if (status.state == IpswManager.State.SUCCESS) {
                IpswManager.clearDownloadId(MainActivity.this);
                downloadId = -1;
                ipswState = "verifying";
                ipswMessage = "Download finished · checking Downloads…";
                updateIpswUi();
                ui.postDelayed(() -> {
                    if (!destroyed && resumed) {
                        refreshIpswState(true);
                    }
                }, 900);
            } else if (status.state == IpswManager.State.FAILED) {
                IpswManager.clearDownloadId(MainActivity.this);
                downloadId = -1;
                setIpswError(IpswManager.failureText(status.reason));
            } else {
                IpswManager.clearDownloadId(MainActivity.this);
                downloadId = -1;
                refreshIpswState(false);
            }
        }
    };

    private void schedulePoll() {
        ui.removeCallbacks(pollDownloadRunnable);
        if (resumed && downloadId >= 0) {
            ui.postDelayed(pollDownloadRunnable, 500);
        }
    }

    private void onIpswPrimary() {
        if ("none".equals(ipswState)) {
            confirmIpswDownload();
        } else if ("incomplete".equals(ipswState) || "invalid".equals(ipswState) || "error".equals(ipswState)) {
            openDownloadsFolder();
        }
    }

    private void onIpswSecondary() {
        if ("downloading".equals(ipswState)) {
            confirmIpswCancel();
        } else if ("incomplete".equals(ipswState) || "invalid".equals(ipswState) || "error".equals(ipswState)) {
            refreshIpswState(true);
        } else {
            openDownloadsFolder();
        }
    }

    private void openDownloadsFolder() {
        try {
            Intent intent = new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            toast("No Downloads app available");
        }
    }

    private void confirmIpswDownload() {
        long available = IpswManager.availableBytes(this);
        StringBuilder message = new StringBuilder();
        message.append("Download iOS ").append(IpswManager.VERSION).append(" (").append(IpswManager.BUILD)
                .append(") for ").append(IpswManager.DEVICE_NAME).append("?\n\n")
                .append(IpswManager.humanBytes(IpswManager.SIZE_BYTES))
                .append(" from Apple's CDN, saved to your normal Download folder as\n")
                .append(IpswManager.FILE_NAME).append(".\n\n")
                .append("It stays in Downloads and is reused for image prep and resets after SHA-256 verification. ")
                .append("Android's DownloadManager keeps it running in the background. Wi-Fi is recommended.");
        if (available > 0) {
            message.append("\n\nFree space now: ").append(IpswManager.humanBytes(available));
        }
        new AlertDialog.Builder(this)
                .setTitle("Download IPSW?")
                .setMessage(message.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download", (dialog, which) -> startIpswDownload())
                .show();
    }

    private void startIpswDownload() {
        long available = IpswManager.availableBytes(this);
        if (available > 0 && available < IpswManager.SIZE_BYTES + (1L << 30)) {
            showDialog("Not enough free space",
                    "This download needs " + IpswManager.humanBytes(IpswManager.SIZE_BYTES)
                            + " plus about 1 GiB headroom. Free space now: "
                            + IpswManager.humanBytes(available) + ".");
            return;
        }
        long id = IpswManager.enqueueDownload(this);
        if (id < 0) {
            setIpswError("Could not start Android's DownloadManager. Check that Downloads is available.");
            return;
        }
        downloadId = id;
        IpswManager.saveDownloadId(this, id);
        lastPollBytes = 0;
        lastPollTime = 0;
        ipswSpeed = 0;
        setIpswDownloading(0, IpswManager.SIZE_BYTES);
        schedulePoll();
        toast("Download started · saved to Downloads");
    }

    private void confirmIpswCancel() {
        new AlertDialog.Builder(this)
                .setTitle("Cancel IPSW download?")
                .setMessage("The partial download will be removed from Downloads. You can start it again later.")
                .setNegativeButton("Keep downloading", null)
                .setPositiveButton("Cancel download", (dialog, which) -> {
                    IpswManager.removeDownload(this, downloadId);
                    IpswManager.clearDownloadId(this);
                    downloadId = -1;
                    ipswSpeed = 0;
                    refreshIpswState(false);
                })
                .show();
    }

    // ------------------------------------------------------------------ initialize / reset iOS image

    private void confirmInitImage(boolean reset) {
        if (actionBusy) {
            return;
        }
        String title = reset ? "Reset iOS installation?" : "Initialize iOS installation?";
        StringBuilder message = new StringBuilder();
        message.append(reset ? "Rebuild " : "Build ")
                .append("image/root from the IPSW cached in your normal Download folder.\n\n")
                .append("Hyper iOS verifies the IPSW size + SHA-256, then runs iDroid fwprep into ")
                .append("/data/local/tmp/hyperios/image/root and writes image/manifest.json.\n\n")
                .append("It can take several minutes and uses about 23–30 GB of free space. ")
                .append("The IPSW in Downloads and the staged runtime are reused and kept. ")
                .append("Only the stage is written; no system, boot or block device is touched.");
        if (reset) {
            message.append("\n\nReset replaces the existing iOS image root and its data with a fresh one.");
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton(reset ? "Reset" : "Initialize", (dialog, which) -> runInitImage(reset))
                .show();
    }

    private void runInitImage(boolean reset) {
        final String action = reset ? "reset-image" : "init-image";
        final String args = reset ? "init-image --reset" : "init-image";
        setActionBusy(true, action);
        showTab(TAB_LOGS, true);
        final StringBuilder liveLog = new StringBuilder();
        liveLog.append("$ sh hyperios-ctl.sh ").append(args).append("\n\n");
        liveLog.append("Verifying cached IPSW (size + SHA-256), then running iDroid fwprep.\n");
        liveLog.append("This can take several minutes; keep this screen open.\n\n");
        setTerminal(liveLog.toString());
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScriptStreaming(this, args, true, 7200, line -> ui.post(() -> {
                if (destroyed) {
                    return;
                }
                if (liveLog.length() < 60000) {
                    liveLog.append(line).append('\n');
                }
                setTerminal(liveLog.toString() + "\n…running…");
            }));
            RootShell.Result check = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !check.timedOut && check.exitCode == 0
                    && check.output.contains("verdict=ready");
            ui.post(() -> {
                setActionBusy(false, action);
                if (destroyed) {
                    return;
                }
                String combined = "$ sh hyperios-ctl.sh " + args + "\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n"
                        + result.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + check.exitCode + ", " + (check.usedRoot ? "root" : "no root") + ")\n\n"
                        + check.output;
                setTerminal(combined);
                setStageBadge(ready);
                showTab(TAB_LOGS, true);
                boolean ok = !result.timedOut && result.exitCode == 0;
                if (ok) {
                    toast(reset ? "iOS installation reset — see Logs" : "iOS installation ready — see Logs");
                } else {
                    toast("iOS initialization failed — see Logs");
                }
            });
        });
    }

    // ------------------------------------------------------------------ runtime actions

    private void onProbeTapped() {
        if (actionBusy) {
            return;
        }
        setActionBusy(true, "probe");
        setTerminal("$ sh hyperios-ctl.sh probe\n\nRunning read-only probe…");
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "probe", true, 30);
            ui.post(() -> {
                setActionBusy(false, "probe");
                String header = "$ sh hyperios-ctl.sh probe\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output + "\n\nSaved: reports/probe-latest.txt");
                showTab(TAB_LOGS, true);
                toast(result.exitCode == 0 ? "Probe finished — see Logs" : "Probe failed — see Logs");
            });
        });
    }

    private void onCheckTapped() {
        if (actionBusy) {
            return;
        }
        runCheck(false);
    }

    private void onSwitchTapped() {
        if (actionBusy) {
            return;
        }
        runCheck(true);
    }

    private void confirmInitializeStage() {
        if (actionBusy) {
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
        setActionBusy(true, "stage");
        setTerminal("$ sh hyperios-ctl.sh stage\n\nInitializing stage directories…");
        io.execute(() -> {
            RootShell.Result stageResult = ScriptStore.runScript(this, "stage", true, 20);
            RootShell.Result checkResult = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !checkResult.timedOut && checkResult.exitCode == 0
                    && checkResult.output.contains("verdict=ready");
            ui.post(() -> {
                setActionBusy(false, "stage");
                String combined = "$ sh hyperios-ctl.sh stage\n"
                        + "(exit " + stageResult.exitCode + ", " + (stageResult.usedRoot ? "root" : "no root") + ")\n\n"
                        + stageResult.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + checkResult.exitCode + ", " + (checkResult.usedRoot ? "root" : "no root") + ")\n\n"
                        + checkResult.output;
                setTerminal(combined);
                setStageBadge(ready);
                showTab(TAB_LOGS, true);
                toast(stageResult.exitCode == 0 ? "Stage initialized — see Logs"
                        : "Stage initialization failed — see Logs");
            });
        });
    }

    private void pickRuntimePackage() {
        if (actionBusy) {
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
                .setPositiveButton("Import", (dialog, which) -> runRuntimeImport(uri))
                .show();
    }

    private void runRuntimeImport(Uri uri) {
        setActionBusy(true, "import");
        setTerminal("Importing runtime package…\n\nCopying selected package into app-private storage.");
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
                    setActionBusy(false, "import");
                    setTerminal("Import failed:\n\n" + message);
                    showTab(TAB_LOGS, true);
                    toast("Runtime import failed — see Logs");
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
                setActionBusy(false, "import");
                String combined = "$ sh hyperios-ctl.sh install-runtime <package>\n"
                        + "(exit " + install.exitCode + ", " + (install.usedRoot ? "root" : "no root") + ")\n\n"
                        + install.output
                        + "\n\n$ sh hyperios-ctl.sh check\n"
                        + "(exit " + check.exitCode + ", " + (check.usedRoot ? "root" : "no root") + ")\n\n"
                        + check.output;
                setTerminal(combined);
                setStageBadge(ready);
                showTab(TAB_LOGS, true);
                toast(install.exitCode == 0 ? "Runtime staged — see Logs"
                        : "Runtime import failed — see Logs");
            });
        });
    }

    private void confirmReturn() {
        if (actionBusy && !sessionRunning) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Return to HyperOS?")
                .setMessage("Takeover mode asks the root supervisor to stop iKernel and restore HyperOS "
                        + "(composer, SurfaceFlinger and zygote). Hosted mode sends SIGTERM only to the "
                        + "iKernel PID recorded in /data/local/tmp/hyperios/logs/session.pid. "
                        + "If no session is active, nothing happens.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Return", (dialog, which) -> runReturn())
                .show();
    }

    private void runReturn() {
        showTab(TAB_LOGS, true);
        toast("Sending return signal…");
        // Run on the auxiliary executor so Return still works while the switch
        // command is blocked waiting for the iKernel session to end.
        final ExecutorService target = sessionRunning ? aux : io;
        target.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "return", true, 15);
            ui.post(() -> {
                if (destroyed) {
                    return;
                }
                String header = "$ sh hyperios-ctl.sh return\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output);
                toast(result.exitCode == 0 ? "Return signal sent" : "No active session — see Logs");
            });
        });
    }

    private void runSwitch() {
        if (actionBusy || sessionRunning) {
            return;
        }
        setActionBusy(true, "switch");
        showTab(TAB_LOGS, true);
        sessionRunning = true;
        final StringBuilder live = new StringBuilder();
        live.append("$ sh scripts/hyperios-ctl.sh switch --confirmed\n\n");
        live.append("Starting iKernel session…\n\n");
        setTerminal(live.toString());
        toast("Starting iKernel session…");
        io.execute(() -> {
            RootShell.Result cfg = ScriptStore.runScript(this, "config-get", true, 8);
            boolean takeover = false;
            for (String line : cfg.output.split("\n")) {
                if ("takeover=1".equals(line.trim())) {
                    takeover = true;
                }
            }
            final boolean isTakeover = takeover;
            ui.post(() -> {
                if (destroyed || !sessionRunning) {
                    return;
                }
                if (isTakeover) {
                    live.append("Takeover mode: HyperOS UI pauses after a short delay. ")
                            .append("Hold Volume Up + Volume Down (~1.5 s) to return, or reboot.\n\n");
                    setTerminal(live.toString());
                } else {
                    live.append("Hosted mode: keep the app open; use Return to HyperOS to stop it.\n\n");
                    setTerminal(live.toString());
                    try {
                        startActivity(new Intent(MainActivity.this, SessionActivity.class));
                    } catch (Exception ignored) {
                        // Logs still show the session; SessionActivity is best-effort presentation.
                    }
                }
            });
            RootShell.Result result = ScriptStore.runScriptStreaming(this, "switch --confirmed", true, 86400,
                    line -> ui.post(() -> {
                        if (destroyed) {
                            return;
                        }
                        if (live.length() < 40000) {
                            live.append(line).append('\n');
                        }
                        setTerminal(live.toString());
                    }));
            RootShell.Result logTail = RootShell.run(
                    "tail -n 80 '/data/local/tmp/hyperios/logs/ikernel.log'", true, 8);
            final String tail = logTail.exitCode == 0 ? logTail.output : "";
            ui.post(() -> {
                sessionRunning = false;
                setActionBusy(false, "switch");
                if (destroyed) {
                    return;
                }
                StringBuilder out = new StringBuilder();
                out.append("$ sh scripts/hyperios-ctl.sh switch --confirmed\n");
                out.append("(exit ").append(result.exitCode)
                        .append(result.timedOut ? ", timeout" : "")
                        .append(", ").append(result.usedRoot ? "root" : "no root").append(")\n\n");
                out.append(result.output);
                if (!tail.isEmpty()) {
                    out.append("\n\n--- ikernel.log (tail) ---\n").append(tail);
                }
                setTerminal(out.toString());
                showTab(TAB_LOGS, true);
                if (isTakeover && result.output.contains("takeover=started")) {
                    toast("Takeover started — hold Volume Up + Volume Down to return");
                } else {
                    toast("iKernel session ended — see Logs");
                }
            });
        });
    }

    private void runCheck(boolean switchIntent) {
        setActionBusy(true, "check");
        setTerminal("$ sh hyperios-ctl.sh check\n\nChecking device profile, root, stage, runtime and image…");
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "check", true, 25);
            boolean ready = !result.timedOut && result.exitCode == 0 && result.output.contains("verdict=ready");
            ui.post(() -> {
                setActionBusy(false, "check");
                String header = "$ sh hyperios-ctl.sh check\n"
                        + "(exit " + result.exitCode + ", " + (result.usedRoot ? "root" : "no root") + ")\n\n";
                setTerminal(header + result.output);
                setStageBadge(ready);
                showTab(TAB_LOGS, true);
                if (switchIntent && ready) {
                    // Only a real switch needs a confirmation dialog; plain checks just log.
                    new AlertDialog.Builder(this)
                            .setTitle("Ready to switch")
                            .setMessage("Runtime and image passed preflight.\n\n"
                                    + "Start the iDroid iKernel session now?\n\n"
                                    + "Hosted mode: keep the app open; use Return to HyperOS to stop it.\n"
                                    + "Takeover mode (takeover=1 in Settings): HyperOS UI pauses temporarily; "
                                    + "hold Volume Up + Volume Down (~1.5 s) to return, or reboot.\n\n"
                                    + "Nothing is flashed and no system partition is written.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Switch to iOS", (dialog, which) -> runSwitch())
                            .show();
                } else if (switchIntent) {
                    toast("Not ready to switch — see Logs");
                } else {
                    toast(ready ? "Ready to switch — see Logs" : "Not ready — see Logs");
                }
            });
        });
    }
}
