/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.loxy.notification

import android.graphics.Camera
import android.graphics.Matrix
import android.util.Log
import android.view.Choreographer
import android.view.View
import com.android.systemui.loxy.fx.FxSpring
import com.android.systemui.statusbar.notification.row.ExpandableView
import kotlin.math.min

/**
 * Heads-up arrival styles that move the real row ([com.loxy.common.LoxyKeys.NOTIF_ANIM]), next to
 * the shader based "Çentikten Kopma" ([LoxyNotchDetach]):
 * - "spring_drop": the card falls from above the screen and bounces at its place;
 * - "slide_side": the card slides in from the right edge;
 * - "pop": the card grows out of its top centre with an overshoot;
 * - "droplet": a small pill at the top of the screen stretches and widens into the card;
 * - "fade_rise": the card fades in while rising a little;
 * - "flip": the card swings down around its top edge like a flap.
 *
 * The row stays at its final place for the stack animator (the caller does not translate it).
 * The motion is applied with [View.setAnimationMatrix] and [View.setTransitionAlpha], which no
 * SystemUI animation touches, and every value is a spring (Madde 24): a run ends when its springs
 * settle.
 */
object LoxyNotifMotion {
    private const val TAG = "LoxyNotifMotion"
    const val SPRING_DROP = "spring_drop"
    const val SLIDE_SIDE = "slide_side"
    const val POP = "pop"
    const val DROPLET = "droplet"
    const val FADE_RISE = "fade_rise"
    const val FLIP = "flip"

    private val STYLES = setOf(SPRING_DROP, SLIDE_SIDE, POP, DROPLET, FADE_RISE, FLIP)
    private val running = HashMap<View, Run>() // main thread only

    @JvmStatic fun handles(style: String): Boolean = style in STYLES

    /** Starts the arrival of [view], which is already placed at [finalY]. */
    @JvmStatic
    fun appear(view: ExpandableView, style: String, finalY: Float, height: Int): Boolean {
        if (!handles(style) || view.width == 0 || height <= 0) return false
        return try {
            cancel(view)
            val run = Run(view, style, finalY, height)
            running[view] = run
            run.start()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "appear failed, using AOSP", e)
            cancel(view)
            false
        }
    }

    /** Stops the motion of [view] and leaves it untransformed and visible. */
    @JvmStatic
    fun cancel(view: View) {
        running.remove(view)?.finish()
    }

    private class Run(
        val row: ExpandableView,
        val style: String,
        val finalY: Float,
        val height: Int,
    ) : Choreographer.FrameCallback {
        // p: the main progress 0 -> 1; q: a second, slower progress (droplet height).
        val p: FxSpring
        val q = FxSpring(0f, 300f, 0.68f)
        val dp = row.resources.displayMetrics.density
        val matrix = Matrix()
        val camera = Camera()
        /** Bottom of the camera cutout (where the island sits); the droplet comes out of it. */
        val islandBottom: Float =
            row.rootWindowInsets
                ?.displayCutout
                ?.boundingRectTop
                ?.takeIf { !it.isEmpty }
                ?.bottom
                ?.toFloat() ?: (6f * dp)
        var lastNanos = 0L
        var done = false

        init {
            p =
                when (style) {
                    SPRING_DROP -> FxSpring(0f, 380f, 0.58f)
                    SLIDE_SIDE -> FxSpring(0f, 420f, 0.80f)
                    POP -> FxSpring(0f, 560f, 0.55f)
                    DROPLET -> FxSpring(0f, 520f, 0.70f)
                    FADE_RISE -> FxSpring(0f, 300f, 0.95f)
                    else -> FxSpring(0f, 340f, 0.66f) // flip
                }
        }

        fun start() {
            p.target = 1f
            q.target = 1f
            apply()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (done) return
            if (!row.isAttachedToWindow) {
                running.remove(row)
                finish()
                return
            }
            val dt =
                if (lastNanos == 0L) 1f / 60f
                else min(1f / 30f, (frameTimeNanos - lastNanos) / 1e9f)
            lastNanos = frameTimeNanos
            p.step(dt)
            q.step(dt)
            apply()
            if (p.settled() && (style != DROPLET || q.settled())) {
                running.remove(row)
                finish()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        private fun apply() {
            val w = row.width.toFloat()
            val h = height.toFloat()
            val t = p.value
            matrix.reset()
            val alpha: Float
            when (style) {
                SPRING_DROP -> {
                    matrix.setTranslate(0f, -(finalY + h + 12f * dp) * (1f - t))
                    alpha = 1f
                }
                SLIDE_SIDE -> {
                    matrix.setTranslate((w + 16f * dp) * (1f - t), 0f)
                    alpha = (t * 2f).coerceIn(0f, 1f)
                }
                POP -> {
                    val s = 0.5f + 0.5f * t
                    matrix.setScale(s, s, w / 2f, 0f)
                    alpha = (t * 2.5f).coerceIn(0f, 1f)
                }
                DROPLET -> {
                    // A pill under the island / notch: narrow first, then it widens (p) and
                    // drops down into the card (q, slower), overshooting a little.
                    val sx = 0.22f + 0.78f * t
                    val sy = 0.28f + 0.72f * q.value
                    matrix.setScale(sx, sy, w / 2f, 0f)
                    matrix.postTranslate(
                        0f,
                        -(finalY - islandBottom).coerceAtLeast(0f) * (1f - q.value),
                    )
                    alpha = (q.value * 3f).coerceIn(0f, 1f)
                }
                FADE_RISE -> {
                    val s = 0.96f + 0.04f * t
                    matrix.setScale(s, s, w / 2f, h / 2f)
                    matrix.postTranslate(0f, 28f * dp * (1f - t))
                    alpha = t.coerceIn(0f, 1f)
                }
                else -> { // flip around the top edge
                    camera.save()
                    camera.rotateX(-80f * (1f - t))
                    camera.getMatrix(matrix)
                    camera.restore()
                    matrix.preTranslate(-w / 2f, 0f)
                    matrix.postTranslate(w / 2f, 0f)
                    alpha = (t * 2f).coerceIn(0f, 1f)
                }
            }
            row.animationMatrix = matrix
            row.transitionAlpha = alpha
        }

        fun finish() {
            done = true
            Choreographer.getInstance().removeFrameCallback(this)
            row.animationMatrix = null
            row.transitionAlpha = 1f
        }
    }
}
