/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.keyguard.dagger

import android.content.Context
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockMessageBuffers
import com.android.systemui.plugins.keyguard.ui.clocks.ClockMetadata
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPickerConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockProvider
import com.android.systemui.plugins.keyguard.ui.clocks.ClockSettings
import com.loxy.clocks.LoxyClockProvider
import com.loxy.clocks.LoxyClockStyle

/**
 * ClockRegistry's default provider on Loxy: the AOSP clock plus the Loxy clocks (LoxyClocksLib),
 * so the clock chosen in Settings (lock_screen_custom_clock_face) is available from the first
 * frame and never disappears with a plugin reload.
 */
class LoxyBuiltInClockProvider(context: Context, private val aosp: ClockProvider) : ClockProvider {
    private val loxy = LoxyClockProvider().apply { onCreate(context, context) }

    override fun initialize(buffers: ClockMessageBuffers?) {
        aosp.initialize(buffers)
        loxy.initialize(buffers)
    }

    override fun getClocks(): List<ClockMetadata> = aosp.getClocks() + loxy.getClocks()

    override fun createClock(ctx: Context, settings: ClockSettings): ClockController? =
        if (isLoxy(settings)) loxy.createClock(ctx, settings) else aosp.createClock(ctx, settings)

    override fun getClockPickerConfig(settings: ClockSettings): ClockPickerConfig =
        if (isLoxy(settings)) loxy.getClockPickerConfig(settings)
        else aosp.getClockPickerConfig(settings)

    private fun isLoxy(settings: ClockSettings) = LoxyClockStyle.fromId(settings.clockId) != null
}
