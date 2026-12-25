package com.angelokimhui.hyperios;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/** Hand-drawn "HyperOS to iOS" handoff banner; no image assets or Apple logos. */
public class HeroArtworkView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float density = 1f;

    public HeroArtworkView(Context context) {
        super(context);
        init();
    }

    public HeroArtworkView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public HeroArtworkView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    private float dp(float value) {
        return value * density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        // Backdrop with soft orange and blue glows.
        final float radius = dp(20);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, 0, w, h,
                new int[]{Color.parseColor("#1C2450"), Color.parseColor("#11162E"), Color.parseColor("#0A0D1A")},
                null, Shader.TileMode.CLAMP));
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, radius, radius, paint);

        paint.setShader(new RadialGradient(w * 0.15f, h * 0.10f, w * 0.55f,
                new int[]{0x66FF7A3D, 0x00FF7A3D}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);

        paint.setShader(new RadialGradient(w * 0.95f, h * 0.95f, w * 0.60f,
                new int[]{0x660A84FF, 0x000A84FF}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);

        // Thin highlight along the top edge.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(0x1FFFFFFF);
        rect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        // ---- HyperOS phone (left) ----
        final RectF leftPhone = new RectF(w * 0.085f, h * 0.16f, w * 0.35f, h * 0.80f);
        final float lpRadius = dp(14);
        paint.setShader(new LinearGradient(leftPhone.left, leftPhone.top, leftPhone.right, leftPhone.bottom,
                new int[]{Color.parseColor("#3B2519"), Color.parseColor("#211A17"), Color.parseColor("#15141B")},
                null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(leftPhone, lpRadius, lpRadius, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(0x80FF9A5C);
        canvas.drawRoundRect(leftPhone, lpRadius, lpRadius, paint);
        paint.setStyle(Paint.Style.FILL);

        // Header pill.
        paint.setColor(0x33FFFFFF);
        rect.set(leftPhone.left + dp(9), leftPhone.top + dp(9),
                leftPhone.left + dp(9) + leftPhone.width() * 0.42f, leftPhone.top + dp(13));
        canvas.drawRoundRect(rect, dp(2), dp(2), paint);

        // 2x2 app tiles.
        final float lpPad = leftPhone.width() * 0.16f;
        final float lpSize = (leftPhone.width() - lpPad * 3) / 2f;
        final int[] lpColors = {0xFFFF7A3D, 0x40FFFFFF, 0xCCFFFFFF, 0x40FFFFFF};
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 2; col++) {
                float l = leftPhone.left + lpPad + col * (lpSize + lpPad);
                float t = leftPhone.top + lpPad * 2.8f + row * (lpSize + lpPad);
                paint.setColor(lpColors[row * 2 + col]);
                rect.set(l, t, l + lpSize, t + lpSize);
                canvas.drawRoundRect(rect, lpSize * 0.28f, lpSize * 0.28f, paint);
            }
        }

        // Dock.
        paint.setColor(0x33FFFFFF);
        rect.set(leftPhone.left + lpPad, leftPhone.bottom - dp(15),
                leftPhone.right - lpPad, leftPhone.bottom - dp(10));
        canvas.drawRoundRect(rect, dp(2.5f), dp(2.5f), paint);

        // ---- Arrow between the two phones ----
        final float arrowY = h * 0.46f;
        final float arrowStart = leftPhone.right + dp(9);
        final float arrowEnd = w * 0.60f - dp(9);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.8f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(0xCCFFFFFF);
        canvas.drawLine(arrowStart, arrowY, arrowEnd, arrowY, paint);
        Path chevron = new Path();
        chevron.moveTo(arrowEnd - dp(5), arrowY - dp(5));
        chevron.lineTo(arrowEnd, arrowY);
        chevron.lineTo(arrowEnd - dp(5), arrowY + dp(5));
        canvas.drawPath(chevron, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x66FFFFFF);
        canvas.drawCircle(arrowStart, arrowY, dp(2.2f), paint);

        // Tiny HANDOFF label above the arrow.
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(7.5f));
        paint.setColor(0x99D5DDF0);
        canvas.drawText("HANDOFF", (arrowStart + arrowEnd) / 2f, arrowY - dp(9), paint);

        // ---- iOS phone (right) ----
        final RectF rightPhone = new RectF(w * 0.60f, h * 0.10f, w * 0.90f, h * 0.83f);
        final float rpRadius = dp(16);
        paint.setShader(new LinearGradient(rightPhone.left, rightPhone.top, rightPhone.right, rightPhone.bottom,
                new int[]{Color.parseColor("#0A84FF"), Color.parseColor("#3F9BFF"), Color.parseColor("#7CC9FF")},
                null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rightPhone, rpRadius, rpRadius, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(0x66FFFFFF);
        canvas.drawRoundRect(rightPhone, rpRadius, rpRadius, paint);
        paint.setStyle(Paint.Style.FILL);

        // Dynamic-island-like cutout (own drawing, no logo).
        paint.setColor(0xCC0A1024);
        float cutW = rightPhone.width() * 0.34f;
        rect.set(rightPhone.centerX() - cutW / 2f, rightPhone.top + dp(8),
                rightPhone.centerX() + cutW / 2f, rightPhone.top + dp(15));
        canvas.drawRoundRect(rect, dp(3.5f), dp(3.5f), paint);

        // 3x3 app grid.
        final float rpPad = rightPhone.width() * 0.14f;
        final float rpSize = (rightPhone.width() - rpPad * 4) / 3f;
        final int[] rpColors = {
                0xE6FFFFFF, 0x99FFFFFF, 0xE6FFFFFF,
                0x99FFFFFF, 0xFFFFD60A, 0x66FFFFFF,
                0xE6FFFFFF, 0x66FFFFFF, 0x99FFFFFF
        };
        final float gridTop = rightPhone.top + rightPhone.height() * 0.17f;
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                float l = rightPhone.left + rpPad + col * (rpSize + rpPad);
                float t = gridTop + row * (rpSize + rpPad);
                paint.setColor(rpColors[row * 3 + col]);
                rect.set(l, t, l + rpSize, t + rpSize);
                canvas.drawRoundRect(rect, rpSize * 0.28f, rpSize * 0.28f, paint);
            }
        }

        // Dock pill.
        paint.setColor(0x33FFFFFF);
        rect.set(rightPhone.left + rpPad, rightPhone.bottom - dp(22),
                rightPhone.right - rpPad, rightPhone.bottom - dp(9));
        canvas.drawRoundRect(rect, dp(5), dp(5), paint);

        // Labels under the phones.
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(9.5f));
        paint.setColor(0xDDDCE3F2);
        canvas.drawText("HyperOS", leftPhone.centerX(), h * 0.945f, paint);
        paint.setColor(0xFFFFFFFF);
        canvas.drawText("iOS", rightPhone.centerX(), h * 0.965f, paint);
    }
}
