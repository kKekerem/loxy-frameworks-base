/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.annotation.ColorInt;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.os.Looper;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;

import com.android.internal.dynamicanimation.animation.DynamicAnimation;
import com.android.internal.dynamicanimation.animation.SpringAnimation;

/**
 * THE button of Loxy OS (item 263, user 16 Dec: "artık tüm her şey bizim butonlarımızla olacak ... asla kotlinde
 * felan çizdirmicen ... bizim dilimizde olacak artık is liquid glass true").
 *
 * <p>One component for every Loxy surface instead of hand-drawn TextViews and Material buttons: a capsule (or a
 * circle for a symbol), the system's liquid glass at the place "dugme" (its kind follows Loxy UI → Sıvı cam), the
 * edge strip that comes with the glass, and a spring press (Anayasa Madde 24; no duration animators): Stüdyo's button
 * v7 — the button grows 8.5 % and springs back past its size before settling (user: "yay efekti, biraz daha fazla
 * genişlesin sonra geri sönsün"), a tick on click, no swell with reduced motion. Kinds only
 * change what is inside the glass and the label colour:
 * <ul>
 *   <li>{@link #KIND_GLASS}: the neutral glass, the theme's label colour;</li>
 *   <li>{@link #KIND_PRIMARY}: the accent inside the glass (Apple's prominent glass button), white label;</li>
 *   <li>{@link #KIND_DESTRUCTIVE}: red inside the glass, white label;</li>
 *   <li>{@link #KIND_PLAIN}: no body (a text button inside content), accent label.</li>
 * </ul>
 * Never a square (item 269): the outline is always a capsule or a circle.
 * @hide
 */
public class LoxyButton extends Button {

    public static final int KIND_GLASS = 0;
    public static final int KIND_PRIMARY = 1;
    public static final int KIND_DESTRUCTIVE = 2;
    public static final int KIND_PLAIN = 3;

    /** The place in the system's glass table (LoxyMaterial.PLACES). */
    public static final String PLACE = "dugme";

    /** Stüdyo düğme v7 (ParcaYay.Sisme.DUGME, ParcaYay.BASMA): the press swell and its spring, both ways. */
    static final float SWELL = 0.085f;
    static final float PRESS_STIFFNESS = 700f;
    static final float PRESS_DAMPING = 0.56f;
    private static final int RED = 0xFFFF453A;

    private int mKind = KIND_GLASS;
    private boolean mCircle;
    private boolean mPressedShown;
    private final SpringAnimation mScaleX;
    private final SpringAnimation mScaleY;

    public LoxyButton(Context context) {
        this(context, null);
    }

    public LoxyButton(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LoxyButton(Context context, AttributeSet attrs, int defStyleAttr) {
        // no theme style: the theme's button background, ripple and elevation are not ours
        super(context, attrs, defStyleAttr, 0);
        float d = getResources().getDisplayMetrics().density;
        setBackground(null);
        setStateListAnimator(null);
        setAllCaps(false);
        setGravity(Gravity.CENTER);
        setSingleLine(true);
        setMinHeight(Math.round(48 * d));
        setMinimumHeight(Math.round(48 * d));
        setMinWidth(Math.round(48 * d));
        setMinimumWidth(Math.round(48 * d));
        setPadding(Math.round(20 * d), 0, Math.round(20 * d), 0);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                int w = v.getWidth();
                int h = v.getHeight();
                if (w <= 0 || h <= 0) return;
                if (mCircle) {
                    int s = Math.min(w, h);
                    int l = (w - s) / 2;
                    int t = (h - s) / 2;
                    o.setOval(l, t, l + s, t + s);
                } else {
                    o.setRoundRect(0, 0, w, h, h / 2f);
                }
            }
        });
        mScaleX = pressSpring(this, DynamicAnimation.SCALE_X);
        mScaleY = pressSpring(this, DynamicAnimation.SCALE_Y);
        applyKind();
    }

    /** One of the KIND_ constants. */
    public LoxyButton setKind(int kind) {
        if (mKind != kind) {
            mKind = kind;
            applyKind();
        }
        return this;
    }

    public int getKind() {
        return mKind;
    }

    /** A circle (for a symbol such as "←" or "+") instead of a capsule. */
    public LoxyButton setCircle(boolean circle) {
        if (mCircle != circle) {
            mCircle = circle;
            if (circle) setPadding(0, 0, 0, 0);
            invalidateOutline();
        }
        return this;
    }

    private void applyKind() {
        int accent = themeColor(android.R.attr.colorAccent, 0xFF0A84FF);
        switch (mKind) {
            case KIND_PRIMARY:
                setLoxyGlassPlace(PLACE);
                setLoxyGlassTint((accent & 0x00FFFFFF) | 0xB8000000);
                setTextColor(0xFFFFFFFF);
                break;
            case KIND_DESTRUCTIVE:
                setLoxyGlassPlace(PLACE);
                setLoxyGlassTint((RED & 0x00FFFFFF) | 0xB8000000);
                setTextColor(0xFFFFFFFF);
                break;
            case KIND_PLAIN:
                setLoxyGlassTint(0);
                setLoxyGlassPlace(null);
                setTextColor(accent);
                break;
            default:
                setLoxyGlassPlace(PLACE);
                setLoxyGlassTint(0);
                setTextColor(themeColor(android.R.attr.textColorPrimary, 0xFFFFFFFF));
                break;
        }
        invalidate();
    }

    private @ColorInt int themeColor(int attr, @ColorInt int fallback) {
        TypedArray a = getContext().obtainStyledAttributes(new int[] {attr});
        try {
            return a.getColor(0, fallback);
        } finally {
            a.recycle();
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.4f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        setPivotX(w / 2f);
        setPivotY(h / 2f);
        invalidateOutline();
    }

    /** The press follows the pressed state (touch and keys alike), on springs. */
    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        boolean pressed = isPressed() && isEnabled();
        if (pressed == mPressedShown) return;
        mPressedShown = pressed;
        swell(this, mScaleX, mScaleY, pressed);
    }

    @Override
    public boolean performClick() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        return super.performClick();
    }

    /** One scale spring of the press (k 700, ζ 0.56), interruptible: a new target keeps the velocity. */
    static SpringAnimation pressSpring(View v, DynamicAnimation.ViewProperty p) {
        SpringAnimation a = new SpringAnimation(v, p, 1f);
        a.getSpring().setStiffness(PRESS_STIFFNESS).setDampingRatio(PRESS_DAMPING);
        a.setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
        return a;
    }

    /**
     * The press of a system button (LoxyButton and the alert's buttons): pressed, it grows 8.5 % — only as far as the
     * room inside a clipping parent, never cut — and released it springs back past its size before settling. With
     * reduced motion (animators off) there is no swell.
     */
    static void swell(View v, SpringAnimation sx, SpringAnimation sy, boolean pressed) {
        float kx = 1f;
        float ky = 1f;
        boolean animate = Looper.myLooper() != null && ValueAnimator.areAnimatorsEnabled();
        if (pressed && animate) {
            kx = ky = 1f + SWELL;
            if (v.getParent() instanceof ViewGroup && ((ViewGroup) v.getParent()).getClipChildren()) {
                ViewGroup p = (ViewGroup) v.getParent();
                int w = v.getWidth();
                int h = v.getHeight();
                if (w > 0) kx = Math.min(kx, 1f + 2f * Math.min(v.getLeft(), p.getWidth() - v.getRight()) / w);
                if (h > 0) ky = Math.min(ky, 1f + 2f * Math.min(v.getTop(), p.getHeight() - v.getBottom()) / h);
                kx = Math.max(1f, kx);
                ky = Math.max(1f, ky);
            }
        }
        v.setPivotX(v.getWidth() / 2f);
        v.setPivotY(v.getHeight() / 2f);
        if (!animate) {
            if (sx.isRunning()) sx.cancel();
            if (sy.isRunning()) sy.cancel();
            v.setScaleX(1f);
            v.setScaleY(1f);
            return;
        }
        sx.animateToFinalPosition(kx);
        sy.animateToFinalPosition(ky);
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return Button.class.getName();
    }
}
