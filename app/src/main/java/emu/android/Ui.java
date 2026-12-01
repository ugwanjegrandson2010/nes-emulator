package emu.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

/**
 * Shared design system: colours, surfaces, ripples, press physics and entrance motion.
 *
 * <p>Everything here is plain framework code so the app stays dependency-free and runs on
 * Android 5.0. Presses scale with a short decelerate and release with a damped overshoot, which
 * reads as weight without a single animation library.</p>
 */
final class Ui {

    static final int BG_TOP = 0xFF140D2B;
    static final int BG_BOTTOM = 0xFF07050E;
    static final int CARD = 0xFF1D1533;
    static final int CARD_HIGH = 0xFF2A1F47;
    static final int TEXT = 0xFFF6F2FF;
    static final int TEXT_DIM = 0xFFB0A3D2;
    static final int TEXT_FAINT = 0xFF756899;
    static final int ACCENT = 0xFF9B6DFF;
    static final int ACCENT_END = 0xFFE45CF0;
    static final int RIPPLE = 0x33FFFFFF;

    private Ui() {
    }

    /** One accent colour per system, used by chips, cards and the running-game bar. */
    static int coreColor(String coreName) {
        if (coreName == null) {
            return ACCENT;
        }
        String name = coreName.toLowerCase(java.util.Locale.US);
        if (name.contains("advance")) return 0xFF5AA9FF;
        if (name.contains("ds")) return 0xFFFF6FA8;
        if (name.contains("game gear")) return 0xFF4FD1C5;
        if (name.contains("master system")) return 0xFF58B6FF;
        if (name.contains("sg-1000")) return 0xFF7FE3C8;
        if (name.contains("atari")) return 0xFFFFC15A;
        if (name.contains("game boy")) return 0xFF7BE08A;
        if (name.contains("nes")) return 0xFFFFB454;
        if (name.contains("dreamcast")) return 0xFFFF8C42;
        if (name.contains("gamemaker")) return 0xFFB48CFF;
        if (name.contains("virtual boy")) return 0xFFE05A5A;
        if (name.contains("mono") || name.contains("mini")) return 0xFF8FD3E8;
        return ACCENT;
    }

    static GradientDrawable verticalGradient(int top, int bottom) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        drawable.setCornerRadius(0f);
        return drawable;
    }

    static GradientDrawable rounded(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    static GradientDrawable roundedGradient(int start, int end, float radius) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        drawable.setCornerRadius(radius);
        return drawable;
    }

    static GradientDrawable roundedOutline(int color, float radius, int strokeColor, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        drawable.setStroke(strokeWidth, strokeColor);
        return drawable;
    }

    /** A rounded surface that ripples, for cards and rows. */
    static RippleDrawable ripple(int fill, float radius, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                rounded(fill, radius), null);
    }

    /** A gradient surface that ripples, for primary buttons and the hero card. */
    static RippleDrawable rippleGradient(int start, int end, float radius, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                roundedGradient(start, end, radius), null);
    }

    /** Subtle scale-on-press with a damped release. Leaves clicks and ripples untouched. */
    static void pressable(final View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.animate().cancel();
                        v.animate().scaleX(0.965f).scaleY(0.965f)
                                .setDuration(90).setInterpolator(new DecelerateInterpolator()).start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(240).setInterpolator(new OvershootInterpolator(1.6f)).start();
                        break;
                    default:
                        break;
                }
                return false;
            }
        });
    }

    /** Fades and lifts a view into place. {@code order} staggers a list top to bottom. */
    static void enter(View view, int order) {
        view.setAlpha(0f);
        view.setTranslationY(dp(view.getContext(), 16));
        view.animate().alpha(1f).translationY(0f)
                .setStartDelay(Math.min(order, 12) * 45L)
                .setDuration(320)
                .setInterpolator(new DecelerateInterpolator(1.4f))
                .start();
    }

    static TextView text(Context context, String value, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return view;
    }

    static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    static View spacer(Context context, int heightDp) {
        View view = new View(context);
        view.setLayoutParams(new ViewGroup.LayoutParams(1, dp(context, heightDp)));
        return view;
    }
}
