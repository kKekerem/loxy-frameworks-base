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

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.loxy.rememberLoxyString
import com.android.systemui.plugins.ActivityStarter
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys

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
            modifier.fillMaxWidth().padding(horizontal = LoxyDesign.PAGE_MARGIN.dp, vertical = 8.dp),
    )
}
