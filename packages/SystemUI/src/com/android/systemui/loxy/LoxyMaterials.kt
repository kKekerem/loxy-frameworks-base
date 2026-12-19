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

package com.android.systemui.loxy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.android.internal.graphics.ColorUtils
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import com.loxy.common.LoxySquircle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Applies [LoxyMaterial] specs to SystemUI surfaces. All helpers return the stock value when the
 * Loxy cache is not initialised, so they are safe to call from any AOSP code path.
 */
object LoxyMaterials {

    /** Whether this device/session can render cross-window (backdrop) blur at all. */
    @JvmStatic
    fun deviceSupportsBlur(): Boolean =
        com.android.systemui.shared.system.BlurUtils.supportsBlursOnWindows()

    /** True when [surface] is GLASS and the device can actually blur behind it. */
    @JvmStatic
    fun wantsBackdropBlur(surface: String): Boolean {
        val spec = LoxyPrefs.material(surface) ?: return false
        return spec.material == LoxyMaterial.GLASS && spec.needsBlur() && deviceSupportsBlur()
    }

    /** Backdrop blur radius in px for [surface] or [fallbackPx] when it has none. */
    @JvmStatic
    fun blurRadiusPx(surface: String, fallbackPx: Int): Int {
        val spec = LoxyPrefs.material(surface) ?: return fallbackPx
        return if (spec.material == LoxyMaterial.GLASS && spec.needsBlur()) spec.blurRadiusPx
        else 0
    }

    /**
     * Fill alpha 0..255 for [surface]. GLASS on a device that cannot blur falls back to an
     * "opaque acrylic" fill (constitution: no Gaussian substitute, opaque fallback), so content
     * always stays readable.
     */
    @JvmStatic
    fun fillAlpha(surface: String): Int {
        val spec = LoxyPrefs.material(surface) ?: return 255
        if (spec.material == LoxyMaterial.GLASS && (!spec.needsBlur() || !deviceSupportsBlur())) {
            return max(spec.fillAlpha, ACRYLIC_FALLBACK_ALPHA)
        }
        return spec.fillAlpha.coerceIn(0, 255)
    }

    /** ~92 % opaque fill used when glass cannot blur. */
    private const val ACRYLIC_FALLBACK_ALPHA = 235

    /** [color] with its alpha replaced by the surface fill alpha (scaled by its own alpha). */
    @JvmStatic
    fun applyFill(surface: String, color: Int): Int {
        if (LoxyPrefs.material(surface) == null) return color
        val a = fillAlpha(surface)
        return ColorUtils.setAlphaComponent(color, a)
    }

    /**
     * Card colour of a glass [surface] (notification cards). AOSP hands a neutral card colour,
     * true black with the Loxy dark theme, and the fill alpha alone made it black glass (user,
     * 11 Nov: "there is no such thing as black glass"). A neutral card on GLASS / TRANSLUCENT
     * becomes a clear veil over the blurred backdrop: a faint white on the dark theme, frosted
     * white on the light one, both following the fill (glass tint) setting. Where the device
     * cannot blur, an opaque acrylic grey, never black. Colourful (colorized) cards keep their
     * colour with the surface fill.
     */
    @JvmStatic
    fun glassCardColor(context: Context, surface: String, color: Int): Int {
        val spec = LoxyPrefs.material(surface) ?: return color
        if (spec.material != LoxyMaterial.GLASS && spec.material != LoxyMaterial.TRANSLUCENT) {
            return applyFill(surface, color)
        }
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        if (hsl[1] > 0.15f && hsl[2] > 0.08f && hsl[2] < 0.92f) return applyFill(surface, color)
        val night =
            (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        val blurs = spec.material == LoxyMaterial.GLASS && spec.needsBlur() && deviceSupportsBlur()
        if (!blurs && spec.material == LoxyMaterial.GLASS) {
            return if (night) 0xF02C2C2E.toInt() else 0xF0F2F2F7.toInt()
        }
        val a = spec.fillAlpha / 255f
        return if (night) {
            ColorUtils.setAlphaComponent(Color.WHITE, (a * 0.32f * 255).toInt().coerceIn(16, 90))
        } else {
            ColorUtils.setAlphaComponent(Color.WHITE, (a * 1.3f * 255).toInt().coerceIn(90, 220))
        }
    }

    /** True when an edge highlight (liquid glass) should be drawn for [surface]. */
    @JvmStatic
    fun wantsSpecularEdge(surface: String): Boolean {
        val spec = LoxyPrefs.material(surface) ?: return false
        return spec.material == LoxyMaterial.GLASS && spec.liquid
    }

    /**
     * Shade / QS panel colour. [aospColor] is what [com.android.systemui.shade.ui.ShadeColors]
     * computed; Loxy only changes its alpha according to the SHADE material.
     */
    @JvmStatic
    fun shadePanel(context: Context, aospColor: Int, blurSupported: Boolean): Int {
        val spec = LoxyPrefs.material(context, LoxyMaterial.SHADE) ?: return aospColor
        // Items 25 / 26 (15 Dec): the panel kept the wallpaper-derived Material You surface colour and only lost
        // alpha, so a purple-blue wallpaper made the shade blue ("opaque colour with transparency added"). The
        // see-through materials now lay a NEUTRAL veil over the blur: graphite on dark, frost on light, black in
        // "Ekstra koyu"; never the wallpaper hue. Item 45 (the user's later word, 11 Nov 18:00): a very faint ~5 %
        // wash of the accent behind the shade and the app drawer.
        val neutral = accentWash(context, neutralVeil(context, 255))
        return when (spec.material) {
            LoxyMaterial.OPAQUE -> ColorUtils.setAlphaComponent(aospColor, 255)
            LoxyMaterial.TRANSPARENT -> ColorUtils.setAlphaComponent(neutral, 0)
            LoxyMaterial.TRANSLUCENT -> ColorUtils.setAlphaComponent(neutral, spec.fillAlpha)
            else -> {
                if (blurSupported && spec.needsBlur()) {
                    ColorUtils.setAlphaComponent(neutral, spec.fillAlpha)
                } else {
                    // no blur here: an opaque acrylic, still neutral
                    ColorUtils.setAlphaComponent(neutral, fillAlpha(LoxyMaterial.SHADE))
                }
            }
        }
    }

    /**
     * The neutral veil laid over a blurred backdrop (items 25 / 26): graphite on dark, frost on light, black in
     * "Ekstra koyu"; never the wallpaper hue, never the accent. [alpha] 0..255.
     */
    @JvmStatic
    fun neutralVeil(context: Context, alpha: Int): Int {
        val night =
            (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        val extraDark = LoxyPrefs.getBool(com.loxy.common.LoxyKeys.EXTRA_DARK_ACTIVE, false)
        val base =
            when {
                night && extraDark -> Color.BLACK
                night -> Color.rgb(28, 28, 30)
                else -> Color.rgb(242, 242, 247)
            }
        return ColorUtils.setAlphaComponent(base, alpha.coerceIn(0, 255))
    }

    /** Item 45 (user, 11 Nov 18:00: "çok hafif %5 felan vurgu rengi"): share of the accent in the shade / drawer veil. */
    const val ACCENT_WASH = 0.05f

    /** [veil] with the faint accent wash of item 45, keeping its alpha. */
    @JvmStatic
    fun accentWash(context: Context, veil: Int): Int =
        ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(veil or (0xFF shl 24), LoxyTheme.accent(context) or (0xFF shl 24), ACCENT_WASH),
            Color.alpha(veil),
        )

    /**
     * Item 215e (16 Dec): makes [v] system glass of the Loxy UI [place] ("widget", "ses_paneli", ...) when that place is
     * glass, or takes the glass off. Returns whether [v] is glass now. Give [v] its shaped background first: the glass
     * takes the view's outline, and a view without one would get the framework's own shape for good.
     */
    @JvmStatic
    fun systemGlass(v: android.view.View, place: String): Boolean {
        val on = com.android.internal.loxy.LoxyMaterial.Surface.isGlass(v.context, place)
        v.setLoxyGlassPlace(if (on) place else null)
        return on
    }

    /** The system edge strip for drawables that have no view (Loxy's own surfaces); null before the app exists. */
    @JvmStatic
    internal fun appContext(): Context? = android.app.ActivityThread.currentApplication()

    /**
     * Scrim behind the shade panels (user, 13 Nov: "blurlar siyahımsı oluyor daha parlak olsun
     * daha canlı gözüksün"): with the glass or transparent shade it keeps 65 % of the AOSP alpha
     * (#404040 at 40 % -> 26 %), so the wallpaper behind stays bright; other materials keep it.
     */
    @JvmStatic
    fun shadeScrim(aospColor: Int): Int {
        val spec = LoxyPrefs.material(LoxyMaterial.SHADE) ?: return aospColor
        if (spec.material != LoxyMaterial.GLASS && spec.material != LoxyMaterial.TRANSPARENT) {
            return aospColor
        }
        return ColorUtils.setAlphaComponent(aospColor, (android.graphics.Color.alpha(aospColor) *
            SHADE_SCRIM_GLASS).roundToInt())
    }

    private const val SHADE_SCRIM_GLASS = 0.65f

    /**
     * Scales the window blur requested by the expanding shade. Non glass materials do not blur
     * (the wake-and-unlock blur is left untouched), glass maps the AOSP maximum onto the Loxy
     * radius.
     */
    @JvmStatic
    fun shadeBlur(blur: Int, aospMaxBlurPx: Float, isWakeAndUnlockBlur: Boolean): Int {
        if (blur <= 0 || isWakeAndUnlockBlur) return blur
        val spec = LoxyPrefs.material(LoxyMaterial.SHADE) ?: return blur
        if (spec.material != LoxyMaterial.GLASS || !spec.needsBlur()) return 0
        if (aospMaxBlurPx <= 0f) return blur
        val ratio = (blur / aospMaxBlurPx).coerceIn(0f, 1f)
        return (ratio * spec.blurRadiusPx).roundToInt()
    }

    /** Window dim amount (0..1) for full screen surfaces such as the power menu. */
    @JvmStatic
    fun dimAmount(surface: String, aospDim: Float): Float {
        val spec = LoxyPrefs.material(surface) ?: return aospDim
        return when (spec.material) {
            LoxyMaterial.OPAQUE -> 0.92f
            LoxyMaterial.TRANSPARENT -> 0f
            LoxyMaterial.TRANSLUCENT -> spec.fillAlpha / 255f
            else -> min(aospDim, max(0.25f, fillAlpha(surface) / 255f * 0.8f))
        }
    }

    /**
     * Neutral dark glass tint used by Loxy's own surfaces (power menu buttons, island...). In
     * "Ekstra koyu" the glass is black (black, white and the accent only, no grey).
     */
    @JvmStatic
    fun glassTint(surface: String): Int {
        val extraDark = LoxyPrefs.getBool(com.loxy.common.LoxyKeys.EXTRA_DARK_ACTIVE, false)
        val base = if (extraDark) Color.BLACK else Color.rgb(28, 28, 32)
        return ColorUtils.setAlphaComponent(base, fillAlpha(surface))
    }
}

/**
 * Superellipse (G2) filled shape with an optional 1px specular edge, used for Loxy's own surfaces.
 * Corners follow [LoxySquircle] (constitution Madde 19).
 */
class LoxySquircleDrawable(
    fillColor: Int,
    private var radiusPx: Float,
    private val exponent: Float = LoxySquircle.N_CARD,
    private var specular: Boolean = false,
) : Drawable() {
    private val fill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
    private val edge =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
    private val path = Path()
    private val rect = RectF()
    private var alphaValue = 255
    private val systemEdge = com.android.internal.loxy.LoxyMaterial.Surface()

    fun setFillColor(color: Int) {
        fill.color = color
        invalidateSelf()
    }

    fun setRadius(radius: Float) {
        radiusPx = radius
        rebuild(bounds)
        invalidateSelf()
    }

    fun setSpecularEnabled(enabled: Boolean) {
        specular = enabled
        invalidateSelf()
    }

    /**
     * Item 215e: the view under this drawable is system glass — the framework draws the body (backdrop, lens, tint)
     * and the edge strip; this drawable then only gives the view its outline.
     */
    var systemGlass: Boolean = false
        set(value) {
            field = value
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuild(bounds)
    }

    private fun rebuild(b: Rect) {
        path.reset()
        if (b.isEmpty) return
        rect.set(b)
        LoxySquircle.addRect(path, rect, radiusPx, exponent)
        edge.shader =
            LinearGradient(
                0f,
                b.top.toFloat(),
                0f,
                b.bottom.toFloat(),
                intArrayOf(0x66FFFFFF, 0x14FFFFFF, 0x26FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
    }

    override fun draw(canvas: Canvas) {
        if (path.isEmpty || systemGlass) return
        val baseAlpha = fill.alpha
        fill.alpha = baseAlpha * alphaValue / 255
        canvas.drawPath(path, fill)
        fill.alpha = baseAlpha
        // 15 Dec (main directive): every object carries the razor-thin flat strip lit from the top left,
        // glass on or off; it is the system's strip (Settings > Loxy UI > Malzemeler > Kenar şeridi)
        val ctx = LoxyMaterials.appContext()
        if (ctx != null) {
            systemEdge.drawEdge(canvas, ctx, path, rect, radiusPx, alphaValue)
        } else if (specular) {
            edge.alpha = alphaValue
            canvas.drawPath(path, edge)
        }
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: android.graphics.Outline) {
        // A rounded rect, not the superellipse: see LoxySquircle.addClipRect.
        if (!rect.isEmpty) {
            LoxySquircle.setOutline(outline, rect, radiusPx, LoxySquircle.CORNER_ALL)
        }
    }
}

/**
 * A 1px "liquid glass" rim drawn as a foreground: brighter at the top, fading towards the middle.
 * The corners use the given circular radii so it lines up with AOSP backgrounds it decorates.
 */
class LoxySpecularEdgeDrawable(private var radiusPx: Float) : Drawable() {
    private val systemEdge = com.android.internal.loxy.LoxyMaterial.Surface()
    private val edgePath = Path()
    private val edgeRect = RectF()
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
    private val rect = RectF()
    private var alphaValue = 255

    fun setRadius(radius: Float) {
        radiusPx = radius
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        paint.shader =
            LinearGradient(
                0f,
                bounds.top.toFloat(),
                0f,
                bounds.bottom.toFloat(),
                intArrayOf(0x8CFFFFFF.toInt(), 0x1AFFFFFF, 0x33FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val ctx = LoxyMaterials.appContext()
        if (ctx != null) {
            // the system strip along the panel's own outline (shown by colour, not width)
            edgeRect.set(b)
            val er = min(radiusPx, min(edgeRect.width(), edgeRect.height()) / 2f)
            edgePath.reset()
            edgePath.addRoundRect(edgeRect, er, er, Path.Direction.CW)
            systemEdge.drawEdge(canvas, ctx, edgePath, edgeRect, er, alphaValue)
            return
        }
        rect.set(b.left + 0.5f, b.top + 0.5f, b.right - 0.5f, b.bottom - 0.5f)
        val r = min(radiusPx, min(rect.width(), rect.height()) / 2f)
        paint.alpha = alphaValue
        canvas.drawRoundRect(rect, r, r, paint)
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
