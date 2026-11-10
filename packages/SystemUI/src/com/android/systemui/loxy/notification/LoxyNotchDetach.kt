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

package com.android.systemui.loxy.notification

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Choreographer
import android.view.View
import com.android.systemui.loxy.LoxyAppStyles
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * "Çentikten Kopma" heads-up animation (LOXY_ANIMASYON_PLANI.md §2).
 *
 * A black drop grows out of the camera cutout (or a short notch at the top centre), drops, its
 * neck pinches off and it spreads into the heads-up card, which takes the notification material
 * and then hands over to the real row. The shapes are 2D signed distance fields joined with a
 * smooth minimum, drawn by an AGSL shader on the window root overlay; every value is a spring
 * (Madde 24) and the phases advance on the springs' own progress, never on timers. The reference
 * prototype is D:/Loxy-HQ/tools/notif_anim/notch_detach_proto.py.
 *
 * The row itself stays at its final position, hidden with [View.setTransitionAlpha] (which no
 * SystemUI animation touches), and is revealed by the "content" spring.
 */
object LoxyNotchDetach {
    private const val TAG = "LoxyNotchDetach"
    const val AOSP = "aosp"
    const val NOTCH_DETACH = "notch_detach"

    private val running = HashMap<View, Run>() // main thread only

    /** Animation id for [view]: per-app override, else the global choice. */
    @JvmStatic
    fun styleFor(view: ExpandableView): String {
        val pkg =
            (view as? ExpandableNotificationRow)?.entryAdapter?.sbn?.packageName
        val perApp = LoxyAppStyles.forPackage(pkg)?.anim
        val style =
            if (!perApp.isNullOrEmpty()) perApp
            else LoxyPrefs.getString(LoxyKeys.NOTIF_ANIM, NOTCH_DETACH)
        // Weak GPU: the shader drop becomes the view-only droplet, which still comes out of the
        // island / notch instead of dropping in from the top of the screen.
        return if (style == NOTCH_DETACH && LoxyPrefs.getInt(LoxyKeys.QUALITY_TIER, 0) >= 2) {
            LoxyNotifMotion.DROPLET
        } else {
            style
        }
    }

    /**
     * Starts the appear animation. Returns true when Loxy handles it; the caller then keeps the
     * row at [finalY] instead of translating it in from above the screen. The row moving styles
     * (spring_drop, slide_side, pop, droplet, fade_rise, flip) are played by [LoxyNotifMotion].
     */
    @JvmStatic
    fun appear(view: ExpandableView, finalY: Float, height: Int): Boolean {
        val style = styleFor(view)
        if (LoxyNotifMotion.handles(style)) {
            cancel(view)
            return LoxyNotifMotion.appear(view, style, finalY, height)
        }
        if (style != NOTCH_DETACH) return false
        return try {
            cancel(view)
            val run = Run.create(view, finalY, height, reverse = false) ?: return false
            running[view] = run
            run.start()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "appear failed, using AOSP", e)
            view.transitionAlpha = 1f
            false
        }
    }

    /**
     * Plays the drop in reverse (card -> drop -> back into the notch) while the AOSP removal runs
     * invisibly underneath, so the row lifecycle is untouched. Only when the shade is closed.
     */
    @JvmStatic
    fun disappear(view: ExpandableView, shadeExpanded: Boolean) {
        cancel(view)
        if (shadeExpanded || styleFor(view) != NOTCH_DETACH) return
        try {
            val run =
                Run.create(view, view.translationY, view.actualHeight, reverse = true) ?: return
            running[view] = run
            run.start()
        } catch (e: RuntimeException) {
            Log.w(TAG, "disappear failed", e)
            view.transitionAlpha = 1f
        }
    }

    /** Stops any Loxy animation of [view] and makes it visible again. */
    @JvmStatic
    fun cancel(view: View) {
        running.remove(view)?.finish()
        LoxyNotifMotion.cancel(view)
    }

    // ------------------------------------------------------------------------ springs
    private class Spring(var x: Float, private val k: Float, private val zeta: Float) {
        var v = 0f
        var target = x

        fun step(dt: Float) {
            val c = 2f * zeta * sqrt(k)
            val h = dt / 8f
            repeat(8) {
                val a = -k * (x - target) - c * v
                v += a * h
                x += v * h
            }
        }

        fun settled(eps: Float) = abs(x - target) < eps && abs(v) < eps * 4f
    }

    // --------------------------------------------------------------------------- run
    private class Run(
        val row: ExpandableView,
        val root: View,
        val card: RectF,
        val cutX: Float,
        val cutY: Float,
        val cutR: Float,
        val dp: Float,
        val reverse: Boolean,
        val drawable: DropDrawable,
    ) : Choreographer.FrameCallback {
        // Same spring pairs as the prototype (values in px).
        val cy = Spring(0f, 520f, 0.80f)
        val cx = Spring(card.centerX(), 600f, 0.85f)
        val hw = Spring(0f, 600f, 0.78f)
        val hh = Spring(0f, 600f, 0.78f)
        val k = Spring(26f * dp, 260f, 1.0f)
        val top = Spring(0f, 900f, 0.9f)
        val fill = Spring(0f, 220f, 1.0f)
        val content = Spring(0f, 260f, 0.9f)
        var phase = 0
        var lastNanos = 0L
        var done = false

        fun start() {
            if (reverse) {
                cy.x = card.centerY(); cy.target = cy.x
                hw.x = card.width() / 2f; hw.target = hw.x
                hh.x = card.height() / 2f; hh.target = hh.x
                k.x = 2f * dp; k.target = k.x
                top.x = -16f * dp; top.target = top.x
                fill.x = 1f; fill.target = 1f
                content.x = 1f; content.target = 1f
            } else {
                cy.x = cutY - 12f * dp; cy.target = cy.x
                cx.x = cutX; cx.target = cutX
                hw.x = max(cutR, 9f * dp); hw.target = hw.x
                hh.x = 2f * dp; hh.target = hh.x
            }
            row.transitionAlpha = 0f
            drawable.setBounds(0, 0, root.width, root.height)
            root.overlay.add(drawable)
            update()
            Choreographer.getInstance().postFrameCallback(this)
        }

        private fun advanceAppear() {
            val firstY = min(cutY + 14f * dp, card.centerY() * 0.4f + 12f * dp)
            when {
                phase == 0 -> { // a notch grows out of the cutout
                    cy.target = firstY; hw.target = 46f * dp; hh.target = 16f * dp
                    top.target = 8f * dp
                    phase = 1
                }
                phase == 1 && cy.x > firstY * 0.85f -> { // the notch drops, a neck stretches
                    cy.target = card.centerY(); hh.target = 22f * dp
                    phase = 2
                }
                phase == 2 && cy.x > card.centerY() * 0.7f -> { // pinch off
                    k.target = 2f * dp; top.target = -16f * dp
                    phase = 3
                }
                phase == 3 && k.x < 8f * dp -> { // detached: spread into the card + material
                    cx.target = card.centerX()
                    hw.target = card.width() / 2f; hh.target = card.height() / 2f
                    fill.target = 1f
                    phase = 4
                }
                phase == 4 && hw.x > card.width() / 2f * 0.85f -> { // show the real row
                    content.target = 1f
                    phase = 5
                }
                phase == 5 && content.x > 0.98f && hw.settled(dp) && cy.settled(dp) -> done = true
            }
        }

        private fun advanceDisappear() {
            when {
                phase == 0 -> { // card -> drop
                    content.target = 0f; fill.target = 0f
                    hw.target = 46f * dp; hh.target = 22f * dp; cx.target = cutX
                    phase = 1
                }
                phase == 1 && hw.x < 60f * dp -> { // rise and rejoin the notch
                    cy.target = cutY + 14f * dp; k.target = 26f * dp; top.target = 8f * dp
                    phase = 2
                }
                phase == 2 && cy.x < cutY + 24f * dp -> { // swallowed by the notch
                    cy.target = cutY - 14f * dp; hh.target = 2f * dp; hw.target = max(cutR, 9f * dp)
                    top.target = -16f * dp
                    phase = 3
                }
                phase == 3 && hh.x < 3f * dp -> done = true
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (done) return
            if (!row.isAttachedToWindow && !reverse) {
                finish(); return
            }
            val dt =
                if (lastNanos == 0L) 1f / 60f
                else min(1f / 30f, (frameTimeNanos - lastNanos) / 1e9f)
            lastNanos = frameTimeNanos
            if (reverse) advanceDisappear() else advanceAppear()
            for (s in arrayOf(cy, cx, hw, hh, k, top, fill, content)) s.step(dt)
            if (!reverse) row.transitionAlpha = content.x.coerceIn(0f, 1f)
            update()
            if (done) {
                running.remove(row)
                finish()
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        private fun update() {
            // The overlay draws above the row: fade it out while the row fades in.
            val overlayAlpha = if (reverse) 1f else 1f - content.x.coerceIn(0f, 1f)
            drawable.set(
                cutX, cutY, if (cutR > 0f) cutR else 0f,
                cutX, top.x - 12f * dp, 40f * dp, 12f * dp,
                cx.x, cy.x, max(1f, hw.x), max(1f, hh.x),
                k.x, fill.x.coerceIn(0f, 1f), overlayAlpha,
            )
        }

        fun finish() {
            done = true
            Choreographer.getInstance().removeFrameCallback(this)
            root.overlay.remove(drawable)
            row.transitionAlpha = 1f
        }

        companion object {
            fun create(row: ExpandableView, finalY: Float, height: Int, reverse: Boolean): Run? {
                val host = row.parent as? View ?: return null
                val root = row.rootView ?: return null
                if (root.width == 0 || height <= 0) return null
                val hostLoc = IntArray(2).also { host.getLocationOnScreen(it) }
                val rootLoc = IntArray(2).also { root.getLocationOnScreen(it) }
                val left = hostLoc[0] - rootLoc[0] + row.left + row.translationX
                val topY = hostLoc[1] - rootLoc[1] + finalY
                val card = RectF(left, topY, left + row.width, topY + height)
                val dp = root.resources.displayMetrics.density
                val cutRect = root.rootWindowInsets?.displayCutout?.boundingRectTop
                val cut = if (cutRect != null && !cutRect.isEmpty) cutRect else null
                val cutX = if (cut != null) cut.exactCenterX() - rootLoc[0] else card.centerX()
                val cutY = if (cut != null) cut.exactCenterY() - rootLoc[1] else 0f
                val cutR = if (cut != null) min(cut.width(), cut.height()) / 2f else 0f
                val res = root.resources
                val radius =
                    LoxyNotifStyle.cornerRadius(
                        res, res.getDimension(R.dimen.notification_corner_radius))
                val color = LoxyMaterials.glassTint(LoxyMaterial.NOTIF_CARD)
                val drawable = DropDrawable(radius, color, 0.35f) ?: return null
                return Run(row, root, card, cutX, cutY, cutR, dp, reverse, drawable)
            }
        }
    }

    // ---------------------------------------------------------------------- drawable
    private class DropDrawable private constructor(private val shader: RuntimeShader) :
        Drawable() {
        private val paint = Paint().apply { shader = this@DropDrawable.shader }
        private var alphaValue = 255

        fun set(
            cutX: Float, cutY: Float, cutR: Float,
            barX: Float, barY: Float, barHw: Float, barHh: Float,
            dropX: Float, dropY: Float, dropHw: Float, dropHh: Float,
            k: Float, fill: Float, overlayAlpha: Float,
        ) {
            shader.setFloatUniform("uCut", cutX, cutY, cutR)
            shader.setFloatUniform("uBar", barX, barY, barHw, barHh)
            shader.setFloatUniform("uDrop", dropX, dropY, dropHw, dropHh)
            shader.setFloatUniform("uK", k)
            shader.setFloatUniform("uFill", fill)
            shader.setFloatUniform("uAlpha", overlayAlpha)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {
            alphaValue = alpha
            paint.alpha = alpha
        }

        override fun getAlpha(): Int = alphaValue

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            private const val AGSL =
                """
                uniform float3 uCut;    // cutout x, y, radius (0 = none)
                uniform float4 uBar;    // notch bar centre x, y, half w, half h
                uniform float4 uDrop;   // drop centre x, y, half w, half h
                uniform float uRadius;  // card corner radius
                uniform float uK;       // metaball blend radius (the neck)
                uniform float uFill;    // 0 black drop -> 1 notification material
                uniform float4 uColor;  // material colour (straight alpha)
                uniform float uRim;     // liquid rim highlight strength
                uniform float uAlpha;   // overlay alpha (hands over to the real row)
                float sdRoundBox(float2 p, float2 c, float2 hs, float r) {
                  r = min(r, min(hs.x, hs.y));
                  float2 q = abs(p - c) - hs + r;
                  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
                }
                float smin(float a, float b, float k) {
                  if (k <= 0.001) { return min(a, b); }
                  float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
                  return mix(b, a, h) - k * h * (1.0 - h);
                }
                half4 main(float2 p) {
                  float mother = sdRoundBox(p, uBar.xy, uBar.zw, uBar.w);
                  if (uCut.z > 0.0) { mother = min(mother, length(p - uCut.xy) - uCut.z); }
                  // r is clamped to the half size: a pill while small, the card radius at rest.
                  float drop = sdRoundBox(p, uDrop.xy, uDrop.zw, uRadius);
                  float d = smin(mother, drop, uK);
                  float cover = clamp(0.5 - d, 0.0, 1.0);
                  if (cover <= 0.0) { return half4(0.0); }
                  float3 col = mix(float3(0.0), uColor.rgb, uFill);
                  float a = mix(1.0, uColor.a, uFill);
                  float rim = clamp(1.0 - abs(d + 1.5) / 1.5, 0.0, 1.0) * uRim * (0.3 + 0.7 * uFill);
                  col += float3(rim);
                  float outA = cover * max(a, rim) * uAlpha;
                  return half4(col * outA, outA);
                }
                """

            /** Null when RuntimeShader is unavailable (caller falls back to AOSP). */
            operator fun invoke(radius: Float, color: Int, rim: Float): DropDrawable? =
                try {
                    val s = RuntimeShader(AGSL)
                    s.setFloatUniform("uRadius", radius)
                    s.setFloatUniform(
                        "uColor",
                        android.graphics.Color.red(color) / 255f,
                        android.graphics.Color.green(color) / 255f,
                        android.graphics.Color.blue(color) / 255f,
                        max(0.6f, android.graphics.Color.alpha(color) / 255f),
                    )
                    s.setFloatUniform("uRim", rim)
                    DropDrawable(s)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "drop shader unavailable", e)
                    null
                }
        }
    }
}
