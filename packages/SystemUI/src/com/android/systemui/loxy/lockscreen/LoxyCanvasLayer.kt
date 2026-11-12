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
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The Loxy lock screen / AOD canvas (LOXY_KILIT_AOD_DUZENLEYICI.md §9.3): draws the elements of
 * the layout document that are not hosted views (date, LED matrix, text, battery, shortcuts)
 * at their grid cells, the lock canvas while the screen is on and the AOD canvas while dozing.
 * The same [LoxyCanvasRenderer] draws the editor's preview.
 */
@Composable
fun LoxyCanvasLayer(modifier: Modifier = Modifier) {
    AndroidView(factory = { ctx -> LoxyCanvasView(ctx) }, modifier = modifier.fillMaxSize())
}

class LoxyCanvasView(context: Context) : View(context) {
    private val renderer = LoxyCanvasRenderer()
    private val state = LoxyCanvasRenderer.State()
    private val main = Handler(Looper.getMainLooper())
    private val area = Rect()
    private var layout: LoxyCanvasLayout? = null
    private var aod = false
    private var ledLoop = false
    private var ledStart = 0L
    /**
     * AOD: the LED matrices play for [AOD_LED_MS] after the screen goes to AOD, then hold the
     * frame they reached (like an AOD GIF). Each animated frame recomposites the whole screen on
     * the GPU; a matrix looping at 4 frames/s all night cost battery (12 Nov measurement).
     */
    private var aodLedUntil = 0L
    /** The LED time held while the AOD animation is over; -1 = playing. */
    private var frozenLedTime = -1L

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
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        context.contentResolver.unregisterContentObserver(observer)
        context.unregisterReceiver(receiver)
        ledLoop = false
        Choreographer.getInstance().removeFrameCallback(ledTick)
    }

    private fun reload() {
        loader.execute {
            val l = LoxyCanvasStore.read(context.contentResolver)
            main.post {
                layout = l
                invalidate()
                updateLedLoop()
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
        val ua =
            context
                .getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        state.watts =
            if (state.plugged && mv > 0 && ua != Int.MIN_VALUE) abs(ua) / 1e6f * mv / 1000f
            else -1f
    }

    /** The LED matrices animate only when one of the shown canvas has more than one frame. */
    private fun updateLedLoop() {
        val l = layout
        val canvas = if (aod) LoxyCanvasLayout.AOD else LoxyCanvasLayout.LOCK
        val want =
            isAttachedToWindow &&
                l != null &&
                !(aod && frozenLedTime >= 0) &&
                l.canvas(canvas).any {
                    it.type == LoxyCanvasLayout.LED &&
                        (it.props.optJSONArray("frames")?.length() ?: 0) > 1
                }
        if (want == ledLoop) return
        ledLoop = want
        if (want) {
            ledStart = SystemClock.uptimeMillis()
            if (aod) aodLedUntil = ledStart + AOD_LED_MS
            scheduleLed()
        } else {
            Choreographer.getInstance().removeFrameCallback(ledTick)
        }
    }

    private fun scheduleLed() {
        // AOD: at most 4 frames / s (§8); awake: the matrices' own speed, at most 12.
        val delay = if (aod) 250L else 83L
        Choreographer.getInstance().postFrameCallbackDelayed(ledTick, delay)
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val insets = rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        area.set(0, insets?.top ?: 0, width, height - (insets?.bottom ?: 0))
        state.now = System.currentTimeMillis()
        state.doze = if (aod) 1f else 0f
        state.ledTimeMs =
            if (aod && frozenLedTime >= 0) frozenLedTime else SystemClock.uptimeMillis() - ledStart
        renderer.draw(canvas, l, if (aod) LoxyCanvasLayout.AOD else LoxyCanvasLayout.LOCK, area,
            state)
    }

    companion object {
        private val loader = Executors.newSingleThreadExecutor()
        /** How long the LED matrices animate after the screen goes to AOD. */
        private const val AOD_LED_MS = 10_000L
    }
}
