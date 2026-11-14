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

package com.android.systemui.loxy.perf

import android.content.Context
import android.os.IPowerManager
import android.os.ServiceManager
import android.os.SystemClock
import android.util.Log

/**
 * Loxy (item 121b): the power HAL's INTERACTION boost for SystemUI animations that no finger
 * drives.
 *
 * A touch makes PowerManagerService send INTERACTION (begonia power HAL: A55 floor 1275 MHz, A76
 * floor 1619 MHz, top-app schedtune 40, uclamp min 50, GPU 806 MHz). Animations without a touch
 * got nothing: the shade closing by itself, the fingerprint unlock, the screen-on lock screen,
 * programmatic expand. Their first frames ran on the A55 cores or on the A76 cores at their
 * lowest clocks and took 50-170 ms instead of 25-70 ms.
 */
object LoxyPerfBoost {
    private const val TAG = "LoxyPerfBoost"

    /** android.hardware.power.Boost.INTERACTION */
    private const val BOOST_INTERACTION = 0

    /** Back-to-back transitions (a scene change and its lock screen transition) ask once. */
    private const val MIN_GAP_MS = 150L

    @Volatile private var lastUptimeMs = -MIN_GAP_MS
    @Volatile private var power: IPowerManager? = null

    /** Asks for the interaction boost for [durationMs]; cheap (oneway binder call). */
    @JvmStatic
    fun interaction(durationMs: Int) {
        val now = SystemClock.uptimeMillis()
        if (now - lastUptimeMs < MIN_GAP_MS) return
        lastUptimeMs = now
        try {
            val pm =
                power
                    ?: IPowerManager.Stub.asInterface(
                            ServiceManager.getService(Context.POWER_SERVICE)
                        )
                        .also { power = it }
            pm?.setPowerBoost(BOOST_INTERACTION, durationMs.coerceIn(100, 2000))
        } catch (e: Exception) {
            Log.w(TAG, "setPowerBoost failed", e)
        }
    }
}
