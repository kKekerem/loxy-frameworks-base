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

import android.service.quicksettings.Tile
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.systemui.loxy.rememberLoxyString
import com.android.systemui.loxy.ui.LoxySquircleShape
import com.android.systemui.loxy.ui.rememberLoxyColors
import com.android.systemui.loxy.ui.rememberLoxyFillAlpha
import com.android.systemui.qs.panels.ui.compose.infinitegrid.TileColors
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import com.loxy.common.LoxySquircle

/**
 * Loxy Tasarım Dili for Quick Settings tiles: G2 squircle tiles with the `m` radius, accent fill
 * when active, neutral LTD card (material [LoxyMaterial.BUTTON]) otherwise.
 *
 * [LoxyKeys.QS_TILE_SHAPE]: "squircle" (default), "pill" (capsule tiles), "circle" (capsule tiles
 * with round icon backgrounds).
 */
object LoxyQsTiles {
    const val SHAPE_SQUIRCLE = "squircle"
    const val SHAPE_CIRCLE = "circle"
    const val SHAPE_PILL = "pill"
    const val SHAPE_ROUNDED = "rounded"
    /** Item 141: round small controls, capsule wide controls, round icon wells (default). */
    const val SHAPE_IOS = "ios"

    private val CAPSULE = 1000.dp

    @Composable
    fun tileCornerRadius(@Suppress("UNUSED_PARAMETER") stock: Dp): Dp {
        val shape by rememberLoxyString(LoxyKeys.QS_TILE_SHAPE, SHAPE_IOS)
        return when (shape) {
            SHAPE_PILL, SHAPE_CIRCLE, SHAPE_IOS -> CAPSULE
            SHAPE_ROUNDED -> 16.dp
            else -> LoxyDesign.RADIUS_M.dp
        }
    }

    @Composable
    fun iconCornerRadius(@Suppress("UNUSED_PARAMETER") stock: Dp): Dp {
        val shape by rememberLoxyString(LoxyKeys.QS_TILE_SHAPE, SHAPE_IOS)
        return when (shape) {
            SHAPE_CIRCLE, SHAPE_IOS -> CAPSULE
            SHAPE_ROUNDED -> 12.dp
            else -> LoxyDesign.RADIUS_S.dp
        }
    }

    /** Squircle with an animatable corner (the stock tiles animate their radius). */
    @JvmStatic
    fun shape(corner: CornerSize): CornerBasedShape = LoxySquircleShape(corner, LoxySquircle.N_TILE)

    /**
     * Expandable launch transitions only understand rounded rectangles. The squircle is drawn by
     * clipping, so the controller gets a rounded rect that fully covers it (smaller radius).
     */
    @JvmStatic
    fun transitionShape(shape: Shape): Shape {
        if (shape !is LoxySquircleShape) return shape
        val corner = shape.topStart
        return RoundedCornerShape(
            object : CornerSize {
                override fun toPx(shapeSize: Size, density: Density): Float =
                    corner.toPx(shapeSize, density) * 0.6f
            }
        )
    }

    /**
     * LTD colours for a tile. [stock] is what AOSP computed (kept for unavailable tiles so the
     * disabled look stays recognisable).
     */
    @Composable
    fun tileColors(
        stock: TileColors,
        visualState: Int,
        dualTarget: Boolean,
        spec: String? = null,
    ): TileColors {
        val c = rememberLoxyColors()
        // Item 141: the control's own colour when on; white / yellow controls get a dark glyph.
        val on = activeColor(spec) ?: c.accent
        val ink = if (on == WHITE || on == YELLOW) Color(0xE6000000) else c.onAccent
        // Glass tiles on the transparent panel (11 Nov); the accent only marks "on".
        val card = c.glass
        return when (visualState) {
            Tile.STATE_ACTIVE ->
                if (dualTarget) {
                    TileColors(
                        background = Color.Transparent,
                        iconBackground = on,
                        label = c.text1,
                        secondaryLabel = c.text2,
                        icon = ink,
                    )
                } else {
                    TileColors(
                        background = on,
                        iconBackground = on,
                        label = ink,
                        secondaryLabel = ink.copy(alpha = 0.78f),
                        icon = ink,
                    )
                }
            Tile.STATE_INACTIVE ->
                TileColors(
                    // Item 141: the glass is drawn behind the tile (loxyTileGlass)
                    background = Color.Transparent,
                    iconBackground = if (dualTarget) c.glassPressed else Color.Transparent,
                    label = c.text1,
                    secondaryLabel = c.text2,
                    icon = c.text1,
                )
            else -> stock
        }
    }

    private val BLUE = Color(0xFF0A84FF)
    private val GREEN = Color(0xFF30D158)
    private val INDIGO = Color(0xFF5E5CE6)
    private val ORANGE = Color(0xFFFF9F0A)
    private val YELLOW = Color(0xFFFFD60A)
    private val RED = Color(0xFFFF453A)
    private val WHITE = Color(0xFFFFFFFF)

    /** Item 141: colour of an active control by its tile spec (null = the user's accent). */
    fun activeColor(spec: String?): Color? =
        when (spec) {
            "internet", "wifi", "bt", "location", "cast", "nfc", "qr_code_scanner" -> BLUE
            "hotspot", "cell", "mobile_data", "saver" -> GREEN
            "dnd", "modes", "priority_modes" -> INDIGO
            "airplane", "night", "alarm", "timer", "onehanded" -> ORANGE
            "battery" -> YELLOW
            "flashlight", "dark", "color_inversion", "inversion" -> WHITE
            "screenrecord", "rotation", "mictoggle", "cameratoggle" -> RED
            else -> null
        }
}
