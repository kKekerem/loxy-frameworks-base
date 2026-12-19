/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.os.Looper;
import android.os.SystemProperties;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import com.android.internal.dynamicanimation.animation.DynamicAnimation;
import com.android.internal.dynamicanimation.animation.SpringAnimation;

/**
 * The system alert (item 273: the approved Stüdyo parts are the system's DEFAULT controls): Stüdyo round "uyarı" v2
 * (user, 4 Dec: "Mükemmel"), for every app's alert — {@link android.app.AlertDialog} and the AppCompat / Material
 * alerts, which use the same {@code android:id/button1..3}.
 *
 * <ul>
 *   <li>The dialog's own three buttons become the system button's look ({@link LoxyButton}): 48 dp glass capsules,
 *       positive the prominent one (accent inside the glass), negative and neutral the neutral glass, 16 sp semibold,
 *       a spring press. They stay the dialog's own Button objects (listeners, {@code getButton()} unchanged); only
 *       their look and their row change.</li>
 *   <li>Two buttons side by side with equal widths when both labels fit; one button full width; three or more (or
 *       labels that do not fit) stacked full width — the primary on top, cancel (negative) last.</li>
 *   <li>Title 17 sp semibold, message 15 sp, both from the start edge; a 34 dp corner (Stüdyo's alert card).</li>
 *   <li>Appearing ({@link #prepareShow}): a centred dialog whose window animation and dim are its theme's own grows in
 *       from 112 % with a fade on a spring (k 600, ζ 0.80 — Stüdyo's UYARI) and the screen behind dims 20 %. Its
 *       exit stays the window manager's short fade (a window's removal cannot wait for a view spring).</li>
 * </ul>
 * {@code persist.loxy.uyari=aosp} keeps AOSP's buttons and window animation.
 *
 * @hide
 */
public final class LoxyAlert {

    private static final int RED = 0xFFFF453A;

    private LoxyAlert() {}

    private static boolean off() {
        return "aosp".equals(SystemProperties.get("persist.loxy.uyari", ""));
    }

    /**
     * AlertController (framework): after its buttons are set up. Returns {positive, negative, neutral} (the same
     * Button objects, restyled and moved into the Loxy row) or null when the alert keeps AOSP's buttons.
     */
    public static Button[] buttons(Button positive, Button negative, Button neutral, View.OnClickListener handler) {
        if (off() || !arrange(positive, negative, neutral)) return null;
        return new Button[] {positive, negative, neutral};
    }

    /**
     * DecorView, after a floating window's first layout: an app's AlertDialog that is not the framework's (AppCompat,
     * Material Components) gets the same buttons.
     */
    public static void adoptDialog(View decor, Window window) {
        try {
            if (decor == null || window == null || !window.isFloating() || off()) return;
            View p = decor.findViewById(android.R.id.button1);
            View n = decor.findViewById(android.R.id.button2);
            View u = decor.findViewById(android.R.id.button3);
            if (!(p instanceof Button) || !(n instanceof Button) || !(u instanceof Button)) return;
            if (arrange((Button) p, (Button) n, (Button) u)) face(decor);
        } catch (RuntimeException e) {
            // the dialog keeps its own buttons
        }
    }

    /**
     * The alert's text and corner as Stüdyo's alert: title 17 sp semibold and message 15 sp, both from the start
     * edge (a title under a visible icon keeps its own alignment), and a 34 dp corner (the window's round outline
     * is widened, never narrowed, and clips the content and the glass to it).
     */
    private static void face(View decor) {
        Context c = decor.getContext();
        View title = decor.findViewById(com.android.internal.R.id.alertTitle);
        if (title == null) {
            // AppCompat / Material alerts: the library's id lives in the app's own package
            int id = c.getResources().getIdentifier("alertTitle", "id", c.getPackageName());
            if (id != 0) title = decor.findViewById(id);
        }
        View icon = decor.findViewById(android.R.id.icon);
        boolean iconShown = icon != null && icon.getVisibility() == View.VISIBLE;
        if (title instanceof TextView) {
            TextView t = (TextView) title;
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            t.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
            if (!iconShown) start(t);
        }
        View message = decor.findViewById(android.R.id.message);
        if (message instanceof TextView) {
            TextView m = (TextView) message;
            m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            start(m);
        }
        final ViewOutlineProvider own = decor.getOutlineProvider();
        if (own == null) return;
        final float radius = 34f * c.getResources().getDisplayMetrics().density;
        decor.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline out) {
                own.getOutline(v, out);
                if (out.mMode == Outline.MODE_ROUND_RECT && out.mRect != null && !out.mRect.isEmpty()) {
                    float max = Math.min(out.mRect.width(), out.mRect.height()) / 2f;
                    out.setRoundRect(out.mRect, Math.min(Math.max(out.mRadius, radius), max));
                }
            }
        });
        decor.setClipToOutline(true);
        decor.invalidateOutline();
    }

    private static void start(TextView t) {
        t.setGravity((t.getGravity() & Gravity.VERTICAL_GRAVITY_MASK) | Gravity.START);
        t.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
    }

    /** Restyles the dialog's three buttons and moves them out of their bar into the Loxy row (in the bar's place). */
    private static boolean arrange(Button pos, Button neg, Button neu) {
        if (pos == null || neg == null || neu == null) return false;
        if (!(pos.getParent() instanceof ViewGroup)) return false;
        ViewGroup bar = (ViewGroup) pos.getParent();
        if (bar instanceof Row) return true;
        if (neg.getParent() != bar || neu.getParent() != bar) return false;
        // only a plain button bar: a dialog of its own design that keeps anything else visible next to the buttons
        // (a "don't ask again" box, a text) keeps its bar
        for (int i = 0; i < bar.getChildCount(); i++) {
            View v = bar.getChildAt(i);
            if (v == pos || v == neg || v == neu) continue;
            if (!(v instanceof android.widget.Space) && v.getVisibility() == View.VISIBLE) return false;
        }
        if (!(bar.getParent() instanceof ViewGroup)) return false;
        ViewGroup holder = (ViewGroup) bar.getParent();
        Context c = bar.getContext();

        Row row = new Row(c);
        row.setLayoutDirection(bar.getLayoutDirection());
        row.mPositive = pos;
        row.mNegative = neg;
        row.mNeutral = neu;
        bar.removeView(neu);
        bar.removeView(neg);
        bar.removeView(pos);
        adopt(neu, LoxyButton.KIND_GLASS);
        adopt(neg, LoxyButton.KIND_GLASS);
        adopt(pos, LoxyButton.KIND_PRIMARY);
        // child order = the side-by-side order (cancel at the start, the action at the end, like AOSP and Apple)
        row.addView(neu);
        row.addView(neg);
        row.addView(pos);

        int index = holder.indexOfChild(bar);
        ViewGroup.LayoutParams lp = bar.getLayoutParams();
        holder.removeViewAt(index);
        holder.addView(row, index, lp);
        return true;
    }

    /** The system button's look ({@link LoxyButton}) on a dialog's own Button. */
    private static void adopt(Button b, int kind) {
        float d = b.getResources().getDisplayMetrics().density;
        b.setBackground(null);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setTranslationZ(0f);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(Math.round(48 * d));
        b.setMinimumHeight(Math.round(48 * d));
        b.setMinWidth(Math.round(48 * d));
        b.setMinimumWidth(Math.round(48 * d));
        b.setPadding(Math.round(20 * d), 0, Math.round(20 * d), 0);
        b.setCompoundDrawables(null, null, null, null);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        b.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        b.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                int w = v.getWidth();
                int h = v.getHeight();
                if (w > 0 && h > 0) o.setRoundRect(0, 0, w, h, h / 2f);
            }
        });
        int accent = themeColor(b.getContext(), android.R.attr.colorAccent, 0xFF0A84FF);
        switch (kind) {
            case LoxyButton.KIND_PRIMARY:
                b.setLoxyGlassPlace(LoxyButton.PLACE);
                b.setLoxyGlassTint((accent & 0x00FFFFFF) | 0xB8000000);
                b.setTextColor(0xFFFFFFFF);
                break;
            case LoxyButton.KIND_DESTRUCTIVE:
                b.setLoxyGlassPlace(LoxyButton.PLACE);
                b.setLoxyGlassTint((RED & 0x00FFFFFF) | 0xB8000000);
                b.setTextColor(0xFFFFFFFF);
                break;
            default:
                b.setLoxyGlassPlace(LoxyButton.PLACE);
                b.setLoxyGlassTint(0);
                b.setTextColor(themeColor(b.getContext(), android.R.attr.textColorPrimary, 0xFFFFFFFF));
                break;
        }
        b.setAlpha(b.isEnabled() ? 1f : 0.4f);
    }

    private static int themeColor(Context c, int attr, int fallback) {
        TypedArray a = c.obtainStyledAttributes(new int[] {attr});
        try {
            return a.getColor(0, fallback);
        } finally {
            a.recycle();
        }
    }

    // ------------------------------------------------------------------ appearing

    /**
     * Called by Dialog.show() before the window is added: swaps the theme's window animation for the spring entrance
     * (the exit becomes a short fade) and the 20 % dim, for centred dialogs that keep the theme's own values.
     */
    public static void prepareShow(Window window, View decor, WindowManager.LayoutParams l) {
        try {
            if (window == null || decor == null || l == null || !window.isFloating() || off()) return;
            if (l.type < WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW
                    || l.type > WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) {
                return;
            }
            if (l.width == WindowManager.LayoutParams.MATCH_PARENT
                    || l.height == WindowManager.LayoutParams.MATCH_PARENT) {
                return; // sheets and full-screen dialogs keep their own motion
            }
            int g = l.gravity & Gravity.VERTICAL_GRAVITY_MASK;
            if (g != 0 && g != Gravity.CENTER_VERTICAL) return;
            TypedArray a = window.getContext().obtainStyledAttributes(new int[] {
                    android.R.attr.windowAnimationStyle, android.R.attr.backgroundDimAmount});
            int themeAnim = a.getResourceId(0, 0);
            float themeDim = a.getFloat(1, -1f);
            a.recycle();
            if (l.windowAnimations != themeAnim) return; // the app chose its own animation
            if (Looper.myLooper() == null || !ValueAnimator.areAnimatorsEnabled()) return;
            l.windowAnimations = com.android.internal.R.style.Animation_ImmersiveModeConfirmation;
            if ((l.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0 && themeDim >= 0f
                    && Math.abs(l.dimAmount - themeDim) < 0.001f) {
                l.dimAmount = 0.2f;
            }
            decor.setAlpha(0f);
            decor.setScaleX(1.12f);
            decor.setScaleY(1.12f);
            spring(decor, DynamicAnimation.SCALE_X, 1f, 600f, 0.80f);
            spring(decor, DynamicAnimation.SCALE_Y, 1f, 600f, 0.80f);
            spring(decor, DynamicAnimation.ALPHA, 1f, 600f, 1f);
        } catch (RuntimeException e) {
            decor.setAlpha(1f);
            decor.setScaleX(1f);
            decor.setScaleY(1f);
        }
    }

    private static SpringAnimation spring(View v, DynamicAnimation.ViewProperty p, float to, float k, float z) {
        SpringAnimation s = new SpringAnimation(v, p, to);
        s.getSpring().setStiffness(k).setDampingRatio(z);
        s.setMinimumVisibleChange(p == DynamicAnimation.ALPHA ? DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA
                : DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
        s.start();
        return s;
    }

    // ------------------------------------------------------------------ the row

    /**
     * The button row: equal widths side by side when they fit, else a full-width stack (primary on top). It also
     * gives its buttons the system button's spring press (it hears their pressed state).
     */
    static final class Row extends ViewGroup {
        Button mPositive;
        Button mNegative;
        Button mNeutral;
        private boolean mStacked;
        private final int mGap;
        private final int mButtonH;
        private final java.util.HashMap<View, Boolean> mPressedShown = new java.util.HashMap<>();
        private final java.util.HashMap<View, SpringAnimation[]> mPress = new java.util.HashMap<>();

        Row(Context c) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            mGap = Math.round(8 * d);
            mButtonH = Math.round(48 * d);
            setPadding(Math.round(20 * d), Math.round(8 * d), Math.round(20 * d), Math.round(20 * d));
            setAddStatesFromChildren(true);
            setClipChildren(false);
            setClipToPadding(false);
        }

        /** The system button's press (LoxyButton.swell: Stüdyo düğme v7, grows 8.5 % and springs back). */
        @Override
        public void childDrawableStateChanged(View child) {
            super.childDrawableStateChanged(child);
            boolean pressed = child.isPressed() && child.isEnabled();
            child.setAlpha(child.isEnabled() ? 1f : 0.4f);
            Boolean shown = mPressedShown.get(child);
            if (shown != null && shown == pressed) return;
            mPressedShown.put(child, pressed);
            if (shown == null && !pressed) return;
            SpringAnimation[] s = mPress.get(child);
            if (s == null) {
                s = new SpringAnimation[] {LoxyButton.pressSpring(child, DynamicAnimation.SCALE_X),
                        LoxyButton.pressSpring(child, DynamicAnimation.SCALE_Y)};
                mPress.put(child, s);
            }
            LoxyButton.swell(child, s[0], s[1], pressed);
        }

        /** The visible buttons in the stacked order: primary, neutral, cancel last. */
        private Button[] stackOrder() {
            return new Button[] {mPositive, mNeutral, mNegative};
        }

        private int visibleCount() {
            int n = 0;
            for (int i = 0; i < getChildCount(); i++) {
                if (getChildAt(i).getVisibility() != GONE) n++;
            }
            return n;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) {
                int sum = 0;
                for (int i = 0; i < getChildCount(); i++) {
                    View v = getChildAt(i);
                    if (v.getVisibility() == GONE) continue;
                    v.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                    sum += v.getMeasuredWidth() + mGap;
                }
                w = sum + getPaddingLeft() + getPaddingRight();
            }
            int inner = Math.max(0, w - getPaddingLeft() - getPaddingRight());
            int n = visibleCount();
            if (n == 0) {
                setMeasuredDimension(w, 0);
                return;
            }
            boolean side = n <= 2;
            int cw = (inner - mGap * (n - 1)) / n;
            if (side && n == 2) {
                for (int i = 0; i < getChildCount(); i++) {
                    View v = getChildAt(i);
                    if (v.getVisibility() == GONE) continue;
                    v.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                    if (v.getMeasuredWidth() > cw) side = false;
                }
            }
            mStacked = !side;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                v.measure(MeasureSpec.makeMeasureSpec(mStacked ? inner : cw, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(mButtonH, MeasureSpec.EXACTLY));
            }
            int h = mStacked ? n * mButtonH + (n - 1) * mGap : mButtonH;
            setMeasuredDimension(w, h + getPaddingTop() + getPaddingBottom());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int left = getPaddingLeft();
            int top = getPaddingTop();
            int width = r - l;
            if (mStacked) {
                for (Button v : stackOrder()) {
                    if (v == null || v.getVisibility() == GONE) continue;
                    v.layout(left, top, left + v.getMeasuredWidth(), top + v.getMeasuredHeight());
                    top += v.getMeasuredHeight() + mGap;
                }
                return;
            }
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            int x = rtl ? width - getPaddingRight() : left;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                int cw = v.getMeasuredWidth();
                if (rtl) {
                    v.layout(x - cw, top, x, top + v.getMeasuredHeight());
                    x -= cw + mGap;
                } else {
                    v.layout(x, top, x + cw, top + v.getMeasuredHeight());
                    x += cw + mGap;
                }
            }
        }
    }
}
