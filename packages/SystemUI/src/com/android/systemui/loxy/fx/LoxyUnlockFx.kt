/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.fx

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.util.Log
import android.view.Choreographer
import android.view.View
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.Edge
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.keyguard.shared.model.TransitionState
import com.android.systemui.keyguard.shared.model.TransitionStep
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.LoxyTheme
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.statusbar.NotificationShadeWindowController
import com.loxy.common.LoxyKeys
import javax.inject.Inject
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Lock screen unlock effects ([LoxyKeys.UNLOCK_EFFECT], Good Lock "LockStar" style): while the
 * keyguard goes away (lock screen or bouncer -> gone) an AGSL [RenderEffect] distorts the
 * notification shade window (the lock screen content) so it swirls, parts like a curtain, ripples,
 * breaks into a mosaic, waves, closes like an iris, fades, dissolves or zooms away. The home screen
 * underneath shows through wherever the effect makes the lock screen transparent.
 *
 * The effect follows the keyguard transition with a stiff spring (no clock of its own), so a
 * finger driven swipe drives it directly. Home screen side motion ([LoxyKeys.UNLOCK_ANIM], zoom /
 * slide) is played by Launcher3.
 */
@SysUISingleton
class LoxyUnlockFx
@Inject
constructor(
    private val context: Context,
    private val transitionInteractor: KeyguardTransitionInteractor,
    private val shadeWindowController: NotificationShadeWindowController,
    @Application private val scope: CoroutineScope,
) : Choreographer.FrameCallback {
    private var target: View? = null
    private var shader: RuntimeShader? = null
    private var variant = NONE
    private val spring = FxSpring(0f, 1200f, 1f)
    private var ticking = false
    private var lastNanos = 0L
    private var finishing = false

    fun start() {
        val lockscreenToGone =
            transitionInteractor.transition(
                edge = Edge.create(from = KeyguardState.LOCKSCREEN, to = Scenes.Gone),
                edgeWithoutSceneContainer =
                    Edge.create(from = KeyguardState.LOCKSCREEN, to = KeyguardState.GONE),
            )
        val bouncerToGone =
            if (SceneContainerFlag.isEnabled) {
                emptyFlow() // the bouncer is an overlay: lock screen -> gone covers it
            } else {
                transitionInteractor.transition(
                    Edge.create(from = KeyguardState.PRIMARY_BOUNCER, to = KeyguardState.GONE)
                )
            }
        scope.launch { merge(lockscreenToGone, bouncerToGone).collect { onStep(it) } }
    }

    private fun onStep(step: TransitionStep) {
        when (step.transitionState) {
            TransitionState.STARTED -> begin()
            TransitionState.RUNNING -> {
                if (variant == NONE) return // "none", or the effect could not start
                spring.target = step.value.coerceIn(0f, 1f)
                tick()
            }
            TransitionState.FINISHED -> end(immediately = true)
            TransitionState.CANCELED -> {
                // Swipe released early: spring back to the intact lock screen, then clear.
                spring.target = 0f
                finishing = true
                tick()
            }
        }
    }

    private fun begin(): Boolean {
        end(immediately = true)
        val id = LoxyPrefs.getString(context, LoxyKeys.UNLOCK_EFFECT, AKIS)
        if (id == AKIS) {
            // Item 260 (ColorOS "One Take"): the lock screen's own views move, so the system glass on it (its
            // SurfaceFlinger layers follow the views' render nodes) goes along; a shader would leave it behind
            val view = shadeWindowController.windowRootView ?: return false
            if (view.width <= 0 || view.height <= 0) return false
            view.pivotX = view.width / 2f
            view.pivotY = view.height * AKIS_PIVOT_Y
            variant = AKIS
            target = view
            shader = null
            spring.snap(0f)
            finishing = false
            apply(0f)
            return true
        }
        val source = SOURCES[id] ?: return false
        if (LoxyPrefs.getInt(context, LoxyKeys.QUALITY_TIER, 0) >= 3) return false
        val view = shadeWindowController.windowRootView ?: return false
        val s = LoxyFxOverlay.shader(source) ?: return false
        val dp = context.resources.displayMetrics.density
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return false
        val accent = LoxyTheme.accent(context)
        try {
            s.setFloatUniform("uRes", w, h)
            s.setFloatUniform(
                "uOrigin",
                w / 2f,
                if (id == RIPPLE) h * 0.86f else h / 2f,
            )
            s.setFloatUniform("uDp", dp)
            s.setFloatUniform(
                "uAccent",
                Color.red(accent) / 255f,
                Color.green(accent) / 255f,
                Color.blue(accent) / 255f,
            )
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "unlock effect $id: bad uniform", e)
            return false
        }
        variant = id
        shader = s
        target = view
        spring.snap(0f)
        finishing = false
        apply(0f)
        return true
    }

    private fun tick() {
        if (ticking) return
        ticking = true
        lastNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!ticking) return
        val dt =
            if (lastNanos == 0L) 1f / 60f else min(1f / 30f, (frameTimeNanos - lastNanos) / 1e9f)
        lastNanos = frameTimeNanos
        spring.step(dt)
        apply(spring.value.coerceIn(0f, 1f))
        if (spring.settled(0.002f)) {
            ticking = false
            if (finishing && spring.target == 0f) end(immediately = true)
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun apply(p: Float) {
        val v = target ?: return
        if (variant == AKIS) {
            // shrinks towards the clock and rises; AOSP fades the lock screen out meanwhile
            val k = 1f - AKIS_SHRINK * p
            v.scaleX = k
            v.scaleY = k
            v.translationY = -AKIS_RISE * v.height * p
            return
        }
        val s = shader ?: return
        try {
            s.setFloatUniform("uP", p)
            v.setRenderEffect(RenderEffect.createRuntimeShaderEffect(s, "uContent"))
        } catch (e: RuntimeException) {
            Log.w(TAG, "unlock effect $variant failed", e)
            end(immediately = true)
        }
    }

    /** Removes the effect; the keyguard is either gone or fully back at this point. */
    private fun end(immediately: Boolean) {
        if (immediately) {
            ticking = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
        if (variant == AKIS) {
            target?.let {
                it.scaleX = 1f
                it.scaleY = 1f
                it.translationY = 0f
            }
        }
        target?.setRenderEffect(null)
        target = null
        shader = null
        variant = NONE
        finishing = false
    }

    companion object {
        private const val TAG = "LoxyUnlockFx"

        const val NONE = "none"
        /** Item 260: ColorOS "One Take" (the default). */
        const val AKIS = "akis"
        private const val AKIS_SHRINK = 0.14f
        private const val AKIS_RISE = 0.10f
        private const val AKIS_PIVOT_Y = 0.32f
        const val FADE = "fade"
        const val SWIRL = "swirl"
        const val CURTAIN = "curtain"
        const val RIPPLE = "ripple"
        const val MOSAIC = "mosaic"
        const val WAVE = "wave"
        const val IRIS = "iris"
        const val DISSOLVE = "dissolve"
        const val ZOOM_BLUR = "zoom_blur"

        private const val HEAD =
            """
            uniform shader uContent;
            uniform float2 uRes;
            uniform float2 uOrigin;
            uniform float uP;
            uniform float uDp;
            uniform float3 uAccent;
            float hash1(float2 q) { return fract(sin(dot(q, float2(127.1, 311.7))) * 43758.5453); }
            float vnoise(float2 q) {
              float2 i = floor(q);
              float2 f = fract(q);
              float2 u = f * f * (3.0 - 2.0 * f);
              return mix(mix(hash1(i), hash1(i + float2(1.0, 0.0)), u.x),
                         mix(hash1(i + float2(0.0, 1.0)), hash1(i + float2(1.0, 1.0)), u.x), u.y);
            }
            """

        /**
         * Item 260 (ColorOS "One Take"): the lock screen recedes as one layer, shrinking towards the clock (a third
         * of the way down) and rising while it fades. Settings' preview draws this; the lock screen itself moves its
         * views by the same numbers (AKIS_*), so the system glass rides along.
         */
        private const val SRC_AKIS =
            HEAD +
                """
                half4 main(float2 p) {
                  float2 o = float2(uRes.x * 0.5, uRes.y * 0.32);
                  float s = 1.0 - 0.14 * uP;
                  float2 q = o + (p - o + float2(0.0, uRes.y * 0.10 * uP)) / s;
                  return uContent.eval(q) * half(1.0 - smoothstep(0.30, 0.95, uP));
                }
                """

        /** The lock screen shrinks back slightly while it fades. */
        private const val SRC_FADE =
            HEAD +
                """
                half4 main(float2 p) {
                  float s = 1.0 + 0.07 * uP;
                  float2 q = uRes * 0.5 + (p - uRes * 0.5) * s;
                  return uContent.eval(q) * half(1.0 - smoothstep(0.0, 0.85, uP));
                }
                """

        /** A whirlpool turns the lock screen into the centre. */
        private const val SRC_SWIRL =
            HEAD +
                """
                half4 main(float2 p) {
                  float2 d = p - uOrigin;
                  float r = length(d);
                  float R = length(uRes) * 0.62;
                  float t = clamp(1.0 - r / R, 0.0, 1.0);
                  float ang = uP * 4.2 * t * t;
                  float c = cos(ang);
                  float s = sin(ang);
                  float2 q = float2(c * d.x - s * d.y, s * d.x + c * d.y) * (1.0 + 0.7 * uP * t);
                  half4 col = uContent.eval(uOrigin + q);
                  return col * half(1.0 - smoothstep(0.55, 1.0, uP));
                }
                """

        /** Two pleated curtains part to the sides. */
        private const val SRC_CURTAIN =
            HEAD +
                """
                half4 main(float2 p) {
                  float mid = uRes.x * 0.5;
                  float off = uP * mid * 1.08;
                  float side = p.x < mid ? -1.0 : 1.0;
                  float qx = p.x - side * off;
                  float inside = side < 0.0 ? step(qx, mid) : step(mid, qx);
                  float k = abs(qx - mid) / mid;
                  float pleat = 0.9 + 0.1 * sin(qx / (22.0 * uDp) * 3.14159 + uP * 2.0);
                  float shade = mix(1.0, pleat * (1.0 - 0.25 * (1.0 - k)), uP);
                  half4 c = uContent.eval(float2(qx, p.y));
                  return half4(c.rgb * half(shade), c.a) * half(inside);
                }
                """

        /** A water ring spreads from the bottom and the lock screen is gone inside it. */
        private const val SRC_RIPPLE =
            HEAD +
                """
                half4 main(float2 p) {
                  float2 d = p - uOrigin;
                  float r = length(d);
                  float R = uP * length(uRes) * 1.05;
                  float x = (r - R) / (58.0 * uDp);
                  float wave = exp(-x * x) * sin(x * 3.0);
                  float2 dir = r > 0.001 ? d / r : float2(0.0, 0.0);
                  half4 c = uContent.eval(p + dir * wave * 24.0 * uDp * (1.0 - uP));
                  float vis = smoothstep(R - 24.0 * uDp, R + 48.0 * uDp, r);
                  float crest = exp(-x * x) * 0.08 * (1.0 - uP);
                  return half4(c.rgb + half3(crest) * c.a, c.a) * half(vis);
                }
                """

        /** The lock screen breaks into growing tiles that drop out one by one. */
        private const val SRC_MOSAIC =
            HEAD +
                """
                half4 main(float2 p) {
                  float bs = max(1.0, 56.0 * uDp * uP * uP);
                  float2 cell = floor(p / bs);
                  float2 q = bs < 1.5 ? p : (cell + 0.5) * bs;
                  half4 c = uContent.eval(q);
                  float h = hash1(cell);
                  float vis = 1.0 - smoothstep(h * 0.55, h * 0.55 + 0.45, uP);
                  return c * half(vis);
                }
                """

        /** A flag-like wave runs through the lock screen and carries it up. */
        private const val SRC_WAVE =
            HEAD +
                """
                half4 main(float2 p) {
                  float amp = 28.0 * uDp * uP;
                  float2 q = p + float2(sin(p.y / (36.0 * uDp) + uP * 7.0) * amp,
                                        uP * uP * uRes.y * 0.18 + sin(p.x / (60.0 * uDp)) * amp * 0.3);
                  return uContent.eval(q) * half(1.0 - smoothstep(0.45, 1.0, uP));
                }
                """

        /** A round aperture opens from the centre with a light rim. */
        private const val SRC_IRIS =
            HEAD +
                """
                half4 main(float2 p) {
                  float r = length(p - uOrigin);
                  float R = uP * length(uRes) * 0.56;
                  float m = smoothstep(R, R + 22.0 * uDp, r);
                  float x = (r - R - 11.0 * uDp) / (5.0 * uDp);
                  float rim = exp(-x * x) * (1.0 - uP) * step(0.001, uP);
                  half4 c = uContent.eval(p);
                  return half4(c.rgb * half(m) + half3(uAccent) * half(rim * 0.7), max(c.a * half(m), half(rim * 0.7)));
                }
                """

        /** The lock screen burns away in noise with an accent coloured edge. */
        private const val SRC_DISSOLVE =
            HEAD +
                """
                half4 main(float2 p) {
                  float n = vnoise(p / (30.0 * uDp)) * 0.65 + vnoise(p / (9.0 * uDp)) * 0.35;
                  float t = uP * 1.12;
                  float m = smoothstep(t - 0.03, t + 0.03, n);
                  float edge = (1.0 - m) * smoothstep(t - 0.1, t - 0.02, n) * step(0.001, uP);
                  half4 c = uContent.eval(p);
                  half3 rgb = c.rgb * half(m) + half3(uAccent) * half(edge);
                  return half4(rgb, max(c.a * half(m), half(edge)));
                }
                """

        /** The lock screen rushes past the viewer with a radial zoom blur. */
        private const val SRC_ZOOM_BLUR =
            HEAD +
                """
                half4 main(float2 p) {
                  float2 d = (p - uOrigin) / (1.0 + 0.35 * uP);
                  half4 acc = half4(0.0);
                  for (int i = 0; i < 8; i++) {
                    float f = 1.0 - uP * 0.22 * float(i) / 7.0;
                    acc += uContent.eval(uOrigin + d * f);
                  }
                  return acc * half(0.125) * half(1.0 - smoothstep(0.5, 1.0, uP));
                }
                """

        private val SOURCES =
            mapOf(
                AKIS to SRC_AKIS,
                FADE to SRC_FADE,
                SWIRL to SRC_SWIRL,
                CURTAIN to SRC_CURTAIN,
                RIPPLE to SRC_RIPPLE,
                MOSAIC to SRC_MOSAIC,
                WAVE to SRC_WAVE,
                IRIS to SRC_IRIS,
                DISSOLVE to SRC_DISSOLVE,
                ZOOM_BLUR to SRC_ZOOM_BLUR,
            )
    }
}
