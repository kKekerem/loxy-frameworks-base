/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Choreographer
import android.view.View
import com.loxy.common.LoxySpringValue
import com.loxy.common.LoxySprings
import com.loxy.common.LoxySquircle
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Loxy OS charging animations, drawn in a full screen trusted overlay:
 *  - "energy": the screen edge above the charging port slowly turns green; once
 *    full, the excess energy breaks into dots that rise and fade (max height is
 *    user adjustable). On the lock screen the dots flow into a battery in the
 *    centre that shows % and the charging power (W).
 *  - "capsule": a status bar pill expands with ⚡ % W and springs back.
 *  - "liquid": a liquid ring fills around % on the lock screen.
 *  - "wave": a liquid with a moving wavy surface rises from the bottom edge to a height
 *    that follows the battery level.
 *  - "rings": concentric rings spread out from the charging port.
 *  - "bolt": a lightning bolt in the centre fills from the bottom up to the level.
 * All motion is spring / physics driven (no fixed-duration animators); the wave and
 * ring phases advance with the frame clock.
 */
class LoxyChargingEffectView(context: Context) : View(context), Choreographer.FrameCallback {

    private val density = resources.displayMetrics.density
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val rect = RectF()

    private var mode = "energy"
    private var onLock = false
    private var portX = 0.5f
    private var portY = 1f
    private var maxHeightFraction = 0.35f
    private var level = 50
    private var watts = 0f
    private var finished: Runnable? = null

    private val green = Color.rgb(48, 209, 88)
    private val fill = LoxySpringValue(0f, floatArrayOf(60f, 1.0f)) { _, _, _ -> invalidate() }
    private val pill = LoxySpringValue(0f, LoxySprings.CHARGE_PILL) { _, _, _ -> invalidate() }

    private class Dot(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float,
        val size: Float, var tx: Float = 0f, var ty: Float = 0f)

    private val dots = ArrayList<Dot>()
    private val random = Random(7)
    private var spawned = 0
    // Seconds of wall time spent in the "full" state (frame counts would depend on the
    // frame rate: 110 frames are 1.8 s at 60 fps but half a minute on a slow device).
    private var hold = 0f
    private var startFrame = 0L
    private var lastFrame = 0L
    private var running = false
    private var phase = 0f
    private val shape = Path()

    fun start(
        mode: String,
        onLockScreen: Boolean,
        normalizedPortX: Float,
        normalizedPortY: Float,
        heightPercent: Int,
        level: Int,
        watts: Float,
        onFinished: Runnable,
    ) {
        this.mode = mode
        onLock = onLockScreen
        portX = normalizedPortX
        portY = normalizedPortY
        maxHeightFraction = heightPercent.coerceIn(0, 100) / 100f
        this.level = level
        this.watts = watts
        finished = onFinished
        dots.clear()
        spawned = 0
        hold = 0f
        startFrame = 0L
        lastFrame = 0L
        phase = 0f
        fill.snapTo(0f)
        pill.snapTo(0f)
        when (mode) {
            "capsule" -> pill.animateTo(1f)
            else -> fill.animateTo(1f)
        }
        running = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!running) return
        if (startFrame == 0L) startFrame = now
        val wall = if (lastFrame == 0L) 1f / 60f else (now - lastFrame) / 1e9f
        // Motion uses a capped step so a long frame does not make the dots jump.
        val dt = min(1f / 30f, wall)
        lastFrame = now
        phase += dt
        when (mode) {
            "energy" -> stepEnergy(dt, wall)
            "capsule" -> stepCapsule(wall)
            else -> stepLiquid(wall)
        }
        // Safety net: the overlay never stays on screen longer than this, whatever happens.
        if (running && now - startFrame > MAX_RUN_NANOS) finish()
        invalidate()
        if (running) Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stepEnergy(dt: Float, wall: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val px = w * portX
        val py = h * portY
        val full = fill.value() > 0.97f
        // User decision 23 Oct: the dots rise from a spot as wide as the charging port, and
        // there are only a few of them.
        val total = if (maxHeightFraction <= 0f) 0 else 24
        val socket = LoxyChargeGlowView.SOCKET_DP * density
        if (full && spawned < total && random.nextFloat() < 0.5f) {
            repeat(1) {
                if (spawned >= total) return@repeat
                val x = px + (random.nextFloat() - 0.5f) * socket
                val d = Dot(x, py - 6 * density, (random.nextFloat() - 0.5f) * 14 * density,
                    -(150 + random.nextFloat() * 120) * density, 1f,
                    (1.4f + random.nextFloat() * 1.8f) * density)
                if (onLock) {
                    d.tx = w / 2f
                    d.ty = h * 0.5f
                }
                dots.add(d)
                spawned++
            }
        }
        val ceiling = py - h * maxHeightFraction
        val it = dots.iterator()
        while (it.hasNext()) {
            val d = it.next()
            if (onLock) {
                // Spring-like pull towards the centre battery.
                val ax = (d.tx - d.x) * 6f - d.vx * 2.2f
                val ay = (d.ty - d.y) * 6f - d.vy * 2.2f
                d.vx += ax * dt
                d.vy += ay * dt
                d.x += d.vx * dt
                d.y += d.vy * dt
                val dist = kotlin.math.hypot(d.tx - d.x, d.ty - d.y)
                if (dist < 18 * density) d.life -= dt * 3f
                d.life -= dt * 0.25f // never longer than about 4 s
            } else {
                d.vy *= (1f - 0.6f * dt) // slight drag
                d.x += d.vx * dt
                d.y += d.vy * dt
                val progress = ((py - d.y) / max(1f, py - ceiling)).coerceIn(0f, 1.2f)
                // The drag stops slow dots below the ceiling: they also fade with age.
                d.life = min(1f - progress, d.life - dt * 0.4f)
            }
            if (d.life <= 0f) it.remove()
        }
        if (full && spawned >= total && dots.isEmpty()) {
            hold += wall
            if (hold > (if (onLock) 1.2f else 0.2f)) {
                if (fill.value() > 0.01f) fill.animateTo(0f) else finish()
            }
        }
    }

    private fun stepCapsule(wall: Float) {
        if (pill.value() > 0.98f && hold <= 2f) {
            hold += wall
            if (hold > 2f) pill.animateTo(0f)
        }
        if (hold > 2f && pill.value() < 0.01f) finish()
    }

    private fun stepLiquid(wall: Float) {
        if (fill.value() > 0.98f && hold <= 1.8f) {
            hold += wall
            if (hold > 1.8f) fill.animateTo(0f)
        }
        if (hold > 1.8f && fill.value() < 0.01f) finish()
    }

    private fun finish() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        finished?.run()
        finished = null
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        when (mode) {
            "energy" -> drawEnergy(canvas)
            "capsule" -> drawCapsule(canvas)
            "wave" -> drawWave(canvas)
            "rings" -> drawRings(canvas)
            "bolt" -> drawBolt(canvas)
            else -> drawLiquid(canvas)
        }
    }

    /** Liquid rising from the bottom edge; its height follows the level, its top moves. */
    private fun drawWave(c: Canvas) {
        val f = fill.value().coerceIn(0f, 1f)
        if (f < 0.01f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val surface = h - h * (0.10f + 0.45f * level / 100f) * f
        val amp = 9 * density * f
        shape.reset()
        shape.moveTo(0f, h)
        var x = 0f
        val step = 6 * density
        while (x <= w + step) {
            val y = surface + sin(x / w * 2f * PI.toFloat() * 1.5f + phase * 2.4f) * amp +
                sin(x / w * 2f * PI.toFloat() * 3.2f - phase * 1.7f) * amp * 0.35f
            shape.lineTo(x, y)
            x += step
        }
        shape.lineTo(w, h)
        shape.close()
        glowPaint.shader = LinearGradient(0f, surface - amp, 0f, h,
            withAlpha(green, (210 * f).toInt()), withAlpha(green, (60 * f).toInt()),
            Shader.TileMode.CLAMP)
        c.drawPath(shape, glowPaint)
        glowPaint.shader = null
        textPaint.color = withAlpha(Color.WHITE, (255 * f).toInt())
        textPaint.textSize = 28 * density
        c.drawText("%$level", w / 2, min(h - 24 * density, surface + 52 * density), textPaint)
    }

    /** Concentric rings spreading out from the charging port. */
    private fun drawRings(c: Canvas) {
        val f = fill.value().coerceIn(0f, 1f)
        if (f < 0.01f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val px = w * portX
        val py = h * portY
        linePaint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 4) {
            val t = ((phase * 0.55f + i / 4f) % 1f)
            val radius = t * w * 0.75f
            linePaint.strokeWidth = (4f - 2.5f * t) * density
            linePaint.color = withAlpha(green, (210 * (1f - t) * f).toInt())
            c.drawCircle(px, py, radius, linePaint)
        }
        if (onLock) {
            textPaint.color = withAlpha(Color.WHITE, (255 * f).toInt())
            textPaint.textSize = 30 * density
            c.drawText("%$level", w / 2, h * 0.5f + 11 * density, textPaint)
        }
    }

    /** A lightning bolt in the centre that fills from the bottom up to the level. */
    private fun drawBolt(c: Canvas) {
        val f = fill.value().coerceIn(0f, 1f)
        if (f < 0.01f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val bw = 70 * density
        val bh = 118 * density
        val left = w / 2 - bw / 2
        val top = h * 0.5f - bh / 2
        shape.reset()
        val pts = floatArrayOf(0.58f, 0f, 0.08f, 0.58f, 0.42f, 0.58f, 0.30f, 1f,
            0.92f, 0.36f, 0.56f, 0.36f, 0.72f, 0f)
        shape.moveTo(left + pts[0] * bw, top + pts[1] * bh)
        var i = 2
        while (i < pts.size) {
            shape.lineTo(left + pts[i] * bw, top + pts[i + 1] * bh)
            i += 2
        }
        shape.close()
        linePaint.strokeWidth = 2.5f * density
        linePaint.strokeJoin = Paint.Join.ROUND
        linePaint.color = withAlpha(Color.WHITE, (220 * f).toInt())
        c.drawPath(shape, linePaint)
        c.save()
        c.clipRect(left, top + bh * (1f - level / 100f * f), left + bw, top + bh)
        dotPaint.color = withAlpha(green, (235 * f).toInt())
        c.drawPath(shape, dotPaint)
        c.restore()
        textPaint.color = withAlpha(Color.WHITE, (255 * f).toInt())
        textPaint.textSize = 22 * density
        c.drawText("%$level", w / 2, top + bh + 34 * density, textPaint)
    }

    private fun drawEnergy(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val px = w * portX
        val py = h * portY
        val f = fill.value().coerceIn(0f, 1f)
        if (f > 0.005f) {
            // A glow about as wide as the charging port (the thin glow window takes over
            // once the effect has ended).
            val socket = LoxyChargeGlowView.SOCKET_DP * density
            val radius = socket * (1.6f + 1.2f * f)
            glowPaint.shader = RadialGradient(px, py, radius,
                intArrayOf(withAlpha(green, (200 * f).toInt()), withAlpha(green, (80 * f).toInt()),
                    Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(px - radius, py - radius, px + radius, h, glowPaint)
            linePaint.strokeWidth = 3 * density
            linePaint.color = withAlpha(green, (255 * f).toInt())
            c.drawLine(px - socket / 2 * f, py - 1.5f * density, px + socket / 2 * f,
                py - 1.5f * density, linePaint)
        }
        for (d in dots) {
            dotPaint.color = withAlpha(green, (255 * d.life.coerceIn(0f, 1f)).toInt())
            c.drawCircle(d.x, d.y, d.size, dotPaint)
        }
        if (onLock) drawCenterBattery(c, f)
    }

    private fun drawCenterBattery(c: Canvas, alpha: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val bw = 64 * density
        val bh = 120 * density
        rect.set(w / 2 - bw / 2, h * 0.5f - bh / 2, w / 2 + bw / 2, h * 0.5f + bh / 2)
        linePaint.strokeWidth = 2.5f * density
        linePaint.color = withAlpha(Color.WHITE, (230 * alpha).toInt())
        c.drawPath(LoxySquircle.rect(rect, 14 * density, LoxySquircle.N_CARD), linePaint)
        val inner = RectF(rect.left + 6 * density, rect.top + 6 * density,
            rect.right - 6 * density, rect.bottom - 6 * density)
        val top = inner.bottom - inner.height() * level / 100f
        dotPaint.color = withAlpha(green, (230 * alpha).toInt())
        c.drawPath(LoxySquircle.rect(RectF(inner.left, top, inner.right, inner.bottom),
            8 * density, LoxySquircle.N_CARD), dotPaint)
        textPaint.color = withAlpha(Color.WHITE, (255 * alpha).toInt())
        textPaint.textSize = 22 * density
        c.drawText("%$level", w / 2, rect.bottom + 34 * density, textPaint)
        if (watts >= 0.5f) {
            textPaint.textSize = 15 * density
            c.drawText(String.format("%.1f W", watts), w / 2, rect.bottom + 58 * density, textPaint)
        }
    }

    private fun drawCapsule(c: Canvas) {
        val p = pill.value().coerceIn(0f, 1.2f)
        if (p < 0.01f) return
        val w = width.toFloat()
        val top = 6 * density
        val height = 26 * density
        val maxW = 150 * density
        val right = w - 14 * density
        rect.set(right - max(height, maxW * p), top, right, top + height)
        dotPaint.color = withAlpha(green, (235 * min(1f, p)).toInt())
        c.drawPath(LoxySquircle.rect(rect, height / 2, LoxySquircle.N_ICON), dotPaint)
        if (p > 0.6f) {
            textPaint.color = withAlpha(Color.BLACK, (255 * ((p - 0.6f) / 0.4f).coerceIn(0f, 1f)).toInt())
            textPaint.textSize = 13 * density
            val label = if (watts >= 0.5f) "⚡ %$level · ${String.format("%.0f", watts)}W" else "⚡ %$level"
            c.drawText(label, rect.centerX(), rect.centerY() + 4.5f * density, textPaint)
        }
    }

    private fun drawLiquid(c: Canvas) {
        val f = fill.value().coerceIn(0f, 1f)
        if (f < 0.01f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 70 * density
        linePaint.strokeWidth = 8 * density
        linePaint.color = withAlpha(Color.WHITE, (60 * f).toInt())
        c.drawCircle(w / 2, h * 0.5f, r, linePaint)
        linePaint.color = withAlpha(green, (255 * f).toInt())
        rect.set(w / 2 - r, h * 0.5f - r, w / 2 + r, h * 0.5f + r)
        linePaint.strokeCap = Paint.Cap.ROUND
        c.drawArc(rect, -90f, 360f * level / 100f * f, false, linePaint)
        textPaint.color = withAlpha(Color.WHITE, (255 * f).toInt())
        textPaint.textSize = 30 * density
        c.drawText("%$level", w / 2, h * 0.5f + 11 * density, textPaint)
    }

    private fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    private companion object {
        const val MAX_RUN_NANOS = 20_000_000_000L
    }
}
