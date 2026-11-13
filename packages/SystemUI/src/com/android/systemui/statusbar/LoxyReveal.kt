/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.provider.Settings
import android.util.Log
import com.android.systemui.statusbar.LightRevealEffect.Companion.getPercentPastThreshold

/**
 * Loxy OS screen on / off reveal styles (Settings > Loxy UI > Motion > Screen), keys
 * `loxy_screen_off_anim` / `loxy_screen_on_anim`. amount 1 = screen fully visible, 0 = fully dark.
 *
 * Gradient styles (crt, crystal, sweep, notch, fade) use the scrim's oval gradient; shader styles
 * ([ShaderReveal]: iris, pulse_ring, liquid_curtain, dots, blinds, squircle) draw the dark area
 * themselves with AGSL. The amount itself is driven by the keyguard / screen off animators.
 */
object LoxyReveal {
    private const val TAG = "LoxyReveal"
    private const val KEY_OFF = "loxy_screen_off_anim"
    private const val KEY_ON = "loxy_screen_on_anim"

    /** Effect for turning the screen on, or null to keep the AOSP effect. */
    fun forScreenOn(context: Context): LightRevealEffect? = byName(read(context, KEY_ON))

    /** Effect for turning the screen off, or null to keep the AOSP effect. */
    fun forScreenOff(context: Context): LightRevealEffect? = byName(read(context, KEY_OFF))

    /**
     * Screen-off effect from the [com.android.systemui.loxy.LoxyPrefs] cache (no Binder call),
     * for the keyguard transitions to AOD / dozing; null keeps the AOSP effect.
     */
    fun forScreenOff(): LightRevealEffect? =
        byName(com.android.systemui.loxy.LoxyPrefs.getString(KEY_OFF, "fade"))

    private fun read(context: Context, key: String) =
        Settings.Secure.getString(context.contentResolver, key) ?: "fade"

    private fun byName(name: String): LightRevealEffect? =
        when (name) {
            "crt" -> CrtReveal
            "crystal" -> CrystalReveal
            "sweep" -> LinearSideLightRevealEffect(isVertical = true)
            "notch" -> NotchReveal
            "fade" -> FadeReveal
            "iris" -> IrisReveal
            "pulse_ring" -> PulseRingReveal
            "liquid_curtain" -> LiquidCurtainReveal
            "dots" -> DotsReveal
            "blinds" -> BlindsReveal
            "squircle" -> SquircleReveal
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
            scrim.startColorAlpha = 0f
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
            scrim.startColorAlpha = 0f
            scrim.revealGradientEndColorAlpha = 1f - amount
            val cx = scrim.viewWidth / 2f
            val cy = scrim.viewHeight / 2f
            scrim.setRevealGradientBounds(cx - 1f, cy - 1f, cx + 1f, cy + 1f)
        }
    }

    // ----------------------------------------------------------------- shader reveals

    /**
     * A reveal that draws its dark area with an AGSL shader ([LightRevealScrim.onDraw] calls
     * [draw]). If the shader cannot be built it behaves like [FadeReveal].
     */
    abstract class ShaderReveal(private val source: String) : LightRevealEffect {
        private var shader: RuntimeShader? = null
        private var failed = false
        private val paint = Paint()
        private var amount = 1f

        override fun setRevealAmountOnScrim(amount: Float, scrim: LightRevealScrim) {
            this.amount = amount
            FadeReveal.setRevealAmountOnScrim(amount, scrim) // fallback values, also keeps bounds > 0
        }

        /** Returns false when the shader is unavailable (the scrim then draws the fallback). */
        fun draw(canvas: Canvas, scrim: LightRevealScrim): Boolean {
            val s = shaderOrNull() ?: return false
            val w = scrim.width.toFloat()
            val h = scrim.height.toFloat()
            if (w <= 0f || h <= 0f) return false
            val dp = scrim.resources.displayMetrics.density
            val c = scrim.revealGradientEndColor
            val cut =
                scrim.rootWindowInsets?.displayCutout?.boundingRectTop?.takeUnless { it.isEmpty }
            return try {
                s.setFloatUniform("uRes", w, h)
                s.setFloatUniform("uAmt", amount.coerceIn(0f, 1f))
                s.setFloatUniform("uDp", dp)
                s.setFloatUniform("uOrigin", w / 2f, h / 2f)
                s.setFloatUniform("uTop", cut?.exactCenterX() ?: (w / 2f), cut?.exactCenterY() ?: 0f)
                s.setFloatUniform(
                    "uColor",
                    Color.red(c) / 255f,
                    Color.green(c) / 255f,
                    Color.blue(c) / 255f,
                )
                s.setFloatUniform(
                    "uAccent",
                    Color.red(ACCENT) / 255f,
                    Color.green(ACCENT) / 255f,
                    Color.blue(ACCENT) / 255f,
                )
                paint.shader = s
                canvas.drawRect(0f, 0f, w, h, paint)
                true
            } catch (e: RuntimeException) {
                Log.w(TAG, "reveal shader failed", e)
                failed = true
                false
            }
        }

        private fun shaderOrNull(): RuntimeShader? {
            if (failed) return null
            shader?.let {
                return it
            }
            return try {
                RuntimeShader(HEAD + source).also { shader = it }
            } catch (e: RuntimeException) {
                Log.w(TAG, "reveal shader rejected", e)
                failed = true
                null
            }
        }
    }

    /** One UI blue for the light accents of the shader reveals. */
    private const val ACCENT = 0xFF3E91FF.toInt()

    private const val HEAD =
        """
        uniform float2 uRes;
        uniform float uAmt;
        uniform float uDp;
        uniform float2 uOrigin;
        uniform float2 uTop;
        uniform float3 uColor;
        uniform float3 uAccent;
        half4 dark(float cover) {
          cover = clamp(cover, 0.0, 1.0);
          return half4(half3(uColor) * half(cover), half(cover));
        }
        """

    /** A six-bladed camera iris turns closed towards the centre. */
    object IrisReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float R = length(uRes) * 0.56 * uAmt;
              float seg = 6.2831853 / 6.0;
              float a = atan(d.y, d.x) + (1.0 - uAmt) * 1.3 + r / max(R, 1.0) * 0.25;
              float pr = R * cos(seg * 0.5) / cos(mod(a, seg) - seg * 0.5);
              float cover = smoothstep(pr - 1.5 * uDp, pr + 1.5 * uDp, r);
              // soft inner shadow of the blades, and a faint seam where two blades meet
              float shadow = smoothstep(pr - 14.0 * uDp, pr, r) * 0.25;
              float seam = smoothstep(1.4 * uDp, 0.0, abs(mod(a + 0.35, seg) - seg * 0.5) * r)
                  * step(pr, r) * 0.25;
              return dark(max(cover - seam, shadow));
            }
            """
        )

    /** The light closes into the centre behind a glowing accent ring. */
    object PulseRingReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float r = length(p - uOrigin);
              float R = length(uRes) * 0.58 * uAmt;
              float cover = smoothstep(R - 2.0 * uDp, R + 2.0 * uDp, r);
              float w = (5.0 + 10.0 * (1.0 - uAmt)) * uDp;
              float x = (r - R) / w;
              float live = step(0.002, uAmt) * (1.0 - step(0.998, uAmt));
              float ring = exp(-x * x) * live;
              float x2 = (r - R * 0.72) / (2.5 * uDp);
              float echo = exp(-x2 * x2) * live * 0.35 * (1.0 - uAmt);
              float light = clamp(ring + echo, 0.0, 1.0);
              half3 rgb = half3(uColor) * half(cover) + half3(uAccent) * half(light);
              return half4(rgb, half(max(cover, light)));
            }
            """
        )

    /** A dark liquid curtain flows down from the top with a soft wave on its edge. */
    object LiquidCurtainReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float t = 1.0 - uAmt;
              float swing = sin(t * 3.14159);
              float edge = t * (uRes.y + 90.0 * uDp) - 45.0 * uDp;
              float wave = sin(p.x / (52.0 * uDp) + t * 8.0) * 20.0 * uDp * swing
                  + sin(p.x / (17.0 * uDp) - t * 5.0) * 6.0 * uDp * swing;
              float e = edge + wave;
              float cover = smoothstep(e + 1.5 * uDp, e - 1.5 * uDp, p.y);
              float x = (p.y - (e - 4.0 * uDp)) / (2.5 * uDp);
              float rim = exp(-x * x) * 0.18 * swing;
              half3 rgb = half3(uColor) * half(cover) + half3(1.0) * half(rim * cover);
              return half4(rgb, half(cover));
            }
            """
        )

    /** Halftone dots grow from the edges inwards until they merge. */
    object DotsReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float cell = 22.0 * uDp;
              float2 c = (floor(p / cell) + 0.5) * cell;
              float dist = length((c - uOrigin) / (uRes * 0.5));
              float local = clamp((1.0 - uAmt) * 1.7 - (1.0 - min(dist, 1.4) / 1.4) * 0.7, 0.0, 1.0);
              float rad = cell * 0.74 * local;
              float cover = smoothstep(rad + 1.0 * uDp, rad - 1.0 * uDp, length(p - c));
              return dark(cover * step(0.001, local));
            }
            """
        )

    /** Venetian blinds close from top to bottom. */
    object BlindsReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float n = 14.0;
              float slat = uRes.y / n;
              float i = floor(p.y / slat);
              float f = fract(p.y / slat);
              float local = clamp((1.0 - uAmt) * 1.6 - i / n * 0.6, 0.0, 1.0);
              float aa = 1.2 * uDp / slat;
              float cover = smoothstep(local + aa, local - aa, f);
              float lip = exp(-((f - local) * (f - local)) / (aa * aa * 4.0)) * 0.12 * step(0.001, local)
                  * (1.0 - step(0.999, local));
              half3 rgb = half3(uColor) * half(cover) + half3(1.0) * half(lip);
              return half4(rgb, half(max(cover, lip)));
            }
            """
        )

    /** The picture shrinks into a One UI squircle (super ellipse, n = 4) in the centre. */
    object SquircleReveal :
        ShaderReveal(
            """
            half4 main(float2 p) {
              float s = max(uAmt, 0.0005);
              float2 hs = uRes * 0.5 * 1.2 * s;
              float2 d = abs(p - uOrigin) / hs;
              float v = pow(pow(d.x, 4.0) + pow(d.y, 4.0), 0.25);
              float aa = 1.5 * uDp / min(hs.x, hs.y);
              float cover = smoothstep(1.0 - aa, 1.0 + aa, v);
              return dark(cover);
            }
            """
        )
}
