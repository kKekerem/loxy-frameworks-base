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

package com.android.systemui.loxy.statusbar

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.android.internal.graphics.ColorUtils
import com.android.systemui.common.ui.compose.load
import com.android.systemui.loxy.rememberLoxyBool
import com.android.systemui.loxy.rememberLoxyString
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryGlyph
import com.android.systemui.statusbar.pipeline.battery.ui.composable.UnifiedBattery
import com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxySquircle
import kotlin.math.ceil
import kotlin.math.max

/**
 * Status bar battery honouring [LoxyKeys.SB_BATTERY_STYLE]. "icon" (default) renders the stock
 * [UnifiedBattery] untouched, every other style is drawn here from the same [BatteryViewModel].
 *
 * Must be used like [UnifiedBattery]: the caller passes the status bar battery [height].
 */
@Composable
fun LoxyStatusBarBattery(
    viewModel: BatteryViewModel,
    isDarkProvider: () -> IsAreaDark,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val style by rememberLoxyString(LoxyKeys.SB_BATTERY_STYLE, LoxyBatteryStyle.ICON)
    if (!LoxyBatteryStyle.isCustom(style)) {
        UnifiedBattery(
            viewModel = viewModel,
            isDarkProvider = isDarkProvider,
            modifier = modifier.height(height).wrapContentWidth(),
        )
        return
    }

    val percentSetting by rememberLoxyBool(LoxyKeys.SB_BATTERY_PERCENT, false)
    val showPercent = percentSetting || style == LoxyBatteryStyle.TEXT
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val heightPx = with(density) { height.toPx() }

    val level = (viewModel.level ?: 0).coerceIn(0, 100)
    val charging = viewModel.isCharging
    val powerSave = viewModel.attribution == BatteryGlyph.Plus
    val text = "$level%"

    val painter = remember { LoxyBatteryPainter() }
    val widthPx = painter.measure(style, heightPx, text, showPercent, charging)
    var bounds by remember { mutableStateOf(Rect()) }
    val description = viewModel.contentDescription.load() ?: ""

    Canvas(
        modifier =
            modifier
                .height(height)
                .width(with(density) { widthPx.toDp() })
                .onLayoutRectChanged { relativeLayoutBounds ->
                    bounds =
                        with(relativeLayoutBounds.boundsInScreen) { Rect(left, top, right, bottom) }
                },
        contentDescription = description,
    ) {
        val dark = isDarkProvider().isDarkTheme(bounds)
        drawIntoCanvas { canvas ->
            painter.draw(
                canvas = canvas.nativeCanvas,
                style = style,
                width = size.width,
                height = size.height,
                level = level,
                text = text,
                showPercent = showPercent,
                charging = charging,
                powerSave = powerSave,
                darkBackground = dark,
                rtl = rtl,
            )
        }
    }
}

/** Style ids of [LoxyKeys.SB_BATTERY_STYLE]. */
object LoxyBatteryStyle {
    const val ICON = "icon"
    const val PILL = "pill"
    const val CIRCLE = "circle"
    const val BAR = "bar"
    const val DOTS = "dots"
    const val TEXT = "text"

    fun isCustom(style: String): Boolean =
        style == PILL || style == CIRCLE || style == BAR || style == DOTS || style == TEXT

    /**
     * Loxy level palette: 0-15 red, 16-30 yellow, 31-79 green, 80-99 cyan, 100 white. On a light
     * status bar (monochrome icons required) only the critical red survives, everything else
     * follows the icon tint.
     */
    fun levelColor(level: Int, darkBackground: Boolean, tint: Int): Int {
        if (level <= 15) return 0xFFFF453A.toInt()
        if (!darkBackground) return tint
        return when {
            level <= 30 -> 0xFFFFD60A.toInt()
            level < 80 -> 0xFF30D158.toInt()
            level < 100 -> 0xFF2AC8DE.toInt()
            else -> Color.WHITE
        }
    }
}

/** Plain android.graphics painter so the same code can be reused by View based surfaces. */
class LoxyBatteryPainter {
    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
        }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val bolt = Path()
    private val rect = RectF()

    /** Width in px needed for [style] at [h] px height. */
    fun measure(style: String, h: Float, text: String, showPercent: Boolean, charging: Boolean): Float {
        val gap = h * 0.22f
        return when (style) {
            LoxyBatteryStyle.PILL -> h * 2.1f
            LoxyBatteryStyle.CIRCLE -> {
                val ring = h * 1.04f
                if (showPercent) ring + gap + textWidth(text, h * 0.9f) else ring
            }
            LoxyBatteryStyle.BAR -> {
                val bar = h * 1.9f
                var w = bar
                if (showPercent) w += gap + textWidth(text, h * 0.9f)
                if (charging) w += gap * 0.6f + boltWidth(h)
                w
            }
            LoxyBatteryStyle.DOTS -> {
                val dot = h * 0.34f
                var w = dot * 5 + dot * 0.5f * 4
                if (showPercent) w += gap + textWidth(text, h * 0.9f)
                if (charging) w += gap * 0.6f + boltWidth(h)
                w
            }
            else -> {
                var w = textWidth(text, h * 0.98f)
                if (charging) w += boltWidth(h) + gap * 0.4f
                w
            }
        } + 1f
    }

    fun draw(
        canvas: AndroidCanvas,
        style: String,
        width: Float,
        height: Float,
        level: Int,
        text: String,
        showPercent: Boolean,
        charging: Boolean,
        powerSave: Boolean,
        darkBackground: Boolean,
        rtl: Boolean,
    ) {
        val tint = if (darkBackground) Color.WHITE else Color.BLACK
        val color = LoxyBatteryStyle.levelColor(level, darkBackground, tint)
        canvas.save()
        if (rtl) {
            // Mirror the geometry but not the glyphs: everything below is laid out LTR, text and
            // the bolt are drawn un-mirrored by flipping back locally.
            canvas.scale(-1f, 1f, width / 2f, height / 2f)
        }
        when (style) {
            LoxyBatteryStyle.PILL ->
                drawPill(canvas, width, height, level, text, showPercent, charging, powerSave,
                    tint, color, rtl)
            LoxyBatteryStyle.CIRCLE ->
                drawCircle(canvas, height, level, text, showPercent, charging, tint, color, rtl)
            LoxyBatteryStyle.BAR ->
                drawBar(canvas, height, level, text, showPercent, charging, powerSave, tint, color,
                    rtl)
            LoxyBatteryStyle.DOTS ->
                drawDots(canvas, height, level, text, showPercent, charging, tint, color, rtl)
            else -> drawText(canvas, height, text, charging, color, rtl)
        }
        canvas.restore()
    }

    private fun drawPill(
        c: AndroidCanvas,
        w: Float,
        h: Float,
        level: Int,
        text: String,
        showPercent: Boolean,
        charging: Boolean,
        powerSave: Boolean,
        tint: Int,
        color: Int,
        rtl: Boolean,
    ) {
        val stroke = max(1f, h * 0.085f)
        rect.set(stroke / 2f, stroke / 2f, w - 1f - stroke / 2f, h - stroke / 2f)
        path.reset()
        LoxySquircle.addRect(path, rect, rect.height() / 2f, LoxySquircle.N_CARD)

        // Track
        fillPaint.color = ColorUtils.setAlphaComponent(tint, 0x38)
        c.drawPath(path, fillPaint)
        // Level fill, clipped to the capsule
        val fillRight = rect.left + rect.width() * level / 100f
        c.save()
        c.clipPath(path)
        fillPaint.color = color
        c.drawRect(rect.left, rect.top, fillRight, rect.bottom, fillPaint)
        c.restore()
        // Outline
        strokePaint.strokeWidth = stroke
        strokePaint.color =
            if (powerSave) 0xFFFFD60A.toInt() else ColorUtils.setAlphaComponent(tint, 0x73)
        c.drawPath(path, strokePaint)

        val cx = rect.centerX()
        val cy = rect.centerY()
        if (showPercent) {
            val size = h * 0.66f
            textPaint.textSize = size
            val onFill =
                if (ColorUtils.calculateLuminance(color) > 0.45) 0xE6000000.toInt()
                else Color.WHITE
            val boltW = if (charging) boltWidth(h * 0.62f) + h * 0.06f else 0f
            val tw = textPaint.measureText(text) + boltW
            val startX = cx - tw / 2f
            // Unfilled part in tint, filled part in a contrasting colour.
            c.save()
            c.clipRect(fillRight, 0f, w, h)
            drawLabel(c, text, startX, cy, size, charging, h * 0.62f, tint, rtl)
            c.restore()
            c.save()
            c.clipRect(0f, 0f, fillRight, h)
            drawLabel(c, text, startX, cy, size, charging, h * 0.62f, onFill, rtl)
            c.restore()
        } else if (charging) {
            val bh = h * 0.7f
            drawBolt(c, cx - boltWidth(bh) / 2f, cy - bh / 2f, bh, tint, rtl)
        }
    }

    private fun drawLabel(
        c: AndroidCanvas,
        text: String,
        startX: Float,
        cy: Float,
        size: Float,
        charging: Boolean,
        boltH: Float,
        color: Int,
        rtl: Boolean,
    ) {
        var x = startX
        if (charging) {
            drawBolt(c, x, cy - boltH / 2f, boltH, color, rtl)
            x += boltWidth(boltH) + boltH * 0.1f
        }
        drawTextLtr(c, text, x, cy, size, color, rtl)
    }

    private fun drawCircle(
        c: AndroidCanvas,
        h: Float,
        level: Int,
        text: String,
        showPercent: Boolean,
        charging: Boolean,
        tint: Int,
        color: Int,
        rtl: Boolean,
    ) {
        val d = h * 1.04f
        val stroke = max(1.5f, h * 0.15f)
        rect.set(stroke / 2f, (h - d) / 2f + stroke / 2f, d - stroke / 2f, (h + d) / 2f - stroke / 2f)
        strokePaint.strokeWidth = stroke
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = ColorUtils.setAlphaComponent(tint, 0x40)
        c.drawOval(rect, strokePaint)
        strokePaint.color = color
        if (level > 0) c.drawArc(rect, -90f, 360f * level / 100f, false, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
        if (charging) {
            val bh = h * 0.5f
            drawBolt(c, rect.centerX() - boltWidth(bh) / 2f, h / 2f - bh / 2f, bh, tint, rtl)
        }
        if (showPercent) {
            val size = h * 0.9f
            drawTextLtr(c, text, d + h * 0.22f, h / 2f, size, tint, rtl)
        }
    }

    private fun drawBar(
        c: AndroidCanvas,
        h: Float,
        level: Int,
        text: String,
        showPercent: Boolean,
        charging: Boolean,
        powerSave: Boolean,
        tint: Int,
        color: Int,
        rtl: Boolean,
    ) {
        val gap = h * 0.22f
        var x = 0f
        if (showPercent) {
            val size = h * 0.9f
            drawTextLtr(c, text, x, h / 2f, size, tint, rtl)
            x += textWidth(text, size) + gap
        }
        val barW = h * 1.9f
        val barH = max(2f, h * 0.36f)
        rect.set(x, (h - barH) / 2f, x + barW, (h + barH) / 2f)
        path.reset()
        LoxySquircle.addRect(path, rect, barH / 2f, LoxySquircle.N_TILE)
        fillPaint.color =
            if (powerSave) 0x66FFD60A else ColorUtils.setAlphaComponent(tint, 0x40)
        c.drawPath(path, fillPaint)
        c.save()
        c.clipPath(path)
        fillPaint.color = color
        c.drawRect(rect.left, rect.top, rect.left + barW * level / 100f, rect.bottom, fillPaint)
        c.restore()
        x += barW
        if (charging) {
            val bh = h * 0.72f
            drawBolt(c, x + gap * 0.6f, h / 2f - bh / 2f, bh, tint, rtl)
        }
    }

    private fun drawDots(
        c: AndroidCanvas,
        h: Float,
        level: Int,
        text: String,
        showPercent: Boolean,
        charging: Boolean,
        tint: Int,
        color: Int,
        rtl: Boolean,
    ) {
        val dot = h * 0.34f
        val spacing = dot * 0.5f
        val filled = level / 20f
        for (i in 0 until 5) {
            val cx = dot / 2f + i * (dot + spacing)
            val amount = (filled - i).coerceIn(0f, 1f)
            fillPaint.color = ColorUtils.setAlphaComponent(tint, 0x40)
            c.drawCircle(cx, h / 2f, dot / 2f, fillPaint)
            if (amount > 0f) {
                fillPaint.color = color
                fillPaint.alpha = (255 * (0.35f + 0.65f * amount)).toInt()
                c.drawCircle(cx, h / 2f, dot / 2f * (0.55f + 0.45f * amount), fillPaint)
                fillPaint.alpha = 255
            }
        }
        var x = dot * 5 + spacing * 4
        val gap = h * 0.22f
        if (showPercent) {
            val size = h * 0.9f
            drawTextLtr(c, text, x + gap, h / 2f, size, tint, rtl)
            x += gap + textWidth(text, size)
        }
        if (charging) {
            val bh = h * 0.72f
            drawBolt(c, x + gap * 0.6f, h / 2f - bh / 2f, bh, tint, rtl)
        }
    }

    private fun drawText(
        c: AndroidCanvas,
        h: Float,
        text: String,
        charging: Boolean,
        color: Int,
        rtl: Boolean,
    ) {
        var x = 0f
        if (charging) {
            val bh = h * 0.8f
            drawBolt(c, x, h / 2f - bh / 2f, bh, color, rtl)
            x += boltWidth(bh) + h * 0.22f * 0.4f
        }
        drawTextLtr(c, text, x, h / 2f, h * 0.98f, color, rtl)
    }

    /** Draws [text] starting at [x] (LTR geometry), vertically centred on [cy]. */
    private fun drawTextLtr(
        c: AndroidCanvas,
        text: String,
        x: Float,
        cy: Float,
        size: Float,
        color: Int,
        rtl: Boolean,
    ) {
        textPaint.textSize = size
        textPaint.color = color
        val w = textPaint.measureText(text)
        val fm = textPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        if (rtl) {
            // Undo the global mirror for glyphs.
            c.save()
            c.scale(-1f, 1f, x + w / 2f, cy)
            c.drawText(text, x, baseline, textPaint)
            c.restore()
        } else {
            c.drawText(text, x, baseline, textPaint)
        }
    }

    private fun drawBolt(c: AndroidCanvas, x: Float, y: Float, h: Float, color: Int, rtl: Boolean) {
        val w = boltWidth(h)
        bolt.reset()
        bolt.moveTo(x + w * 0.62f, y)
        bolt.lineTo(x + w * 0.08f, y + h * 0.58f)
        bolt.lineTo(x + w * 0.46f, y + h * 0.58f)
        bolt.lineTo(x + w * 0.34f, y + h)
        bolt.lineTo(x + w * 0.92f, y + h * 0.40f)
        bolt.lineTo(x + w * 0.54f, y + h * 0.40f)
        bolt.close()
        fillPaint.color = color
        if (rtl) {
            c.save()
            c.scale(-1f, 1f, x + w / 2f, y + h / 2f)
            c.drawPath(bolt, fillPaint)
            c.restore()
        } else {
            c.drawPath(bolt, fillPaint)
        }
    }

    private fun boltWidth(h: Float): Float = h * 0.62f

    private fun textWidth(text: String, size: Float): Float {
        textPaint.textSize = size
        return ceil(textPaint.measureText(text))
    }
}
