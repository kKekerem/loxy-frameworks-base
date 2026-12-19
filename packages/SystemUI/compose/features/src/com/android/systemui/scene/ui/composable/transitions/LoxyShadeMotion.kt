/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.scene.ui.composable.transitions

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.TransitionBuilder

/**
 * Loxy 227b (16 Dec): how the notification and control panels (the dual shade overlays) open and close when they are
 * not dragged (tap, status bar tap, keyboard, back), chosen in Loxy UI > Animasyonlar > "Bildirim ve kontrol paneli"
 * (loxy_shade_anim). Springs only (Anayasa Madde 24): the AOSP 300 ms tween is gone. A drag still follows the finger
 * (the panel's own mechanics motion); the style sets the spring it settles on.
 *
 * SceneContainer sets [style] right before it builds the transitions and builds them again when the setting changes.
 */
object LoxyShadeMotion {
    const val KEY = "loxy_shade_anim"
    const val CURTAIN = "perde"
    const val BOUNCY = "yay"
    const val GLASS = "cam"
    const val QUICK = "hizli"

    @Volatile var style: String = CURTAIN

    /** The spring of the style; [durationScale] < 1 (the "slightly faster" keys) makes it stiffer the same way. */
    fun spec(durationScale: Double): AnimationSpec<Float> {
        val k = (1.0 / (durationScale * durationScale)).toFloat()
        return when (style) {
            BOUNCY -> spring(dampingRatio = 0.72f, stiffness = 520f * k)
            QUICK -> spring(dampingRatio = 1f, stiffness = 1400f * k)
            else -> spring(dampingRatio = 0.9f, stiffness = 600f * k)
        }
    }

    /**
     * "cam": like iOS, the panel also grows out of the glass from 94 % (its alpha and size are already the reveal's:
     * a second alpha or size transformation on the panel would throw in SceneTransitions).
     */
    fun TransitionBuilder.loxyPanelExtras(panel: ElementKey) {
        if (style == GLASS) scaleDraw(panel, scaleX = 0.94f, scaleY = 0.94f)
    }
}
