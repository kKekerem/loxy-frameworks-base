/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.systemui.loxy.qs.LoxyQsPanel
import com.android.systemui.qs.panels.ui.viewmodel.TileGridViewModel

/**
 * Displays a grid of tiles with an optional reveal animation.
 *
 * @param enableRevealEffect If `true`, the tiles will animate using the reveal animation.
 */
@Composable
fun ContentScope.TileGrid(
    viewModel: TileGridViewModel,
    modifier: Modifier = Modifier,
    listening: () -> Boolean = { true },
    enableRevealEffect: Boolean = false,
) {
    val gridLayout = viewModel.gridLayout
    val allTiles = viewModel.tileViewModels
    // Loxy: connectivity tiles form one large module above the grid (still editable as tiles).
    val (moduleTiles, tiles) =
        LoxyQsPanel.splitConnectivity(allTiles, LoxyQsPanel.connectivityEnabled())
    if (moduleTiles.isEmpty()) {
        with(gridLayout) {
            TileGrid(
                tiles = tiles,
                modifier = modifier,
                listening = listening,
                enableRevealEffect = enableRevealEffect,
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LoxyQsPanel.ConnectivityModule(tiles = moduleTiles, listening = listening)
        with(gridLayout) {
            TileGrid(
                tiles = tiles,
                modifier = modifier,
                listening = listening,
                enableRevealEffect = enableRevealEffect,
            )
        }
    }
}
