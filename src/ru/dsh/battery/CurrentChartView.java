package ru.dsh.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight signed-current chart. Positive values are charging current and
 * negative values are discharge current, so the zero line is always visible.
 */
final class CurrentChartView extends View {
    private static final int PLOT_POINTS = 90;

    private final List<Float> values = new ArrayList<>();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lastDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private boolean sensorAvailable = true;
    private boolean fullCharge;

    CurrentChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    CurrentChartView(Context context) {
        super(context);
        init(context);
    }

    private void init(Context context) {
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(Ui.dp(context, 2.2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(Ui.ACCENT);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1f, Ui.dp(context, 0.7f)));
        gridPaint.setColor(0x331D3348);

        labelPaint.setTextSize(Ui.sp(context, 9f));
        labelPaint.setColor(Ui.TEXT_MUTED);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setTextAlign(Paint.Align.RIGHT);

        placeholderPaint.setTextSize(Ui.sp(context, 12f));
        placeholderPaint.setColor(Ui.TEXT_MUTED);
        placeholderPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        placeholderPaint.setTextAlign(Paint.Align.CENTER);

        lastDotPaint.setStyle(Paint.Style.FILL);
        lastDotPaint.setColor(Ui.ACCENT);
    }

    void setData(List<Float> samples, boolean available) {
        sensorAvailable = available;
        fullCharge = false;
        values.clear();
        if (available && samples != null) {
            for (Float sample : samples) {
                if (sample != null && Float.isFinite(sample)) {
                    values.add(sample);
                }
            }
        }
        setContentDescription(available
                ? "График тока за последние три минуты"
                : "Датчик тока недоступен");
        invalidate();
    }

    void setFullCharge() {
        sensorAvailable = true;
        fullCharge = true;
        values.clear();
        setContentDescription("Заряд завершён");
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        Context context = getContext();
        float left = Ui.dp(context, 40f);
        float right = Ui.dp(context, 2f);
        float top = Ui.dp(context, 7f);
        float bottom = Ui.dp(context, 7f);

        if (!sensorAvailable || fullCharge || values.size() < 3) {
            String text;
            if (fullCharge) {
                text = "Заряд завершён";
            } else if (!sensorAvailable) {
                text = "Датчик тока недоступен";
            } else {
                text = "Собираем данные…";
            }
            float baseline = height / 2f
                    - (placeholderPaint.getFontMetrics().ascent
                    + placeholderPaint.getFontMetrics().descent) / 2f;
            canvas.drawText(text, width / 2f, baseline, placeholderPaint);
            return;
        }

        float maxAbs = 200f;
        for (Float value : values) {
            maxAbs = Math.max(maxAbs, Math.abs(value));
        }
        float yMax = (float) (Math.ceil(maxAbs / 500f) * 500f);
        float plotLeft = left;
        float plotRight = width - right;
        float plotTop = top;
        float plotBottom = height - bottom;
        float plotHeight = plotBottom - plotTop;
        float zeroY = plotTop + plotHeight / 2f;

        gridPaint.setColor(0x331D3348);
        canvas.drawLine(plotLeft, plotTop, plotRight, plotTop, gridPaint);
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, gridPaint);
        gridPaint.setColor(0x661D3348);
        canvas.drawLine(plotLeft, zeroY, plotRight, zeroY, gridPaint);

        Paint.FontMetrics metrics = labelPaint.getFontMetrics();
        float textOffset = (metrics.ascent + metrics.descent) / 2f;
        float labelX = plotLeft - Ui.dp(context, 7f);
        canvas.drawText("+" + compactNumber(yMax), labelX, plotTop - textOffset, labelPaint);
        canvas.drawText("0", labelX, zeroY - textOffset, labelPaint);
        canvas.drawText("−" + compactNumber(yMax), labelX, plotBottom - textOffset, labelPaint);

        int count = Math.min(values.size(), PLOT_POINTS);
        int first = values.size() - count;
        float plotWidth = plotRight - plotLeft;
        float stepX = count > 1 ? plotWidth / (count - 1) : 0f;
        float halfHeight = plotHeight / 2f;

        linePath.reset();
        float lastX = plotLeft;
        float lastY = zeroY;
        for (int i = 0; i < count; i++) {
            float value = values.get(first + i);
            float x = plotLeft + i * stepX;
            float y = zeroY - (value / yMax) * halfHeight;
            if (i == 0) {
                linePath.moveTo(x, y);
            } else {
                linePath.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
        }
        canvas.drawPath(linePath, linePaint);

        lastDotPaint.setColor(Ui.ACCENT);
        canvas.drawCircle(lastX, lastY, Ui.dp(context, 3f), lastDotPaint);
        lastDotPaint.setColor(Ui.SURFACE);
        canvas.drawCircle(lastX, lastY, Ui.dp(context, 1.2f), lastDotPaint);
    }

    private static String compactNumber(float value) {
        String text = String.format(Locale.ROOT, "%,d", Math.round(value));
        return text.replace(',', ' ');
    }
}
