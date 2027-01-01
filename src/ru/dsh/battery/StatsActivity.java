package ru.dsh.battery;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * History analysis screen. All numbers come from locally recorded charge
 * counter, level, temperature and voltage samples.
 */
public final class StatsActivity extends Activity {
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final long[] PERIODS = {
            DAY_MS, 7L * DAY_MS, 30L * DAY_MS
    };
    private static final String[] PERIOD_LABELS = {
            "24 часа", "7 дней", "30 дней"
    };
    private static final Locale RU = Locale.forLanguageTag("ru-RU");
    private static final long AUTO_REFRESH_MS = 30_000L;
    private static final long LOG_POLL_MS = 10_000L;
    private static final long SHIZUKU_CACHE_MS = 12L * 60L * 60L * 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat dayFormat = new SimpleDateFormat("d MMM", RU);
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", RU);
    private final SimpleDateFormat dateTimeFormat = new SimpleDateFormat("dd.MM HH:mm", RU);

    private BatteryHistory history;
    private BatteryInfoReader reader;
    private SharedPreferences preferences;
    private boolean resumed;
    private int selectedPeriod;
    private int loadSequence;

    private TextView[] periodChips;
    private TextView rangeView;
    private TextView warningView;
    private TextView cyclesValue;
    private TextView cyclesCaption;
    private TextView dischargedValue;
    private TextView dischargedWh;
    private TextView chargedValue;
    private TextView chargedWh;
    private StatCell sessionsCell;
    private StatCell capacityCell;
    private StatCell temperatureCell;
    private StatCell voltageCell;
    private StatCell levelCell;
    private StatCell coverageCell;
    private StatsChartView levelChart;
    private StatsChartView temperatureChart;
    private LinearLayout sessionsContainer;
    private TextView sessionsOverflow;
    private TextView shizukuStatusChip;
    private TextView shizukuValue;
    private TextView shizukuCaption;
    private TextView shizukuCapacityView;
    private TextView shizukuAction;
    private boolean shizukuFetching;
    private boolean shizukuPermissionDenied;
    private String shizukuError;

    private final Runnable autoRefresh = new Runnable() {
        @Override
        public void run() {
            if (resumed) {
                loadStats();
                handler.postDelayed(this, AUTO_REFRESH_MS);
            }
        }
    };

    private final Runnable historyPoller = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            BatteryHistory.get(StatsActivity.this).record(reader.read());
            handler.postDelayed(this, LOG_POLL_MS);
        }
    };

    private final Shizuku.OnRequestPermissionResultListener shizukuPermissionListener =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != ShizukuBatteryData.REQUEST_CODE) {
                        return;
                    }
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        shizukuPermissionDenied = false;
                        shizukuError = null;
                        fetchShizuku(true);
                    } else {
                        shizukuPermissionDenied = true;
                        shizukuError = null;
                        updateShizukuCard();
                    }
                }
            };

    private final Shizuku.OnBinderReceivedListener shizukuBinderListener =
            new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    maybeAutoFetchShizuku();
                    updateShizukuCard();
                }
            };

    private final Shizuku.OnBinderDeadListener shizukuBinderDeadListener =
            new Shizuku.OnBinderDeadListener() {
                @Override
                public void onBinderDead() {
                    shizukuError = null;
                    updateShizukuCard();
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        history = BatteryHistory.get(this);
        reader = new BatteryInfoReader(this);
        preferences = getSharedPreferences(BatteryMonitorService.PREFS, MODE_PRIVATE);
        configureWindow();
        buildUi();
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener, handler);
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener, handler);
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener, handler);
        updateShizukuCard();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        loadStats();
        handler.removeCallbacks(autoRefresh);
        handler.removeCallbacks(historyPoller);
        handler.postDelayed(autoRefresh, AUTO_REFRESH_MS);
        handler.post(historyPoller);
        maybeAutoFetchShizuku();
        updateShizukuCard();
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(autoRefresh);
        handler.removeCallbacks(historyPoller);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(autoRefresh);
        handler.removeCallbacks(historyPoller);
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener);
        Shizuku.removeBinderReceivedListener(shizukuBinderListener);
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener);
        executor.shutdownNow();
        super.onDestroy();
    }

    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(0xFF050B14);
        window.setNavigationBarColor(0xFF040911);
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
        addPeriodSelector(content);
        addSummaryCard(content);
        addShizukuCard(content);
        addDetailsCard(content);
        addChartCard(content, false);
        addChartCard(content, true);
        addSessionsCard(content);
        addFooter(content);

        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private void addHeader(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = Ui.text(this, "←", 22f, Ui.TEXT, true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(Ui.dp(this, 10), Ui.dp(this, 2),
                Ui.dp(this, 10), Ui.dp(this, 4));
        back.setBackground(Ui.pillBackground(this, Ui.SURFACE_2, Ui.STROKE, 100f));
        back.setContentDescription("Назад");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        row.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = Ui.text(this, "Статистика", 27f, Ui.TEXT, false);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.leftMargin = Ui.dp(this, 12);
        row.addView(title, titleParams);
        parent.addView(row, matchWrap());
    }

    private void addPeriodSelector(LinearLayout parent) {
        LinearLayout selector = new LinearLayout(this);
        selector.setOrientation(LinearLayout.HORIZONTAL);
        selector.setBackground(Ui.cardBackground(this, Ui.SURFACE, Ui.STROKE));
        selector.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 4), Ui.dp(this, 4));

        periodChips = new TextView[PERIOD_LABELS.length];
        for (int i = 0; i < PERIOD_LABELS.length; i++) {
            final int index = i;
            TextView chip = Ui.text(this, PERIOD_LABELS[i], 13f, Ui.TEXT_DIM, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(this, 4), Ui.dp(this, 10),
                    Ui.dp(this, 4), Ui.dp(this, 10));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (selectedPeriod != index) {
                        selectedPeriod = index;
                        updatePeriodChips();
                        loadStats();
                    }
                }
            });
            periodChips[i] = chip;
            selector.addView(chip, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams selectorParams = matchWrap();
        selectorParams.topMargin = Ui.dp(this, 14);
        parent.addView(selector, selectorParams);
        updatePeriodChips();

        rangeView = Ui.text(this, "", 12f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams rangeParams = matchWrap();
        rangeParams.topMargin = Ui.dp(this, 9);
        parent.addView(rangeView, rangeParams);

        warningView = Ui.text(this,
                "Фоновая слежка выключена. История пополняется только при открытом приложении.",
                12f, Ui.WARN, false);
        warningView.setLineSpacing(0f, 1.18f);
        warningView.setPadding(Ui.dp(this, 12), Ui.dp(this, 9),
                Ui.dp(this, 12), Ui.dp(this, 9));
        warningView.setBackground(Ui.pillBackground(this,
                Ui.withAlpha(Ui.WARN, 0.11f), Ui.withAlpha(Ui.WARN, 0.3f), 16f));
        warningView.setVisibility(View.GONE);
        LinearLayout.LayoutParams warningParams = matchWrap();
        warningParams.topMargin = Ui.dp(this, 10);
        parent.addView(warningView, warningParams);
    }

    private void addSummaryCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));

        card.addView(Ui.label(this, "ЦИКЛЫ ЗАРЯДА/РАЗРЯДА"), matchWrap());
        cyclesValue = Ui.text(this, "…", 40f, Ui.TEXT_DIM, true);
        cyclesValue.setLineSpacing(0f, 0.96f);
        LinearLayout.LayoutParams cyclesParams = matchWrap();
        cyclesParams.topMargin = Ui.dp(this, 8);
        card.addView(cyclesValue, cyclesParams);
        cyclesCaption = Ui.text(this, "эквивалент по разряженной ёмкости",
                11f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams cyclesCaptionParams = matchWrap();
        cyclesCaptionParams.topMargin = Ui.dp(this, 4);
        card.addView(cyclesCaption, cyclesCaptionParams);

        addDivider(card, 14, 12);

        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, Ui.dp(this, 10), 0);
        left.addView(Ui.label(this, "РАЗРЯЖЕНО"), wrapWrap());
        dischargedValue = Ui.text(this, "—", 20f, Ui.TEXT, true);
        LinearLayout.LayoutParams valueParams = wrapWrap();
        valueParams.topMargin = Ui.dp(this, 4);
        left.addView(dischargedValue, valueParams);
        dischargedWh = Ui.text(this, "", 11f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams captionParams = wrapWrap();
        captionParams.topMargin = Ui.dp(this, 2);
        left.addView(dischargedWh, captionParams);
        columns.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(Ui.dp(this, 10), 0, 0, 0);
        right.addView(Ui.label(this, "ЗАРЯЖЕНО"), wrapWrap());
        chargedValue = Ui.text(this, "—", 20f, Ui.TEXT, true);
        LinearLayout.LayoutParams chargedParams = wrapWrap();
        chargedParams.topMargin = Ui.dp(this, 4);
        right.addView(chargedValue, chargedParams);
        chargedWh = Ui.text(this, "", 11f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams chargedCaptionParams = wrapWrap();
        chargedCaptionParams.topMargin = Ui.dp(this, 2);
        right.addView(chargedWh, chargedCaptionParams);
        columns.addView(right, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(columns, matchWrap());
        parent.addView(card);
    }

    private void addShizukuCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 11));
        card.setBackground(Ui.cardBackground(this, Ui.SURFACE,
                Ui.withAlpha(Ui.CYAN, 0.3f)));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, "АППАРАТНЫЙ СЧЁТЧИК"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shizukuStatusChip = Ui.pill(this, "SHIZUKU", 9f, Ui.TEXT_MUTED,
                Ui.withAlpha(Ui.STROKE, 0.35f), Ui.STROKE);
        header.addView(shizukuStatusChip, wrapWrap());
        card.addView(header, matchWrap());

        shizukuValue = Ui.text(this, "—", 40f, Ui.TEXT_DIM, true);
        shizukuValue.setLineSpacing(0f, 0.96f);
        LinearLayout.LayoutParams valueParams = matchWrap();
        valueParams.topMargin = Ui.dp(this, 8);
        card.addView(shizukuValue, valueParams);

        shizukuCaption = Ui.text(this, "проверяем доступ…", 11f, Ui.TEXT_MUTED, false);
        shizukuCaption.setLineSpacing(0f, 1.18f);
        LinearLayout.LayoutParams captionParams = matchWrap();
        captionParams.topMargin = Ui.dp(this, 4);
        card.addView(shizukuCaption, captionParams);

        shizukuCapacityView = Ui.text(this, "", 11f, Ui.TEXT_MUTED, false);
        shizukuCapacityView.setLineSpacing(0f, 1.18f);
        LinearLayout.LayoutParams capacityParams = matchWrap();
        capacityParams.topMargin = Ui.dp(this, 8);
        card.addView(shizukuCapacityView, capacityParams);

        shizukuAction = Ui.text(this, "Подключить Shizuku", 13f, Ui.BG, true);
        shizukuAction.setGravity(Gravity.CENTER);
        shizukuAction.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        shizukuAction.setBackground(Ui.pillBackground(this, Ui.ACCENT, Ui.ACCENT, 100f));
        shizukuAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onShizukuAction();
            }
        });
        LinearLayout.LayoutParams actionParams = matchWrap();
        actionParams.topMargin = Ui.dp(this, 11);
        card.addView(shizukuAction, actionParams);
        parent.addView(card);
    }

    private void maybeAutoFetchShizuku() {
        if (shizukuFetching || !resumed) {
            return;
        }
        if (!ShizukuBatteryData.hasPermission()) {
            return;
        }
        ShizukuBatteryData.Snapshot cached = ShizukuBatteryData.cached(this);
        long now = System.currentTimeMillis();
        if (cached.fetchedAtMs == 0L || now - cached.fetchedAtMs > SHIZUKU_CACHE_MS) {
            fetchShizuku(false);
        }
    }

    private void onShizukuAction() {
        if (shizukuFetching) {
            return;
        }
        if (!ShizukuBatteryData.isServiceAvailable()) {
            updateShizukuCard();
            return;
        }
        if (ShizukuBatteryData.hasPermission()) {
            fetchShizuku(true);
            return;
        }
        shizukuPermissionDenied = false;
        shizukuError = null;
        ShizukuBatteryData.requestPermission();
        updateShizukuCard();
    }

    private void fetchShizuku(boolean force) {
        if (shizukuFetching || !ShizukuBatteryData.hasPermission()) {
            updateShizukuCard();
            return;
        }
        if (!force) {
            ShizukuBatteryData.Snapshot cached = ShizukuBatteryData.cached(this);
            if (cached.fetchedAtMs != 0L) {
                return;
            }
        }
        shizukuFetching = true;
        shizukuError = null;
        shizukuPermissionDenied = false;
        updateShizukuCard();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                ShizukuBatteryData.Snapshot result = null;
                String failure = null;
                try {
                    result = ShizukuBatteryData.fetch(StatsActivity.this);
                } catch (Throwable t) {
                    failure = t.getMessage();
                    if (failure == null || failure.trim().isEmpty()) {
                        failure = "ошибка чтения";
                    }
                }
                final String error = failure;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        shizukuFetching = false;
                        shizukuError = error;
                        updateShizukuCard();
                    }
                });
            }
        });
    }

    private void updateShizukuCard() {
        if (shizukuValue == null) {
            return;
        }
        boolean available = ShizukuBatteryData.isServiceAvailable();
        boolean granted = available && ShizukuBatteryData.hasPermission();
        ShizukuBatteryData.Snapshot cached = ShizukuBatteryData.cached(this);

        if (granted) {
            shizukuStatusChip.setText("SHIZUKU");
            shizukuStatusChip.setTextColor(Ui.ACCENT);
            shizukuStatusChip.setBackground(Ui.pillBackground(this,
                    Ui.withAlpha(Ui.ACCENT, 0.12f), Ui.withAlpha(Ui.ACCENT, 0.35f), 100f));
        } else if (available) {
            shizukuStatusChip.setText("НЕТ ДОСТУПА");
            shizukuStatusChip.setTextColor(Ui.WARN);
            shizukuStatusChip.setBackground(Ui.pillBackground(this,
                    Ui.withAlpha(Ui.WARN, 0.11f), Ui.withAlpha(Ui.WARN, 0.32f), 100f));
        } else {
            shizukuStatusChip.setText("ОФЛАЙН");
            shizukuStatusChip.setTextColor(Ui.TEXT_MUTED);
            shizukuStatusChip.setBackground(Ui.pillBackground(this,
                    Ui.withAlpha(Ui.STROKE, 0.35f), Ui.STROKE, 100f));
        }

        if (cached.cycleCount != null) {
            shizukuValue.setText(Ui.number(cached.cycleCount));
            shizukuValue.setTextColor(Ui.TEXT);
        } else {
            shizukuValue.setText("—");
            shizukuValue.setTextColor(Ui.TEXT_DIM);
        }

        if (shizukuFetching) {
            shizukuCaption.setText("читаем системный журнал…");
        } else if (shizukuError != null) {
            shizukuCaption.setText("Ошибка: " + shizukuError);
        } else if (!available) {
            shizukuCaption.setText("Shizuku не запущен. Запустите его и откройте экран заново.");
        } else if (!granted) {
            shizukuCaption.setText(shizukuPermissionDenied
                    ? "Доступ не выдан. Его можно разрешить в приложении Shizuku."
                    : "Нужно разрешение Shizuku для чтения системного счётчика.");
        } else if (cached.cycleCount == null) {
            shizukuCaption.setText("Системный счётчик пока не найден в журнале.");
        } else {
            shizukuCaption.setText("циклов по данным системы Samsung · обновлено "
                    + dateTimeFormat.format(new Date(cached.fetchedAtMs)));
        }

        String capacity = systemCapacityText(cached);
        if (capacity.length() == 0) {
            shizukuCapacityView.setVisibility(View.GONE);
        } else {
            shizukuCapacityView.setVisibility(View.VISIBLE);
            shizukuCapacityView.setText(capacity);
        }

        if (shizukuFetching) {
            styleShizukuAction("Чтение…", false);
        } else if (!available) {
            styleShizukuAction("Shizuku не запущен", false);
        } else if (!granted) {
            styleShizukuAction("Подключить Shizuku", true);
        } else {
            styleShizukuAction("Обновить", true);
        }
    }

    private String systemCapacityText(ShizukuBatteryData.Snapshot snapshot) {
        StringBuilder text = new StringBuilder();
        if (snapshot.ratedMah != null || snapshot.typicalMah != null) {
            text.append("Android:");
            if (snapshot.ratedMah != null) {
                text.append(" rated ").append(Ui.number(snapshot.ratedMah));
            }
            if (snapshot.typicalMah != null) {
                text.append(" / typical ").append(Ui.number(snapshot.typicalMah));
            }
            text.append(" мА·ч.");
        }
        if (snapshot.estimatedMah != null || snapshot.learnedMah != null) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append("Система:");
            if (snapshot.estimatedMah != null) {
                text.append(" оценка ").append(Ui.number(snapshot.estimatedMah));
            }
            if (snapshot.learnedMah != null) {
                text.append(" / learned ").append(Ui.number(snapshot.learnedMah));
            }
            text.append(" мА·ч.");
        }
        return text.toString();
    }

    private void styleShizukuAction(String label, boolean enabled) {
        shizukuAction.setText(label);
        shizukuAction.setClickable(enabled);
        shizukuAction.setEnabled(enabled);
        shizukuAction.setAlpha(enabled ? 1f : 0.55f);
        if (enabled) {
            shizukuAction.setTextColor(Ui.BG);
            shizukuAction.setBackground(Ui.pillBackground(this,
                    Ui.ACCENT, Ui.ACCENT, 100f));
        } else {
            shizukuAction.setTextColor(Ui.TEXT_MUTED);
            shizukuAction.setBackground(Ui.pillBackground(this,
                    Ui.SURFACE_2, Ui.STROKE, 100f));
        }
    }

    private void addDetailsCard(LinearLayout parent) {
        LinearLayout card = newCard();
        TextView title = Ui.label(this, "ПОКАЗАТЕЛИ ЗА ПЕРИОД");
        title.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 4));
        card.addView(title, matchWrap());

        sessionsCell = statCell("СЕАНСОВ ЗАРЯДКИ", 20f);
        capacityCell = statCell("ЁМКОСТЬ", 16f);
        temperatureCell = statCell("ТЕМПЕРАТУРА", 17f);
        voltageCell = statCell("НАПРЯЖЕНИЕ", 17f);
        levelCell = statCell("УРОВЕНЬ ЗАРЯДА", 17f);
        coverageCell = statCell("ПОКРЫТИЕ", 20f);

        addStatRow(card, sessionsCell, capacityCell, true);
        addStatRow(card, temperatureCell, voltageCell, true);
        addStatRow(card, levelCell, coverageCell, false);
        parent.addView(card);
    }

    private void addChartCard(LinearLayout parent, boolean temperature) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, temperature ? "ТЕМПЕРАТУРА" : "ЗАРЯД ВО ВРЕМЕНИ"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView caption = Ui.text(this, temperature ? "°C" : "0–100 %",
                10f, Ui.TEXT_MUTED, true);
        header.addView(caption, wrapWrap());
        card.addView(header, matchWrap());

        StatsChartView chart = new StatsChartView(this);
        LinearLayout.LayoutParams chartParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 166));
        chartParams.topMargin = Ui.dp(this, 4);
        card.addView(chart, chartParams);
        if (temperature) {
            temperatureChart = chart;
        } else {
            levelChart = chart;
        }
        parent.addView(card);
    }

    private void addSessionsCard(LinearLayout parent) {
        LinearLayout card = newCard();
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 14));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.label(this, "ПОСЛЕДНИЕ ЗАРЯДКИ"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sessionsOverflow = Ui.text(this, "", 10f, Ui.TEXT_MUTED, false);
        header.addView(sessionsOverflow, wrapWrap());
        card.addView(header, matchWrap());

        sessionsContainer = new LinearLayout(this);
        sessionsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams containerParams = matchWrap();
        containerParams.topMargin = Ui.dp(this, 8);
        card.addView(sessionsContainer, containerParams);
        parent.addView(card);
    }

    private void addFooter(LinearLayout parent) {
        TextView footer = Ui.text(this,
                "Циклы — расчётный эквивалент по разряженной ёмкости. "
                        + "Аппаратный счётчик циклов читается через Shizuku, если доступ выдан. "
                        + "История хранится локально 35 дней.",
                11f, Ui.TEXT_MUTED, false);
        footer.setGravity(Gravity.CENTER);
        footer.setLineSpacing(0f, 1.2f);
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

    private StatCell statCell(String label, float valueSizeSp) {
        StatCell cell = new StatCell();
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

    private void addStatRow(LinearLayout card, StatCell left, StatCell right,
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

    private void updatePeriodChips() {
        for (int i = 0; i < periodChips.length; i++) {
            boolean selected = i == selectedPeriod;
            periodChips[i].setTextColor(selected ? 0xFF052017 : Ui.TEXT_DIM);
            GradientDrawable background = Ui.pillBackground(this,
                    selected ? Ui.ACCENT : 0x00000000,
                    selected ? 0x00000000 : 0x00000000, 100f);
            periodChips[i].setBackground(background);
        }
    }

    private void loadStats() {
        if (executor.isShutdown()) {
            return;
        }
        final long now = System.currentTimeMillis();
        final long since = now - PERIODS[selectedPeriod];
        final int sequence = ++loadSequence;
        final boolean backgroundEnabled = preferences.getBoolean(
                BatteryMonitorService.KEY_ENABLED, false);
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    List<BatteryReading> samples = history.loadSamplesSince(since);
                    BatteryReading fullCharge = history.loadLatestFullCharge();
                    BatteryStats stats = BatteryStats.compute(samples, fullCharge, since, now);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (sequence != loadSequence || isFinishing() || isDestroyed()) {
                                return;
                            }
                            applyStats(stats, backgroundEnabled);
                        }
                    });
                }
            });
        } catch (RuntimeException ignored) {
            // The screen is being destroyed.
        }
    }

    private void applyStats(final BatteryStats stats, boolean backgroundEnabled) {
        rangeView.setText(rangeLabel(stats));
        warningView.setVisibility(backgroundEnabled ? View.GONE : View.VISIBLE);

        boolean hasData = stats.sampleCount > 0;
        if (!hasData) {
            cyclesValue.setText("—");
            cyclesValue.setTextColor(Ui.TEXT_DIM);
            cyclesCaption.setText("данных за период пока нет");
            dischargedValue.setText("—");
            dischargedWh.setText("");
            chargedValue.setText("—");
            chargedWh.setText("");
        } else {
            if (stats.cyclesEquivalent == null) {
                cyclesValue.setText("—");
                cyclesValue.setTextColor(Ui.TEXT_DIM);
                cyclesCaption.setText("недостаточно разрядных данных");
            } else {
                cyclesValue.setText(formatCycles(stats.cyclesEquivalent));
                cyclesValue.setTextColor(Ui.ACCENT);
                cyclesCaption.setText("эквивалент по разряженной ёмкости");
            }
            dischargedValue.setText(mah(stats.dischargedUah));
            dischargedWh.setText(wh(stats.dischargedWh));
            chargedValue.setText(mah(stats.chargedUah));
            chargedWh.setText(wh(stats.chargedWh));
        }

        setStat(sessionsCell, hasData ? String.valueOf(stats.chargeSessionCount) : "—",
                hasData ? "за период" : "нет данных", hasData);
        if (stats.capacityMah != null) {
            setStat(capacityCell, Ui.number(stats.capacityMah) + " мА·ч",
                    stats.capacityMeasured ? "по заряду до 100 %" : "оценка", true);
        } else {
            setStat(capacityCell, "—", "данных пока мало", false);
        }
        setStat(temperatureCell, temperatureRange(stats),
                stats.avgTempC == null ? "нет замеров"
                        : "средняя " + Ui.decimal(stats.avgTempC, 1) + " °C",
                stats.minTempC != null);
        setStat(voltageCell, voltageRange(stats),
                stats.avgVoltageMv == null ? "нет замеров"
                        : "среднее " + Ui.decimal(stats.avgVoltageMv / 1000f, 2) + " В",
                stats.minVoltageMv != null);
        setStat(levelCell,
                stats.firstLevel >= 0 && stats.lastLevel >= 0
                        ? stats.firstLevel + " → " + stats.lastLevel + " %" : "—",
                "начало → конец", stats.firstLevel >= 0 && stats.lastLevel >= 0);
        if (hasData) {
            String sampleWord = plural(stats.sampleCount, "замер", "замера", "замеров");
            if (stats.sampleCount < 2) {
                setStat(coverageCell, "—", stats.sampleCount + " " + sampleWord, false);
            } else {
                setStat(coverageCell, coverage(stats.coverage),
                        stats.sampleCount + " " + sampleWord, true);
            }
        } else {
            setStat(coverageCell, "—", "нет замеров", false);
        }

        String startLabel;
        String middleLabel;
        String endLabel;
        if (selectedPeriod == 0) {
            startLabel = dateTimeFormat.format(new Date(stats.sinceMs));
            middleLabel = timeFormat.format(new Date((stats.sinceMs + stats.nowMs) / 2L));
            endLabel = dateTimeFormat.format(new Date(stats.nowMs));
        } else {
            startLabel = dayFormat.format(new Date(stats.sinceMs));
            middleLabel = dayFormat.format(new Date((stats.sinceMs + stats.nowMs) / 2L));
            endLabel = dayFormat.format(new Date(stats.nowMs));
        }
        levelChart.setData(stats.chartPoints, false, stats.sinceMs, stats.nowMs,
                stats.chartGapMs, startLabel, middleLabel, endLabel);
        temperatureChart.setData(stats.chartPoints, true, stats.sinceMs, stats.nowMs,
                stats.chartGapMs, startLabel, middleLabel, endLabel);
        populateSessions(stats);
    }

    private void populateSessions(BatteryStats stats) {
        sessionsContainer.removeAllViews();
        if (stats.sessions.isEmpty()) {
            TextView empty = Ui.text(this, "Сеансов зарядки за период нет.",
                    12f, Ui.TEXT_MUTED, false);
            sessionsContainer.addView(empty, wrapWrap());
            sessionsOverflow.setText("");
            return;
        }
        int total = stats.sessions.size();
        int from = Math.max(0, total - 5);
        sessionsOverflow.setText(total > 5 ? "показаны последние 5" : "");
        for (int i = total - 1; i >= from; i--) {
            BatteryStats.ChargeSession session = stats.sessions.get(i);
            sessionsContainer.addView(sessionRow(session), matchWrap());
            if (i > from) {
                addDivider(sessionsContainer, 10, 10);
            }
        }
    }

    private View sessionRow(BatteryStats.ChargeSession session) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView when = Ui.text(this, sessionRange(session), 12f, Ui.TEXT, false);
        top.addView(when, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (session.startLevel >= 0 && session.endLevel >= 0) {
            TextView percent = Ui.text(this,
                    session.startLevel + " → " + session.endLevel + " %",
                    12f, Ui.ACCENT, true);
            top.addView(percent, wrapWrap());
        }
        box.addView(top, matchWrap());

        StringBuilder detail = new StringBuilder();
        if (session.chargedUah > 0) {
            detail.append("Заряжено ").append(mah(session.chargedUah));
            detail.append(" · ");
        }
        detail.append("Длительность ").append(sessionDuration(session));
        TextView detailView = Ui.text(this, detail.toString(), 11f, Ui.TEXT_MUTED, false);
        LinearLayout.LayoutParams detailParams = wrapWrap();
        detailParams.topMargin = Ui.dp(this, 3);
        box.addView(detailView, detailParams);
        return box;
    }

    private String rangeLabel(BatteryStats stats) {
        if (selectedPeriod == 0) {
            return dayFormat.format(new Date(stats.sinceMs)) + ", "
                    + timeFormat.format(new Date(stats.sinceMs)) + " — "
                    + dayFormat.format(new Date(stats.nowMs)) + ", "
                    + timeFormat.format(new Date(stats.nowMs));
        }
        return dayFormat.format(new Date(stats.sinceMs)) + " — "
                + dayFormat.format(new Date(stats.nowMs));
    }

    private String sessionRange(BatteryStats.ChargeSession session) {
        String startDay = dayFormat.format(new Date(session.startTs));
        String startTime = timeFormat.format(new Date(session.startTs));
        if (session.ongoing) {
            return startDay + ", " + startTime + " → идёт";
        }
        String endDay = dayFormat.format(new Date(session.endTs));
        String endTime = timeFormat.format(new Date(session.endTs));
        if (startDay.equals(endDay)) {
            return startDay + ", " + startTime + " → " + endTime;
        }
        return startDay + ", " + startTime + " → " + endDay + ", " + endTime;
    }

    private String sessionDuration(BatteryStats.ChargeSession session) {
        long durationMs = Math.max(0L, session.endTs - session.startTs);
        int minutes = Math.max(1, Math.round(durationMs / 60000f));
        return Ui.minutes(minutes);
    }

    private static void setStat(StatCell cell, String value, String caption,
            boolean available) {
        cell.value.setText(value);
        cell.value.setTextColor(available ? Ui.TEXT : Ui.TEXT_DIM);
        cell.caption.setText(caption);
    }

    private static String mah(long uah) {
        long value = Math.round(uah / 1000.0);
        return Ui.number((int) value) + " мА·ч";
    }

    private static String wh(float value) {
        return Ui.decimal(value, 2) + " Вт·ч";
    }

    private static String coverage(float value) {
        float percent = value * 100f;
        if (percent >= 10f) {
            return Math.round(percent) + " %";
        }
        if (percent > 0f && percent < 0.1f) {
            return "< 0,1 %";
        }
        return Ui.decimal(percent, 1) + " %";
    }

    private static String plural(int value, String one, String few, String many) {
        int mod100 = Math.abs(value) % 100;
        if (mod100 >= 11 && mod100 <= 14) {
            return many;
        }
        int mod10 = mod100 % 10;
        if (mod10 == 1) {
            return one;
        }
        if (mod10 >= 2 && mod10 <= 4) {
            return few;
        }
        return many;
    }

    private static String formatCycles(float value) {
        if (value < 0.001f) {
            return "≈ < 0,001";
        }
        if (value < 0.1f) {
            return "≈ " + Ui.decimal(value, 3);
        }
        if (value < 10f) {
            return "≈ " + Ui.decimal(value, 2);
        }
        return Ui.decimal(value, 1);
    }

    private static String temperatureRange(BatteryStats stats) {
        if (stats.minTempC == null || stats.maxTempC == null) {
            return "—";
        }
        if (Math.abs(stats.maxTempC - stats.minTempC) < 0.05f) {
            return Ui.decimal(stats.minTempC, 1) + " °C";
        }
        return Ui.decimal(stats.minTempC, 1) + "–"
                + Ui.decimal(stats.maxTempC, 1) + " °C";
    }

    private static String voltageRange(BatteryStats stats) {
        if (stats.minVoltageMv == null || stats.maxVoltageMv == null) {
            return "—";
        }
        float min = stats.minVoltageMv / 1000f;
        float max = stats.maxVoltageMv / 1000f;
        if (Math.abs(max - min) < 0.005f) {
            return Ui.decimal(min, 2) + " В";
        }
        return Ui.decimal(min, 2) + "–" + Ui.decimal(max, 2) + " В";
    }

    private static final class StatCell {
        LinearLayout root;
        TextView label;
        TextView value;
        TextView caption;
    }
}
