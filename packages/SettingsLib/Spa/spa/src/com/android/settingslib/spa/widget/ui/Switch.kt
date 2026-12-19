/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.settingslib.spa.widget.ui

import android.view.View
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.viewinterop.AndroidView
import com.android.settingslib.spa.framework.compose.contentDescription
import com.android.settingslib.spa.framework.util.wrapOnSwitchWithLog

/**
 * Loxy (item 273: the approved Stüdyo parts are the system's default controls): THE system switch —
 * android.widget.Switch, drawn by the framework as LoxySwitch (Stüdyo switch v3) — instead of Material 3's Compose
 * switch, so the SPA pages (app info, app lists, special app access) match the rest of the system.
 *
 * The view never takes a touch itself and only shows [checked] (a controlled switch, like Material's): with
 * [onCheckedChange] null the row takes the tap (SwitchPreference); with it set (TwoTargetSwitchPreference) this
 * composable is its own Role.Switch target. While pressed — the row or the switch — the knob turns into the glass lens.
 */
@Composable
internal fun SettingsSwitch(
    checked: Boolean?,
    changeable: () -> Boolean,
    contentDescription: String? = null,
    onCheckedChange: ((newChecked: Boolean) -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val onChange = wrapOnSwitchWithLog(onCheckedChange)
    val enabled = checked != null && changeable()
    val pressed by interactionSource.collectIsPressedAsState()
    var modifier = Modifier.contentDescription(contentDescription)
    if (checked != null && onChange != null) {
        modifier =
            modifier.toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onChange,
            )
    }
    AndroidView(
        factory = { ctx ->
            android.widget.Switch(ctx).apply {
                background = null
                isClickable = false
                isFocusable = false
                // the row (or the toggleable above) is the accessibility node
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isChecked = checked == true
            }
        },
        update = { sw ->
            if (sw.isChecked != (checked == true)) sw.isChecked = checked == true
            sw.isEnabled = enabled
            sw.isPressed = pressed && enabled
        },
        modifier = modifier,
    )
}
