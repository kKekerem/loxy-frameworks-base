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

/**
 * Settings.Secure keys introduced by SystemUI that are not (yet) part of
 * [com.loxy.common.LoxyKeys]. Move them into LoxyKeys (same names, same values) when the common
 * library is next updated; the strings are the contract with the Loxy UI settings pages.
 */
object LoxySysuiKeys {
    /** Panel brightness/volume sliders: "vertical" (default, thick columns) | "horizontal". */
    const val QS_SLIDER_STYLE = "loxy_qs_slider_style"
    const val QS_SLIDER_VERTICAL = "vertical"
    const val QS_SLIDER_HORIZONTAL = "horizontal"

    /** Large connectivity module (Wi-Fi, Bluetooth, ...) above the tiles: 1 (default) | 0. */
    const val QS_CONNECTIVITY = "loxy_qs_connectivity"

    /** Media module size in the panel: "large" (default) | "medium" | "small". */
    const val QS_MEDIA_SIZE = "loxy_qs_media_size"

    /** Volume panel position chosen by dragging, fraction 0..1 of the screen; unset = preset. */
    const val VOLUME_X = "loxy_volume_x"
    const val VOLUME_Y = "loxy_volume_y"

    /** Written by LoxyServices' IslandController: 1 while the live capsule is on screen. */
    const val ISLAND_VISIBLE = "loxy_island_visible"
}
