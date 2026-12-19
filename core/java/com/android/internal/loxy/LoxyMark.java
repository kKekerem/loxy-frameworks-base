/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemProperties;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.widget.CheckedTextView;
import android.widget.CompoundButton;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.dynamicanimation.animation.SpringForce;

/**
 * The system's check box and radio marks (item 273: the approved Stüdyo parts are the system's DEFAULT controls):
 * Stüdyo round "onay_radyo" v3 (user, 4 Dec: "Çok iyi bunlar olmuş"; earlier "tik animasyonlu çok mükemmel",
 * "içeriden gelmesin, tikle beraber çıksın yukarı"), as the button drawable of {@link android.widget.CheckBox} and
 * {@link android.widget.RadioButton}.
 *
 * <ul>
 *   <li>Check box: a light grey disc; checked, the accent disc fades in at full size together with the white tick,
 *       rising 4 dp into place and growing from 86 % with a small overshoot while the tick is written along its
 *       path. It never floods out of its centre.</li>
 *   <li>Radio: a light grey disc; checked, the accent disc grows in and the white dot follows with an overshoot.</li>
 *   <li>Single-choice lists ({@link android.widget.CheckedTextView} with the theme's single-choice indicator, e.g.
 *       every list dialog): nothing when off; on, an accent tick written in at the END of the row (Apple's single
 *       choice). Multiple choice: the check box mark at the start.</li>
 *   <li>Turning off dips a little and springs back. One spring (k 520, ζ 0.62 — Stüdyo's ONAY); springs only.</li>
 * </ul>
 *
 * <p>Only where the theme's default mark would be drawn: a box whose XML / style names its own {@code button}
 * keeps it, and an app that sets its own drawable later replaces this one. {@code persist.loxy.onay=aosp} turns the
 * Loxy marks off device-wide.
 *
 * @hide
 */
public final class LoxyMark extends Drawable {

    private static final float BOX_DP = 32f;
    private static final float MARK_DP = 22f;

    private static final int CHECK = 0;
    private static final int RADIO = 1;
    private static final int TICK = 2;

    private final int mKind;
    private final float mD;
    private final int mAccent;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mTick = new Path();
    private final Path mPart = new Path();
    private final PathMeasure mMeasure = new PathMeasure();
    private final FloatValueHolder mValue = new FloatValueHolder(0f);
    private final SpringAnimation mSpring;
    private final Context mContext;
    private ColorStateList mTint;
    private boolean mChecked;
    private boolean mEnabled = true;
    private boolean mStateKnown;
    private int mAlpha = 255;

    private LoxyMark(Context context, int kind) {
        mContext = context;
        mKind = kind;
        mD = context.getResources().getDisplayMetrics().density;
        mAccent = accent(context);
        mLine.setStyle(Paint.Style.STROKE);
        mLine.setStrokeCap(Paint.Cap.ROUND);
        mLine.setStrokeJoin(Paint.Join.ROUND);
        mSpring = new SpringAnimation(mValue);
        mSpring.setSpring(new SpringForce(0f).setStiffness(520f).setDampingRatio(0.62f));
        mSpring.setMinimumVisibleChange(0.002f);
        mSpring.addUpdateListener((a, v, vel) -> invalidateSelf());
    }

    /**
     * Gives [button] (a CheckBox or RadioButton just constructed) the Loxy mark, unless its XML / style names its own
     * button drawable or the device runs AOSP's marks.
     */
    public static void apply(CompoundButton button, Context context, AttributeSet attrs, boolean radio) {
        if ("aosp".equals(SystemProperties.get("persist.loxy.onay", ""))) return;
        TypedArray own = context.obtainStyledAttributes(attrs, com.android.internal.R.styleable.CompoundButton,
                0, 0);
        boolean custom = own.hasValue(com.android.internal.R.styleable.CompoundButton_button);
        own.recycle();
        if (custom) return;
        button.setButtonDrawable(new LoxyMark(context, radio ? RADIO : CHECK));
    }

    /**
     * Gives a CheckedTextView just constructed the Loxy mark where it shows the theme's own choice indicator: as its
     * check mark, or as its start drawable (the Material choice dialogs). A single choice becomes the tick at the
     * end of the row, a multiple choice the check box mark.
     */
    public static void applyChecked(CheckedTextView v, Context c, AttributeSet attrs, int defStyleAttr,
            int defStyleRes) {
        try {
            if ("aosp".equals(SystemProperties.get("persist.loxy.onay", ""))) return;
            Resources.Theme th = c.getTheme();
            TypedValue tv = new TypedValue();
            int single = th.resolveAttribute(android.R.attr.listChoiceIndicatorSingle, tv, true) ? tv.resourceId : 0;
            int multi = th.resolveAttribute(android.R.attr.listChoiceIndicatorMultiple, tv, true) ? tv.resourceId : 0;
            if (single == 0 && multi == 0) return;
            TypedArray a = c.obtainStyledAttributes(attrs, com.android.internal.R.styleable.CheckedTextView,
                    defStyleAttr, defStyleRes);
            int mark = a.getResourceId(com.android.internal.R.styleable.CheckedTextView_checkMark, 0);
            a.recycle();
            if (mark != 0 && (mark == single || mark == multi)) {
                v.setCheckMarkDrawable(new LoxyMark(c, mark == single ? TICK : CHECK));
            }
            TypedArray t = c.obtainStyledAttributes(attrs, com.android.internal.R.styleable.TextView,
                    defStyleAttr, defStyleRes);
            int start = t.getResourceId(com.android.internal.R.styleable.TextView_drawableStart, 0);
            int left = t.getResourceId(com.android.internal.R.styleable.TextView_drawableLeft, 0);
            t.recycle();
            if (start != 0 && (start == single || start == multi)) {
                Drawable[] d = v.getCompoundDrawablesRelative();
                if (start == single) {
                    v.setCompoundDrawablesRelativeWithIntrinsicBounds(null, d[1], new LoxyMark(c, TICK), d[3]);
                } else {
                    v.setCompoundDrawablesRelativeWithIntrinsicBounds(new LoxyMark(c, CHECK), d[1], d[2], d[3]);
                }
            } else if (start == 0 && left != 0 && (left == single || left == multi)) {
                Drawable[] d = v.getCompoundDrawables();
                if (left == single) {
                    v.setCompoundDrawablesWithIntrinsicBounds(null, d[1], new LoxyMark(c, TICK), d[3]);
                } else {
                    v.setCompoundDrawablesWithIntrinsicBounds(new LoxyMark(c, CHECK), d[1], d[2], d[3]);
                }
            }
        } catch (RuntimeException e) {
            // keep the theme's indicator
        }
    }

    // ------------------------------------------------------------------ Drawable

    @Override
    public int getIntrinsicWidth() {
        return Math.round(BOX_DP * mD);
    }

    @Override
    public int getIntrinsicHeight() {
        return Math.round(BOX_DP * mD);
    }

    @Override
    public boolean isStateful() {
        return true;
    }

    @Override
    public boolean hasFocusStateSpecified() {
        return false;
    }

    @Override
    protected boolean onStateChange(int[] state) {
        boolean checked = false;
        boolean enabled = false;
        for (int s : state) {
            if (s == android.R.attr.state_checked) checked = true;
            else if (s == android.R.attr.state_enabled) enabled = true;
        }
        boolean changed = enabled != mEnabled;
        mEnabled = enabled;
        if (checked != mChecked || !mStateKnown) {
            mChecked = checked;
            float target = checked ? 1f : 0f;
            if (mStateKnown && canAnimate()) {
                mSpring.animateToFinalPosition(target);
            } else {
                if (mSpring.isRunning()) mSpring.cancel();
                mValue.setValue(target);
            }
            mStateKnown = true;
            changed = true;
        }
        return changed;
    }

    /** Animate only on the view's looper, with animations on, while the box is on screen. */
    private boolean canAnimate() {
        if (Looper.myLooper() == null || !ValueAnimator.areAnimatorsEnabled()) return false;
        Callback cb = getCallback();
        return cb instanceof View && ((View) cb).isAttachedToWindow() && ((View) cb).isLaidOut()
                && ((View) cb).isShown();
    }

    @Override
    public void jumpToCurrentState() {
        if (mSpring.isRunning()) mSpring.skipToEnd();
    }

    @Override
    public void setTintList(ColorStateList tint) {
        mTint = tint;
        invalidateSelf();
    }

    @Override
    public void setAlpha(int alpha) {
        mAlpha = alpha;
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return mAlpha;
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        mPaint.setColorFilter(cf);
        mLine.setColorFilter(cf);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    private boolean dark() {
        return (mContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private int accentNow() {
        if (mTint != null) {
            return mTint.getColorForState(
                    new int[] {android.R.attr.state_enabled, android.R.attr.state_checked}, mAccent);
        }
        return mAccent;
    }

    @Override
    public void draw(Canvas c) {
        boolean dark = dark();
        float cx = getBounds().exactCenterX();
        float cy = getBounds().exactCenterY();
        float raw = mValue.getValue();
        float a = Math.max(0f, raw);
        float on = Math.min(1f, a);
        // turning off overshoots too: the empty mark dips a little and springs back
        float r = MARK_DP * mD / 2f * (1f + Math.max(-0.12f, Math.min(0f, raw)) * 1.2f);
        int alpha = mEnabled ? mAlpha : Math.round(mAlpha * 0.43f);
        int save = alpha < 255 ? c.saveLayerAlpha(null, alpha) : -1;
        int accent = accentNow() | 0xFF000000;
        if (mKind == TICK) {
            // nothing when off; the accent tick written in when on
            if (a > 0.01f) {
                mLine.setColor(accent);
                mLine.setStrokeWidth(2.4f * mD);
                tick(c, cx, cy, r * 0.95f, on);
            }
            if (save >= 0) c.restoreToCount(save);
            return;
        }
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(dark ? 0x5C787880 : 0x33787880);
        c.drawCircle(cx, cy, r, mPaint);
        if (a > 0.01f) {
            if (mKind == RADIO) {
                mPaint.setColor(accent);
                c.drawCircle(cx, cy, r * Math.min(1f, a * 1.25f), mPaint);
                float dot = Math.max(0f, Math.min(1f, (a - 0.35f) / 0.65f));
                mPaint.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, r * 0.38f * dot * Math.max(1f, a), mPaint);
            } else {
                int s = c.save();
                c.translate(0f, (1f - on) * 4f * mD);
                float k = 0.86f + 0.14f * Math.max(on, Math.min(1.06f, a));
                c.scale(k, k, cx, cy);
                mPaint.setColor(accent);
                mPaint.setAlpha(Math.round(255 * on));
                c.drawCircle(cx, cy, r, mPaint);
                mPaint.setAlpha(255);
                mLine.setColor(0xFFFFFFFF);
                mLine.setStrokeWidth(2.2f * mD);
                tick(c, cx, cy, r * 0.62f, on);
                c.restoreToCount(s);
            }
        }
        if (save >= 0) c.restoreToCount(save);
    }

    /** The tick written along its path up to [progress]. */
    private void tick(Canvas c, float cx, float cy, float r, float progress) {
        mTick.rewind();
        mTick.moveTo(cx - r * 0.72f, cy + r * 0.04f);
        mTick.lineTo(cx - r * 0.22f, cy + r * 0.52f);
        mTick.lineTo(cx + r * 0.78f, cy - r * 0.52f);
        mMeasure.setPath(mTick, false);
        mPart.rewind();
        mMeasure.getSegment(0f, mMeasure.getLength() * Math.max(0f, Math.min(1f, progress)), mPart, true);
        c.drawPath(mPart, mLine);
    }

    private static int accent(Context c) {
        TypedValue v = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.colorControlActivated, v, true)
                && v.type >= TypedValue.TYPE_FIRST_COLOR_INT && v.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            return v.data;
        }
        if (c.getTheme().resolveAttribute(android.R.attr.colorAccent, v, true)) return v.data;
        return 0xFF0A84FF;
    }
}
