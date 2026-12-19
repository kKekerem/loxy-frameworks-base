/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Looper;
import android.os.SystemProperties;
import android.view.HapticFeedbackConstants;
import android.view.View;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.dynamicanimation.animation.SpringForce;

/**
 * The system's slider (item 273: the approved Stüdyo parts are the system's DEFAULT controls): the look and motion
 * of Stüdyo round "kaydırıcı" v3 (user, 4 Dec: "Çok iyi"), drawn for {@link android.widget.SeekBar}.
 *
 * <ul>
 *   <li>A 6 dp capsule track in the system fill colour; the part before the thumb in the accent colour (or the
 *       app's progress tint); buffered (secondary) progress a step lighter.</li>
 *   <li>A white 38 × 24 dp oval thumb with a soft shadow.</li>
 *   <li>Touched: the thumb grows by 14 × 8 dp and turns into a liquid-glass lens — no fill, the track magnified
 *       inside it, a razor-thin rim lit from the top left (item 268), back to white on release.</li>
 *   <li>The value follows the finger directly while dragging; a tap (or a value set by the app) travels there on
 *       a spring (k 900, ζ 0.85 — Stüdyo's KAYDIRICI). Springs only (Anayasa Madde 24): ProgressBar's 80 ms animator is not used.</li>
 *   <li>Haptic ticks at both ends, and on every step of a stepped slider (tick marks or ≤ 20 steps).</li>
 *   <li>Tick marks as dots under the track.</li>
 * </ul>
 *
 * <p>{@link android.widget.AbsSeekBar} keeps everything else (touch mapping, keys, accessibility, listeners). An app
 * that brings its own thumb / progress drawable, or a style that sets them, keeps AOSP's drawing;
 * {@code persist.loxy.kaydirici=aosp} turns the Loxy slider off device-wide.
 *
 * @hide
 */
public final class LoxySeekBar {

    private static final float TRACK_H = 6f;
    private static final float THUMB_W = 38f;
    private static final float THUMB_H = 24f;
    private static final float GROW_W = 14f;
    private static final float GROW_H = 8f;
    private static final float LENS_ZOOM = 1.25f;
    /** Room for the held thumb's shadow / lens above and below. */
    private static final float MIN_H = THUMB_H + GROW_H + 4f;

    /** The hold spring (Stüdyo's TOPUZ_CAM): the thumb grows into the lens and back on it. */
    public static final float HOLD_STIFFNESS = 700f;
    public static final float HOLD_DAMPING = 0.74f;
    /** The held thumb's size (dp) along and across the rail: the room a host gives {@link #drawThumb}. */
    public static final float HELD_LENGTH_DP = THUMB_W + GROW_W;
    public static final float HELD_THICKNESS_DP = THUMB_H + GROW_H;

    private final View mHost;
    private final float mD;
    private final int mAccent;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mTrack = new RectF();
    private final RectF mThumb = new RectF();
    private final RectF mTmp = new RectF();
    private final Path mClip = new Path();
    private final FloatValueHolder mShownValue = new FloatValueHolder(0f);
    private final SpringAnimation mShown;
    private final FloatValueHolder mPressValue = new FloatValueHolder(0f);
    private final SpringAnimation mPress;
    private boolean mPressed;
    private boolean mJumpNext;
    private boolean mPlaced;
    private int mLastUserProgress = Integer.MIN_VALUE;
    /** The rim light: one gradient over the unit square, placed on the knob with a matrix every frame. */
    private final LinearGradient mRimShader = new LinearGradient(0f, 0f, 1f, 1f,
            new int[] {0xD9FFFFFF, 0x33FFFFFF, 0x14FFFFFF, 0x59FFFFFF},
            new float[] {0f, 0.45f, 0.7f, 1f}, Shader.TileMode.CLAMP);
    private final android.graphics.Matrix mRimMatrix = new android.graphics.Matrix();

    private LoxySeekBar(View host) {
        mHost = host;
        mD = host.getResources().getDisplayMetrics().density;
        mAccent = accent(host.getContext());
        mShown = new SpringAnimation(mShownValue);
        mShown.setSpring(new SpringForce(0f).setStiffness(900f).setDampingRatio(0.85f));
        mShown.setMinimumVisibleChange(0.0005f);
        mShown.addUpdateListener((a, v, vel) -> mHost.invalidate());
        mPress = new SpringAnimation(mPressValue);
        mPress.setSpring(new SpringForce(0f).setStiffness(HOLD_STIFFNESS).setDampingRatio(HOLD_DAMPING));
        mPress.setMinimumVisibleChange(0.002f);
        mPress.addUpdateListener((a, v, vel) -> mHost.invalidate());
        mRim.setStyle(Paint.Style.STROKE);
    }

    /** The Loxy slider for [host], or null when the device runs AOSP's slider. */
    public static LoxySeekBar create(View host) {
        if ("aosp".equals(SystemProperties.get("persist.loxy.kaydirici", ""))) return null;
        return new LoxySeekBar(host);
    }

    private static boolean canAnimate() {
        return Looper.myLooper() != null && ValueAnimator.areAnimatorsEnabled();
    }

    /** The smallest content height (px) the slider needs: the held thumb and its shadow. */
    public int minHeight() {
        return Math.round(MIN_H * mD);
    }

    // ------------------------------------------------------------------ motion

    /** A finger landed: the next value change (the jump to the finger) travels on the spring. */
    public void touchDown() {
        mJumpNext = true;
        setPressed(true);
    }

    /** The finger left (or the gesture was taken over). */
    public void touchUp() {
        mJumpNext = false;
        setPressed(false);
    }

    /**
     * The value moved to [scale] (0..1). [followFinger]: the user is dragging, so the thumb sits under the finger
     * (once it has caught up with a tap's jump).
     */
    public void setTarget(float scale, boolean followFinger) {
        boolean jump = mJumpNext;
        mJumpNext = false;
        if (!mPlaced || !canAnimate() || !mHost.isAttachedToWindow() || !mHost.isLaidOut()) {
            snap(scale);
            return;
        }
        if (followFinger && !jump && !mShown.isRunning()) {
            snap(scale);
            return;
        }
        mShown.animateToFinalPosition(scale);
    }

    /** Puts the thumb at [scale] at once (layout, first value). */
    public void snap(float scale) {
        if (mShown.isRunning()) mShown.cancel();
        mShownValue.setValue(scale);
        mPlaced = true;
        mHost.invalidate();
    }

    private void setPressed(boolean pressed) {
        if (mPressed == pressed) return;
        mPressed = pressed;
        if (!canAnimate()) {
            if (mPress.isRunning()) mPress.cancel();
            mPressValue.setValue(pressed ? 1f : 0f);
            mHost.invalidate();
            return;
        }
        mPress.animateToFinalPosition(pressed ? 1f : 0f);
    }

    public void jumpToCurrentState() {
        if (mPress.isRunning()) mPress.skipToEnd();
        if (mShown.isRunning()) mShown.skipToEnd();
    }

    /** The user moved the value to [progress]: a haptic tick at the ends and on every step of a stepped slider. */
    public void userProgress(int progress, int min, int max, boolean stepped) {
        int last = mLastUserProgress;
        mLastUserProgress = progress;
        if (last == Integer.MIN_VALUE || last == progress) return;
        if (progress == min || progress == max || stepped) {
            mHost.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    /** The gesture ended: the next drag starts counting again. */
    public void userDone() {
        mLastUserProgress = Integer.MIN_VALUE;
    }

    /** Lets the haptics know where the user starts. */
    public void userStart(int progress) {
        mLastUserProgress = progress;
    }

    // ------------------------------------------------------------------ drawing

    private boolean dark() {
        return (mHost.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Draws the slider. The thumb's centre travels where AbsSeekBar maps the finger ([pl] .. w - [pr]), pulled in
     * just enough that the held lens is not cut by the view's edge.
     *
     * @param secondary the buffered part (0..1), negative for none
     * @param tint the app's progress tint, 0 for the accent
     * @param ticks the number of steps to mark under the track, 0 for none
     */
    public void draw(Canvas c, int w, int h, int pl, int pt, int pr, int pb, boolean mirror, boolean enabled,
            boolean focused, float secondary, int tint, int ticks) {
        boolean dark = dark();
        int save = enabled ? -1 : c.saveLayerAlpha(null, 110);
        float halfLens = (THUMB_W + GROW_W) / 2f * mD;
        float half = THUMB_W / 2f * mD;
        float inset = Math.max(0f, halfLens - pl);
        float insetR = Math.max(0f, halfLens - pr);
        float start = pl + inset;
        float end = w - pr - insetR;
        if (end < start) end = start;
        float cy = pt + (h - pt - pb) / 2f;
        float th = TRACK_H * mD;
        mTrack.set(start - half, cy - th / 2f, end + half, cy + th / 2f);
        float shown = Math.max(0f, Math.min(1f, mShownValue.getValue()));
        float x = mirror ? end - shown * (end - start) : start + shown * (end - start);
        float sec = secondary < 0f ? -1f : Math.max(0f, Math.min(1f, secondary));
        float secX = sec < 0f ? x : (mirror ? end - sec * (end - start) : start + sec * (end - start));
        int active = tint != 0 ? tint : (mAccent | 0xFF000000);
        int inactive = inactiveColor(dark);
        track(c, dark, x, secX, mirror, active, inactive);
        if (ticks > 0) ticks(c, dark, start, end, ticks);

        float h1 = Math.max(0f, Math.min(1f, mPressValue.getValue()));
        placeThumb(x, cy, h1, false);
        knob(c, dark, x, secX, mirror, active, inactive, h1, false);
        if (focused) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(2f * mD);
            mPaint.setColor(mAccent | 0xFF000000);
            mTmp.set(mTrack);
            mTmp.inset(-6f * mD, -12f * mD);
            c.drawRoundRect(mTmp, mTmp.height() / 2f, mTmp.height() / 2f, mPaint);
            mPaint.setStyle(Paint.Style.FILL);
        }
        if (save >= 0) c.restoreToCount(save);
    }

    /**
     * Draws only the thumb, centred at ([cx], [cy]), for a slider whose rail is drawn elsewhere — SystemUI's Compose
     * sliders (item 263: one drawing, the framework's; no copy of it in Kotlin). [held] (0..1) is the hold, driven by
     * the host on the {@link #HOLD_STIFFNESS} / {@link #HOLD_DAMPING} spring: 0 is the white oval, 1 the glass lens
     * with the rail — [active] up to the centre, [inactive] (0: the system's fill colour) after it — magnified inside.
     * [vertical] rails fill upwards,
     * [mirror] horizontal ones from the right. The host gives it {@link #HELD_LENGTH_DP} × {@link #HELD_THICKNESS_DP}
     * (dp) of room plus the shadow's few dp.
     */
    public void drawThumb(Canvas c, float cx, float cy, float held, boolean vertical, boolean mirror, int active,
            int inactive, boolean enabled) {
        boolean dark = dark();
        float h1 = Math.max(0f, Math.min(1f, held));
        placeThumb(cx, cy, h1, vertical);
        int save = -1;
        if (!enabled) {
            mTmp.set(mThumb);
            mTmp.inset(-8f * mD, -8f * mD);
            save = c.saveLayerAlpha(mTmp, 110);
        }
        // the rail under the lens, laid along the slider's own axis (turned inside the lens when vertical)
        float th = TRACK_H * mD;
        float reach = HELD_LENGTH_DP * mD;
        mTrack.set(cx - reach, cy - th / 2f, cx + reach, cy + th / 2f);
        knob(c, dark, cx, cx, mirror, active, inactive != 0 ? inactive : inactiveColor(dark), h1, vertical);
        if (save >= 0) c.restoreToCount(save);
    }

    /**
     * Draws only the rail, for a host that places the thumb itself (SystemUI's Compose sliders, item 263): the thumb's
     * centre travels from [start] to [end] on the line [cross] — x for a horizontal rail, y for a vertical one, whose
     * [start] is its bottom — and, as in {@link #draw}, the capsule reaches half a resting thumb past both ends. The
     * part up to [fraction] (0..1) is [active], the rest [inactive] (0: the system's fill colour); [mirror] fills a
     * horizontal rail from the right.
     */
    public void drawRail(Canvas c, float start, float end, float cross, float fraction, boolean vertical,
            boolean mirror, int active, int inactive, boolean enabled) {
        boolean dark = dark();
        int s = c.save();
        float x0;
        float cy;
        float len;
        if (vertical) {
            // drawn as a horizontal rail from the bottom, turned a quarter left about its start
            c.rotate(-90f, cross, start);
            x0 = cross;
            cy = start;
            len = start - end;
            mirror = false;
        } else {
            x0 = start;
            cy = cross;
            len = end - start;
        }
        len = Math.max(0f, len);
        float half = THUMB_W / 2f * mD;
        float th = TRACK_H * mD;
        mTrack.set(x0 - half, cy - th / 2f, x0 + len + half, cy + th / 2f);
        if (!enabled) {
            mTmp.set(mTrack);
            c.saveLayerAlpha(mTmp, 110);
        }
        float f = Math.max(0f, Math.min(1f, fraction));
        float x = mirror ? x0 + len - f * len : x0 + f * len;
        track(c, dark, x, x, mirror, active, inactive != 0 ? inactive : inactiveColor(dark));
        c.restoreToCount(s);
    }

    private static int inactiveColor(boolean dark) {
        return dark ? 0x5C787880 : 0x33787880;
    }

    /** The thumb's rectangle around ([x], [cy]) at hold [h1]: longer along the rail, swapped for a vertical one. */
    private void placeThumb(float x, float cy, float h1, boolean vertical) {
        float along = (THUMB_W + GROW_W * h1) * mD;
        float across = (THUMB_H + GROW_H * h1) * mD;
        float w = vertical ? across : along;
        float h = vertical ? along : across;
        mThumb.set(x - w / 2f, cy - h / 2f, x + w / 2f, cy + h / 2f);
    }

    /** The thumb at {@link #mThumb}: white with a soft shadow, fading into the glass lens as it is held. */
    private void knob(Canvas c, boolean dark, float x, float secX, boolean mirror, int active, int inactive,
            float h1, boolean vertical) {
        float r = Math.min(mThumb.width(), mThumb.height()) / 2f;
        if (h1 > 0.01f) lens(c, dark, x, secX, mirror, active, inactive, h1, r, vertical);
        float fill = 1f - h1;
        if (fill > 0.01f) {
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(0xFFFFFFFF);
            mPaint.setAlpha(Math.round(255 * fill));
            int shadow = Math.round((dark ? 0x22 : 0x40) * fill);
            mPaint.setShadowLayer(4f * mD, 0f, 1.5f * mD, shadow << 24);
            c.drawRoundRect(mThumb, r, r, mPaint);
            mPaint.clearShadowLayer();
            mPaint.setAlpha(255);
        }
    }

    private void track(Canvas c, boolean dark, float x, float secX, boolean mirror, int active, int inactive) {
        float r = mTrack.height() / 2f;
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(inactive);
        c.drawRoundRect(mTrack, r, r, mPaint);
        if (secX != x) {
            mPaint.setColor(dark ? 0x66EBEBF5 : 0x4D3C3C43);
            part(c, secX, mirror, r);
        }
        mPaint.setColor(active);
        part(c, x, mirror, r);
    }

    /** The track from its start to [x] (a capsule at least as long as it is high). */
    private void part(Canvas c, float x, boolean mirror, float r) {
        if (mirror) {
            mTmp.set(Math.min(mTrack.right - mTrack.height(), x), mTrack.top, mTrack.right, mTrack.bottom);
        } else {
            mTmp.set(mTrack.left, mTrack.top, Math.max(mTrack.left + mTrack.height(), x), mTrack.bottom);
        }
        c.drawRoundRect(mTmp, r, r, mPaint);
    }

    private void ticks(Canvas c, boolean dark, float start, float end, int n) {
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(dark ? 0x4DEBEBF5 : 0x4D3C3C43);
        float dy = mTrack.bottom + 9f * mD;
        float rad = 1.75f * mD;
        for (int i = 0; i <= n; i++) {
            c.drawCircle(start + (end - start) * i / n, dy, rad, mPaint);
        }
    }

    /** The held thumb: clear glass — the track magnified inside it, the rim lit from the top left. */
    private void lens(Canvas c, boolean dark, float x, float secX, boolean mirror, int active, int inactive,
            float t, float r, boolean vertical) {
        int s = c.save();
        mClip.rewind();
        mClip.addRoundRect(mThumb, r, r, Path.Direction.CW);
        c.clipPath(mClip);
        float z = 1f + (LENS_ZOOM - 1f) * t;
        // a vertical rail is the horizontal one turned a quarter left: its start (the accent) at the bottom
        if (vertical) c.rotate(-90f, mThumb.centerX(), mThumb.centerY());
        c.scale(z, z, mThumb.centerX(), mThumb.centerY());
        track(c, dark, x, secX, mirror, active, inactive);
        c.restoreToCount(s);
        mRimMatrix.setScale(mThumb.width(), mThumb.height());
        mRimMatrix.postTranslate(mThumb.left, mThumb.top);
        mRimShader.setLocalMatrix(mRimMatrix);
        if (mRim.getShader() != mRimShader) mRim.setShader(mRimShader);
        mRim.setStrokeWidth(Math.max(1f, 0.9f * mD));
        mRim.setAlpha(Math.round(255 * t));
        float hw = mRim.getStrokeWidth() / 2f;
        mTmp.set(mThumb);
        mTmp.inset(hw, hw);
        c.drawRoundRect(mTmp, r - hw, r - hw, mRim);
    }

    private static int accent(Context c) {
        android.util.TypedValue v = new android.util.TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.colorAccent, v, true)) return v.data;
        return 0xFF0A84FF;
    }
}
