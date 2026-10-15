/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar

import android.content.Context
import android.provider.Settings
import com.android.systemui.statusbar.LightRevealEffect.Companion.getPercentPastThreshold

/**
 * Loxy OS screen on / off reveal styles (Settings > Loxy UI > Motion > Screen).
 * amount 1 = screen fully visible, 0 = fully dark.
 */
object LoxyReveal {
    private const val KEY_OFF = "loxy_screen_off_anim"
    private const val KEY_ON = "loxy_screen_on_anim"

    /** Effect for turning the screen on, or null to keep the AOSP effect. */
    fun forScreenOn(context: Context): LightRevealEffect? = byName(read(context, KEY_ON))

    /** Effect for turning the screen off, or null to keep the AOSP effect. */
    fun forScreenOff(context: Context): LightRevealEffect? = byName(read(context, KEY_OFF))

    private fun read(context: Context, key: String) =
        Settings.Secure.getString(context.contentResolver, key) ?: "fade"

    private fun byName(name: String): LightRevealEffect? =
        when (name) {
            "crt" -> CrtReveal
            "crystal" -> CrystalReveal
            "sweep" -> LinearSideLightRevealEffect(isVertical = true)
            "notch" -> NotchReveal
            "fade" -> FadeReveal
            else -> null // "off" / unknown: AOSP default
        }

    /** Old TV: the picture squashes into a bright horizontal line, then into a dot. */
    object CrtReveal : LightRevealEffect {
        override fun setRevealAmountOnScrim(amount: Float, scrim: LightRevealScrim) {
            val w = scrim.viewWidth.toFloat()
            val h = scrim.viewHeight.toFloat()
            // 1 -> 0.35: height collapses to a line; 0.35 -> 0: width collapses.
            val vertical = ((amount - 0.35f) / 0.65f).coerceIn(0f, 1f)
            val horizontal = (amount / 0.35f).coerceIn(0f, 1f)
            val halfH = (h * 0.7f) * vertical + h * 0.006f
            val halfW = (w * 0.75f) * horizontal + w * 0.01f
            scrim.interpolatedRevealAmount = amount
            scrim.startColorAlpha = 0f
            scrim.revealGradientEndColorAlpha = if (amount >= 0.999f) 0f else 1f
            scrim.setRevealGradientBounds(w / 2 - halfW, h / 2 - halfH, w / 2 + halfW, h / 2 + halfH)
        }
    }

    /** The screen closes into (and opens from) a crystal-shaped point in the centre. */
    object CrystalReveal : LightRevealEffect {
        override fun setRevealAmountOnScrim(amount: Float, scrim: LightRevealScrim) {
            val w = scrim.viewWidth.toFloat()
            val h = scrim.viewHeight.toFloat()
            val r = maxOf(w, h) * amount
            scrim.interpolatedRevealAmount = amount
            scrim.revealGradientEndColorAlpha = 1f - getPercentPastThreshold(amount, 0.85f)
            // Taller than wide: the crystal silhouette.
            scrim.setRevealGradientBounds(w / 2 - r * 0.62f, h / 2 - r, w / 2 + r * 0.62f, h / 2 + r)
        }
    }

    /**
     * The picture is pulled into the camera (notch or hole) at the top: the lit area narrows
     * first, travels up to the camera and vanishes there. Screen on plays it backwards.
     * Without a cutout the top centre is used.
     */
    object NotchReveal : LightRevealEffect {
        override fun setRevealAmountOnScrim(amount: Float, scrim: LightRevealScrim) {
            val w = scrim.viewWidth.toFloat()
            val h = scrim.viewHeight.toFloat()
            val cut = scrim.rootWindowInsets?.displayCutout?.boundingRectTop?.takeUnless { it.isEmpty }
            val tx = cut?.exactCenterX() ?: (w / 2f)
            val ty = cut?.exactCenterY() ?: (h * 0.015f)
            val pull = 1f - amount
            // Width goes first (amount^2), height follows linearly: a tall sliver rising.
            val cx = w / 2f + (tx - w / 2f) * pull
            val cy = h / 2f + (ty - h / 2f) * minOf(1f, pull * 1.25f)
            val halfW = w * 0.9f * amount * amount + w * 0.006f
            val halfH = h * 0.9f * amount + h * 0.004f
            scrim.interpolatedRevealAmount = amount
            scrim.startColorAlpha = 0f
            scrim.revealGradientEndColorAlpha = if (amount >= 0.999f) 0f else 1f
            scrim.setRevealGradientBounds(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        }
    }

    /** Plain soft fade to / from black. */
    object FadeReveal : LightRevealEffect {
        override fun setRevealAmountOnScrim(amount: Float, scrim: LightRevealScrim) {
            scrim.interpolatedRevealAmount = amount
            scrim.revealGradientEndColorAlpha = 1f - amount
            val cx = scrim.viewWidth / 2f
            val cy = scrim.viewHeight / 2f
            scrim.setRevealGradientBounds(cx - 1f, cy - 1f, cx + 1f, cy + 1f)
        }
    }
}
