/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemProperties;
import android.view.View;

import com.android.internal.dynamicanimation.animation.DynamicAnimation;
import com.android.internal.dynamicanimation.animation.SpringAnimation;

/**
 * The system menu's motion (item 273: the approved Stüdyo parts are the system's DEFAULT controls): Stüdyo round
 * "menü" v2 (user, 4 Dec: "Çok iyi"; v1 "Üç noktaya tıklayınca genişleyen kart"). A list menu of any app
 * (overflow, popup menu, spinner, autocomplete — the PopupWindows {@link LoxyMaterial#popupGlass} makes glass) grows
 * OUT OF its button: the card starts at the button's size and place and springs open (response 0.38 s, ζ 0.78 —
 * Stüdyo's MENU), the rows fade in once it is half open; closing runs it back into the button and fades it.
 * It replaces PopupWindow's duration-based enter / exit transitions for these menus only.
 * {@code persist.loxy.menu=aosp} keeps AOSP's transitions.
 *
 * @hide
 */
public final class LoxyMenu {

    private static final float OPEN_K = 273f;
    private static final float OPEN_Z = 0.78f;

    private LoxyMenu() {}

    private static boolean on(View bg, View content) {
        if (bg == null || content == null || bg == content) return false;
        if ("aosp".equals(SystemProperties.get("persist.loxy.menu", ""))) return false;
        if (Looper.myLooper() == null || !ValueAnimator.areAnimatorsEnabled()) return false;
        return LoxyMaterial.listKind(content, 2) > 0 && bg.getWidth() > 0 && bg.getHeight() > 0;
    }

    /** Where the card starts: the button's place (pivot) and size (scale) relative to the card. */
    private static float[] origin(View bg, Rect epicenter) {
        int w = bg.getWidth();
        int h = bg.getHeight();
        float px = w / 2f;
        float py = 0f;
        float sx = 0.3f;
        float sy = 0.12f;
        if (epicenter != null && !epicenter.isEmpty()) {
            px = clamp(epicenter.exactCenterX() - bg.getLeft(), 0f, w);
            py = clamp(epicenter.exactCenterY() - bg.getTop(), 0f, h);
            sx = clamp(epicenter.width() / (float) w, 0.15f, 1f);
            sy = clamp(epicenter.height() / (float) h, 0.08f, 1f);
        }
        return new float[] {px, py, sx, sy};
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static SpringAnimation spring(View v, DynamicAnimation.ViewProperty p, float to, float k, float z) {
        SpringAnimation s = new SpringAnimation(v, p, to);
        s.getSpring().setStiffness(k).setDampingRatio(z);
        s.setMinimumVisibleChange(p == DynamicAnimation.ALPHA ? DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA
                : DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
        return s;
    }

    /**
     * After the menu's first layout: grows it out of its button. Returns false (AOSP's enter transition runs) when
     * this is not a list menu or motion is off.
     */
    public static boolean springIn(View bg, View content, Rect epicenter) {
        try {
            if (!on(bg, content)) return false;
            float[] o = origin(bg, epicenter);
            bg.setPivotX(o[0]);
            bg.setPivotY(o[1]);
            bg.setScaleX(o[2]);
            bg.setScaleY(o[3]);
            bg.setAlpha(0f);
            content.setAlpha(0f);
            spring(bg, DynamicAnimation.SCALE_X, 1f, OPEN_K, OPEN_Z).start();
            SpringAnimation sy = spring(bg, DynamicAnimation.SCALE_Y, 1f, OPEN_K, OPEN_Z);
            final boolean[] rows = {false};
            sy.addUpdateListener((a, value, velocity) -> {
                if (!rows[0] && value > 0.5f) {
                    rows[0] = true;
                    spring(content, DynamicAnimation.ALPHA, 1f, 600f, 1f).start();
                }
            });
            sy.addEndListener((a, canceled, value, velocity) -> {
                if (!rows[0]) {
                    rows[0] = true;
                    content.setAlpha(1f);
                }
            });
            sy.start();
            spring(bg, DynamicAnimation.ALPHA, 1f, 1500f, 1f).start();
            return true;
        } catch (RuntimeException e) {
            bg.setScaleX(1f);
            bg.setScaleY(1f);
            bg.setAlpha(1f);
            content.setAlpha(1f);
            return false;
        }
    }

    /**
     * Closing: runs the menu back into its button and fades it, then [end] (which removes the window). Returns false
     * (AOSP's exit transition runs) when this is not a list menu or motion is off.
     */
    public static boolean springOut(View bg, View content, Rect epicenter, Runnable end) {
        try {
            if (!on(bg, content)) return false;
            float[] o = origin(bg, epicenter);
            bg.setPivotX(o[0]);
            bg.setPivotY(o[1]);
            spring(bg, DynamicAnimation.SCALE_X, o[2], 600f, 1f).start();
            spring(bg, DynamicAnimation.SCALE_Y, o[3], 600f, 1f).start();
            spring(content, DynamicAnimation.ALPHA, 0f, 1500f, 1f).start();
            SpringAnimation fade = spring(bg, DynamicAnimation.ALPHA, 0f, 900f, 1f);
            final boolean[] done = {false};
            fade.addEndListener((a, canceled, value, velocity) -> {
                if (!done[0]) {
                    done[0] = true;
                    end.run();
                    // the window is gone; the content view may be shown again by the same PopupWindow
                    content.setAlpha(1f);
                    bg.setScaleX(1f);
                    bg.setScaleY(1f);
                    bg.setAlpha(1f);
                }
            });
            fade.start();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
