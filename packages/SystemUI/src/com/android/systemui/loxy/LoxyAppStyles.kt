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

import android.util.Log
import com.loxy.common.LoxyKeys
import org.json.JSONException
import org.json.JSONObject

/**
 * Parsed view of [LoxyKeys.APP_STYLES]:
 * `{ "pkg": { "color": <int ARGB>, "anim": "<id>", "edge": <int ARGB> } }`.
 * A colour of 0 (or a missing field) means "not set".
 */
object LoxyAppStyles {
    private const val TAG = "LoxyAppStyles"

    data class Style(val color: Int, val anim: String?, val edge: Int)

    @Volatile private var lastRaw: String? = null
    @Volatile private var parsed: Map<String, Style> = emptyMap()

    /** Style for [packageName], or null. Never throws. */
    @JvmStatic
    fun forPackage(packageName: String?): Style? {
        if (packageName.isNullOrEmpty()) return null
        return all()[packageName]
    }

    /** Accent colour (ARGB) for [packageName] or 0. */
    @JvmStatic fun accentColor(packageName: String?): Int = forPackage(packageName)?.color ?: 0

    /** Edge lighting colour for [packageName]: "edge", else "color", else 0. */
    @JvmStatic
    fun edgeColor(packageName: String?): Int {
        val style = forPackage(packageName) ?: return 0
        return if (style.edge != 0) style.edge else style.color
    }

    private fun all(): Map<String, Style> {
        val raw = LoxyPrefs.getString(LoxyKeys.APP_STYLES, "")
        if (raw == lastRaw) return parsed
        val result = HashMap<String, Style>()
        if (raw.isNotEmpty()) {
            try {
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val obj = root.optJSONObject(pkg) ?: continue
                    result[pkg] =
                        Style(
                            color = readColor(obj, "color"),
                            anim = obj.optString("anim", "").ifEmpty { null },
                            edge = readColor(obj, "edge"),
                        )
                }
            } catch (e: JSONException) {
                Log.w(TAG, "Malformed ${LoxyKeys.APP_STYLES}", e)
            }
        }
        parsed = result
        lastRaw = raw
        return result
    }

    /** Accepts ints, longs (unsigned ARGB) and "#AARRGGBB" strings. */
    private fun readColor(obj: JSONObject, name: String): Int {
        if (!obj.has(name)) return 0
        val value = obj.opt(name)
        return when (value) {
            is Int -> value
            is Long -> value.toInt()
            is Number -> value.toLong().toInt()
            is String ->
                try {
                    android.graphics.Color.parseColor(value)
                } catch (e: IllegalArgumentException) {
                    0
                }
            else -> 0
        }
    }
}
