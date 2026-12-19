/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityNodeInfo;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;

/**
 * THE segmented control of Loxy OS (item 263, user 16 Dec: "artık tüm her şey bizim butonlarımızla olacak"), drawn
 * as the approved Stüdyo part (item 273): round "segment" v7 (user 4 Dec: v6 "Çok iyi"; v4 "çevresini saran cam
 * bizim tam cam olmalı"; v5 "biraz daha şeffaf, biraz daha geniş"; v6 note: the same glass piece wherever the
 * selection moves).
 *
 * <ul>
 *   <li>The well is the system's liquid glass (place "dugme", the kind follows Loxy UI → Sıvı cam), a 36 dp capsule;
 *       the view keeps 15 × 9 dp of room around it for the swell, so the glass piece is never cut.</li>
 *   <li>The selection is a piece of glass: at rest a faint white capsule (16 % dark, 50 % light). When the selection
 *       changes it lifts and swells 13 × 7 dp (k 700, ζ 0.62), flies to the new segment on k 380, ζ 0.66 stretching
 *       along its speed like a drop of liquid (0.12 per segment/s, at most 0.7), and settles back; while it swells
 *       its fill gives way to the glass — a razor-thin light strip on its rim (rule 268: light only in the strip) —
 *       and the labels under it magnify 14 %.</li>
 *   <li>Holding the selected segment and dragging moves the piece with the finger; a tap picks a segment. A vertical
 *       swipe that starts on it still scrolls the list it sits in.</li>
 *   <li>A tick on each change, arrow keys move the selection, right-to-left order. Never a square (item 269). With
 *       animators off (reduced motion) nothing swells and the piece jumps.</li>
 * </ul>
 * @hide
 */
public class LoxySegment extends View {

    /** Called when the user picks another segment (not when the caller sets it). */
    public interface OnSelectedListener {
        void onSelected(LoxySegment segment, int index);
    }

    /** Stüdyo segment STANDART: a 36 dp well, 14 sp labels. */
    private static final float WELL_DP = 36f;
    private static final float TEXT_SP = 14f;
    private static final float INSET_DP = 3f;
    private static final float PAD_DP = 16f;
    /** Room around the well for the swell (ParcaSegment PAY_YATAY_DP / PAY_DIKEY_DP). */
    private static final float ROOM_X_DP = 15f;
    private static final float ROOM_Y_DP = 9f;
    /** The swell of the travelling piece (ParcaYay.Sisme.SECIM_YATAY_DP / SECIM_DIKEY_DP). */
    private static final float SWELL_X_DP = 13f;
    private static final float SWELL_Y_DP = 7f;
    /** Stretch along the speed (ParcaYay.Sisme.GERILME_KATSAYI / GERILME_EN_FAZLA). */
    private static final float STRETCH_PER_SPEED = 0.12f;
    private static final float STRETCH_MAX = 0.7f;
    /** The labels under the glass piece magnify this much. */
    private static final float LENS = 0.14f;

    private CharSequence[] mItems = new CharSequence[0];
    private int mSelected;
    private OnSelectedListener mListener;
    private final TextPaint mText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface mRegular = Typeface.create(Typeface.DEFAULT, 500, false);
    private final Typeface mBold = Typeface.create(Typeface.DEFAULT, 600, false);
    private final float mTextPx;
    private final Paint mPill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LinearGradient mRimShader = new LinearGradient(0f, 0f, 1f, 1f,
            new int[] {0xD9FFFFFF, 0x33FFFFFF, 0x14FFFFFF, 0x59FFFFFF},
            new float[] {0f, 0.45f, 0.7f, 1f}, Shader.TileMode.CLAMP);
    private final Matrix mRimMatrix = new Matrix();
    private final RectF mWell = new RectF();
    private final RectF mR = new RectF();
    private final float mD;
    private final int mLabel;
    private final boolean mDark;
    private final int mTouchSlop;
    /** The piece's position, in segments (0 .. n-1), on a spring; its speed stretches it. */
    private final FloatValueHolder mPos = new FloatValueHolder(0f);
    private final SpringAnimation mSpring;
    private float mSpeed;
    /** The swell, 0 .. 1 (a little more on the overshoot), on its own spring. */
    private final FloatValueHolder mSwell = new FloatValueHolder(0f);
    private final SpringAnimation mSwellSpring;
    private boolean mDragging;
    private boolean mOnSelected;
    private float mDownX;
    private float mDownY;

    public LoxySegment(Context context) {
        this(context, null);
    }

    public LoxySegment(Context context, AttributeSet attrs) {
        super(context, attrs);
        mD = getResources().getDisplayMetrics().density;
        mLabel = themeColor(android.R.attr.textColorPrimary, 0xFFFFFFFF);
        mDark = (0.299f * ((mLabel >> 16) & 0xFF) + 0.587f * ((mLabel >> 8) & 0xFF) + 0.114f * (mLabel & 0xFF)) > 128f;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mTextPx = TEXT_SP * getResources().getDisplayMetrics().scaledDensity;
        mText.setTextSize(mTextPx);
        mText.setTextAlign(Paint.Align.CENTER);
        mRim.setStyle(Paint.Style.STROKE);
        mRim.setStrokeWidth(0.9f * mD);
        mRim.setShader(mRimShader);
        setFocusable(true);
        setClickable(true);
        // the glass is the well only (the room around it stays clear)
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                well();
                if (mWell.isEmpty()) return;
                o.setRoundRect(Math.round(mWell.left), Math.round(mWell.top), Math.round(mWell.right),
                        Math.round(mWell.bottom), mWell.height() / 2f);
            }
        });
        setLoxyGlassPlace(LoxyButton.PLACE);
        mSpring = new SpringAnimation(mPos);
        mSpring.getSpring().setStiffness(380f).setDampingRatio(0.66f);
        mSpring.addUpdateListener((a, v, vel) -> {
            mSpeed = vel;
            invalidate();
        });
        mSpring.addEndListener((a, canceled, v, vel) -> {
            mSpeed = 0f;
            if (!mDragging && !canceled) swellTo(0f);
            invalidate();
        });
        mSwellSpring = new SpringAnimation(mSwell);
        mSwellSpring.getSpring().setStiffness(700f).setDampingRatio(0.62f);
        mSwellSpring.addUpdateListener((a, v, vel) -> invalidate());
    }

    private int themeColor(int attr, int fallback) {
        TypedArray a = getContext().obtainStyledAttributes(new int[] {attr});
        try {
            return a.getColor(0, fallback);
        } finally {
            a.recycle();
        }
    }

    private static boolean canAnimate() {
        return Looper.myLooper() != null && ValueAnimator.areAnimatorsEnabled();
    }

    public LoxySegment setItems(CharSequence... items) {
        mItems = items == null ? new CharSequence[0] : items.clone();
        mSelected = Math.max(0, Math.min(mSelected, mItems.length - 1));
        jump(mSelected);
        requestLayout();
        invalidate();
        return this;
    }

    public int getItemCount() {
        return mItems.length;
    }

    public int getSelectedIndex() {
        return mSelected;
    }

    /** Picks [index] without telling the listener; [animate] flies the glass piece there. */
    public LoxySegment setSelectedIndex(int index, boolean animate) {
        if (mItems.length == 0) return this;
        index = Math.max(0, Math.min(index, mItems.length - 1));
        boolean changed = index != mSelected;
        mSelected = index;
        if (animate && isAttachedToWindow() && isLaidOut() && canAnimate()) {
            if (changed) swellTo(1f);
            mSpring.animateToFinalPosition(index);
        } else {
            jump(index);
        }
        invalidate();
        return this;
    }

    public LoxySegment setOnSelectedListener(OnSelectedListener l) {
        mListener = l;
        return this;
    }

    /** The piece at [index] at once, not swollen. */
    private void jump(float index) {
        if (mSpring.isRunning()) mSpring.cancel();
        if (mSwellSpring.isRunning()) mSwellSpring.cancel();
        mPos.setValue(index);
        mSwell.setValue(0f);
        mSpeed = 0f;
    }

    private void swellTo(float to) {
        if (!canAnimate()) {
            if (mSwellSpring.isRunning()) mSwellSpring.cancel();
            mSwell.setValue(0f);
            return;
        }
        mSwellSpring.animateToFinalPosition(to);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        jump(mSelected);
    }

    // ------------------------------------------------------------------ size and drawing

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        float widest = 0f;
        mText.setTypeface(mBold);
        mText.setTextSize(mTextPx);
        for (CharSequence s : mItems) widest = Math.max(widest, mText.measureText(s, 0, s.length()));
        int want = Math.round(mItems.length * (widest + 2 * PAD_DP * mD) + 2 * (INSET_DP + ROOM_X_DP) * mD);
        setMeasuredDimension(resolveSize(want, wSpec),
                resolveSize(Math.round((WELL_DP + 2 * ROOM_Y_DP) * mD), hSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        invalidateOutline();
    }

    /** The well: a WELL_DP capsule centred in the view, ROOM around it (less when the view is smaller). */
    private void well() {
        float w = getWidth();
        float h = getHeight();
        float wellH = Math.min(WELL_DP * mD, h);
        float roomX = Math.min(ROOM_X_DP * mD, Math.max(0f, w / 8f));
        float top = (h - wellH) / 2f;
        mWell.set(roomX, top, w - roomX, top + wellH);
    }

    private float segmentWidth() {
        return mItems.length == 0 ? 0f : (mWell.width() - 2 * INSET_DP * mD) / mItems.length;
    }

    private boolean rtl() {
        return getLayoutDirection() == LAYOUT_DIRECTION_RTL;
    }

    /** Left edge of segment [i] (fractional while the piece travels), in view coordinates. */
    private float segmentLeft(float i) {
        float sw = segmentWidth();
        float in = INSET_DP * mD;
        return rtl() ? mWell.right - in - sw * (i + 1f) : mWell.left + in + sw * i;
    }

    @Override
    protected void onDraw(Canvas c) {
        int n = mItems.length;
        if (n == 0) return;
        well();
        float sw = segmentWidth();
        float in = INSET_DP * mD;
        float pos = mPos.getValue();
        float swell = canAnimate() ? Math.max(0f, Math.min(1.15f, mSwell.getValue())) : 0f;
        float s1 = Math.min(1f, swell);

        // the glass piece: stretched along its speed, swollen while it travels
        float x = segmentLeft(pos);
        mR.set(x, mWell.top + in, x + sw, mWell.bottom - in);
        float stretch = canAnimate() ? Math.min(STRETCH_MAX, Math.abs(mSpeed) * STRETCH_PER_SPEED) : 0f;
        mR.inset(-sw * stretch / 2f, mR.height() * stretch * 0.12f);
        mR.inset(-SWELL_X_DP * mD * s1, -SWELL_Y_DP * mD * s1);
        float r = mR.height() / 2f;
        // at rest a faint white capsule; swelling, its fill gives way to the glass
        int fill = Math.round(255 * (mDark ? 0.16f : 0.5f) * (1f - s1));
        if (fill > 2) {
            mPill.setColor((fill << 24) | 0x00FFFFFF);
            c.drawRoundRect(mR, r, r, mPill);
        }
        // the razor-thin light strip on the glass piece's rim (light only in the strip)
        if (isEnabled()) {
            mRimMatrix.setScale(mR.width(), mR.height());
            mRimMatrix.postTranslate(mR.left, mR.top);
            mRimShader.setLocalMatrix(mRimMatrix);
            c.drawRoundRect(mR, r, r, mRim);
        }

        // labels; the ones under the glass piece magnify while it swells
        Paint.FontMetrics fm;
        float cy = mWell.centerY();
        for (int i = 0; i < n; i++) {
            float near = Math.max(0f, 1f - Math.abs(pos - i));
            float grow = 1f + LENS * s1 * near;
            mText.setTypeface(near > 0.5f ? mBold : mRegular);
            mText.setTextSize(mTextPx * grow);
            mText.setColor(mLabel);
            mText.setAlpha(isEnabled() ? 255 : 100);
            fm = mText.getFontMetrics();
            CharSequence s = TextUtils.ellipsize(mItems[i], mText, sw * grow - 2 * 8 * mD, TextUtils.TruncateAt.END);
            c.drawText(s, 0, s.length(), segmentLeft(i) + sw / 2f, cy - (fm.ascent + fm.descent) / 2f, mText);
        }
        if (isFocused() && !isInTouchMode()) {
            mPill.setStyle(Paint.Style.STROKE);
            mPill.setStrokeWidth(2f * mD);
            mPill.setColor(themeColor(android.R.attr.colorAccent, 0xFF0A84FF));
            mR.set(mWell);
            mR.inset(-3f * mD, -3f * mD);
            c.drawRoundRect(mR, mR.height() / 2f, mR.height() / 2f, mPill);
            mPill.setStyle(Paint.Style.FILL);
        }
    }

    // ------------------------------------------------------------------ touch and keys

    private int indexAt(float x) {
        well();
        float sw = segmentWidth();
        if (sw <= 0f) return 0;
        int i = (int) Math.floor((x - mWell.left - INSET_DP * mD) / sw);
        if (rtl()) i = mItems.length - 1 - i;
        return Math.max(0, Math.min(mItems.length - 1, i));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled() || mItems.length == 0) return false;
        float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownX = x;
                mDownY = e.getY();
                mDragging = false;
                mOnSelected = indexAt(x) == mSelected;
                if (mOnSelected) swellTo(1f);
                setPressed(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - mDownX;
                if (!mDragging && mOnSelected && Math.abs(dx) > mTouchSlop
                        && Math.abs(dx) > Math.abs(e.getY() - mDownY)) {
                    // a sideways drag of the selected piece: the list must not take it any more
                    mDragging = true;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (mDragging) {
                    float sw = segmentWidth();
                    if (sw > 0f) {
                        float f = (x - mWell.left - INSET_DP * mD) / sw - 0.5f;
                        if (rtl()) f = mItems.length - 1 - f;
                        if (mSpring.isRunning()) mSpring.cancel();
                        mPos.setValue(Math.max(0f, Math.min(mItems.length - 1, f)));
                        invalidate();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                setPressed(false);
                int i = mDragging ? Math.round(Math.max(0f, Math.min(mItems.length - 1, mPos.getValue())))
                        : indexAt(x);
                boolean dragged = mDragging;
                mDragging = false;
                if (i == mSelected) {
                    animateTo(i);
                    if (!dragged) swellTo(0f);
                } else {
                    pick(i);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                mDragging = false;
                swellTo(0f);
                animateTo(mSelected);
                return true;
            default:
                return true;
        }
    }

    private void animateTo(int i) {
        if (!canAnimate()) {
            jump(i);
            invalidate();
            return;
        }
        mSpring.animateToFinalPosition(i);
    }

    private void pick(int i) {
        if (i == mSelected) return;
        mSelected = i;
        if (canAnimate()) {
            swellTo(1f);
            mSpring.animateToFinalPosition(i);
        } else {
            jump(i);
        }
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        playSoundEffect(SoundEffectConstants.CLICK);
        invalidate();
        if (mListener != null) mListener.onSelected(this, i);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isEnabled() && mItems.length > 0) {
            int step = 0;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) step = rtl() ? -1 : 1;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) step = rtl() ? 1 : -1;
            int to = mSelected + step;
            if (step != 0 && to >= 0 && to < mItems.length) {
                pick(to);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.RadioGroup");
        if (mItems.length > 0) {
            info.setText(mItems[mSelected]);
            info.setStateDescription((mSelected + 1) + " / " + mItems.length);
        }
    }
}
