package ru.dsh.battery;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

final class Ui {
    static final int BG = 0xFF060D17;
    static final int SURFACE = 0xFF0D1A29;
    static final int SURFACE_2 = 0xFF122235;
    static final int STROKE = 0xFF1D3348;
    static final int TEXT = 0xFFF1F6FB;
    static final int TEXT_DIM = 0xFFA2B6CA;
    static final int TEXT_MUTED = 0xFF6F859B;
    static final int ACCENT = 0xFF46D9A4;
    static final int CYAN = 0xFF5BC8F5;
    static final int WARN = 0xFFF4C258;
    static final int BAD = 0xFFFB7185;
    static final int WARM = 0xFFF3A35C;

    private static final Locale RU = Locale.forLanguageTag("ru-RU");

    private Ui() {
    }

    static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    static float sp(Context context, float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics());
    }

    static TextView text(Context context, CharSequence text, float sizeSp, int color,
            boolean medium) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif",
                Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        return view;
    }

    static TextView label(Context context, CharSequence text) {
        TextView view = text(context, text, 11f, TEXT_MUTED, true);
        view.setLetterSpacing(0.12f);
        return view;
    }

    static TextView pill(Context context, CharSequence text, float sizeSp, int foreground,
            int fill, int stroke) {
        TextView view = text(context, text, sizeSp, foreground, true);
        view.setGravity(android.view.Gravity.CENTER);
        view.setPadding(dp(context, 9), dp(context, 4), dp(context, 9), dp(context, 4));
        view.setBackground(pillBackground(context, fill, stroke, 100f));
        view.setLetterSpacing(0.04f);
        return view;
    }

    static GradientDrawable cardBackground(Context context, int fill, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(dp(context, 24));
        drawable.setColor(fill);
        drawable.setStroke(Math.max(1, dp(context, 0.7f)), stroke);
        return drawable;
    }

    static GradientDrawable pillBackground(Context context, int fill, int stroke,
            float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setColor(fill);
        if (Color.alpha(stroke) > 0) {
            drawable.setStroke(Math.max(1, dp(context, 0.7f)), stroke);
        }
        return drawable;
    }

    static GradientDrawable dotBackground(Context context, int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        return drawable;
    }

    static View divider(Context context, int color) {
        View divider = new View(context);
        divider.setBackgroundColor(color);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1)));
        return divider;
    }

    static View dot(Context context, int color, int sizeDp) {
        View dot = new View(context);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(context, sizeDp), dp(context, sizeDp));
        dot.setLayoutParams(params);
        dot.setBackground(dotBackground(context, color));
        return dot;
    }

    static void margins(View view, int left, int top, int right, int bottom) {
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        ViewGroup.MarginLayoutParams params;
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            params = (ViewGroup.MarginLayoutParams) raw;
        } else {
            params = new LinearLayout.LayoutParams(
                    raw == null ? ViewGroup.LayoutParams.WRAP_CONTENT : raw.width,
                    raw == null ? ViewGroup.LayoutParams.WRAP_CONTENT : raw.height);
        }
        params.setMargins(left, top, right, bottom);
        view.setLayoutParams(params);
    }

    static int withAlpha(int color, float alpha) {
        int a = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    static String number(int value) {
        String text = String.format(Locale.ROOT, "%,d", value);
        return text.replace(',', '\u00A0');
    }

    static String decimal(float value, int digits) {
        return String.format(RU, "%." + digits + "f", value);
    }

    static String minutes(Integer minutes) {
        if (minutes == null) {
            return "—";
        }
        if (minutes >= 1440) {
            return "> 24 ч";
        }
        int total = Math.max(0, minutes);
        if (total < 1) {
            return "< 1 мин";
        }
        if (total < 60) {
            return total + " мин";
        }
        int hours = total / 60;
        int rest = total % 60;
        if (rest == 0) {
            return hours + " ч";
        }
        return hours + " ч " + rest + " мин";
    }
}
