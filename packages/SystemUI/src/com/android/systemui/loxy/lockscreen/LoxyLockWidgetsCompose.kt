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

package com.android.systemui.loxy.lockscreen

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.loxy.rememberLoxyString
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import androidx.compose.ui.res.dimensionResource
import com.loxy.common.LoxyCanvasLayout
import com.loxy.common.LoxyCanvasRenderer
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys
import kotlin.math.roundToInt

/**
 * The lock screen widgets ([LoxyKeys.LOCK_WIDGETS], Settings > Kilit ekranı widget'ları) on the
 * Compose lock screen (scene container). The legacy keyguard blueprint hosts the same
 * [LoxyLockWidgetGrid] through [LoxyLockWidgetsSection]; with the scene container that blueprint
 * is not shown, so the clock regions place the grid under the clock themselves.
 */
@Composable
fun LoxyLockWidgetsArea(activityStarter: ActivityStarter, modifier: Modifier = Modifier) {
    val raw by rememberLoxyString(LoxyKeys.LOCK_WIDGETS, "")
    val context = LocalContext.current
    // Nothing configured: no space is taken.
    if (raw.isEmpty() || LoxyLockWidgets.current(context).isEmpty()) return
    AndroidView(
        factory = { ctx -> LoxyLockWidgetGrid(ctx, activityStarter) {} },
        update = { grid -> grid.refresh() },
        modifier =
            // item 224: the same side lines as the notification cards below (not 12 dp next to their 16 dp)
            modifier
                .fillMaxWidth()
                .padding(
                    horizontal = dimensionResource(R.dimen.notification_side_paddings_single),
                    vertical = 8.dp,
                ),
    )
}

/**
 * The lock / AOD editor's widgets at their own cells of the lock canvas
 * (LOXY_KILIT_AOD_DUZENLEYICI.md, [LoxyCanvasWidgets]). The area is the screen between the
 * status bar and the navigation bar, as for the rest of the canvas ([LoxyCanvasView]). Placed
 * above the lock screen layout: each widget takes touches only inside its own frame. The
 * frames stay composed while dozing (only hidden) so a view is never re-parented.
 */
@Composable
fun LoxyCanvasWidgetsArea(activityStarter: ActivityStarter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val controller = remember(context) { LoxyCanvasWidgetController(context, activityStarter) }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.stop() }
    }
    val shown = controller.shown.value
    if (shown.isEmpty()) return
    val awake = controller.awake.value
    val view = LocalView.current
    val area = remember { Rect() }
    val cell = remember { RectF() }
    Layout(
        content = {
            for (s in shown) {
                key(s.frame) {
                    AndroidView(
                        factory = { s.frame },
                        update = { frame ->
                            // item 223: in on the system spring when the lock screen wakes
                            if (awake) LoxyWidgetSpring.show(frame, s.item.element.alpha)
                            else LoxyWidgetSpring.hide(frame)
                        },
                    )
                }
            }
        },
        modifier = modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val insets = view.rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        // Item 120: the canvas starts below the notch, never in it.
        area.set(0, LoxyCanvasRenderer.canvasTop(view), width, height - (insets?.bottom ?: 0))
        // Item 224 (16 Dec): the canvas cells run edge to edge and touch each other; a widget's glass then sat on the
        // screen edge and against its neighbour. At the screen edges it keeps the notification cards' side line, between
        // cells a gutter (half on each side).
        val side = view.resources.getDimensionPixelSize(R.dimen.notification_side_paddings_single)
        val half = 4f * view.resources.displayMetrics.density
        val rects =
            shown.map { s ->
                LoxyCanvasRenderer.cellRect(s.item.element, area, LoxyCanvasLayout.LOCK, cell)
                val l = if (cell.left <= area.left + 0.5f) area.left + side.toFloat() else cell.left + half
                val r = if (cell.right >= area.right - 0.5f) area.right - side.toFloat() else cell.right - half
                Rect(
                    l.roundToInt(),
                    (cell.top + half).roundToInt(),
                    r.roundToInt(),
                    (cell.bottom - half).roundToInt(),
                )
            }
        val placeables =
            measurables.mapIndexed { i, m ->
                val r = rects[i]
                m.measure(Constraints.fixed(r.width().coerceAtLeast(0), r.height().coerceAtLeast(0)))
            }
        layout(width, height) {
            placeables.forEachIndexed { i, p -> p.place(rects[i].left, rects[i].top) }
        }
    }
}
