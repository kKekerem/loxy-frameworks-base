/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import com.loxy.common.LoxySpringValue

/**
 * Thin green glow above the charging port, shown for as long as a charger is plugged in (user
 * decision 23 Oct). It lives in its own short, untouchable window at the bottom of the screen,
 * is about as wide as the port and fades in and out with a spring.
 */
class LoxyChargeGlowView(context: Context, private val portX: Float) : View(context) {

    private val density = resources.displayMetrics.density
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val green = Color.rgb(48, 209, 88)
    private var onHidden: Runnable? = null
    private val alphaSpring =
        LoxySpringValue(0f, floatArrayOf(120f, 1.0f)) { value, _, settled ->
            invalidate()
            if (settled && value < 0.01f) {
                onHidden?.run()
                onHidden = null
            }
        }

    fun show() {
        onHidden = null
        alphaSpring.animateTo(1f)
    }

    /** Fades out, then runs [whenHidden] (the caller removes the window). */
    fun hide(whenHidden: Runnable) {
        onHidden = whenHidden
        alphaSpring.animateTo(0f)
    }

    override fun onDraw(canvas: Canvas) {
        val a = alphaSpring.value().coerceIn(0f, 1f)
        if (a < 0.005f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * portX
        val socket = SOCKET_DP * density
        val radius = socket * 1.6f
        glowPaint.shader = RadialGradient(cx, h, radius,
            intArrayOf(withAlpha(green, (150 * a).toInt()), withAlpha(green, (60 * a).toInt()),
                Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(cx - radius, h - radius, cx + radius, h, glowPaint)
        linePaint.strokeWidth = 2f * density
        linePaint.color = withAlpha(green, (230 * a).toInt())
        canvas.drawLine(cx - socket / 2, h - density, cx + socket / 2, h - density, linePaint)
    }

    override fun onDetachedFromWindow() {
        alphaSpring.stop()
        super.onDetachedFromWindow()
    }

    private fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    companion object {
        /** Width of a USB-C port on a typical phone, in dp. */
        const val SOCKET_DP = 48f
        /** Height of the glow window, in dp. */
        const val HEIGHT_DP = 80
    }
}
