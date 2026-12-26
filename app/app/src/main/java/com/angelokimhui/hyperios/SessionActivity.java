package com.angelokimhui.hyperios;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen host view for a running iKernel session. Connects to iKernel's panel link
 * (IDFB RGBA frames, IDTC touch, IDKY keys), scales frames to the Xiaomi 15 panel and sends
 * touch/volume input back. Volume Up + Volume Down (held ~1.5 s), Back, or the Return control
 * asks hyperios-ctl.sh return to stop the recorded iKernel process.
 */
public class SessionActivity extends Activity implements PanelLinkClient.Listener {
    private PanelLinkClient link;
    private PanelView panelView;
    private TextView statusView;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean frameSeen;
    private volatile boolean destroyed;
    private boolean returning;
    private boolean volUp;
    private boolean volDown;

    private final Runnable chordRunnable = () -> {
        if (volUp && volDown) {
            returnToHyperos();
        }
    };

    private final Runnable connectTimeout = () -> {
        if (!frameSeen && !destroyed && !isFinishing()) {
            Toast.makeText(this, "iKernel panel link not ready — back to Logs", Toast.LENGTH_LONG).show();
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        window.setStatusBarColor(Color.BLACK);
        window.setNavigationBarColor(Color.BLACK);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        link = new PanelLinkClient(this);
        panelView = new PanelView(this, link);
        root.addView(panelView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        statusView = new TextView(this);
        statusView.setText("Connecting to iKernel panel link…");
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        statusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(20), dp(14), dp(20), dp(14));
        statusView.setBackground(rounded(0xCC101820, 18));
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(statusView, statusLp);

        TextView returnView = new TextView(this);
        returnView.setText("Return");
        returnView.setTextColor(Color.WHITE);
        returnView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        returnView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        returnView.setGravity(Gravity.CENTER);
        returnView.setPadding(dp(16), dp(9), dp(16), dp(9));
        returnView.setBackground(rounded(0xAA000000, 999));
        returnView.setClickable(true);
        returnView.setOnClickListener(v -> returnToHyperos());
        FrameLayout.LayoutParams returnLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        returnLp.setMargins(0, dp(42), dp(16), 0);
        root.addView(returnView, returnLp);

        setContentView(root);
        hideSystemBars();
        panelView.requestFocus();
        link.start();
        ui.postDelayed(connectTimeout, 60000);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private void hideSystemBars() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            }
        } else {
            //noinspection deprecation
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    // --- PanelLinkClient.Listener (reader thread) ---------------------------

    @Override
    public void onFrame(int width, int height, byte[] rgba) {
        if (destroyed) {
            return;
        }
        panelView.onFrame(width, height, rgba);
        if (!frameSeen) {
            frameSeen = true;
            ui.post(() -> {
                if (!destroyed && statusView != null) {
                    statusView.setVisibility(View.GONE);
                }
            });
        }
    }

    @Override
    public void onPower(boolean on, int refreshHz, int brightnessPercent) {
        ui.post(() -> {
            if (destroyed) {
                return;
            }
            if (on) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    @Override
    public void onConnection(boolean connected, String reason) {
        ui.post(() -> {
            if (destroyed || frameSeen || statusView == null) {
                return;
            }
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(connected ? "iKernel connected — waiting for first frame…"
                    : "Waiting for iKernel panel link…");
        });
    }

    // --- input --------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            int usage = code == KeyEvent.KEYCODE_VOLUME_UP
                    ? PanelLinkClient.USAGE_VOLUME_UP : PanelLinkClient.USAGE_VOLUME_DOWN;
            if (link != null) {
                if (down) {
                    if (event.getRepeatCount() == 0) {
                        link.sendKey(usage, true);
                    }
                } else {
                    link.sendKey(usage, false);
                }
            }
            if (down && event.getRepeatCount() == 0) {
                if (code == KeyEvent.KEYCODE_VOLUME_UP) {
                    volUp = true;
                } else {
                    volDown = true;
                }
                if (volUp && volDown) {
                    ui.removeCallbacks(chordRunnable);
                    ui.postDelayed(chordRunnable, 1500);
                }
            } else if (!down) {
                if (code == KeyEvent.KEYCODE_VOLUME_UP) {
                    volUp = false;
                } else {
                    volDown = false;
                }
                if (!(volUp && volDown)) {
                    ui.removeCallbacks(chordRunnable);
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        returnToHyperos();
    }

    private void returnToHyperos() {
        if (returning) {
            return;
        }
        returning = true;
        if (statusView != null) {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("Returning to HyperOS…");
        }
        io.execute(() -> {
            RootShell.Result result = ScriptStore.runScript(this, "return", true, 15);
            ui.post(() -> {
                if (destroyed) {
                    return;
                }
                Toast.makeText(this, result.exitCode == 0 ? "Return signal sent"
                        : "Return: no active session", Toast.LENGTH_SHORT).show();
                finish();
            });
        });
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (link != null) {
            link.stop();
        }
        if (panelView != null) {
            panelView.stopRender();
        }
        io.shutdownNow();
        super.onDestroy();
    }

    // --- frame presentation + touch mapping ---------------------------------

    private static final class PanelView extends SurfaceView implements SurfaceHolder.Callback {
        private final PanelLinkClient link;
        private final Object lock = new Object();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final RectF dest = new RectF();
        private final Set<Integer> active = new HashSet<>();
        private Bitmap front;
        private Bitmap back;
        private Bitmap snapshot;
        private int frameW;
        private int frameH;
        private boolean dirty;
        private boolean surfaceReady;
        private boolean renderRunning;
        private Thread renderThread;

        PanelView(Context context, PanelLinkClient link) {
            super(context);
            this.link = link;
            getHolder().addCallback(this);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setBackgroundColor(Color.BLACK);
        }

        void onFrame(int width, int height, byte[] rgba) {
            synchronized (lock) {
                if (front == null || frameW != width || frameH != height) {
                    if (front != null) {
                        front.recycle();
                        back.recycle();
                        snapshot.recycle();
                    }
                    front = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    back = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    frameW = width;
                    frameH = height;
                }
                back.copyPixelsFromBuffer(ByteBuffer.wrap(rgba, 0, width * height * 4));
                Bitmap tmp = front;
                front = back;
                back = tmp;
                dirty = true;
                lock.notifyAll();
            }
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            synchronized (lock) {
                surfaceReady = true;
                if (renderThread == null) {
                    renderRunning = true;
                    renderThread = new Thread(this::renderLoop, "panel-render");
                    renderThread.setDaemon(true);
                    renderThread.start();
                }
                lock.notifyAll();
            }
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            synchronized (lock) {
                lock.notifyAll();
            }
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            stopRender();
        }

        void stopRender() {
            Thread thread;
            synchronized (lock) {
                renderRunning = false;
                surfaceReady = false;
                thread = renderThread;
                renderThread = null;
                lock.notifyAll();
            }
            if (thread != null) {
                try {
                    thread.join(600);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void renderLoop() {
            while (true) {
                int width;
                int height;
                int viewW = getWidth();
                int viewH = getHeight();
                synchronized (lock) {
                    while (renderRunning && (!surfaceReady || !dirty)) {
                        try {
                            lock.wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (!renderRunning || !surfaceReady) {
                        return;
                    }
                    if (front == null) {
                        dirty = false;
                        continue;
                    }
                    width = frameW;
                    height = frameH;
                    Canvas snapCanvas = new Canvas(snapshot);
                    snapCanvas.drawBitmap(front, 0f, 0f, null);
                    if (viewW > 0 && viewH > 0 && width > 0 && height > 0) {
                        float scale = Math.min((float) viewW / width, (float) viewH / height);
                        float dw = width * scale;
                        float dh = height * scale;
                        float left = (viewW - dw) / 2f;
                        float top = (viewH - dh) / 2f;
                        dest.set(left, top, left + dw, top + dh);
                    }
                    dirty = false;
                }
                Canvas canvas = null;
                try {
                    canvas = getHolder().lockCanvas();
                    if (canvas != null) {
                        canvas.drawColor(Color.BLACK);
                        RectF target;
                        synchronized (lock) {
                            target = new RectF(dest);
                        }
                        if (!target.isEmpty()) {
                            canvas.drawBitmap(snapshot, null, target, paint);
                        }
                    }
                } catch (Exception ignored) {
                    // Surface went away; surfaceCreated will restart drawing.
                } finally {
                    if (canvas != null) {
                        try {
                            getHolder().unlockCanvasAndPost(canvas);
                        } catch (Exception ignored) {
                            // Surface went away.
                        }
                    }
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            RectF d;
            synchronized (lock) {
                if (dest.isEmpty()) {
                    return true;
                }
                d = new RectF(dest);
            }
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    int id = event.getPointerId(0);
                    float[] p = map(event.getX(0), event.getY(0), d);
                    active.add(id);
                    link.sendTouch(id, PanelLinkClient.PHASE_DOWN, p[0], p[1]);
                    break;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int index = event.getActionIndex();
                    int id = event.getPointerId(index);
                    float[] p = map(event.getX(index), event.getY(index), d);
                    active.add(id);
                    link.sendTouch(id, PanelLinkClient.PHASE_DOWN, p[0], p[1]);
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    for (int i = 0; i < event.getPointerCount(); i++) {
                        int id = event.getPointerId(i);
                        float[] p = map(event.getX(i), event.getY(i), d);
                        link.sendTouch(id, PanelLinkClient.PHASE_MOVE, p[0], p[1]);
                    }
                    break;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int index = event.getActionIndex();
                    int id = event.getPointerId(index);
                    float[] p = map(event.getX(index), event.getY(index), d);
                    link.sendTouch(id, PanelLinkClient.PHASE_UP, p[0], p[1]);
                    active.remove(id);
                    break;
                }
                case MotionEvent.ACTION_UP: {
                    int id = event.getPointerId(0);
                    float[] p = map(event.getX(0), event.getY(0), d);
                    link.sendTouch(id, PanelLinkClient.PHASE_UP, p[0], p[1]);
                    active.clear();
                    break;
                }
                case MotionEvent.ACTION_CANCEL: {
                    for (int id : active) {
                        link.sendTouch(id, PanelLinkClient.PHASE_CANCEL, 0.5f, 0.5f);
                    }
                    active.clear();
                    break;
                }
                default:
                    break;
            }
            return true;
        }

        private float[] map(float x, float y, RectF d) {
            float nx = (x - d.left) / d.width();
            float ny = (y - d.top) / d.height();
            nx = Math.max(0f, Math.min(1f, nx));
            ny = Math.max(0f, Math.min(1f, ny));
            return new float[]{nx, ny};
        }
    }
}
