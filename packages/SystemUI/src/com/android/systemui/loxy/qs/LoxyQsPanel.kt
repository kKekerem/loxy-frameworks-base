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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.service.quicksettings.Tile
import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.brightness.domain.model.GammaBrightness
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.brightness.ui.viewmodel.Drag
import com.android.systemui.common.shared.model.Icon as SysuiIcon
import com.android.systemui.loxy.LoxyIslandBridge
import com.android.systemui.loxy.LoxySysuiKeys
import com.android.systemui.loxy.rememberLoxyBool
import com.android.systemui.loxy.rememberLoxyString
import com.android.systemui.loxy.ui.LoxyColors
import com.android.systemui.loxy.ui.LoxyColumnSlider
import com.android.systemui.loxy.ui.LoxySquircleShape
import com.android.systemui.loxy.ui.loxySpring
import com.android.systemui.loxy.ui.rememberLoxyColors
import com.android.systemui.loxy.ui.rememberLoxyFillAlpha
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.plugins.qs.QSTile
import com.android.systemui.qs.panels.ui.compose.TileListener
import com.android.systemui.qs.panels.ui.compose.infinitegrid.SmallTileContent
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import com.android.systemui.util.policy.PolicyRestriction
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyMaterial
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Loxy panel layout ("control centre" feel):
 * - [LoxySysuiKeys.QS_SLIDER_STYLE] "vertical" (default): brightness and media volume become thick
 *   vertical columns beside the tile modules; "horizontal": the LTD thin brightness slider above.
 * - [LoxySysuiKeys.QS_CONNECTIVITY] (default on): Wi-Fi/Internet, Bluetooth, airplane, hotspot
 *   tiles are lifted out of the grid into one large connectivity module. They stay in the tile
 *   list, so the stock edit mode still adds/removes/reorders them.
 * - [LoxySysuiKeys.QS_MEDIA_SIZE]: size of the media module.
 */
object LoxyQsPanel {
    private const val TAG = "LoxyQsPanel"

    /** Tiles that may form the connectivity module, in display order. */
    private val MODULE_SPECS = listOf("airplane", "internet", "wifi", "cell", "bt", "hotspot")

    @Composable
    fun verticalSliders(): Boolean {
        val style by
            rememberLoxyString(LoxySysuiKeys.QS_SLIDER_STYLE, LoxySysuiKeys.QS_SLIDER_VERTICAL)
        return style != LoxySysuiKeys.QS_SLIDER_HORIZONTAL
    }

    @Composable
    fun mediaStyle(stock: MediaPresentationStyle): MediaPresentationStyle {
        val size by rememberLoxyString(LoxySysuiKeys.QS_MEDIA_SIZE, "large")
        return when (size) {
            "small" -> MediaPresentationStyle.Compact
            "medium" -> MediaPresentationStyle.Compressed
            else -> stock
        }
    }

    /** Splits [tiles] into (connectivity module tiles, remaining grid tiles). */
    fun splitConnectivity(
        tiles: List<TileViewModel>,
        enabled: Boolean,
    ): Pair<List<TileViewModel>, List<TileViewModel>> {
        if (!enabled) return emptyList<TileViewModel>() to tiles
        val picked =
            MODULE_SPECS.mapNotNull { s -> tiles.firstOrNull { it.spec.spec == s } }.take(4)
        val hasNet = picked.any { it.spec.spec == "internet" || it.spec.spec == "wifi" }
        val hasBt = picked.any { it.spec.spec == "bt" }
        if (!hasNet || !hasBt) return emptyList<TileViewModel>() to tiles
        val pickedSpecs = picked.map { it.spec }.toSet()
        return picked to tiles.filterNot { it.spec in pickedSpecs }
    }

    @Composable
    fun connectivityEnabled(): Boolean {
        val on by rememberLoxyBool(LoxySysuiKeys.QS_CONNECTIVITY, true)
        return on
    }

    /**
     * Tile modules on the left, [columns] (fixed width each) on the right with the same height as
     * the modules (clamped). Uses a plain measure pass: the grid may contain lazy layouts, so no
     * intrinsic measurements.
     */
    @Composable
    fun TilesWithColumns(
        tiles: @Composable () -> Unit,
        columns: @Composable () -> Unit,
        columnCount: Int,
        modifier: Modifier = Modifier,
    ) {
        Layout(contents = listOf(tiles, columns), modifier = modifier) { measurables, constraints ->
            val tileMeasurables = measurables[0]
            val columnMeasurables = measurables[1]
            val colW = 64.dp.roundToPx()
            val gap = 10.dp.roundToPx()
            val width =
                if (constraints.hasBoundedWidth) constraints.maxWidth else 400.dp.roundToPx()
            val count = max(columnCount, columnMeasurables.size)
            val columnsWidth = if (columnMeasurables.isEmpty()) 0 else count * (colW + gap)
            val tilesWidth = (width - columnsWidth).coerceAtLeast(0)
            val tilePlaceables =
                tileMeasurables.map {
                    it.measure(
                        Constraints(
                            minWidth = tilesWidth,
                            maxWidth = tilesWidth,
                            minHeight = 0,
                            maxHeight = constraints.maxHeight,
                        )
                    )
                }
            val tilesHeight = tilePlaceables.maxOfOrNull { it.height } ?: 0
            val colH = tilesHeight.coerceIn(176.dp.roundToPx(), 340.dp.roundToPx())
            val colPlaceables = columnMeasurables.map { it.measure(Constraints.fixed(colW, colH)) }
            val height = max(tilesHeight, if (colPlaceables.isEmpty()) 0 else colH)
            layout(width, height) {
                tilePlaceables.forEach { it.placeRelative(0, 0) }
                var x = tilesWidth + gap
                colPlaceables.forEach {
                    it.placeRelative(x, (height - colH) / 2)
                    x += colW + gap
                }
            }
        }
    }

    /** Brightness as a thick column, driven by the stock brightness view model. */
    @Composable
    fun BrightnessColumn(viewModel: BrightnessSliderViewModel, modifier: Modifier = Modifier) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val gamma = viewModel.currentBrightness.value
        val min = viewModel.minBrightness.value
        val maxB = viewModel.maxBrightness.value
        val range = (maxB - min).coerceAtLeast(1)
        val fraction =
            if (gamma == BrightnessSliderViewModel.initialValue.value) 0f
            else ((gamma - min).toFloat() / range).coerceIn(0f, 1f)
        val restriction by
            viewModel.policyRestriction.collectAsStateWithLifecycle(
                initialValue = PolicyRestriction.NoRestriction
            )
        val restricted = restriction as? PolicyRestriction.Restricted
        fun toGamma(f: Float) = GammaBrightness(min + (f * range).roundToInt())
        LoxyColumnSlider(
            value = fraction,
            enabled = restricted == null,
            onDisabledClick = { restricted?.let { viewModel.showPolicyRestrictionDialog(it) } },
            onValueChange = { f ->
                scope.launch { viewModel.onDrag(Drag.Dragging(toGamma(f))) }
                LoxyIslandBridge.onBrightness(context, f)
            },
            onValueChangeFinished = { f ->
                scope.launch { viewModel.onDrag(Drag.Stopped(toGamma(f))) }
                viewModel.emitBrightnessTouchForFalsing()
            },
            contentDescription = context.getString(R.string.accessibility_brightness),
            modifier = modifier,
        ) { tint ->
            Icon(
                painter = painterResource(R.drawable.ic_brightness_full),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(24.dp),
            )
        }
    }

    /** Media volume as a thick column (STREAM_MUSIC, no system volume UI while dragging). */
    @Composable
    fun VolumeColumn(modifier: Modifier = Modifier) {
        val context = LocalContext.current
        val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
        if (audio == null) {
            Box(modifier)
            return
        }
        val stream = AudioManager.STREAM_MUSIC
        val maxV = remember(audio) { audio.getStreamMaxVolume(stream).coerceAtLeast(1) }
        val minV = remember(audio) { audio.getStreamMinVolume(stream).coerceIn(0, maxV - 1) }
        var level by remember(audio) { mutableIntStateOf(audio.getStreamVolume(stream)) }
        DisposableEffect(context, audio) {
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        level = audio.getStreamVolume(stream)
                    }
                }
            val filter =
                IntentFilter("android.media.VOLUME_CHANGED_ACTION").apply {
                    addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
                }
            var registered = false
            try {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                registered = true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to observe volume", e)
            }
            level = audio.getStreamVolume(stream)
            onDispose { if (registered) context.unregisterReceiver(receiver) }
        }
        val span = (maxV - minV).coerceAtLeast(1)
        LoxyColumnSlider(
            value = ((level - minV).toFloat() / span).coerceIn(0f, 1f),
            onValueChange = { f ->
                val v = minV + (f * span).roundToInt()
                if (v != level) {
                    try {
                        audio.setStreamVolume(stream, v, 0)
                        level = v
                    } catch (e: SecurityException) {
                        Log.w(TAG, "Volume change refused", e)
                    }
                }
            },
            onValueChangeFinished = {},
            contentDescription = context.getString(R.string.stream_music),
            modifier = modifier,
        ) { tint ->
            Icon(
                painter = painterResource(R.drawable.ic_volume_media),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(24.dp),
            )
        }
    }

    /** Large connectivity module: 2x2 round toggles with labels in one LTD card. */
    @Composable
    fun ConnectivityModule(
        tiles: List<TileViewModel>,
        listening: () -> Boolean,
        modifier: Modifier = Modifier,
    ) {
        TileListener(tiles, listening)
        val colors = rememberLoxyColors()
        val alpha = rememberLoxyFillAlpha(LoxyMaterial.BUTTON)
        val shape = remember { LoxySquircleShape(LoxyDesign.RADIUS_L.dp) }
        Column(
            verticalArrangement = spacedBy(6.dp),
            modifier =
                modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.card.copy(alpha = alpha))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            tiles.chunked(2).forEach { row ->
                Row(horizontalArrangement = spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { tile -> ConnectivityCell(tile, colors, Modifier.weight(1f)) }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ConnectivityCell(tile: TileViewModel, colors: LoxyColors, modifier: Modifier) {
        val state by produceState(tile.currentState, tile) { tile.state.collect { value = it } }
        val active = state.state == Tile.STATE_ACTIVE
        val unavailable = state.state == Tile.STATE_UNAVAILABLE
        val circle by
            animateColorAsState(
                if (active) colors.accent else colors.cardPressed,
                loxySpring(),
                label = "LoxyConnectivityCircle",
            )
        val iconColor = if (active) colors.onAccent else colors.text1
        val dual = state.handlesSecondaryClick
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                modifier
                    .height(58.dp)
                    .clip(LoxySquircleShape(LoxyDesign.RADIUS_S.dp))
                    .combinedClickable(
                        enabled = !unavailable,
                        onClick = { if (dual) tile.toggleClick() else tile.mainClick(null) },
                        onLongClick = {
                            if (dual) tile.mainClick(null) else tile.settingsClick(null)
                        },
                    ),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).clip(CircleShape).background(circle),
            ) {
                SmallTileContent(
                    iconProvider = { loxyTileIcon(state) },
                    color = if (unavailable) iconColor.copy(alpha = 0.38f) else iconColor,
                    size = { 22.dp },
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = state.label?.toString() ?: "",
                    color = colors.text1,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val secondary = state.secondaryLabel?.toString()
                if (!secondary.isNullOrEmpty()) {
                    Text(
                        text = secondary,
                        color = colors.text2,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    private fun Context.loxyTileIcon(state: QSTile.State): SysuiIcon {
        val qsIcon =
            state.icon
                ?: try {
                    state.iconSupplier?.get()
                } catch (e: RuntimeException) {
                    null
                }
        return qsIcon?.let {
            if (it is QSTileImpl.ResourceIcon) SysuiIcon.Resource(it.resId, null)
            else SysuiIcon.Loaded(it.getDrawable(this), null)
        } ?: SysuiIcon.Resource(R.drawable.ic_error_outline, null)
    }
}
