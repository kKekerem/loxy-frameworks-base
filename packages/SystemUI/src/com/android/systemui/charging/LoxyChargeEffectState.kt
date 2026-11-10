/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.charging

import java.util.concurrent.CopyOnWriteArraySet

/**
 * Whether the Loxy charging animation (LoxyChargingEffectView) is on screen. Its battery level and
 * wattage are drawn over the lock screen, so the lock screen widgets step aside meanwhile
 * (LoxyLockWidgetGrid). Main thread only.
 */
object LoxyChargeEffectState {
    fun interface Listener {
        fun onChargeEffectChanged(active: Boolean)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    @JvmStatic
    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            listeners.forEach { it.onChargeEffectChanged(value) }
        }

    @JvmStatic
    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }
}
