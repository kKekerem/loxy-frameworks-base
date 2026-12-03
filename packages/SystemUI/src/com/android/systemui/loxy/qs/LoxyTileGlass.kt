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
