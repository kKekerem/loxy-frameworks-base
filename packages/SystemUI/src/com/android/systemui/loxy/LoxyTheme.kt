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

package com.android.systemui.loxy

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import com.android.internal.graphics.ColorUtils
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys

/**
 * Loxy Tasarım Dili tokens for SystemUI. The colours are [LoxyDesign]'s, which come from the
 * system palette (surface_container / surface_bright / on_surface roles); "Ekstra koyu" is black,
 * white and the accent only. The theme itself is read through the [LoxyPrefs] cache so the
 * helpers are cheap enough for draw / compose paths.
 */
object LoxyTheme {

    @JvmStatic
    fun theme(context: Context): Int {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != Configuration.UI_MODE_NIGHT_YES) return LoxyDesign.THEME_LIGHT
        return if (LoxyPrefs.getBool(context, LoxyKeys.EXTRA_DARK_ACTIVE, false)) {
            LoxyDesign.THEME_EXTRA_DARK
        } else {
            LoxyDesign.THEME_DARK
        }
    }

    /** User accent ("#RRGGBB" or ARGB int), else the wallpaper (Monet) accent, else Loxy cyan. */
    @JvmStatic
    fun accent(context: Context): Int {
        userAccent(LoxyPrefs.getString(context, LoxyKeys.ACCENT_COLOR, ""))?.let {
            return it
        }
        return try {
            context.getColor(
                if (theme(context) == LoxyDesign.THEME_LIGHT) {
                    android.R.color.system_accent1_600
                } else {
                    android.R.color.system_accent1_200
                }
            )
        } catch (e: RuntimeException) {
            LoxyDesign.ACCENT_FALLBACK
        }
    }

    private fun userAccent(raw: String): Int? {
        val v = raw.trim()
        if (v.isEmpty() || v == "auto" || v == "0") return null
        return try {
            if (v.startsWith("#")) Color.parseColor(v) else v.toLong().toInt().takeIf { it != 0 }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Text/icon colour drawn on top of [color] (white or near-black). */
    @JvmStatic
    fun onColor(color: Int): Int =
        if (ColorUtils.calculateLuminance(color or 0xFF000000.toInt()) > 0.55) {
            LoxyDesign.TEXT_PRIMARY[LoxyDesign.THEME_LIGHT]
        } else {
            Color.WHITE
        }

    @JvmStatic fun isExtraDark(context: Context): Boolean =
        theme(context) == LoxyDesign.THEME_EXTRA_DARK

    @JvmStatic fun bg(context: Context): Int = LoxyDesign.bg(context, theme(context))

    @JvmStatic fun card(context: Context): Int = LoxyDesign.card(context, theme(context))

    /** Pressed card: extra dark takes a touch of the accent (no grey), else on_surface at 10 %. */
    @JvmStatic
    fun cardPressed(context: Context): Int {
        val t = theme(context)
        if (t == LoxyDesign.THEME_EXTRA_DARK) {
            return LoxyDesign.tint(Color.BLACK, accent(context), 0.18f)
        }
        return LoxyDesign.tint(
            LoxyDesign.card(context, t),
            LoxyDesign.textPrimary(context, t),
            0.10f,
        )
    }

    @JvmStatic fun switchOff(context: Context): Int = LoxyDesign.SWITCH_OFF[theme(context)]

    @JvmStatic fun separator(context: Context): Int = LoxyDesign.SEPARATOR[theme(context)]

    @JvmStatic
    fun textPrimary(context: Context): Int = LoxyDesign.textPrimary(context, theme(context))

    @JvmStatic
    fun textSecondary(context: Context): Int = LoxyDesign.textSecondary(context, theme(context))

    @JvmStatic fun dp(context: Context, dp: Float): Float = LoxyDesign.dp(context, dp)

    @JvmStatic fun dpi(context: Context, dp: Float): Int = LoxyDesign.dpi(context, dp)
}
