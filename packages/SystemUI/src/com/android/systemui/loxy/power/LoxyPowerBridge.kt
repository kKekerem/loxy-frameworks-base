/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.power

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxySpringValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * Bridge between the power menu and the boot / shutdown animation
 * (LOXY_ANIMASYON_PLANI.md §5):
 * - Power off: the screen collapses into the Loxy crystal, which lights up; then the
 *   real shutdown starts and the crystal shutdown animation takes over.
 * - Restart: the same collapse, then the crystal makes one turn round its long axis;
 *   the boot animation starts from the same crystal.
 *
 * Everything moves on springs (Madde 24). A safety timer still runs the action if the
 * frame loop never settles, so power off can never get stuck behind an animation.
 * "loxy_power_anim" = crystal (default) | off.
 */
object LoxyPowerBridge {
    private const val TAG = "LoxyPowerBridge"
    const val KEY = "loxy_power_anim"
    const val KIND_OFF = 0
    const val KIND_RESTART = 1
    private const val SAFETY_MS = 3000L
    private const val LEFTOVER_MS = 10000L

    private val COLLAPSE = floatArrayOf(70f, 1.0f) // slow, no overshoot
    private val SPIN = floatArrayOf(30f, 0.85f) // one turn with a soft settle

    /** Plays the bridge, then runs [action]; runs it at once when disabled or on failure. */
    @JvmStatic
    fun run(context: Context, kind: Int, action: Runnable) {
        val style = Settings.Secure.getString(context.contentResolver, KEY) ?: "crystal"
        if (style == "off") {
            action.run()
            return
        }
        try {
            Bridge(context, kind, action).start()
        } catch (e: RuntimeException) {
            Log.w(TAG, "power bridge unavailable", e)
            action.run()
        }
    }

    private class Bridge(context: Context, private val kind: Int, private val action: Runnable) {
        // A window context on the default display (system windows need a visual context).
        private val windowContext: Context =
            context.createDisplayContext(
                    context.getSystemService(DisplayManager::class.java)
                        .getDisplay(Display.DEFAULT_DISPLAY)
                )
                .createWindowContext(TYPE, null)
        private val wm = windowContext.getSystemService(WindowManager::class.java)
        private val handler = Handler(Looper.getMainLooper())
        private val done = AtomicBoolean(false)
        private val view = CrystalView(windowContext, LoxyDesign.accent(context))
        private val safety = Runnable { finish() }

        private val collapse =
            LoxySpringValue(0f, COLLAPSE) { v, _, settled ->
                view.collapse = v
                view.invalidate()
                if (settled && v >= 0.999f) onCollapsed()
            }
        private val spin =
            LoxySpringValue(0f, SPIN) { v, _, settled ->
                view.turn = v
                view.invalidate()
                if (settled && abs(v - TWO_PI) < 0.01f) finish()
            }

        fun start() {
            val lp =
                WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    TYPE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT,
                )
            lp.title = "LoxyPowerBridge"
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            lp.fitInsetsTypes = 0
            wm.addView(view, lp)
            handler.postDelayed(safety, SAFETY_MS)
            collapse.animateTo(1f)
        }

        private fun onCollapsed() {
            if (kind == KIND_RESTART) spin.animateTo(TWO_PI) else finish()
        }

        /** Runs the real power action once. The overlay stays until the screen goes dark. */
        private fun finish() {
            if (!done.compareAndSet(false, true)) return
            handler.removeCallbacks(safety)
            action.run()
            // Never leave a black overlay behind if the power action did not happen.
            handler.postDelayed({ if (view.isAttachedToWindow) wm.removeView(view) }, LEFTOVER_MS)
        }
    }

    /** Black closes in around a crystal-shaped window that shrinks to the centre and glows. */
    private class CrystalView(context: Context, private val accent: Int) : View(context) {
        var collapse = 0f
        var turn = 0f
        private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = Color.WHITE
            }
        private val outside = Path().apply { fillType = Path.FillType.INVERSE_WINDING }
        private val crystal = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            // Crystal half height: from beyond the screen corners down to 7% of the width.
            val full = (w * w + h * h).let { Math.sqrt(it.toDouble()).toFloat() }
            val small = w * 0.07f
            val p = collapse.coerceIn(0f, 1.2f)
            val halfH = small + (full - small) * (1f - min(1f, p))
            // Restart: one turn round the long axis shows as the width breathing (cos).
            val widthScale = abs(cos(turn.toDouble())).toFloat().coerceAtLeast(0.08f)
            crystalPath(crystal, cx, cy, halfH, widthScale)
            outside.set(crystal)
            outside.fillType = Path.FillType.INVERSE_WINDING
            black.alpha = (255 * min(1f, 0.35f + p)).toInt().coerceIn(0, 255)
            canvas.drawPath(outside, black)
            // Late in the collapse the crystal itself lights up in the accent colour.
            val lit = ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)
            if (lit > 0f) {
                glow.shader =
                    LinearGradient(
                        cx - halfH * 0.5f, cy - halfH, cx + halfH * 0.5f, cy + halfH,
                        Color.WHITE, accent, Shader.TileMode.CLAMP,
                    )
                glow.alpha = (255 * lit).toInt()
                canvas.drawPath(crystal, glow)
                edge.strokeWidth = halfH * 0.04f
                edge.alpha = (200 * lit).toInt()
                canvas.drawPath(crystal, edge)
            }
        }

        /** Leaning hexagonal gem like the logo: long top point, short bottom point. */
        private fun crystalPath(path: Path, cx: Float, cy: Float, halfH: Float, ws: Float) {
            val hw = halfH * 0.42f * ws
            path.reset()
            path.moveTo(cx, cy - halfH)
            path.lineTo(cx + hw, cy - halfH * 0.30f)
            path.lineTo(cx + hw, cy + halfH * 0.35f)
            path.lineTo(cx, cy + halfH * 0.72f)
            path.lineTo(cx - hw, cy + halfH * 0.35f)
            path.lineTo(cx - hw, cy - halfH * 0.30f)
            path.close()
        }
    }

    private const val TWO_PI = 6.2831855f
    private const val TYPE = WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY
}
