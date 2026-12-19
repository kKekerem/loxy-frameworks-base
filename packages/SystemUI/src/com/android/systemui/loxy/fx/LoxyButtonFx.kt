/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.fx

import android.content.Context
import android.graphics.RectF
import android.os.Handler
import android.view.Surface
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.plugins.VolumeDialogController
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.power.shared.model.WakeSleepReason
import com.android.systemui.power.shared.model.WakefulnessState
import com.android.systemui.res.R
import com.android.systemui.volume.Events
import com.loxy.common.LoxyKeys
import javax.inject.Inject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hardware key press effects ([LoxyKeys.BUTTON_ANIM]), drawn on the screen edge next to the key:
 * - power: when the power key wakes the device or puts it to sleep ([PowerInteractor]);
 * - volume up / down: every volume key press that shows the volume panel
 *   ([VolumeDialogController]); the direction comes from the level change, or from the limit
 *   when the level is already at its minimum / maximum.
 *
 * Key positions: the power key is at `physical_power_button_center_screen_location_y` on the
 * right edge (natural orientation), the volume rocker below it (Pixel / emulator skin layout).
 */
@SysUISingleton
class LoxyButtonFx
@Inject
constructor(
    private val context: Context,
    private val overlay: LoxyFxOverlay,
    private val volumeDialogController: VolumeDialogController,
    private val powerInteractor: PowerInteractor,
    @Application private val scope: CoroutineScope,
    @Main private val mainHandler: Handler,
) {
    private var lastStream = -1
    private var lastLevel = -1
    private var levelMin = 0
    private var pendingDir = 0

    private val volumeCallbacks =
        object : VolumeDialogController.Callbacks {
            override fun onShowRequested(reason: Int, keyguardLocked: Boolean, lockTaskModeState: Int) {
                if (reason != Events.SHOW_REASON_VOLUME_CHANGED) return
                val dir =
                    when {
                        pendingDir != 0 -> pendingDir
                        lastLevel >= 0 && lastLevel <= levelMin -> -1
                        else -> 1
                    }
                pendingDir = 0
                play(if (dir > 0) Key.VOLUME_UP else Key.VOLUME_DOWN)
            }

            override fun onStateChanged(state: VolumeDialogController.State) {
                val ss = state.states.get(state.activeStream) ?: return
                if (state.activeStream == lastStream && lastLevel >= 0) {
                    if (ss.level > lastLevel) pendingDir = 1
                    else if (ss.level < lastLevel) pendingDir = -1
                }
                lastStream = state.activeStream
                lastLevel = ss.level
                levelMin = ss.levelMin
            }

            override fun onDismissRequested(reason: Int) {}

            override fun onLayoutDirectionChanged(layoutDirection: Int) {}

            override fun onConfigurationChanged() {}

            override fun onShowVibrateHint() {}

            override fun onShowSilentHint() {}

            override fun onScreenOff() {}

            override fun onShowSafetyWarning(flags: Int) {}

            override fun onAccessibilityModeChanged(showA11yStream: Boolean?) {}

            override fun onCaptionComponentStateChanged(
                isComponentEnabled: Boolean?,
                fromTooltip: Boolean?,
            ) {}

            override fun onCaptionEnabledStateChanged(
                isEnabled: Boolean?,
                checkBeforeSwitch: Boolean?,
            ) {}

            override fun onShowCsdWarning(csdWarning: Int, durationMs: Int) {}

            override fun onVolumeChangedFromKey() {}
        }

    fun start() {
        volumeDialogController.addCallback(volumeCallbacks, mainHandler)
        scope.launch {
            powerInteractor.detailedWakefulnessEvents.collect { w ->
                val waking =
                    w.internalWakefulnessState == WakefulnessState.STARTING_TO_WAKE &&
                        w.lastWakeReason == WakeSleepReason.POWER_BUTTON
                val sleeping =
                    w.internalWakefulnessState == WakefulnessState.STARTING_TO_SLEEP &&
                        w.lastSleepReason == WakeSleepReason.POWER_BUTTON
                if (waking || sleeping) play(Key.POWER)
            }
        }
    }

    private enum class Key(val id: String) {
        POWER("power"),
        VOLUME_UP("vol_up"),
        VOLUME_DOWN("vol_down"),
    }

    private fun play(key: Key) {
        val variant = LoxyPrefs.getString(context, LoxyKeys.BUTTON_ANIM, DEFAULT)
        if (variant == OFF) return
        val runKey = LoxyFxOverlay.KEY_BUTTON + "_" + key.id
        overlay.find(runKey)?.let { running ->
            if (running.variant == variant && !running.cancelled) {
                // Held / repeated key: pulse again from where the springs are, no restart flash.
                running.phase = 0
                if (running.p.value > 0.35f) running.p.snap(0.35f)
                if (variant == RIPPLE || variant == PULSE) running.aux.snap(0f)
                running.fade.target = 1f
                return
            }
        }
        val dp = overlay.density
        val (w, h) = overlay.screenSize()
        val rotation =
            try {
                context.display?.rotation
            } catch (e: UnsupportedOperationException) {
                null
            } ?: Surface.ROTATION_0
        val rotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val naturalH = if (rotated) w else h
        val powerY =
            try {
                context.resources.getDimensionPixelSize(
                    R.dimen.physical_power_button_center_screen_location_y
                ).toFloat()
            } catch (e: android.content.res.Resources.NotFoundException) {
                0f
            }.takeIf { it > 0f } ?: (naturalH * 0.28f)
        // Item 52: the effect comes out at the key's real place — the user's calibration (Loxy UI > Hareket > Tuş
        // konumları), else the device's ro.loxy.key_pos, else the Pixel layout (volume rocker under the power key).
        val pixel =
            when (key) {
                Key.POWER -> powerY / naturalH
                Key.VOLUME_UP -> powerY / naturalH + 0.11f
                Key.VOLUME_DOWN -> powerY / naturalH + 0.19f
            }
        val ny =
            LoxyKeys.keyPos(
                    context.contentResolver,
                    key.id,
                    android.os.SystemProperties.get(LoxyKeys.KEY_POS_PROP, ""),
                    pixel,
                )
                .coerceIn(0.05f, 0.95f)
        // Natural right edge (nx = 1) mapped into the current rotation, plus the inward normal.
        val (ox, oy) = map(1f, ny, rotation, w, h)
        val (ix, iy) = map(0.98f, ny, rotation, w, h)
        val len = max(1f, hypot(ix - ox, iy - oy))
        val half = (if (key == Key.POWER) 30f else 26f) * dp
        val source =
            when (variant) {
                RIPPLE -> LoxyFxShaders.BTN_RIPPLE
                LIQUID_DROP -> LoxyFxShaders.BTN_LIQUID_DROP
                LINE_SWEEP -> LoxyFxShaders.BTN_LINE_SWEEP
                PULSE -> LoxyFxShaders.BTN_PULSE
                SPARK -> LoxyFxShaders.BTN_SPARK
                GLASS -> LoxyFxShaders.BTN_GLASS
                else -> LoxyFxShaders.BTN_EDGE_GLOW
            }
        val shader = LoxyFxOverlay.shader(source) ?: return
        val reach =
            when (variant) {
                LINE_SWEEP -> max(w, h).toFloat()
                RIPPLE -> half * 5f
                SPARK -> 120f * dp
                else -> half * 2.6f
            }
        val bounds =
            RectF(
                max(0f, min(ox, ox + (ix - ox) / len * reach) - reach),
                max(0f, min(oy, oy + (iy - oy) / len * reach) - reach),
                min(w.toFloat(), max(ox, ox + (ix - ox) / len * reach) + reach),
                min(h.toFloat(), max(oy, oy + (iy - oy) / len * reach) + reach),
            )
        val script: (FxRun) -> Boolean =
            when (variant) {
                RIPPLE -> FxRun.chained(0.35f)
                PULSE -> FxRun.chained(0.5f)
                GLASS -> FxRun.chained(0.01f)
                LIQUID_DROP -> DROP
                else -> FxRun.BURST
            }
        // Items 34 / 52: no accent (no blue) in the key effect: white light with a soft neutral second tone.
        val run =
            FxRun(runKey, variant, shader, bounds, ox, oy, half, KEY_LIGHT, KEY_LIGHT_2, script).apply {
                dirX = (ix - ox) / len
                dirY = (iy - oy) / len
                when (variant) {
                    LIQUID_DROP -> p.apply { stiffness = 380f; damping = 0.45f }
                    LINE_SWEEP -> p.apply { stiffness = 110f; damping = 1f }
                    SPARK -> p.apply { stiffness = 140f; damping = 1f }
                    RIPPLE -> {
                        p.apply { stiffness = 130f; damping = 1f }
                        aux.apply { stiffness = 130f; damping = 1f }
                    }
                    PULSE -> {
                        p.apply { stiffness = 520f; damping = 0.55f }
                        aux.apply { stiffness = 180f; damping = 1f }
                    }
                    GLASS -> {
                        p.apply { stiffness = 420f; damping = 0.7f }
                        aux.apply { stiffness = 45f; damping = 1f }
                    }
                    else -> p.apply { stiffness = 300f; damping = 0.8f }
                }
                tune(context)
            }
        overlay.play(run)
    }

    private fun map(nx: Float, ny: Float, rotation: Int, w: Int, h: Int): Pair<Float, Float> =
        when (rotation) {
            Surface.ROTATION_90 -> (ny * w) to ((1f - nx) * h)
            Surface.ROTATION_180 -> ((1f - nx) * w) to ((1f - ny) * h)
            Surface.ROTATION_270 -> ((1f - ny) * w) to (nx * h)
            else -> (nx * w) to (ny * h)
        }

    companion object {
        /** Items 34 / 52: the key effect's light, never the accent. */
        private const val KEY_LIGHT = 0xFFFFFFFF.toInt()
        private const val KEY_LIGHT_2 = 0xFFD8D8DE.toInt()

        const val EDGE_GLOW = "edge_glow" // default
        const val RIPPLE = "ripple"
        const val LIQUID_DROP = "liquid_drop"
        const val LINE_SWEEP = "line_sweep"
        const val PULSE = "pulse"
        const val SPARK = "spark"
        const val GLASS = "glass"
        const val OFF = "off"
        const val DEFAULT = EDGE_GLOW

        /** liquid_drop: the drop swells with a wobble, is pulled back into the edge, then fades. */
        private val DROP: (FxRun) -> Boolean = { r ->
            when (r.phase) {
                0 -> {
                    r.fade.target = 1f
                    r.p.target = 1f
                    r.aux.target = 1f
                    r.phase = 1
                }
                1 ->
                    if ((r.p.value > 0.9f && r.p.settled(0.05f)) || r.cancelled) {
                        r.p.stiffness = 220f
                        r.p.damping = 0.9f
                        r.p.target = 0f
                        r.aux.target = 0f
                        r.phase = 2
                    }
                2 ->
                    if (r.p.value < 0.25f) {
                        r.fade.stiffness = 200f
                        r.fade.damping = 1f
                        r.fade.target = 0f
                        r.phase = 3
                    }
            }
            r.phase == 3 && r.fade.value < 0.01f
        }
    }
}
