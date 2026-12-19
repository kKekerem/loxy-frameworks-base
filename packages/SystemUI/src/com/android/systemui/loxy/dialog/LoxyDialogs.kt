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

package com.android.systemui.loxy.dialog

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Switch
import com.android.internal.graphics.ColorUtils
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.LoxyTheme
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyMaterial
import com.loxy.common.LoxySpringValue
import com.loxy.common.LoxySprings
import com.loxy.common.LoxySquircle

/**
 * Loxy Tasarım Dili for SystemUI dialogs (internet, bluetooth, ... every [SystemUIDialog]):
 * G2 squircle card with the `l` radius, LTD card colour with the [LoxyMaterial.DIALOG] material
 * (glass blurs what is behind the dialog when the device can), and iOS pill switches.
 * Everything is best effort: on any failure the stock AOSP look stays.
 */
object LoxyDialogs {
    private const val TAG = "LoxyDialogs"

    @JvmStatic
    fun style(dialog: Dialog) {
        val window = dialog.window ?: return
        try {
            LoxyPrefs.init(dialog.context)
            val context = window.context
            val target = findBackgroundView(window.decorView) ?: return
            val current = target.background
            val existing = findLoxyBackground(current)
            val fill = dialogFill(context)
            if (existing != null) {
                existing.setColor(fill)
                existing.setSpecular(LoxyMaterials.wantsSpecularEdge(LoxyMaterial.DIALOG))
            } else if (current != null && current !is ColorDrawable) {
                val insets = current.opticalInsets
                val bg = LoxyDialogBackground(context, fill)
                bg.setSpecular(LoxyMaterials.wantsSpecularEdge(LoxyMaterial.DIALOG))
                target.background =
                    if (insets == Insets.NONE) bg
                    else InsetDrawable(bg, insets.left, insets.top, insets.right, insets.bottom)
            }
            if (LoxyMaterials.wantsBackdropBlur(LoxyMaterial.DIALOG)) {
                val attrs = window.attributes
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attrs.blurBehindRadius = LoxyMaterials.blurRadiusPx(LoxyMaterial.DIALOG, 0)
                window.attributes = attrs
            }
            // 215e-6e (16 Dec): the dialog card is the system glass of the "uyari" place (the drawn fill and
            // the old gradient rim stay off then; the system glass draws the edge strip)
            val glass = LoxyMaterials.systemGlass(target, DIALOG_GLASS_PLACE)
            findLoxyBackground(target.background)?.setSystemGlass(glass)
            styleSwitches(window.decorView)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to apply the Loxy dialog style", e)
        }
    }

    /** The Loxy UI glass place of SystemUI dialogs (com.android.internal.loxy.LoxyMaterial.PLACES). */
    private const val DIALOG_GLASS_PLACE = "uyari"

    /** Replaces the look of every [Switch] below [root] with the LTD pill switch. */
    @JvmStatic
    fun styleSwitches(root: View) {
        if (root is Switch) {
            styleSwitch(root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) styleSwitches(root.getChildAt(i))
        }
    }

    @JvmStatic
    fun styleSwitch(sw: Switch) {
        if (sw.trackDrawable is LoxySwitchDrawable) return
        try {
            val context = sw.context
            sw.thumbDrawable = SpacerDrawable(
                LoxyTheme.dpi(context, LoxyDesign.SWITCH_WIDTH / 2f),
                LoxyTheme.dpi(context, LoxyDesign.SWITCH_HEIGHT),
            )
            sw.trackDrawable = LoxySwitchDrawable(context)
            sw.thumbTintList = null
            sw.trackTintList = null
            sw.switchMinWidth = LoxyTheme.dpi(context, LoxyDesign.SWITCH_WIDTH)
            sw.showText = false
            sw.refreshDrawableState()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to restyle switch", e)
        }
    }

    private fun dialogFill(context: Context): Int =
        ColorUtils.setAlphaComponent(
            LoxyTheme.card(context),
            LoxyMaterials.fillAlpha(LoxyMaterial.DIALOG),
        )

    /** Same lookup as SystemUIDialog: the animator's background view, else the decor view. */
    private fun findBackgroundView(decor: View): View? {
        val tagged =
            decor.findViewByPredicate<View> { v: View ->
                v.getTag(com.android.systemui.animation.R.id.tag_dialog_background) != null
            }
        return tagged ?: decor
    }

    private fun findLoxyBackground(d: Drawable?): LoxyDialogBackground? =
        when (d) {
            is LoxyDialogBackground -> d
            is InsetDrawable -> d.drawable as? LoxyDialogBackground
            else -> null
        }

    /** Draws nothing; only reserves the knob slot so [Switch] measures 46 x 28 dp. */
    private class SpacerDrawable(private val w: Int, private val h: Int) : Drawable() {
        override fun draw(canvas: Canvas) {}

        override fun getIntrinsicWidth(): Int = w

        override fun getIntrinsicHeight(): Int = h

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSPARENT
    }
}

/**
 * Dialog card: a [GradientDrawable] (so the dialog launch animator still finds its colour and
 * corner radius) that paints a G2 squircle instead of a circular rounded rect.
 */
class LoxyDialogBackground(context: Context, fill: Int) : GradientDrawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
    private val path = Path()
    private val rect = RectF()
    private var specular = false

    init {
        shape = RECTANGLE
        setColor(fill)
        cornerRadius = LoxyDesign.dp(context, LoxyDesign.RADIUS_L)
    }

    fun setSpecular(on: Boolean) {
        specular = on
        invalidateSelf()
    }

    /** 215e-6e: the view is the system glass; this drawable then only gives the shape (outline). */
    private var systemGlass = false

    fun setSystemGlass(on: Boolean) {
        if (on == systemGlass) return
        systemGlass = on
        invalidateSelf()
    }

    private fun rebuild() {
        path.reset()
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)
        val radii = cornerRadii
        val r = if (radii != null && radii.isNotEmpty()) radii.max() else cornerRadius
        LoxySquircle.addRect(path, rect, r, LoxySquircle.N_CARD)
    }

    override fun draw(canvas: Canvas) {
        rebuild()
        if (path.isEmpty || systemGlass) return
        val base = color?.defaultColor ?: Color.WHITE
        paint.color = base
        paint.alpha = Color.alpha(base) * alpha / 255
        canvas.drawPath(path, paint)
        if (specular) {
            edge.shader =
                LinearGradient(
                    0f,
                    rect.top,
                    0f,
                    rect.bottom,
                    intArrayOf(0x66FFFFFF, 0x14FFFFFF, 0x26FFFFFF),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            edge.alpha = alpha
            canvas.drawPath(path, edge)
        }
    }

    override fun getOutline(outline: Outline) {
        rebuild()
        if (path.isEmpty) {
            super.getOutline(outline)
            return
        }
        // A rounded rect, not the superellipse: see LoxySquircle.addClipRect.
        val radii = cornerRadii
        val r = if (radii != null && radii.isNotEmpty()) radii.max() else cornerRadius
        LoxySquircle.setOutline(outline, rect, r, LoxySquircle.CORNER_ALL)
    }
}

/**
 * iOS-style pill switch drawn entirely by the track drawable: 46 x 28 dp rail (accent when on,
 * LTD switch-off tone when off) and a 24 dp white knob that slides with the LTD spring.
 */
class LoxySwitchDrawable(context: Context) : Drawable(), LoxySpringValue.Listener {
    private val width = LoxyDesign.dp(context, LoxyDesign.SWITCH_WIDTH)
    private val height = LoxyDesign.dp(context, LoxyDesign.SWITCH_HEIGHT)
    private val knobRadius = LoxyDesign.dp(context, LoxyDesign.SWITCH_KNOB) / 2f
    private val onColor = LoxyTheme.accent(context)
    private val offColor = LoxyTheme.switchOff(context)
    private val shadowOffset = LoxyDesign.dp(context, 1f)
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x29000000 }
    private val rect = RectF()
    private val spring = LoxySpringValue(0f, LoxySprings.BASELINE, this)
    private var checked = false
    private var enabled = true
    private var hasState = false
    private var alphaValue = 255

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val c = state.contains(android.R.attr.state_checked)
        val e = state.contains(android.R.attr.state_enabled)
        var changed = false
        if (!hasState) {
            hasState = true
            checked = c
            spring.snapTo(if (c) 1f else 0f)
            changed = true
        } else if (c != checked) {
            checked = c
            spring.animateTo(if (c) 1f else 0f)
            changed = true
        }
        if (e != enabled) {
            enabled = e
            changed = true
        }
        return changed
    }

    override fun onSpringUpdate(value: Float, velocity: Float, settled: Boolean) {
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val t = spring.value().coerceIn(0f, 1f)
        val left = b.exactCenterX() - width / 2f
        val top = b.exactCenterY() - height / 2f
        rect.set(left, top, left + width, top + height)
        val a = if (enabled) alphaValue else alphaValue * 2 / 5
        rail.color = ColorUtils.blendARGB(offColor, onColor, t)
        rail.alpha = Color.alpha(rail.color) * a / 255
        canvas.drawRoundRect(rect, height / 2f, height / 2f, rail)
        val inset = (height - knobRadius * 2f) / 2f
        val cx = left + inset + knobRadius + t * (width - 2f * (inset + knobRadius))
        val cy = top + height / 2f
        shadow.alpha = 0x29 * a / 255
        canvas.drawCircle(cx, cy + shadowOffset, knobRadius + shadowOffset / 2f, shadow)
        knob.alpha = a
        canvas.drawCircle(cx, cy, knobRadius, knob)
    }

    override fun getIntrinsicWidth(): Int = Math.round(width)

    override fun getIntrinsicHeight(): Int = Math.round(height)

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        rail.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
