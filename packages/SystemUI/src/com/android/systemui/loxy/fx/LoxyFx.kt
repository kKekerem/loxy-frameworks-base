/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.fx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Handler
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.loxy.LoxyPrefs
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxySprings
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Damped spring integrated on the frame clock (constitution Madde 24): `x'' = -k (x - target) -
 * 2 zeta sqrt(k) x'`. There is no duration anywhere; a run ends when its springs settle.
 */
class FxSpring(initial: Float, var stiffness: Float, var damping: Float) {
    var value = initial
    var velocity = 0f
    var target = initial

    constructor(initial: Float, preset: FloatArray) : this(initial, preset[0], preset[1])

    fun snap(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    fun step(dt: Float) {
        val c = 2f * damping * sqrt(stiffness)
        val h = dt / SUBSTEPS
        repeat(SUBSTEPS) {
            val a = -stiffness * (value - target) - c * velocity
            velocity += a * h
            value += velocity * h
        }
    }

    fun settled(eps: Float = 0.003f) = abs(value - target) < eps && abs(velocity) < eps * 12f

    private companion object {
        const val SUBSTEPS = 6
    }
}

/**
 * One effect playing on the [LoxyFxView]: an AGSL shader drawn into [bounds], three springs that
 * feed the shader (`uP` main progress, `uFade` alpha, `uAux` variant specific) plus `uScan` (face
 * scanning level), and a [script] that moves the spring targets. The script runs once per frame
 * before the springs step and returns true when the effect is finished.
 *
 * Every shader starts with [LoxyFxShaders.PRELUDE] so all uniforms below always exist.
 */
class FxRun(
    val key: String,
    val variant: String,
    private val shader: RuntimeShader,
    val bounds: RectF,
    val originX: Float,
    val originY: Float,
    val size: Float,
    val color1: Int,
    val color2: Int,
    val script: (FxRun) -> Boolean,
) {
    val paint = Paint().also { it.shader = shader }
    val p = FxSpring(0f, 420f, 0.74f)
    val fade = FxSpring(0f, 900f, 0.85f)
    val aux = FxSpring(0f, 260f, 0.9f)
    val scan = FxSpring(0f, 220f, 1f)
    var phase = 0
    var dirX = 0f
    var dirY = 0f

    /** Set from outside (face auth running): the script keeps the scanning loop alive. */
    var scanning = false

    /** Set from outside (success arrived): the script plays its success phase. */
    var success = false

    /** Set from outside: finish as soon as possible (fade out). */
    var cancelled = false

    private val missing = HashSet<String>()

    /** Applies the speed / bounce of Loxy UI > Motion to every spring of this run. */
    fun tune(context: Context) {
        val speed = LoxyPrefs.getInt(context, LoxyKeys.MOTION_SPEED, LoxySprings.MOTION_SPEED_DEFAULT) / 100f
        val bounce = LoxyPrefs.getInt(context, LoxyKeys.MOTION_BOUNCE, 50)
        for (s in arrayOf(p, fade, aux, scan)) {
            s.stiffness *= speed * speed
            s.damping = (s.damping - (bounce - 50) / 250f).coerceIn(0.35f, 1.2f)
        }
    }

    fun step(dt: Float): Boolean {
        val done = script(this)
        p.step(dt)
        fade.step(dt)
        aux.step(dt)
        scan.step(dt)
        return done
    }

    fun applyUniforms(w: Int, h: Int, density: Float) {
        set("uRes", w.toFloat(), h.toFloat())
        set("uOrigin", originX, originY)
        set("uP", p.value)
        set("uFade", fade.value.coerceIn(0f, 1f))
        set("uAux", aux.value)
        set("uScan", scan.value.coerceIn(0f, 1f))
        set("uSize", size)
        set("uDp", density)
        set("uDir", dirX, dirY)
        set("uC1", *rgba(color1))
        set("uC2", *rgba(color2))
    }

    private fun set(name: String, vararg v: Float) {
        if (name in missing) return
        try {
            shader.setFloatUniform(name, v)
        } catch (e: IllegalArgumentException) {
            missing.add(name) // optimised away by the compiler: nothing to feed
        }
    }

    private fun rgba(c: Int) =
        floatArrayOf(
            Color.red(c) / 255f,
            Color.green(c) / 255f,
            Color.blue(c) / 255f,
            Color.alpha(c) / 255f,
        )

    // ---------------------------------------------------------------- reusable scripts
    companion object {
        /** p 0 -> 1, then fade out once p is (nearly) there. */
        val BURST: (FxRun) -> Boolean = { r ->
            when (r.phase) {
                0 -> {
                    r.fade.target = 1f
                    r.p.target = 1f
                    r.phase = 1
                }
                1 ->
                    if (r.p.value > 0.92f || r.cancelled) {
                        r.fade.stiffness = min(r.fade.stiffness, 160f)
                        r.fade.damping = 1f
                        r.fade.target = 0f
                        r.phase = 2
                    }
            }
            r.phase == 2 && r.fade.value < 0.01f
        }

        /** Like [BURST] but `aux` follows once p passed [auxAt] (second ring, pop, ...). */
        fun chained(auxAt: Float): (FxRun) -> Boolean = { r ->
            when (r.phase) {
                0 -> {
                    r.fade.target = 1f
                    r.p.target = 1f
                    r.phase = 1
                }
                1 ->
                    if (r.p.value > auxAt || r.cancelled) {
                        r.aux.target = 1f
                        r.phase = 2
                    }
                2 ->
                    if (r.aux.value > 0.9f || r.cancelled) {
                        r.fade.stiffness = min(r.fade.stiffness, 160f)
                        r.fade.damping = 1f
                        r.fade.target = 0f
                        r.phase = 3
                    }
            }
            r.phase == 3 && r.fade.value < 0.01f
        }
    }
}

/**
 * Full screen view drawing every running [FxRun] on top of each other. It ticks on the
 * Choreographer only while something runs and reports [onIdle] when the last run ended.
 */
class LoxyFxView(context: Context) : View(context), Choreographer.FrameCallback {
    private val runs = LinkedHashMap<String, FxRun>()
    private var ticking = false
    private var lastNanos = 0L
    private val density = resources.displayMetrics.density
    var onIdle: (() -> Unit)? = null

    fun play(run: FxRun) {
        runs.remove(run.key)
        runs[run.key] = run
        if (!ticking) {
            ticking = true
            lastNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
        invalidate()
    }

    fun find(key: String): FxRun? = runs[key]

    fun hasRuns(): Boolean = runs.isNotEmpty()

    fun clear() {
        runs.clear()
        stopTicking()
        invalidate()
    }

    private fun stopTicking() {
        ticking = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!ticking) return
        val dt =
            if (lastNanos == 0L) 1f / 60f else min(1f / 30f, (frameTimeNanos - lastNanos) / 1e9f)
        lastNanos = frameTimeNanos
        val it = runs.values.iterator()
        while (it.hasNext()) {
            val run = it.next()
            val done =
                try {
                    run.step(dt)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "effect ${run.key}/${run.variant} failed", e)
                    true
                }
            if (done) it.remove()
        }
        invalidate()
        if (runs.isEmpty()) {
            stopTicking()
            onIdle?.invoke()
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onDraw(canvas: Canvas) {
        for (run in runs.values) {
            run.applyUniforms(width, height, density)
            canvas.drawRect(run.bounds, run.paint)
        }
    }

    override fun onDetachedFromWindow() {
        stopTicking()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TAG = "LoxyFxView"
    }
}

/**
 * The trusted, untouchable full screen overlay window the Loxy effects are drawn in (above the
 * shade, the volume panel and the keyguard: TYPE_NAVIGATION_BAR_PANEL, like edge lighting). The
 * window exists only while an effect plays.
 */
@SysUISingleton
class LoxyFxOverlay
@Inject
constructor(private val context: Context, @Main private val mainHandler: Handler) {
    private val windowManager: WindowManager? = context.getSystemService(WindowManager::class.java)
    private var view: LoxyFxView? = null
    private var attached = false

    val density: Float
        get() = context.resources.displayMetrics.density

    /** Current window size (natural size of the default display in its current rotation). */
    fun screenSize(): Pair<Int, Int> {
        val b = windowManager?.currentWindowMetrics?.bounds
        return if (b != null && !b.isEmpty) b.width() to b.height()
        else context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
    }

    /** The top camera cutout (notch or punch hole) in window pixels, or null without one. */
    fun cameraCutout(): android.graphics.Rect? {
        val cutout = windowManager?.currentWindowMetrics?.windowInsets?.displayCutout ?: return null
        return cutout.boundingRectTop.takeUnless { it.isEmpty }
    }

    /** Must be called on the main thread. */
    fun play(run: FxRun) {
        val v =
            view
                ?: LoxyFxView(context).also { created ->
                    created.onIdle = { mainHandler.post { removeIfIdle() } }
                    view = created
                }
        if (!attached) {
            try {
                windowManager?.addView(v, layoutParams()) ?: return
                attached = true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to add the effect window", e)
                return
            }
        }
        v.play(run)
    }

    fun find(key: String): FxRun? = view?.find(key)

    fun clear() {
        view?.clear()
        removeIfIdle()
    }

    private fun removeIfIdle() {
        val v = view ?: return
        if (!attached || v.hasRuns()) return
        try {
            windowManager?.removeViewImmediate(v)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to remove the effect window", e)
        }
        attached = false
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        val lp =
            WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
        lp.privateFlags =
            lp.privateFlags or
                WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS or
                WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION or
                WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
        lp.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.setFitInsetsTypes(0)
        lp.title = "LoxyFx"
        return lp
    }

    companion object {
        private const val TAG = "LoxyFxOverlay"
        const val KEY_FINGERPRINT = "fp"
        const val KEY_FACE = "face"
        const val KEY_BUTTON = "button"

        /** Builds a shader, or null when AGSL is unavailable (the caller then skips the effect). */
        fun shader(source: String): RuntimeShader? =
            try {
                RuntimeShader(source)
            } catch (e: RuntimeException) {
                Log.w(TAG, "shader rejected", e)
                null
            }
    }
}
