package ru.dsh.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Large circular state-of-charge indicator. The bottom gap in the ring is
 * intentional; it makes the percentage the visual anchor of the screen.
 */
final class BatteryGaugeView extends View {
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint percentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();

    private int percent = -1;
    private int ringColor = Ui.ACCENT;
    private int statusColor = Ui.TEXT_DIM;
    private String status = "";

    BatteryGaugeView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    BatteryGaugeView(Context context) {
        super(context);
        init(context);
    }

    private void init(Context context) {
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(0xFF1B2D40);
        progressPaint.setStyle(Paint.Style.STROKE);
        progressPaint.setStrokeCap(Paint.Cap.ROUND);
        progressPaint.setColor(ringColor);

        valuePaint.setColor(Ui.TEXT);
        valuePaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        valuePaint.setTextAlign(Paint.Align.LEFT);

        percentPaint.setColor(Ui.TEXT);
        percentPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        percentPaint.setTextAlign(Paint.Align.LEFT);

        labelPaint.setColor(Ui.TEXT_MUTED);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setLetterSpacing(0.16f);

        statusPaint.setTextAlign(Paint.Align.CENTER);
        statusPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void setData(int percent, String statusText, int statusColor, int ringColor) {
        this.percent = Math.max(-1, Math.min(100, percent));
        this.status = statusText == null ? "" : statusText;
        this.statusColor = statusColor;
        this.ringColor = ringColor;
        progressPaint.setColor(ringColor);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        Context context = getContext();

        float stroke = Ui.dp(context, 12f);
        float size = Math.min(width, height) - stroke - Ui.dp(context, 6f);
        float radius = size / 2f;
        float cx = width / 2f;
        float cy = height / 2f;

        trackPaint.setStrokeWidth(stroke);
        progressPaint.setStrokeWidth(stroke);

        arcBounds.set(cx - radius, cy - radius, cx + radius, cy + radius);

        // A very soft tint in the middle makes the dial feel like a lit
        // instrument without adding visual noise.
        glowPaint.setShader(new RadialGradient(cx, cy, radius - stroke,
                new int[]{Ui.withAlpha(ringColor, 0.16f), 0x00000000},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius - stroke, glowPaint);

        canvas.drawArc(arcBounds, 135f, 270f, false, trackPaint);
        if (percent > 0) {
            float sweep = 270f * percent / 100f;
            canvas.drawArc(arcBounds, 135f, sweep, false, progressPaint);
        }

        float labelSize = Ui.sp(context, 10f);
        labelPaint.setTextSize(labelSize);
        canvas.drawText("УРОВЕНЬ", cx, cy - Ui.sp(context, 44f), labelPaint);

        float bigSize = Ui.sp(context, 66f);
        float smallSize = Ui.sp(context, 28f);
        valuePaint.setTextSize(bigSize);
        percentPaint.setTextSize(smallSize);
        Paint.FontMetrics bigMetrics = valuePaint.getFontMetrics();
        float valueBaseline = cy + Ui.sp(context, 1f)
                - (bigMetrics.ascent + bigMetrics.descent) / 2f;

        if (percent >= 0) {
            String number = String.valueOf(percent);
            float numberWidth = valuePaint.measureText(number);
            float percentWidth = percentPaint.measureText("%");
            float gap = Ui.sp(context, 2f);
            float totalWidth = numberWidth + gap + percentWidth;
            float startX = cx - totalWidth / 2f;
            canvas.drawText(number, startX, valueBaseline, valuePaint);
            canvas.drawText("%", startX + numberWidth + gap, valueBaseline, percentPaint);
        } else {
            String dash = "—";
            float dashWidth = valuePaint.measureText(dash);
            canvas.drawText(dash, cx - dashWidth / 2f, valueBaseline, valuePaint);
        }

        statusPaint.setColor(statusColor);
        float statusSize = Ui.sp(context, 11.5f);
        statusPaint.setTextSize(statusSize);
        float maxStatusWidth = radius * 1.45f;
        while (statusPaint.measureText(status) > maxStatusWidth
                && statusSize > Ui.sp(context, 8f)) {
            statusSize -= Ui.sp(context, 0.5f);
            statusPaint.setTextSize(statusSize);
        }
        canvas.drawText(status, cx, cy + Ui.sp(context, 49f), statusPaint);
    }
}
