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

package com.android.systemui.loxy.qs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.systemui.loxy.rememberLoxyString
import com.loxy.common.LoxyKeys

/**
 * [LoxyKeys.QS_TILE_SHAPE]: "squircle" (default) keeps the stock rounded tiles, "pill" makes every
 * tile a capsule, "circle" additionally makes the icon backgrounds round. Corner sizes larger than
 * half the tile are clamped by Compose, so a large radius yields a capsule.
 */
object LoxyQsTiles {
    const val SHAPE_SQUIRCLE = "squircle"
    const val SHAPE_CIRCLE = "circle"
    const val SHAPE_PILL = "pill"

    private val CAPSULE = 1000.dp

    @Composable
    fun tileCornerRadius(stock: Dp): Dp {
        val shape by rememberLoxyString(LoxyKeys.QS_TILE_SHAPE, SHAPE_SQUIRCLE)
        return if (shape == SHAPE_PILL || shape == SHAPE_CIRCLE) CAPSULE else stock
    }

    @Composable
    fun iconCornerRadius(stock: Dp): Dp {
        val shape by rememberLoxyString(LoxyKeys.QS_TILE_SHAPE, SHAPE_SQUIRCLE)
        return if (shape == SHAPE_CIRCLE) CAPSULE else stock
    }
}
