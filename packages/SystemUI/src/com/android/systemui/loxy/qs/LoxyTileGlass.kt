/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.qs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.Dp
import com.android.systemui.loxy.rememberLoxyInt
import com.loxy.common.LoxyGlass
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxySquircle
import kotlin.math.abs
import kotlin.math.min

/**
 * Items 141 / 149 (3 Dec 2026): every Control Center control sits on Loxy liquid glass ([LoxyGlass.LIQUID]), drawn
 * behind the tile; the tile's own background stays transparent while it is off and takes the control's colour
 * when it is on (see [LoxyQsTiles.tileColors]). The glass follows the user's transparency slider, "reduce
 * transparency" and the GPU quality tier, and is rebuilt only when one of those or the tile size changes.
 */
@Composable
fun Modifier.loxyTileGlass(circle: Boolean, radius: Dp): Modifier {
    val context = LocalContext.current
    val density = LocalDensity.current
    val transparency by rememberLoxyInt(LoxyKeys.GLASS_TRANSPARENCY, LoxyGlass.TRANSPARENCY_DEFAULT)
    val reduce by rememberLoxyInt(LoxyKeys.REDUCE_TRANSPARENCY, 0)
    val tier by rememberLoxyInt(LoxyKeys.QUALITY_TIER, 0)
    val dark = LoxyGlass.isDark(context)
    val holder =
        remember(transparency, reduce, tier, dark) {
            GlassHolder(
                LoxyGlass.GlassDrawable(
                    LoxyGlass.style(LoxyGlass.LIQUID, dark, transparency, reduce != 0, tier),
                    density.density,
                ).apply { setShadowEnabled(false) }
            )
        }
    val radiusPx = with(density) { radius.toPx() }
    return this.drawBehind {
        val w = size.width
        val h = size.height
        if (w < 1f || h < 1f) return@drawBehind
        holder.layout(w, h, circle && abs(w - h) < 0.12f * h, radiusPx)
        drawIntoCanvas { holder.glass.draw(it.nativeCanvas) }
    }
}

private class GlassHolder(val glass: LoxyGlass.GlassDrawable) {
    private var lastW = -1f
    private var lastH = -1f
    private var lastCircle = false
    private var lastRadius = -1f

    fun layout(w: Float, h: Float, circle: Boolean, radius: Float) {
        if (w == lastW && h == lastH && circle == lastCircle && radius == lastRadius) return
        lastW = w
        lastH = h
        lastCircle = circle
        lastRadius = radius
        if (circle) glass.setCircle()
        else glass.setRounded(min(radius, min(w, h) / 2f), LoxySquircle.N_TILE, LoxySquircle.CORNER_ALL)
        glass.setBounds(0, 0, w.toInt(), h.toInt())
    }
}

/** 215e-6c (16 Dec): the Loxy UI glass place of the Control Center (com.android.internal.loxy.LoxyMaterial.PLACES). */
private const val CC_GLASS_PLACE = "denetim_merkezi"

/** Whether the Control Center place is glass (read once per tile composition; Loxy UI changes recompose the panel). */
@Composable
fun rememberLoxyTileSystemGlass(): Boolean {
    val context = LocalContext.current
    return remember { com.android.internal.loxy.LoxyMaterial.Surface.isGlass(context, CC_GLASS_PLACE) }
}

/**
 * 215e-6c: THE system glass behind a tile's content — a real View in the Control Center place (lens, the real
 * backdrop every frame, the edge strip), shaped like the tile (a circle for round icon tiles). Compose has no
 * per-node glass flag, so the tile carries a plain View for it.
 */
@Composable
fun LoxyTileSystemGlass(circle: Boolean, radius: Dp, modifier: Modifier = Modifier) {
    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    AndroidView(
        factory = { ctx -> TileGlassView(ctx).apply { setLoxyGlassPlace(CC_GLASS_PLACE) } },
        update = { v -> v.shape(circle, radiusPx) },
        modifier = modifier,
    )
}

/** Whether [place] is glass in Loxy UI (read once per composition). */
@Composable
fun rememberLoxyPlaceSystemGlass(place: String): Boolean {
    val context = LocalContext.current
    return remember(place) { com.android.internal.loxy.LoxyMaterial.Surface.isGlass(context, place) }
}

/**
 * 215e-6h: THE system glass of [place] behind Compose content (the media card's "medya_kontrol"): a plain View in
 * that place shaped as a rounded rect of [radius]; Compose has no per-node glass flag.
 */
@Composable
fun LoxyPlaceSystemGlass(place: String, radius: Dp, modifier: Modifier = Modifier) {
    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    AndroidView(
        factory = { ctx -> TileGlassView(ctx).apply { setLoxyGlassPlace(place) } },
        update = { v -> v.shape(false, radiusPx) },
        modifier = modifier,
    )
}

private class TileGlassView(context: android.content.Context) : android.view.View(context) {
    private var circle = false
    private var radiusPx = 0f

    init {
        outlineProvider =
            object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    val w = view.width
                    val h = view.height
                    val half = min(w, h) / 2f
                    val round = circle && abs(w - h) < 0.12f * h
                    outline.setRoundRect(0, 0, w, h, if (round) half else min(radiusPx, half))
                }
            }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun shape(circle: Boolean, radiusPx: Float) {
        if (circle == this.circle && radiusPx == this.radiusPx) return
        this.circle = circle
        this.radiusPx = radiusPx
        invalidateOutline()
    }
}
