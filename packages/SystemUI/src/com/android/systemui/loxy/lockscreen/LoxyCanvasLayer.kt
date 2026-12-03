/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.loxy.lockscreen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.loxy.common.LoxyCanvasLayout
import com.loxy.common.LoxyCanvasRenderer
import com.loxy.common.LoxyCanvasStore
import com.loxy.common.LoxySquircle
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/**
 * The Loxy lock screen / AOD canvas (LOXY_KILIT_AOD_DUZENLEYICI.md §9.3): draws the elements of
 * the layout document that are not hosted views (date, LED matrix, text, battery, shortcuts)
 * at their grid cells, the lock canvas while the screen is on and the AOD canvas while dozing.
 * The same [LoxyCanvasRenderer] draws the editor's preview.
 */
@Composable
fun LoxyCanvasLayer(modifier: Modifier = Modifier, covered: () -> Boolean = { false }) {
    AndroidView(
        factory = { ctx -> LoxyCanvasView(ctx) },
        modifier = modifier.fillMaxSize(),
        // Item 121g: read here, not in the caller's composition. The update block runs again
        // by itself when the state it read changes; the lock screen around it does not
        // recompose when the PIN pad comes or goes.
        update = { it.setCovered(covered()) },
    )
}

class LoxyCanvasView(context: Context) : View(context) {
    private val renderer = LoxyCanvasRenderer()
    private val state = LoxyCanvasRenderer.State()
    private val main = Handler(Looper.getMainLooper())
    private val area = Rect()
    private var layout: LoxyCanvasLayout? = null
    private var aod = false
    private var ledLoop = false
    /**
     * Loxy (item 121g): the PIN pad (bouncer) covers the lock screen. Its LED matrices pause
     * behind it: each LED frame redrew the whole lock screen window and SurfaceFlinger blurred it
     * again, 10-12 times a second while the PIN was typed.
     */
    private var covered = false
    private var ledStart = 0L
    /**
     * AOD: the LED matrices play for [AOD_LED_MS] after the screen goes to AOD, then hold the
     * frame they reached (like an AOD GIF). Each animated frame recomposites the whole screen on
     * the GPU; a matrix looping at 4 frames/s all night cost battery (12 Nov measurement).
     */
    private var aodLedUntil = 0L
    /** The LED time held while the AOD animation is over; -1 = playing. */
    private var frozenLedTime = -1L

    // AOD charging (LOXY_YAPILACAKLAR_1111.md item 23): a battery with % and W and sparkles
    // falling into it while a charger is plugged in.
    private class Spark(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var life: Float,
        val size: Float,
    )

    private val sparks = ArrayList<Spark>()
    private val sparkRandom = java.util.Random(23)
    /** The AOD charging battery is drawn (AOD, plugged in, effect not off). */
    private var chargeShown = false
    /** The sparkles flow until this uptime, then the battery stays still. */
    private var chargeUntil = 0L
    private var chargeLoop = false
    private var lastChargeFrame = 0L
    private var spawnDebt = 0f
    private var lastWattsRead = 0L
    private var voltageMv = 0
    private val chargeTarget = RectF()
    private var ownBattery = false
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chargeFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chargeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val chargeText =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        }
    private val tmpRect = RectF()

    private val chargeTick =
        object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (!chargeLoop) return
                stepSparks(now)
                invalidate()
                // The flow is over and the last sparkle has gone: hold the battery still.
                if (SystemClock.uptimeMillis() >= chargeUntil && sparks.isEmpty()) {
                    chargeLoop = false
                    return
                }
                Choreographer.getInstance().postFrameCallbackDelayed(this, CHARGE_FRAME_MS)
            }
        }

    private val observer =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = reload()
        }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_SCREEN_OFF -> updateAod()
                    Intent.ACTION_BATTERY_CHANGED -> battery(intent)
                }
                invalidate()
                updateLedLoop()
                updateChargeLoop()
            }
        }

    private val ledTick =
        Choreographer.FrameCallback {
            if (!ledLoop) return@FrameCallback
            if (aod && SystemClock.uptimeMillis() >= aodLedUntil) {
                frozenLedTime = SystemClock.uptimeMillis() - ledStart
                ledLoop = false
                invalidate()
                return@FrameCallback
            }
            invalidate()
            scheduleLed()
        }

    init {
        state.density = resources.displayMetrics.density
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.contentResolver.registerContentObserver(LoxyCanvasStore.URI, false, observer)
        val f =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
        context.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)?.let { battery(it) }
        updateAod()
        reload()
        updateChargeLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        context.contentResolver.unregisterContentObserver(observer)
        context.unregisterReceiver(receiver)
        ledLoop = false
        Choreographer.getInstance().removeFrameCallback(ledTick)
        chargeLoop = false
        Choreographer.getInstance().removeFrameCallback(chargeTick)
        sparks.clear()
    }

    private fun reload() {
        loader.execute {
            val l = LoxyCanvasStore.read(context.contentResolver)
            main.post {
                layout = l
                invalidate()
                updateLedLoop()
                updateChargeLoop()
            }
        }
    }

    private fun updateAod() {
        val pm = context.getSystemService(PowerManager::class.java)
        val now = pm != null && !pm.isInteractive
        if (now != aod || frozenLedTime >= 0 && !now) {
            // Entering AOD starts a new AOD play time; waking up plays freely again.
            frozenLedTime = -1L
            aodLedUntil = SystemClock.uptimeMillis() + AOD_LED_MS
        }
        aod = now
    }

    private fun battery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        state.batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        state.plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val mv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        voltageMv = mv
        val ua =
            context
                .getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        state.watts =
            if (state.plugged && mv > 0 && ua != Int.MIN_VALUE) abs(ua) / 1e6f * mv / 1000f
            else -1f
    }

    /**
     * Item 121g: pauses the LED matrices while the PIN pad covers the lock screen. They go on
     * from their own time when it shows again, as if they had kept playing.
     */
    fun setCovered(c: Boolean) {
        if (c == covered) return
        covered = c
        updateLedLoop(keepTime = true)
    }

    /** The LED matrices animate only when one of the shown canvas has more than one frame. */
    private fun updateLedLoop(keepTime: Boolean = false) {
        val l = layout
        val canvas = if (aod) LoxyCanvasLayout.AOD else LoxyCanvasLayout.LOCK
        val want =
            isAttachedToWindow &&
                !covered &&
                l != null &&
                !(aod && frozenLedTime >= 0) &&
                l.canvas(canvas).any {
                    it.type == LoxyCanvasLayout.LED &&
                        (it.props.optJSONArray("frames")?.length() ?: 0) > 1
                }
        if (want == ledLoop) return
        ledLoop = want
        if (want) {
            if (!keepTime || ledStart == 0L) {
                ledStart = SystemClock.uptimeMillis()
                if (aod) aodLedUntil = ledStart + AOD_LED_MS
            }
            scheduleLed()
        } else {
            Choreographer.getInstance().removeFrameCallback(ledTick)
        }
    }

    private fun scheduleLed() {
        // Loxy (item 121d): wake when a matrix shows its next frame (its own speed: at most 4
        // frames / s on the AOD (§8), 12 awake). A fixed 83 ms tick redrew the whole lock screen
        // ~10 times a second, and SurfaceFlinger composed it twice each time, while the default
        // 4 fps matrices changed 4 times. Once every "loop once" matrix shows its last frame,
        // nothing changes any more: no further tick.
        val delay = nextLedChangeMs() ?: return
        Choreographer.getInstance().postFrameCallbackDelayed(ledTick, delay)
    }

    /** Milliseconds until a LED matrix of the shown canvas changes frame; null if none will. */
    private fun nextLedChangeMs(): Long? {
        val l = layout ?: return null
        val which = if (aod) LoxyCanvasLayout.AOD else LoxyCanvasLayout.LOCK
        val elapsed = SystemClock.uptimeMillis() - ledStart
        var next = Long.MAX_VALUE
        for (e in l.canvas(which)) {
            if (e.type != LoxyCanvasLayout.LED) continue
            val frames = e.props.optJSONArray("frames")?.length() ?: 0
            if (frames <= 1) continue
            // The same clamp and step as LoxyCanvasRenderer.drawLed.
            val fps = e.props.optInt("fps", 4).coerceIn(1, if (aod) 4 else 12).toLong()
            val step = elapsed * fps / 1000L
            if (LoxyCanvasRenderer.LOOP_ONCE == e.props.optString("loop", "") &&
                step >= frames - 1) {
                continue
            }
            // The first millisecond of the next step.
            val at = ((step + 1) * 1000L + fps - 1) / fps
            next = min(next, at - elapsed)
        }
        return if (next == Long.MAX_VALUE) null else next.coerceAtLeast(16L)
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val insets = rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        // Item 120: the canvas starts below the notch, never in it.
        area.set(0, LoxyCanvasRenderer.canvasTop(this), width, height - (insets?.bottom ?: 0))
        state.now = System.currentTimeMillis()
        state.doze = if (aod) 1f else 0f
        state.ledTimeMs =
            if (aod && frozenLedTime >= 0) frozenLedTime else SystemClock.uptimeMillis() - ledStart
        renderer.draw(canvas, l, if (aod) LoxyCanvasLayout.AOD else LoxyCanvasLayout.LOCK, area,
            state)
        if (chargeShown) drawCharging(canvas, l)
    }

    // ------------------------------------------------------------------ AOD charging

    // Loxy 144: no AOD battery in "notch" mode either (unset = "notch"): the island shows it
    private fun chargeAnimOn(): Boolean =
        (Settings.Secure.getString(context.contentResolver, CHARGE_ANIM_KEY) ?: "notch").let {
            it != "off" && it != "notch"
        }

    private fun updateChargeLoop() {
        val show = isAttachedToWindow && aod && state.plugged && layout != null && chargeAnimOn()
        if (show != chargeShown) {
            chargeShown = show
            // Into the AOD, or the charger going in on it: the sparkles flow for a while
            // (like the LED matrices; each frame redraws the whole shade window).
            if (show) chargeUntil = SystemClock.uptimeMillis() + AOD_CHARGE_MS
            invalidate()
        }
        val want = chargeShown && SystemClock.uptimeMillis() < chargeUntil
        if (want == chargeLoop) return
        chargeLoop = want
        if (want) {
            lastChargeFrame = 0L
            spawnDebt = 0f
            Choreographer.getInstance().postFrameCallback(chargeTick)
        } else if (!chargeShown) {
            Choreographer.getInstance().removeFrameCallback(chargeTick)
            sparks.clear()
        }
    }

    /**
     * Where the sparkles go: the user's own AOD battery element, or a battery of ours in the
     * largest free band of rows over the middle columns (never on top of an element).
     */
    private fun placeBattery(l: LoxyCanvasLayout) {
        val elements = l.canvas(LoxyCanvasLayout.AOD)
        val own = elements.firstOrNull { it.type == LoxyCanvasLayout.BATTERY }
        if (own != null) {
            LoxyCanvasRenderer.cellRect(own, area, LoxyCanvasLayout.AOD, chargeTarget)
            ownBattery = false
            return
        }
        ownBattery = true
        val rows = LoxyCanvasLayout.ROWS
        val busy = BooleanArray(rows)
        val midL = LoxyCanvasLayout.COLS / 2 - 1
        val midR = LoxyCanvasLayout.COLS / 2 + 1
        for (e in elements) {
            if (e.col + e.w <= midL || e.col >= midR) continue
            for (r in e.row until minOf(rows, e.row + e.h)) if (r >= 0) busy[r] = true
        }
        var bestStart = -1
        var bestLen = 0
        var r = 0
        while (r < rows) {
            if (busy[r]) {
                r++
                continue
            }
            val start = r
            while (r < rows && !busy[r]) r++
            // Prefer the lower band on a tie: the battery sits nearer the charging port.
            if (r - start >= bestLen) {
                bestLen = r - start
                bestStart = start
            }
        }
        val cellH = area.height() / rows.toFloat()
        if (bestLen == 0) {
            chargeTarget.set(area.left.toFloat(), area.exactCenterY() - cellH,
                area.right.toFloat(), area.exactCenterY() + cellH)
        } else {
            chargeTarget.set(area.left.toFloat(), area.top + bestStart * cellH,
                area.right.toFloat(), area.top + (bestStart + bestLen) * cellH)
        }
    }

    private fun stepSparks(now: Long) {
        val dt = if (lastChargeFrame == 0L) 1f / 20f else min(0.1f, (now - lastChargeFrame) / 1e9f)
        lastChargeFrame = now
        val d = state.density
        // Live charging power, once a second.
        val wall = SystemClock.uptimeMillis()
        if (wall - lastWattsRead > 1000L && voltageMv > 0) {
            lastWattsRead = wall
            val ua =
                context
                    .getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
            if (ua != Int.MIN_VALUE) state.watts = abs(ua) / 1e6f * voltageMv / 1000f
        }
        val tx = chargeTarget.centerX()
        val ty = chargeTarget.centerY()
        if (width > 0 && chargeTarget.height() > 0f && wall < chargeUntil) {
            spawnDebt += dt * SPARKS_PER_SECOND
            while (spawnDebt >= 1f && sparks.size < MAX_SPARKS) {
                spawnDebt -= 1f
                sparks.add(
                    Spark(
                        x = area.left + sparkRandom.nextFloat() * area.width(),
                        y = area.top + sparkRandom.nextFloat() * 40f * d,
                        vx = (sparkRandom.nextFloat() - 0.5f) * 30f * d,
                        vy = (20f + sparkRandom.nextFloat() * 40f) * d,
                        life = 1f,
                        size = (1.2f + sparkRandom.nextFloat() * 2f) * d,
                    )
                )
            }
            if (spawnDebt > 1f) spawnDebt = 1f
        }
        val it = sparks.iterator()
        while (it.hasNext()) {
            val p = it.next()
            // A soft spring towards the battery: they fall, then gather into it.
            val ax = (tx - p.x) * 2.2f - p.vx * 1.6f
            val ay = (ty - p.y) * 2.2f - p.vy * 1.6f
            p.vx += ax * dt
            p.vy += ay * dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            if (kotlin.math.hypot(tx - p.x, ty - p.y) < 24f * d) p.life -= dt * 2.5f
            p.life -= dt * 0.15f
            if (p.life <= 0f) it.remove()
        }
    }

    private fun drawCharging(c: Canvas, l: LoxyCanvasLayout) {
        placeBattery(l)
        val d = state.density
        val green = Color.rgb(48, 209, 88)
        for (p in sparks) {
            val a = p.life.coerceIn(0f, 1f)
            sparkPaint.color = withAlpha(green, (90 * a).toInt())
            c.drawCircle(p.x, p.y, p.size * 2.2f, sparkPaint)
            sparkPaint.color = withAlpha(Color.WHITE, (230 * a).toInt())
            c.drawCircle(p.x, p.y, p.size * 0.6f, sparkPaint)
        }
        if (!ownBattery) return
        // A few pixels of drift each minute, so the battery does not burn in overnight.
        val minute = (System.currentTimeMillis() / 60_000L).toInt()
        val shiftX = ((minute * 7) % 9 - 4) * d
        val shiftY = ((minute * 5) % 9 - 4) * d
        // Battery block: body 120 dp + two text lines; shrinks to fit the free band.
        val blockH = 184f * d
        val scale = (chargeTarget.height() * 0.9f / blockH).coerceIn(0.45f, 1f)
        val bw = 64f * d * scale
        val bh = 120f * d * scale
        val cx = chargeTarget.centerX() + shiftX
        val top = chargeTarget.centerY() - blockH * scale / 2f + shiftY
        tmpRect.set(cx - bw / 2f, top, cx + bw / 2f, top + bh)
        chargeStroke.strokeWidth = 2.5f * d * scale
        chargeStroke.color = withAlpha(Color.WHITE, 200)
        c.drawPath(LoxySquircle.rect(tmpRect, 14f * d * scale, LoxySquircle.N_CARD), chargeStroke)
        val pad = 6f * d * scale
        val level = state.batteryPct.coerceIn(0, 100)
        val innerTop = tmpRect.bottom - pad - (tmpRect.height() - 2 * pad) * level / 100f
        chargeFill.color = withAlpha(green, 210)
        val inner = RectF(tmpRect.left + pad, innerTop, tmpRect.right - pad, tmpRect.bottom - pad)
        if (inner.height() > 0f) {
            c.drawPath(LoxySquircle.rect(inner, 8f * d * scale, LoxySquircle.N_CARD), chargeFill)
        }
        chargeText.color = withAlpha(Color.WHITE, 235)
        chargeText.textSize = 22f * d * scale
        if (state.batteryPct >= 0) {
            c.drawText("%" + state.batteryPct, cx, tmpRect.bottom + 34f * d * scale, chargeText)
        }
        if (state.watts >= 0.5f) {
            chargeText.textSize = 15f * d * scale
            c.drawText(String.format(java.util.Locale.getDefault(), "%.1f W", state.watts), cx,
                tmpRect.bottom + 58f * d * scale, chargeText)
        }
    }

    private fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    companion object {
        private val loader = Executors.newSingleThreadExecutor()
        /** How long the LED matrices animate after the screen goes to AOD. */
        private const val AOD_LED_MS = 10_000L
        /** AOD charging sparkles: 15 frames / s for [AOD_CHARGE_MS], only while plugged in. */
        private const val CHARGE_FRAME_MS = 66L
        private const val AOD_CHARGE_MS = 12_000L
        private const val SPARKS_PER_SECOND = 9f
        private const val MAX_SPARKS = 60
        private const val CHARGE_ANIM_KEY = "loxy_charge_anim"
    }
}
