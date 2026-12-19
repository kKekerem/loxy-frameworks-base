/*
 * Copyright (C) 2023 The Android Open Source Project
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.viewinterop.AndroidView
import com.android.settingslib.spa.framework.util.wrapOnSwitchWithLog

/**
 * Loxy (item 273): THE system check box — android.widget.CheckBox, drawn by the framework with LoxyMark (Stüdyo
 * onay_radyo v3: a disc with a rising tick on a spring) — instead of Material 3's Compose check box. A controlled
 * check box: the view never takes a touch and only shows [checked]; with [onCheckedChange] null the row takes the tap
 * (CheckboxPreference), otherwise this composable is its own Role.Checkbox target.
 */
@Composable
internal fun SettingsCheckbox(
    checked: Boolean?,
    changeable: () -> Boolean,
    onCheckedChange: ((newChecked: Boolean) -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val onChange = wrapOnSwitchWithLog(onCheckedChange)
    val enabled = checked != null && changeable()
    var modifier: Modifier = Modifier
    if (checked != null && onChange != null) {
        modifier =
            modifier.toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onChange,
            )
    }
    AndroidView(
        factory = { ctx ->
            android.widget.CheckBox(ctx).apply {
                background = null
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isChecked = checked == true
            }
        },
        update = { cb ->
            if (cb.isChecked != (checked == true)) cb.isChecked = checked == true
            cb.isEnabled = enabled
        },
        modifier = modifier,
    )
}
