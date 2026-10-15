/*
 * Copyright (C) 2026 Loxy OS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.loxy.edgelight

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.graphics.ColorUtils
import com.loxy.common.LoxySprings
import com.loxy.common.LoxySquircle
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Full screen, non touchable overlay that draws a glow around the display edge, following the
 * display corner radius with superellipse corners. The overall presence (fade in / out) is a
 * spring; the motion inside each style is driven by frame time.
 */
class LoxyEdgeLightView(context: Context) : View(context) {

    var style: String = STYLE_LINE
        set(value) {
            if (field != value) {
                field = value
                shaderDirty = true
            }
        }

    var strokeWidthPx: Float = 4f * context.resources.displayMetrics.density
        set(value) {
            if (field != value) {
                field = value
                rebuildPath(width, height)
            }
        }

    var color: Int = Color.WHITE
        set(value) {
            field = value
            shaderDirty = true
            invalidate()
        }

    /** Invoked once the light faded out completely. */
    var onHidden: (() -> Unit)? = null

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val segment = Path()
    private val rect = RectF()
    private val pathMeasure = PathMeasure()
    private val rotationMatrix = Matrix()
    private var pathLength = 0f
    private var topCenterDistance = 0f
    private var cornerRadiusPx = 0f
    private var shaderDirty = true
    private var sweep: SweepGradient? = null
    private var startTime = 0L
    private var presence = 0f
    private var glowBlurRadius = -1f
    private var glowFilter: BlurMaskFilter? = null

    private val presenceHolder = FloatValueHolder(0f)
    private val presenceSpring: SpringAnimation =
        SpringAnimation(presenceHolder).apply {
            setSpring(
                SpringForce(0f)
                    .setStiffness(LoxySprings.BASELINE[0] / 2f)
                    .setDampingRatio(1f)
            )
            setMinimumVisibleChange(1f / 256f)
            addUpdateListener { _, value, _ ->
                presence = value.coerceIn(0f, 1f)
                invalidate()
            }
            addEndListener { _, _, value, _ ->
                if (value <= 0.001f) onHidden?.invoke()
            }
        }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Fades the light in (spring) and restarts the internal motion clock. */
    fun show() {
        if (startTime == 0L || presence <= 0.001f) startTime = SystemClock.uptimeMillis()
        presenceSpring.animateToFinalPosition(1f)
        postInvalidateOnAnimation()
    }

    /** Fades the light out (spring); [onHidden] runs at the end. */
    fun hide() {
        presenceSpring.animateToFinalPosition(0f)
    }

    fun cancel() {
        presenceSpring.cancel()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        var radius = 0
        for (pos in
            intArrayOf(
                RoundedCorner.POSITION_TOP_LEFT,
                RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT,
                RoundedCorner.POSITION_BOTTOM_RIGHT,
            )) {
            insets.getRoundedCorner(pos)?.let { radius = max(radius, it.radius) }
        }
        if (radius.toFloat() != cornerRadiusPx) {
            cornerRadiusPx = radius.toFloat()
            rebuildPath(width, height)
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPath(w, h)
    }

    private fun rebuildPath(w: Int, h: Int) {
        path.reset()
        if (w <= 0 || h <= 0) return
        val inset = strokeWidthPx / 2f
        rect.set(inset, inset, w - inset, h - inset)
        val radius =
            if (cornerRadiusPx > 0f) cornerRadiusPx - inset
            else 0.06f * minOf(w, h).toFloat()
        LoxySquircle.addRect(path, rect, max(0f, radius), LoxySquircle.N_CARD)
        pathMeasure.setPath(path, true)
        pathLength = pathMeasure.length
        // The squircle path starts on the top edge right after the top-left corner.
        val cornerExtent = minOf(max(0f, radius) * 1.28f, minOf(rect.width(), rect.height()) / 2f)
        topCenterDistance = rect.width() / 2f - cornerExtent
        shaderDirty = true
    }

    private fun ensureShader() {
        if (!shaderDirty) return
        shaderDirty = false
        val cx = width / 2f
        val cy = height / 2f
        sweep =
            when (style) {
                STYLE_PRISM ->
                    SweepGradient(
                        cx,
                        cy,
                        intArrayOf(
                            0xFFFF453A.toInt(),
                            0xFFFFD60A.toInt(),
                            0xFF30D158.toInt(),
                            0xFF2AC8DE.toInt(),
                            0xFF5E5CE6.toInt(),
                            0xFFBF5AF2.toInt(),
                            0xFFFF453A.toInt(),
                        ),
                        null,
                    )
                STYLE_SHIMMER -> {
                    val dim = ColorUtils.setAlphaComponent(color, 0x55)
                    SweepGradient(
                        cx,
                        cy,
                        intArrayOf(dim, color, Color.WHITE, color, dim, dim),
                        floatArrayOf(0f, 0.06f, 0.1f, 0.14f, 0.2f, 1f),
                    )
                }
                else -> null
            }
    }

    override fun onDraw(canvas: Canvas) {
        if (presence <= 0f || path.isEmpty) return
        ensureShader()
        val t = (SystemClock.uptimeMillis() - startTime) / 1000f
        val alpha = (presence * 255).toInt().coerceIn(0, 255)
        var width = strokeWidthPx

        corePaint.shader = null
        glowPaint.shader = null
        corePaint.color = color
        glowPaint.color = color

        when (style) {
            STYLE_PULSE -> {
                val wave = 0.5f + 0.5f * sin((2.0 * PI * t / 1.1).toFloat())
                width *= 0.7f + 0.6f * wave
                drawStroke(canvas, path, width, (alpha * (0.45f + 0.55f * wave)).toInt())
            }
            STYLE_WAVE -> drawWave(canvas, t, width, alpha)
            STYLE_SHIMMER,
            STYLE_PRISM -> {
                val shader = sweep
                if (shader != null) {
                    rotationMatrix.setRotate(t * 140f, this.width / 2f, height / 2f)
                    shader.setLocalMatrix(rotationMatrix)
                    corePaint.shader = shader
                    glowPaint.shader = shader
                }
                drawStroke(canvas, path, width, alpha)
            }
            else -> drawStroke(canvas, path, width, alpha)
        }
        postInvalidateOnAnimation()
    }

    private fun drawStroke(canvas: Canvas, p: Path, width: Float, alpha: Int) {
        glowPaint.strokeWidth = width * 2.2f
        val blurRadius = max(1f, width * 1.6f)
        if (blurRadius != glowBlurRadius) {
            glowBlurRadius = blurRadius
            glowFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
        }
        glowPaint.maskFilter = glowFilter
        glowPaint.alpha = (alpha * 0.7f).toInt()
        canvas.drawPath(p, glowPaint)
        corePaint.strokeWidth = width
        corePaint.alpha = alpha
        canvas.drawPath(p, corePaint)
    }

    /** Two comets leave the top centre and run down both sides of the screen. */
    private fun drawWave(canvas: Canvas, t: Float, width: Float, alpha: Int) {
        if (pathLength <= 0f) return
        // Faint base line so the shape of the screen stays readable.
        drawStroke(canvas, path, width * 0.6f, (alpha * 0.25f).toInt())
        val period = 1.6f
        val progress = (t % period) / period
        val half = pathLength / 2f
        val travel = progress * half
        val comet = pathLength * 0.12f
        for (direction in intArrayOf(1, -1)) {
            val head = topCenterDistance + direction * travel
            val tail = head - direction * comet
            val start = minOf(head, tail)
            val end = max(head, tail)
            drawSegment(canvas, start, end, width, alpha)
        }
    }

    private fun drawSegment(canvas: Canvas, start: Float, end: Float, width: Float, alpha: Int) {
        var s = start
        var e = end
        while (s < 0f) {
            s += pathLength
            e += pathLength
        }
        segment.reset()
        if (e <= pathLength) {
            pathMeasure.getSegment(s, e, segment, true)
        } else {
            pathMeasure.getSegment(s, pathLength, segment, true)
            pathMeasure.getSegment(0f, e - pathLength, segment, true)
        }
        drawStroke(canvas, segment, width * 1.3f, alpha)
    }

    companion object {
        const val STYLE_LINE = "line"
        const val STYLE_WAVE = "wave"
        const val STYLE_SHIMMER = "shimmer"
        const val STYLE_PULSE = "pulse"
        const val STYLE_PRISM = "prism"
    }
}
