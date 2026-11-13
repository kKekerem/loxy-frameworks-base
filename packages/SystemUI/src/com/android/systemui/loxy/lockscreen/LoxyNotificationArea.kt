/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.loxy.lockscreen

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import com.loxy.common.LoxyCanvasLayout
import com.loxy.common.LoxyCanvasStore
import java.util.concurrent.Executors

/**
 * Puts the lock screen notification stack into the notification area of the user's layout
 * (LOXY_KILIT_AOD_DUZENLEYICI.md §3, §9.3). Android's scene layout still decides the frame the
 * stack gets; inside it the stack is padded down to the area's top and up from its bottom, so
 * the notifications show where the editor shows them. Without a document nothing changes.
 */
@Composable
fun LoxyNotificationArea(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    var area by remember { mutableStateOf<LoxyCanvasLayout.Element?>(null) }
    var frameTop by remember { mutableFloatStateOf(0f) }
    var frameBottom by remember { mutableFloatStateOf(0f) }

    DisposableEffect(Unit) {
        val cr = context.contentResolver
        val main = Handler(Looper.getMainLooper())
        fun load() =
            loader.execute {
                val e =
                    LoxyCanvasStore.read(cr).canvas(LoxyCanvasLayout.LOCK).firstOrNull {
                        it.type == LoxyCanvasLayout.NOTIFICATIONS
                    }
                main.post { area = e }
            }
        val observer =
            object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = load()
            }
        cr.registerContentObserver(LoxyCanvasStore.URI, false, observer)
        load()
        onDispose { cr.unregisterContentObserver(observer) }
    }

    val e = area
    var top = 0f
    var bottom = 0f
    if (e != null && frameBottom > frameTop) {
        val insets = view.rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        // Item 120: the canvas starts below the notch, never in it.
        val screenTop = com.loxy.common.LoxyCanvasRenderer.canvasTop(view).toFloat()
        val screenBottom = view.rootView.height - (insets?.bottom ?: 0).toFloat()
        val cellH = (screenBottom - screenTop) / LoxyCanvasLayout.ROWS
        val wantTop = (screenTop + (e.row + e.nudgeY) * cellH).coerceAtLeast(screenTop)
        val wantBottom = wantTop + e.h * cellH
        top = (wantTop - frameTop).coerceAtLeast(0f)
        bottom = (frameBottom - wantBottom).coerceAtLeast(0f)
        if (top + bottom > frameBottom - frameTop) {
            top = 0f
            bottom = 0f
        }
    }
    Box(
        modifier =
            modifier.fillMaxSize().onGloballyPositioned {
                val y = it.positionInWindow().y
                frameTop = y
                frameBottom = y + it.size.height
            }
    ) {
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .padding(
                        top = with(density) { top.toDp() },
                        bottom = with(density) { bottom.toDp() },
                    ),
            content = content,
        )
    }
}

private val loader = Executors.newSingleThreadExecutor()
