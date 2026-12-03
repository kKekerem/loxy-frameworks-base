/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import com.loxy.common.LoxySquircle
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Loxy charging "energy", rewritten by hand (item 148, 3 Dec 2026: "çok çakma duruyor").
 *
 *  - Field: a living energy layer rising from the bottom edge above the charging port, drawn by an AGSL
 *    shader: flowing fbm noise sets the height of the layer, thin tendrils break off it, a white-hot core
 *    line runs along the edge, and the colour goes deep green -> green -> lime with the heat.
 *  - Sparks: glowing sprites with short trails that rise with buoyancy, two detuned turbulence sines and
 *    drag, twinkle, and fade out below the user's height limit.
 *  - Lock screen: the sparks are pulled into a frosted glass battery in the centre (stiff, slightly
 *    underdamped spring: they swirl in), which is filled to the level with liquid energy whose surface moves.
 *
 * Motion of the overall effect stays on the springs of [LoxyChargingEffectView]; the noise and the wave
 * phases advance with the frame clock.
 */
internal class LoxyEnergyRenderer(private val density: Float) {

    private val field = RuntimeShader(FIELD_SHADER)
    private val fieldPaint = Paint().apply { shader = field }
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sprite: Bitmap = makeSprite(max(16, (28 * density).toInt()))
    private val dst = RectF()
    private val rnd = Random(11)

    private class Spark(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var life: Float,
        val size: Float,
        val seed: Float,
    ) {
        val tx = FloatArray(TRAIL)
        val ty = FloatArray(TRAIL)
    }

    private val sparks = ArrayList<Spark>()
    private var emitCarry = 0f
    private var age = 0f

    fun reset() {
        sparks.clear()
        emitCarry = 0f
        age = 0f
    }

    fun isEmpty(): Boolean = sparks.isEmpty()

    /**
     * Advances the sparks by [dt] seconds.
     *
     * @param emit 0..1 emission strength (0 = no new sparks)
     * @param baseY y of the edge the energy comes out of (the port)
     * @param ceiling y at which free sparks have faded out (the user's height limit)
     * @param targetX lock screen battery centre, or NaN to let the sparks rise freely
     */
    fun step(
        dt: Float,
        w: Float,
        portX: Float,
        baseY: Float,
        ceiling: Float,
        emit: Float,
        targetX: Float,
        targetY: Float,
    ) {
        age += dt
        if (emit > 0f) {
            emitCarry += dt * EMIT_PER_SECOND * emit
            while (emitCarry >= 1f && sparks.size < MAX_SPARKS) {
                emitCarry -= 1f
                // Roughly gaussian spread around the port, wider as the field grows.
                val g = (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) / 1.5f
                val x = portX + g * w * (0.14f + 0.22f * emit)
                val s =
                    Spark(
                        x,
                        baseY - (2f + rnd.nextFloat() * 10f) * density,
                        (rnd.nextFloat() - 0.5f) * 24f * density,
                        -(90f + rnd.nextFloat() * 170f) * density,
                        1f,
                        0.7f + rnd.nextFloat() * 0.9f,
                        rnd.nextFloat() * 6.2832f,
                    )
                for (i in 0 until TRAIL) {
                    s.tx[i] = s.x
                    s.ty[i] = s.y
                }
                sparks.add(s)
            }
        }
        val span = max(1f, baseY - ceiling)
        val it = sparks.iterator()
        while (it.hasNext()) {
            val s = it.next()
            for (i in TRAIL - 1 downTo 1) {
                s.tx[i] = s.tx[i - 1]
                s.ty[i] = s.ty[i - 1]
            }
            s.tx[0] = s.x
            s.ty[0] = s.y
            if (!targetX.isNaN()) {
                val ax = (targetX - s.x) * 7f - s.vx * 2.4f
                val ay = (targetY - s.y) * 7f - s.vy * 2.4f
                s.vx += ax * dt
                s.vy += ay * dt
                s.x += s.vx * dt
                s.y += s.vy * dt
                if (hypot(targetX - s.x, targetY - s.y) < 22f * density) s.life -= dt * 3.5f
                s.life -= dt * 0.22f // never longer than about 4.5 s
            } else {
                val turb =
                    (sin(age * 3.1f + s.seed) + 0.6f * sin(age * 7.3f + s.seed * 1.7f)) * 38f * density
                s.vx += (turb - s.vx * 1.6f) * dt
                s.vy += (-60f * density - s.vy * 0.35f) * dt
                s.x += s.vx * dt
                s.y += s.vy * dt
                val p = ((baseY - s.y) / span).coerceIn(0f, 1.3f)
                s.life = min(s.life - dt * 0.18f, 1f - p * p)
            }
            if (s.life <= 0f || s.y < -40f * density) it.remove()
        }
    }

    /** The energy layer along the edge; [fill] 0..1 from the spring, [time] in seconds. */
    fun drawField(
        c: Canvas,
        w: Float,
        h: Float,
        portX: Float,
        baseY: Float,
        fieldHeight: Float,
        fill: Float,
        time: Float,
    ) {
        if (fill < 0.004f) return
        field.setFloatUniform("uRes", w, h)
        field.setFloatUniform("uTime", time)
        field.setFloatUniform("uFill", fill)
        field.setFloatUniform("uPort", portX, baseY)
        field.setFloatUniform("uHeight", fieldHeight)
        field.setFloatUniform("uDensity", density)
        c.drawRect(0f, max(0f, baseY - fieldHeight * 1.6f), w, h, fieldPaint)
    }

    fun drawSparks(c: Canvas, time: Float) {
        for (s in sparks) {
            val life = s.life.coerceIn(0f, 1f)
            val r = SPRITE_DP * density * s.size
            for (i in TRAIL - 1 downTo 0) {
                val k = 1f - (i + 1f) / (TRAIL + 1f)
                spritePaint.alpha = (255f * life * k * 0.45f).toInt().coerceIn(0, 255)
                val rr = r * (0.45f + 0.4f * k)
                dst.set(s.tx[i] - rr, s.ty[i] - rr, s.tx[i] + rr, s.ty[i] + rr)
                c.drawBitmap(sprite, null, dst, spritePaint)
            }
            val twinkle = 0.75f + 0.25f * sin(time * 11f + s.seed * 3f)
            spritePaint.alpha = (255f * life * twinkle).toInt().coerceIn(0, 255)
            dst.set(s.x - r, s.y - r, s.x + r, s.y + r)
            c.drawBitmap(sprite, null, dst, spritePaint)
        }
    }

    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val liquidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liquid = Path()
    private val box = RectF()
    private val inner = RectF()

    /** Frosted glass battery in the centre of the lock screen, filled to [level] with liquid energy. */
    fun drawBattery(
        c: Canvas,
        cx: Float,
        cy: Float,
        level: Int,
        alpha: Float,
        time: Float,
        text: Paint,
        watts: Float,
    ) {
        if (alpha < 0.01f) return
        val bw = 70f * density
        val bh = 128f * density
        val radius = 22f * density
        val halo = bh * 0.95f
        haloPaint.shader =
            RadialGradient(cx, cy, halo, argb((70f * alpha).toInt(), GREEN), argb(0, GREEN),
                Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, halo, haloPaint)

        box.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
        val outline = LoxySquircle.rect(box, radius, LoxySquircle.N_CARD)
        glassPaint.shader =
            LinearGradient(box.left, box.top, box.right, box.bottom, argb((70f * alpha).toInt(), Color.WHITE),
                argb((22f * alpha).toInt(), Color.WHITE), Shader.TileMode.CLAMP)
        c.drawPath(outline, glassPaint)

        val inset = 5f * density
        inner.set(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset)
        val top = inner.bottom - inner.height() * level.coerceIn(0, 100) / 100f
        val amp = 3.2f * density
        liquid.reset()
        liquid.moveTo(inner.left, inner.bottom)
        var x = inner.left
        val step = 3f * density
        while (x <= inner.right + 0.5f) {
            val t = (x - inner.left) / inner.width()
            val y = top + sin(t * 7.54f + time * 3f) * amp + sin(t * 16.96f - time * 2.1f) * amp * 0.4f
            liquid.lineTo(x, max(inner.top, y))
            x += step
        }
        liquid.lineTo(inner.right, inner.bottom)
        liquid.close()
        c.save()
        c.clipPath(LoxySquircle.rect(inner, radius - inset, LoxySquircle.N_CARD))
        liquidPaint.shader =
            LinearGradient(0f, top, 0f, inner.bottom,
                intArrayOf(argb((255f * alpha).toInt(), LIME), argb((240f * alpha).toInt(), GREEN),
                    argb((230f * alpha).toInt(), DEEP)),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(liquid, liquidPaint)
        c.restore()

        rimPaint.strokeWidth = 1.6f * density
        rimPaint.shader =
            LinearGradient(box.left, box.top, box.right, box.bottom, argb((230f * alpha).toInt(), Color.WHITE),
                argb((60f * alpha).toInt(), Color.WHITE), Shader.TileMode.CLAMP)
        c.drawPath(outline, rimPaint)

        val capW = 22f * density
        val capH = 6f * density
        box.set(cx - capW / 2f, cy - bh / 2f - capH - 2f * density, cx + capW / 2f, cy - bh / 2f - 2f * density)
        glassPaint.shader = null
        glassPaint.color = argb((150f * alpha).toInt(), Color.WHITE)
        c.drawRoundRect(box, capH / 2f, capH / 2f, glassPaint)

        text.color = argb((255f * alpha).toInt(), Color.WHITE)
        text.textSize = 24f * density
        c.drawText("%$level", cx, cy + bh / 2f + 38f * density, text)
        if (watts >= 0.5f) {
            text.textSize = 15f * density
            text.color = argb((200f * alpha).toInt(), Color.WHITE)
            c.drawText(String.format("%.1f W", watts), cx, cy + bh / 2f + 62f * density, text)
        }
    }

    private fun makeSprite(px: Int): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = px / 2f
        p.shader =
            RadialGradient(r, r, r,
                intArrayOf(0xFFFFFFFF.toInt(), 0xF0D8FFD0.toInt(), 0x9930D158.toInt(), 0x3330D158, 0x0030D158),
                floatArrayOf(0f, 0.12f, 0.3f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(r, r, r, p)
        return b
    }

    private fun argb(a: Int, rgb: Int): Int = (rgb and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    companion object {
        const val TRAIL = 4
        const val MAX_SPARKS = 140
        const val EMIT_PER_SECOND = 60f
        const val SPRITE_DP = 7f
        val GREEN = Color.rgb(48, 209, 88)
        val LIME = Color.rgb(170, 255, 140)
        val DEEP = Color.rgb(10, 120, 60)

        /** Premultiplied output; y grows downwards, so "up from the port" is uPort.y - y. */
        private const val FIELD_SHADER =
            """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uFill;
            uniform float2 uPort;
            uniform float uHeight;
            uniform float uDensity;

            float hash(float2 p) {
                p = fract(p * float2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float a = hash(i);
                float b = hash(i + float2(1.0, 0.0));
                float c = hash(i + float2(0.0, 1.0));
                float d = hash(i + float2(1.0, 1.0));
                float2 u = f * f * (3.0 - 2.0 * f);
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }

            float fbm(float2 p) {
                float v = 0.0;
                float a = 0.5;
                for (int i = 0; i < 5; i++) {
                    v += a * noise(p);
                    p = p * 2.03 + float2(1.7, 9.2);
                    a *= 0.5;
                }
                return v;
            }

            half4 main(float2 xy) {
                float dy = uPort.y - xy.y;
                if (dy < -2.0) {
                    return half4(0.0);
                }
                float dx = xy.x - uPort.x;
                float spread = uRes.x * (0.20 + 0.30 * uFill);
                float hx = exp(-(dx * dx) / (2.0 * spread * spread));
                float scale = 1.0 / (60.0 * uDensity);
                float2 q = float2(xy.x * scale, dy * scale * 0.8 - uTime * 0.85);
                float n = fbm(q + float2(0.0, uTime * 0.12));
                float n2 = fbm(q * 2.2 + float2(uTime * 0.25, 3.1));
                float h = max(1.0, uHeight * uFill * (0.30 + 0.70 * hx) * (0.65 + 0.7 * n));
                float body = 1.0 - smoothstep(0.0, h, dy);
                body = body * body;
                float tendril = smoothstep(0.58, 0.92, n2) * (1.0 - smoothstep(0.0, h * 1.25, dy)) * hx;
                float core = exp(-max(dy, 0.0) / (3.0 * uDensity + 6.0 * uDensity * uFill)) * (0.25 + 0.75 * hx);
                float a = clamp(body * (0.30 + 0.45 * hx) + tendril * 0.35 + core * 0.95, 0.0, 1.0) * uFill;
                float heat = clamp(body * 0.7 + core, 0.0, 1.0);
                float3 deep = float3(0.04, 0.47, 0.24);
                float3 green = float3(0.19, 0.82, 0.35);
                float3 lime = float3(0.70, 1.0, 0.58);
                float3 col = mix(deep, green, smoothstep(0.0, 0.5, heat));
                col = mix(col, lime, smoothstep(0.45, 0.9, heat));
                col = mix(col, float3(1.0), clamp(core * 0.55, 0.0, 1.0));
                return half4(col * a, a);
            }
            """
    }
}
