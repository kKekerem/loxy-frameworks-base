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

package com.android.systemui.loxy.statusbar

import android.graphics.Rect
import android.net.TrafficStats
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.android.systemui.loxy.rememberLoxyBool
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import com.loxy.common.LoxyKeys
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val SAMPLE_INTERVAL_MS = 1500L
private const val MIN_VISIBLE_BYTES_PER_SECOND = 1024L

/** Download/upload rate in bytes per second, or null while idle. */
private data class NetRate(val down: Long, val up: Long)

/**
 * Compact two line network speed meter ([LoxyKeys.SB_NET_SPEED]). Samples [TrafficStats] every
 * 1.5 s while the screen is interactive and hides itself below 1 KB/s.
 */
@Composable
fun LoxyNetSpeed(isDarkProvider: () -> IsAreaDark, modifier: Modifier = Modifier) {
    val enabled by rememberLoxyBool(LoxyKeys.SB_NET_SPEED, false)
    if (!enabled) return

    val context = LocalContext.current
    var rate by remember { mutableStateOf<NetRate?>(null) }

    LaunchedEffect(Unit) {
        val power = context.getSystemService(PowerManager::class.java)
        var lastRx = -1L
        var lastTx = -1L
        var lastTime = 0L
        while (isActive) {
            if (power == null || power.isInteractive) {
                val sample =
                    withContext(Dispatchers.IO) {
                        longArrayOf(TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes())
                    }
                val now = SystemClock.elapsedRealtime()
                val rx = sample[0]
                val tx = sample[1]
                val unsupported = TrafficStats.UNSUPPORTED.toLong()
                if (rx == unsupported || tx == unsupported) {
                    rate = null
                } else {
                    if (lastRx >= 0 && now > lastTime) {
                        val seconds = (now - lastTime) / 1000f
                        val down = ((rx - lastRx).coerceAtLeast(0) / seconds).toLong()
                        val up = ((tx - lastTx).coerceAtLeast(0) / seconds).toLong()
                        rate =
                            if (maxOf(down, up) < MIN_VISIBLE_BYTES_PER_SECOND) null
                            else NetRate(down, up)
                    }
                    lastRx = rx
                    lastTx = tx
                    lastTime = now
                }
            } else {
                // Screen off: forget the baseline so the first sample after wake isn't a spike.
                lastRx = -1L
                rate = null
            }
            delay(SAMPLE_INTERVAL_MS)
        }
    }

    val current = rate ?: return
    var bounds by remember { mutableStateOf(Rect()) }
    val color = if (isDarkProvider().isDarkTheme(bounds)) Color.White else Color.Black
    val style =
        TextStyle(
            color = color,
            fontSize = 8.5.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum",
        )
    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.End,
        modifier =
            modifier.onLayoutRectChanged { relativeLayoutBounds ->
                bounds =
                    with(relativeLayoutBounds.boundsInScreen) { Rect(left, top, right, bottom) }
            },
    ) {
        BasicText(text = "↓ " + formatRate(current.down), style = style, maxLines = 1)
        BasicText(text = "↑ " + formatRate(current.up), style = style, maxLines = 1)
    }
}

private fun formatRate(bytesPerSecond: Long): String {
    val kb = bytesPerSecond / 1024f
    return when {
        kb < 1f -> "0 K/s"
        kb < 100f -> String.format(Locale.ROOT, "%.1f K/s", kb)
        kb < 1024f -> String.format(Locale.ROOT, "%.0f K/s", kb)
        kb < 1024f * 100f -> String.format(Locale.ROOT, "%.1f M/s", kb / 1024f)
        else -> String.format(Locale.ROOT, "%.0f M/s", kb / 1024f)
    }
}
