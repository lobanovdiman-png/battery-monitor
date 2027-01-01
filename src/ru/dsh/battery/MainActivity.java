package ru.dsh.battery;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

/**
 * Single-screen battery dashboard. The data is always read from the device;
 * no network permission is requested.
 */
public final class MainActivity extends Activity {
    private static final int REQUEST_NOTIFICATIONS = 901;
    private static final int MAX_SAMPLES = 90;
    private static final long SAMPLE_INTERVAL_MS = 2000L;
    private static final Locale RU = Locale.forLanguageTag("ru-RU");
    private static final int DOT_OFF = 0xFF3D5065;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Float> samples = new ArrayDeque<>();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", RU);

    private BatteryInfoReader reader;
    private SharedPreferences preferences;
    private boolean resumed;
    private long lastSampleAtMs;
    private boolean suppressMonitorSwitch;
    private boolean awaitingNotificationPermission;

    private BatteryGaugeView gaugeView;
    private TextView updatedView;
    private TextView capacityValueView;
    private TextView capacitySourceChip;
    private TextView designValueView;
    private TextView wearValueView;
    private TextView capacityNoteView;
    private TextView monitorStateView;
    private View monitorDot;
    private CurrentChartView chartView;
    private TextView chartSourceNote;
    private Switch monitorSwitch;

    private MetricCell temperatureCell;
    private MetricCell currentCell;
    private MetricCell powerCell;
    private MetricCell voltageCell;
    private MetricCell chargeCell;
    private MetricCell etaCell;
    private MetricCell cyclesCell;
    private MetricCell technologyCell;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            refresh();
            handler.postDelayed(this, SAMPLE_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        reader = new BatteryInfoReader(this);
        preferences = getSharedPreferences(BatteryMonitorService.PREFS, MODE_PRIVATE);
        configureWindow();
        buildUi();
        BatteryInfo initial = reader.read();
        BatteryHistory.get(this).record(initial);
        applyInfo(initial);
        updateMonitorUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        long now = System.currentTimeMillis();
        if (lastSampleAtMs > 0 && now - lastSampleAtMs > 10_000L) {
            samples.clear();
            lastSampleAtMs = 0L;
            chartView.setData(Collections.<Float>emptyList(), true);
        }
        if (!awaitingNotificationPermission) {
            ensureMonitorState();
            updateMonitorUi();
        }
        handler.removeCallbacks(refreshRunnable);
        handler.post(refreshRunnable);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(refreshRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(refreshRunnable);
        super.onDestroy();
    }

    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(0xFF050B14);
        window.setNavigationBarColor(0xFF040911);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
        }
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundResource(R.drawable.bg_app);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int screenWidthDp = Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        int sideDp = Math.max(16, (screenWidthDp - 560) / 2);
        content.setPadding(Ui.dp(this, sideDp), Ui.dp(this, 15),
                Ui.dp(this, sideDp), Ui.dp(this, 34));

        addHeader(content);
        addGaugeCard(content);
        addCapacityCard(content);
        addStatsCard(content);
        addMetricsCard(content);
        addChartCard(content);
        addMonitorCard(content);
        addFooter(content);

        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private void addHeader(LinearLayout parent) {
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_stat_battery);
        icon.setColorFilter(Ui.ACCENT);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                Ui.dp(this, 27), Ui.dp(this, 27));
        iconParams.rightMargin = Ui.dp(this, 10);
        titleRow.addView(icon, iconParams);

        TextView title = Ui.text(this, "Батарея", 29f, Ui.TEXT, false);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleRow.addView(title);
        parent.addView(titleRow, matchWrap());

        LinearLayout subtitleRow = new LinearLayout(this);
        subtitleRow.setOrientation(LinearLayout.HORIZONTAL);
        subtitleRow.setGravity(Gravity.CENTER_VERTICAL);
        String model = (Build.MODEL == null || Build.MODEL.trim().isEmpty())
                ? "Android" : Build.MODEL;
        TextView deviceView = Ui.text(this, model + " · Android " + Build.VERSION.RELEASE,
                12f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams deviceParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        subtitleRow.addView(deviceView, deviceParams);

        updatedView = Ui.text(this, "", 12f, Ui.TEXT_MUTED, false);
        subtitleRow.addView(updatedView, wrapWrap());
        LinearLayout.LayoutParams subtitleParams = matchWrap();
        subtitleParams.topMargin = Ui.dp(this, 7);
        parent.addView(subtitleRow, subtitleParams);
    }

    private void addGaugeCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 2), Ui.dp(this, 1),
                Ui.dp(this, 2), Ui.dp(this, 1));
        gaugeView = new BatteryGaugeView(this);
        card.addView(gaugeView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 204)));
        parent.addView(card);
    }

    private void addCapacityCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, "ЁМКОСТЬ"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        capacitySourceChip = Ui.pill(this, "…", 9f, Ui.TEXT_MUTED,
                Ui.withAlpha(Ui.STROKE, 0.35f), Ui.STROKE);
        header.addView(capacitySourceChip, wrapWrap());
        card.addView(header, matchWrap());

        TextView label = Ui.text(this, "Фактическая ёмкость", 12f, Ui.TEXT_DIM, false);
        LinearLayout.LayoutParams labelParams = matchWrap();
        labelParams.topMargin = Ui.dp(this, 14);
        card.addView(label, labelParams);

        capacityValueView = Ui.text(this, "…", 36f, Ui.TEXT, true);
        capacityValueView.setLineSpacing(0f, 1.0f);
        LinearLayout.LayoutParams valueParams = matchWrap();
        valueParams.topMargin = Ui.dp(this, 4);
        card.addView(capacityValueView, valueParams);

        addDivider(card, 14, 12);

        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(Ui.text(this, "Проектная", 11f, Ui.TEXT_MUTED, false), wrapWrap());
        designValueView = Ui.text(this, "—", 16f, Ui.TEXT, true);
        LinearLayout.LayoutParams designParams = wrapWrap();
        designParams.topMargin = Ui.dp(this, 4);
        left.addView(designValueView, designParams);
        stats.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, Ui.dp(this, 10), 0);
        right.setPadding(Ui.dp(this, 10), 0, 0, 0);
        right.addView(Ui.text(this, "Износ", 11f, Ui.TEXT_MUTED, false), wrapWrap());
        wearValueView = Ui.text(this, "—", 16f, Ui.TEXT, true);
        LinearLayout.LayoutParams wearParams = wrapWrap();
        wearParams.topMargin = Ui.dp(this, 4);
        right.addView(wearValueView, wearParams);
        stats.addView(right, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(stats, matchWrap());

        addDivider(card, 12, 10);

        capacityNoteView = Ui.text(this, "", 11f, Ui.TEXT_MUTED, false);
        capacityNoteView.setLineSpacing(0f, 1.24f);
        card.addView(capacityNoteView, matchWrap());
        parent.addView(card);
    }

    private void addMetricsCard(LinearLayout parent) {
        LinearLayout card = newCard();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 5));
        header.addView(Ui.label(this, "СЕЙЧАС"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(Ui.text(this, "в реальном времени", 10f, Ui.TEXT_MUTED, false),
                wrapWrap());
        card.addView(header, matchWrap());

        temperatureCell = metricCell("ТЕМПЕРАТУРА", 24f);
        currentCell = metricCell("ТОК", 24f);
        powerCell = metricCell("МОЩНОСТЬ", 24f);
        voltageCell = metricCell("НАПРЯЖЕНИЕ", 24f);
        chargeCell = metricCell("В БАТАРЕЕ", 17f);
        etaCell = metricCell("ВРЕМЯ", 20f);
        cyclesCell = metricCell("ЦИКЛЫ", 24f);
        technologyCell = metricCell("ТЕХНОЛОГИЯ", 20f);

        addMetricRow(card, temperatureCell, currentCell, true);
        addMetricRow(card, powerCell, voltageCell, true);
        addMetricRow(card, chargeCell, etaCell, true);
        addMetricRow(card, cyclesCell, technologyCell, false);
        parent.addView(card);
    }

    private void addStatsCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));
        card.setBackground(Ui.cardBackground(this, Ui.SURFACE,
                Ui.withAlpha(Ui.ACCENT, 0.35f)));
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription("Открыть статистику батареи");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout textColumn = new LinearLayout(this);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.addView(Ui.text(this, "Статистика и циклы", 16f, Ui.TEXT, true),
                wrapWrap());
        TextView subtitle = Ui.text(this, "Графики, расход и сеансы зарядки",
                12f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams subtitleParams = wrapWrap();
        subtitleParams.topMargin = Ui.dp(this, 4);
        textColumn.addView(subtitle, subtitleParams);
        row.addView(textColumn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(this, "›", 28f, Ui.ACCENT, false);
        row.addView(arrow, wrapWrap());
        card.addView(row, matchWrap());
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, StatsActivity.class));
            }
        });
        parent.addView(card);
    }

    private void addChartCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, "ТОК ВО ВРЕМЕНИ"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView range = Ui.text(this, "3 МИН · мА", 10f, Ui.TEXT_MUTED, true);
        range.setLetterSpacing(0.06f);
        header.addView(range, wrapWrap());
        card.addView(header, matchWrap());

        chartView = new CurrentChartView(this);
        LinearLayout.LayoutParams chartParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 142));
        chartParams.topMargin = Ui.dp(this, 4);
        card.addView(chartView, chartParams);
        chartView.setData(Collections.<Float>emptyList(), true);

        chartSourceNote = Ui.text(this,
                "Ток — средняя оценка за минуту по счётчику заряда: система не отдаёт его напрямую.",
                10f, Ui.TEXT_MUTED, false);
        chartSourceNote.setLineSpacing(0f, 1.2f);
        chartSourceNote.setVisibility(View.GONE);
        LinearLayout.LayoutParams noteParams = matchWrap();
        noteParams.topMargin = Ui.dp(this, 5);
        card.addView(chartSourceNote, noteParams);
        parent.addView(card);
    }

    private void addMonitorCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, "ФОНОВАЯ СЛЕЖКА"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        monitorSwitch = new Switch(this);
        monitorSwitch.setContentDescription("Фоновая слежка");
        monitorSwitch.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0xFFFFFFFF, 0xFF8A9CB0}));
        monitorSwitch.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Ui.ACCENT, 0xFF293C50}));
        monitorSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (suppressMonitorSwitch) {
                    return;
                }
                if (isChecked) {
                    requestMonitorEnable();
                } else {
                    disableMonitor();
                }
            }
        });
        header.addView(monitorSwitch, wrapWrap());
        card.addView(header, matchWrap());

        TextView description = Ui.text(this,
                "Уведомление в шторке с показателями и запись истории.",
                13f, Ui.TEXT_DIM, false);
        description.setLineSpacing(0f, 1.17f);
        LinearLayout.LayoutParams descriptionParams = matchWrap();
        descriptionParams.topMargin = Ui.dp(this, 10);
        card.addView(description, descriptionParams);

        TextView rules = Ui.text(this,
                "Тревога: нагрев от 43 °C, заряд ниже 15 %.",
                12f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams rulesParams = matchWrap();
        rulesParams.topMargin = Ui.dp(this, 6);
        card.addView(rules, rulesParams);

        LinearLayout stateRow = new LinearLayout(this);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        monitorDot = Ui.dot(this, DOT_OFF, 8);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(
                Ui.dp(this, 8), Ui.dp(this, 8));
        dotParams.rightMargin = Ui.dp(this, 7);
        monitorDot.setLayoutParams(dotParams);
        stateRow.addView(monitorDot);
        monitorStateView = Ui.text(this, "Выключена", 12f, Ui.TEXT_MUTED, false);
        stateRow.addView(monitorStateView, wrapWrap());
        LinearLayout.LayoutParams stateParams = matchWrap();
        stateParams.topMargin = Ui.dp(this, 12);
        card.addView(stateRow, stateParams);
        parent.addView(card);
    }

    private void addFooter(LinearLayout parent) {
        TextView footer = Ui.text(this,
                "Данные считываются локально и никуда не отправляются.",
                11f, Ui.TEXT_MUTED, false);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = Ui.dp(this, 18);
        parent.addView(footer, params);
    }

    private LinearLayout newCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.cardBackground(this, Ui.SURFACE, Ui.STROKE));
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = Ui.dp(this, 12);
        card.setLayoutParams(params);
        return card;
    }

    private void addDivider(LinearLayout card, int topDp, int bottomDp) {
        View divider = new View(this);
        divider.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.7f)));
        params.topMargin = Ui.dp(this, topDp);
        params.bottomMargin = Ui.dp(this, bottomDp);
        card.addView(divider, params);
    }

    private MetricCell metricCell(String label, float valueSizeSp) {
        MetricCell cell = new MetricCell();
        cell.root = new LinearLayout(this);
        cell.root.setOrientation(LinearLayout.VERTICAL);
        cell.label = Ui.text(this, label, 10f, Ui.TEXT_MUTED, true);
        cell.label.setLetterSpacing(0.08f);
        cell.root.addView(cell.label, wrapWrap());
        cell.value = Ui.text(this, "—", valueSizeSp, Ui.TEXT, true);
        LinearLayout.LayoutParams valueParams = wrapWrap();
        valueParams.topMargin = Ui.dp(this, 4);
        cell.root.addView(cell.value, valueParams);
        cell.caption = Ui.text(this, "", 11f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams captionParams = wrapWrap();
        captionParams.topMargin = Ui.dp(this, 3);
        cell.root.addView(cell.caption, captionParams);
        return cell;
    }

    private void addMetricRow(LinearLayout card, MetricCell left, MetricCell right,
            boolean dividerAfter) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 18), Ui.dp(this, 11),
                Ui.dp(this, 18), Ui.dp(this, 11));
        left.root.setPadding(0, 0, Ui.dp(this, 10), 0);
        right.root.setPadding(Ui.dp(this, 10), 0, 0, 0);
        row.addView(left.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(right.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, matchWrap());
        if (dividerAfter) {
            addDivider(card, 0, 0);
        }
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void refresh() {
        BatteryInfo info = reader.read();
        BatteryHistory.get(this).record(info);
        applyInfo(info);
        if (info.currentMa == null) {
            if (info.isFull()) {
                chartView.setFullCharge();
            } else {
                chartView.setData(Collections.<Float>emptyList(), info.currentEstimatePending);
            }
            return;
        }
        if (lastSampleAtMs > 0 && info.updatedAtMs - lastSampleAtMs > 10_000L) {
            samples.clear();
        }
        samples.addLast(info.currentMa);
        while (samples.size() > MAX_SAMPLES) {
            samples.removeFirst();
        }
        lastSampleAtMs = info.updatedAtMs;
        chartView.setData(new ArrayList<>(samples), true);
    }

    private void applyInfo(BatteryInfo info) {
        int ringColor = ringColor(info);
        gaugeView.setData(info.percent, info.statusCaption(), statusColor(info), ringColor);
        gaugeView.setContentDescription("Заряд батареи " + Math.max(info.percent, 0)
                + " процентов, " + info.statusCaption());
        updatedView.setText("обновлено в " + timeFormat.format(new Date(info.updatedAtMs)));

        applyCapacity(info);
        applyMetrics(info);
        boolean counterCurrent = info.currentMa != null
                && info.currentSource == BatteryInfo.CURRENT_SOURCE_COUNTER;
        chartSourceNote.setVisibility(counterCurrent ? View.VISIBLE : View.GONE);
    }

    private void applyCapacity(BatteryInfo info) {
        if (info.actualCapacityMah == null) {
            capacityValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
            capacityValueView.setTextColor(Ui.TEXT_DIM);
            capacityValueView.setText("Недоступно");
        } else {
            capacityValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f);
            capacityValueView.setTextColor(Ui.TEXT);
            capacityValueView.setText(capacityValueText(info));
        }

        if (info.actualCapacityMah == null) {
            capacitySourceChip.setText("НЕТ ДАННЫХ");
            paintChip(Ui.TEXT_MUTED, Ui.withAlpha(Ui.STROKE, 0.35f), Ui.STROKE);
        } else if (info.capacitySource == BatteryInfo.SOURCE_SYSFS) {
            capacitySourceChip.setText("КОНТРОЛЛЕР");
            paintChip(Ui.ACCENT, Ui.withAlpha(Ui.ACCENT, 0.12f),
                    Ui.withAlpha(Ui.ACCENT, 0.35f));
        } else {
            capacitySourceChip.setText("ОЦЕНКА");
            paintChip(Ui.WARN, Ui.withAlpha(Ui.WARN, 0.11f),
                    Ui.withAlpha(Ui.WARN, 0.35f));
        }

        if (info.designCapacityMah == null) {
            designValueView.setText("—");
        } else {
            designValueView.setText(Ui.number(info.designCapacityMah) + " мА·ч");
        }

        Integer health = info.healthPercent();
        if (health == null) {
            wearValueView.setText("—");
        } else {
            int wear = Math.max(0, 100 - health);
            String prefix = info.capacitySource == BatteryInfo.SOURCE_SYSFS ? "" : "≈ ";
            wearValueView.setText(prefix + wear + " %");
        }
        capacityNoteView.setText(capacityNote(info));
    }

    private CharSequence capacityValueText(BatteryInfo info) {
        boolean estimated = info.capacitySource != BatteryInfo.SOURCE_SYSFS;
        SpannableStringBuilder text = new SpannableStringBuilder();
        if (estimated) {
            text.append("≈ ");
            text.setSpan(new ForegroundColorSpan(Ui.TEXT_DIM), 0, 2,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new RelativeSizeSpan(0.62f), 0, 2,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        text.append(Ui.number(info.actualCapacityMah));
        int unitStart = text.length();
        text.append(" мА·ч");
        text.setSpan(new ForegroundColorSpan(Ui.TEXT_DIM), unitStart, text.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new RelativeSizeSpan(0.5f), unitStart, text.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private void paintChip(int foreground, int fill, int stroke) {
        capacitySourceChip.setTextColor(foreground);
        GradientDrawable background = Ui.pillBackground(this, fill, stroke, 100f);
        capacitySourceChip.setBackground(background);
    }

    private String capacityNote(BatteryInfo info) {
        StringBuilder note = new StringBuilder();
        if (info.actualCapacityMah == null) {
            note.append("Система не отдаёт полную ёмкость, а счётчик заряда недоступен.");
        } else if (info.capacitySource == BatteryInfo.SOURCE_SYSFS) {
            note.append("Фактическая ёмкость — из контроллера батареи (charge_full).");
        } else if (info.capacitySource == BatteryInfo.SOURCE_CHARGE_COUNTER) {
            if (info.percent >= 100) {
                note.append("Фактическая ёмкость — по счётчику заряда при 100 % "
                        + "(полный заряд).");
            } else {
                note.append("Фактическая ёмкость — оценка: остаток заряда ÷ уровень");
                if (info.percent >= 0) {
                    note.append(" (").append(info.percent).append(" %)");
                }
                note.append(". Точнее у полного заряда.");
            }
        } else {
            note.append("Фактическая ёмкость — оценка по счётчику энергии.");
        }

        if (info.designCapacityMah != null) {
            note.append('\n');
            if (info.designFromSpec) {
                String model = (Build.MODEL == null || Build.MODEL.trim().isEmpty())
                        ? "этого устройства" : Build.MODEL;
                note.append("Проектная ").append(Ui.number(info.designCapacityMah))
                        .append(" мА·ч — справочно для ").append(model)
                        .append(" (типичная).");
            } else {
                note.append("Проектная ёмкость — из контроллера (charge_full_design).");
            }
        }

        ShizukuBatteryData.Snapshot raw = ShizukuBatteryData.cached(this);
        if (raw != null && (raw.ratedMah != null || raw.typicalMah != null
                || raw.learnedMah != null)) {
            note.append('\n').append("Android:");
            if (raw.ratedMah != null) {
                note.append(" rated ").append(Ui.number(raw.ratedMah));
            }
            if (raw.typicalMah != null) {
                note.append(" / typical ").append(Ui.number(raw.typicalMah));
            }
            if (raw.learnedMah != null) {
                note.append(" / learned ").append(Ui.number(raw.learnedMah));
            }
            note.append(" мА·ч (Shizuku).");
        }

        String health = info.healthLabel();
        if (health != null) {
            note.append('\n').append("Состояние АКБ: ").append(health).append('.');
        }
        return note.toString();
    }

    private void applyMetrics(BatteryInfo info) {
        if (info.temperatureC == null) {
            setMetric(temperatureCell, "н/д", Ui.TEXT_DIM, "нет датчика");
        } else {
            float temp = info.temperatureC;
            int color = Ui.TEXT;
            String caption = "норма";
            if (temp >= 43f) {
                color = Ui.BAD;
                caption = "перегрев";
            } else if (temp >= 38f) {
                color = Ui.WARN;
                caption = "тёплая";
            } else if (temp <= 5f) {
                color = Ui.CYAN;
                caption = "холод";
            }
            setMetric(temperatureCell, Ui.decimal(temp, 1) + " °C", color, caption);
        }

        if (info.currentMa == null) {
            if (info.currentEstimatePending) {
                setMetric(currentCell, "…", Ui.TEXT_DIM, "собираем данные");
            } else if (info.isFull()) {
                setMetric(currentCell, "0 мА", Ui.TEXT_DIM, "заряд завершён");
            } else {
                setMetric(currentCell, "н/д", Ui.TEXT_DIM, "нет датчика");
            }
        } else {
            float current = info.currentMa;
            boolean derived = info.currentSource == BatteryInfo.CURRENT_SOURCE_COUNTER;
            String prefix = derived ? "≈ " : "";
            if (Math.abs(current) < 10f) {
                setMetric(currentCell, "0 мА", Ui.TEXT_DIM, "нет тока");
            } else if (current > 0f) {
                setMetric(currentCell, prefix + "+" + currentMagnitude(current), Ui.CYAN,
                        derived ? "по счётчику" : "заряд");
            } else {
                setMetric(currentCell, prefix + "−" + currentMagnitude(current), Ui.WARM,
                        derived ? "по счётчику" : "разряд");
            }
        }

        Float power = info.powerW();
        if (power == null) {
            if (info.isFull()) {
                setMetric(powerCell, "0,0 Вт", Ui.TEXT_DIM, "заряд завершён");
            } else {
                setMetric(powerCell, "н/д", Ui.TEXT_DIM, "нет данных");
            }
        } else {
            float magnitude = Math.abs(power);
            String caption;
            int color;
            if (power > 0.05f) {
                caption = "в батарею";
                color = Ui.CYAN;
            } else if (power < -0.05f) {
                caption = "из батареи";
                color = Ui.WARM;
            } else {
                caption = "нет нагрузки";
                color = Ui.TEXT_DIM;
            }
            setMetric(powerCell, Ui.decimal(magnitude, 1) + " Вт", color, caption);
        }

        if (info.voltageMv == null) {
            setMetric(voltageCell, "н/д", Ui.TEXT_DIM, "нет данных");
        } else {
            setMetric(voltageCell, Ui.decimal(info.voltageMv / 1000f, 2) + " В",
                    Ui.TEXT, "на клеммах");
        }

        if (info.chargeCounterMah == null) {
            setMetric(chargeCell, "н/д", Ui.TEXT_DIM, "нет счётчика");
        } else {
            setMetric(chargeCell, Ui.number(info.chargeCounterMah.intValue()) + " мА·ч",
                    Ui.TEXT, info.isFull() ? "полный заряд" : "остаток");
        }

        if (info.isFull()) {
            etaCell.label.setText("ЗАРЯД");
            setMetric(etaCell, "готово", Ui.ACCENT, "заряд завершён");
        } else {
            etaCell.label.setText(info.etaLabel().toUpperCase(RU));
            Integer eta = info.etaMinutes();
            if (eta == null) {
                setMetric(etaCell, "—", Ui.TEXT_DIM, "нет данных");
            } else if (info.currentMa != null && info.currentMa > 50f
                    && info.percent >= 100) {
                setMetric(etaCell, "готово", Ui.ACCENT, "полный заряд");
            } else {
                setMetric(etaCell, Ui.minutes(eta), Ui.TEXT, "оценка");
            }
        }

        Integer cycles = info.cycleCount;
        String cyclesCaption = "циклов";
        if (cycles == null) {
            ShizukuBatteryData.Snapshot raw = ShizukuBatteryData.cached(this);
            if (raw != null && raw.cycleCount != null) {
                cycles = raw.cycleCount;
                cyclesCaption = "через Shizuku";
            }
        }
        if (cycles == null) {
            setMetric(cyclesCell, "н/д", Ui.TEXT_DIM, "недоступно");
        } else {
            setMetric(cyclesCell, Ui.number(cycles), Ui.TEXT, cyclesCaption);
        }

        if (info.technology == null || info.technology.trim().isEmpty()) {
            setMetric(technologyCell, "н/д", Ui.TEXT_DIM, "тип элемента");
        } else {
            setMetric(technologyCell, info.technology, Ui.TEXT, "тип элемента");
        }
    }

    private static void setMetric(MetricCell cell, String value, int color, String caption) {
        cell.value.setText(value);
        cell.value.setTextColor(color);
        cell.caption.setText(caption);
    }

    private static String currentMagnitude(float currentMa) {
        float magnitude = Math.abs(currentMa);
        if (magnitude >= 1000f) {
            return Ui.decimal(magnitude / 1000f, 2) + " А";
        }
        return Math.round(magnitude) + " мА";
    }

    private static int statusColor(BatteryInfo info) {
        switch (info.status) {
            case android.os.BatteryManager.BATTERY_STATUS_CHARGING:
                return Ui.CYAN;
            case android.os.BatteryManager.BATTERY_STATUS_FULL:
                return Ui.ACCENT;
            case android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                return Ui.WARN;
            case android.os.BatteryManager.BATTERY_STATUS_DISCHARGING:
                return Ui.TEXT_DIM;
            default:
                return Ui.TEXT_MUTED;
        }
    }

    private static int ringColor(BatteryInfo info) {
        if (info.percent < 0) {
            return Ui.TEXT_MUTED;
        }
        if (info.percent <= 15) {
            return Ui.BAD;
        }
        if (info.percent <= 35) {
            return Ui.WARN;
        }
        return Ui.ACCENT;
    }

    private boolean hasNotificationPermission() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean startMonitorService() {
        try {
            startForegroundService(new Intent(this, BatteryMonitorService.class));
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void requestMonitorEnable() {
        if (!hasNotificationPermission()) {
            awaitingNotificationPermission = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
            return;
        }
        preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, true).apply();
        if (!startMonitorService()) {
            preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
            updateMonitorUi();
            Toast.makeText(this, "Не удалось запустить фоновую слежку",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        updateMonitorUi();
        Toast.makeText(this, "Фоновая слежка включена", Toast.LENGTH_SHORT).show();
    }

    private void disableMonitor() {
        preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
        stopService(new Intent(this, BatteryMonitorService.class));
        updateMonitorUi();
        Toast.makeText(this, "Фоновая слежка выключена", Toast.LENGTH_SHORT).show();
    }

    /**
     * Starts the service again if the user had opted in and Android killed the
     * process. Called when the activity becomes visible.
     */
    private void ensureMonitorState() {
        if (!preferences.getBoolean(BatteryMonitorService.KEY_ENABLED, false)) {
            return;
        }
        if (!hasNotificationPermission()) {
            preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
            return;
        }
        if (!BatteryMonitorService.sRunning && !startMonitorService()) {
            preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
            Toast.makeText(this, "Не удалось запустить фоновую слежку",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void updateMonitorUi() {
        boolean enabled = preferences.getBoolean(BatteryMonitorService.KEY_ENABLED, false);
        if (monitorSwitch != null) {
            suppressMonitorSwitch = true;
            monitorSwitch.setChecked(enabled);
            suppressMonitorSwitch = false;
        }
        if (monitorStateView != null) {
            monitorStateView.setText(enabled ? "Активна" : "Выключена");
            monitorStateView.setTextColor(enabled ? Ui.ACCENT : Ui.TEXT_MUTED);
        }
        if (monitorDot != null) {
            monitorDot.setBackground(Ui.dotBackground(this, enabled ? Ui.ACCENT : DOT_OFF));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_NOTIFICATIONS) {
            return;
        }
        awaitingNotificationPermission = false;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, true).apply();
            if (!startMonitorService()) {
                preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
                Toast.makeText(this, "Не удалось запустить фоновую слежку",
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Фоновая слежка включена", Toast.LENGTH_SHORT).show();
            }
        } else {
            preferences.edit().putBoolean(BatteryMonitorService.KEY_ENABLED, false).apply();
            Toast.makeText(this,
                    "Без разрешения на уведомления фоновая слежка недоступна",
                    Toast.LENGTH_LONG).show();
        }
        updateMonitorUi();
    }

    private static final class MetricCell {
        LinearLayout root;
        TextView label;
        TextView value;
        TextView caption;
    }
}
