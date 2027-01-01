package ru.dsh.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Time-based history chart for state-of-charge or temperature. The x-axis is
 * real time, not sample index, so a long logging gap is visible as a gap.
 */
final class StatsChartView extends View {
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();

    private List<BatteryStats.ChartPoint> points = Collections.emptyList();
    private boolean temperatureMode;
    private long sinceMs;
    private long nowMs;
    private long maxGapMs;
    private String startLabel = "";
    private String middleLabel = "";
    private String endLabel = "";

    StatsChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    StatsChartView(Context context) {
        super(context);
        init(context);
    }

    private void init(Context context) {
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1f, Ui.dp(context, 0.7f)));
        gridPaint.setColor(0x551D3348);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(Ui.dp(context, 2.2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        labelPaint.setTextSize(Ui.sp(context, 9f));
        labelPaint.setColor(Ui.TEXT_MUTED);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        placeholderPaint.setTextSize(Ui.sp(context, 12f));
        placeholderPaint.setColor(Ui.TEXT_MUTED);
        placeholderPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        placeholderPaint.setTextAlign(Paint.Align.CENTER);

        dotPaint.setStyle(Paint.Style.FILL);
    }

    void setData(List<BatteryStats.ChartPoint> data, boolean temperature,
            long sinceMs, long nowMs, long maxGapMs,
            String startLabel, String middleLabel, String endLabel) {
        this.points = data == null ? Collections.<BatteryStats.ChartPoint>emptyList()
                : new ArrayList<>(data);
        this.temperatureMode = temperature;
        this.sinceMs = sinceMs;
        this.nowMs = nowMs;
        this.maxGapMs = maxGapMs;
        this.startLabel = startLabel == null ? "" : startLabel;
        this.middleLabel = middleLabel == null ? "" : middleLabel;
        this.endLabel = endLabel == null ? "" : endLabel;
        setContentDescription(temperature
                ? "График температуры батареи за период"
                : "График уровня заряда за период");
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
        float bottom = height - Ui.dp(context, 23f);

        float[] ticks = yTicks();
        if (points.isEmpty() || ticks == null) {
            float baseline = height / 2f
                    - (placeholderPaint.getFontMetrics().ascent
                    + placeholderPaint.getFontMetrics().descent) / 2f;
            canvas.drawText("Нет данных за период", width / 2f, baseline,
                    placeholderPaint);
            return;
        }

        float yMin = ticks[0];
        float yMax = ticks[ticks.length - 1];
        float span = Math.max(0.001f, yMax - yMin);
        float plotLeft = left;
        float plotRight = width - right;
        float plotTop = top;
        float plotBottom = bottom;
        float plotWidth = Math.max(1f, plotRight - plotLeft);
        float plotHeight = Math.max(1f, plotBottom - plotTop);

        for (float tick : ticks) {
            float y = plotBottom - (tick - yMin) / span * plotHeight;
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint);
            labelPaint.setTextAlign(Paint.Align.RIGHT);
            labelPaint.setColor(Ui.TEXT_MUTED);
            float baseline = y - (labelPaint.getFontMetrics().ascent
                    + labelPaint.getFontMetrics().descent) / 2f;
            canvas.drawText(axisLabel(tick), plotLeft - Ui.dp(context, 6f),
                    baseline, labelPaint);
        }

        linePaint.setColor(temperatureMode ? Ui.WARM : Ui.ACCENT);
        dotPaint.setColor(temperatureMode ? Ui.WARM : Ui.ACCENT);
        linePath.reset();
        boolean started = false;
        long previousTs = 0L;
        float lastX = 0f;
        float lastY = 0f;
        boolean hasDot = false;
        long period = Math.max(1L, nowMs - sinceMs);

        for (BatteryStats.ChartPoint point : points) {
            Float value = temperatureMode ? point.temperatureC : point.level;
            if (value == null) {
                started = false;
                continue;
            }
            float x = plotLeft + (point.timestampMs - sinceMs) / (float) period
                    * plotWidth;
            x = Math.max(plotLeft, Math.min(plotRight, x));
            float y = plotBottom - (value - yMin) / span * plotHeight;
            if (!started || point.timestampMs - previousTs > maxGapMs) {
                linePath.moveTo(x, y);
                started = true;
            } else {
                linePath.lineTo(x, y);
            }
            previousTs = point.timestampMs;
            lastX = x;
            lastY = y;
            hasDot = true;
        }
        canvas.drawPath(linePath, linePaint);
        if (hasDot) {
            dotPaint.setColor(temperatureMode ? Ui.WARM : Ui.ACCENT);
            canvas.drawCircle(lastX, lastY, Ui.dp(context, 3f), dotPaint);
            dotPaint.setColor(Ui.SURFACE);
            canvas.drawCircle(lastX, lastY, Ui.dp(context, 1.2f), dotPaint);
        }

        labelPaint.setTextAlign(Paint.Align.LEFT);
        labelPaint.setColor(Ui.TEXT_MUTED);
        float timeBaseline = height - Ui.dp(context, 5f);
        canvas.drawText(startLabel, plotLeft, timeBaseline, labelPaint);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(middleLabel, (plotLeft + plotRight) / 2f, timeBaseline,
                labelPaint);
        labelPaint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(endLabel, plotRight, timeBaseline, labelPaint);
    }

    private float[] yTicks() {
        if (!temperatureMode) {
            return new float[]{0f, 50f, 100f};
        }
        float minimum = Float.MAX_VALUE;
        float maximum = -Float.MAX_VALUE;
        boolean found = false;
        for (BatteryStats.ChartPoint point : points) {
            if (point.temperatureC != null) {
                minimum = Math.min(minimum, point.temperatureC);
                maximum = Math.max(maximum, point.temperatureC);
                found = true;
            }
        }
        if (!found) {
            return null;
        }
        float lower = (float) Math.floor((minimum - 1f) / 5f) * 5f;
        float upper = (float) Math.ceil((maximum + 1f) / 5f) * 5f;
        if (upper - lower < 10f) {
            upper = lower + 10f;
        }
        return new float[]{lower, (lower + upper) / 2f, upper};
    }

    private String axisLabel(float value) {
        if (Math.abs(value - Math.rint(value)) < 0.01f) {
            return String.valueOf(Math.round(value));
        }
        return Ui.decimal(value, 1);
    }
}
