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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Observes a Loxy string key from Compose. Recomposes the caller when the value changes. */
@Composable
fun rememberLoxyString(key: String, def: String): State<String> {
    val context = LocalContext.current
    val state = remember(key) { mutableStateOf(LoxyPrefs.getString(context, key, def)) }
    DisposableEffect(key, def) {
        val listener =
            LoxyPrefs.Listener { changed ->
                if (changed == key) state.value = LoxyPrefs.getString(key, def)
            }
        LoxyPrefs.addListener(listener)
        // Catch up with a change that may have happened between remember and the effect.
        state.value = LoxyPrefs.getString(key, def)
        onDispose { LoxyPrefs.removeListener(listener) }
    }
    return state
}

@Composable
fun rememberLoxyInt(key: String, def: Int): State<Int> {
    val context = LocalContext.current
    val state = remember(key) { mutableStateOf(LoxyPrefs.getInt(context, key, def)) }
    DisposableEffect(key, def) {
        val listener =
            LoxyPrefs.Listener { changed ->
                if (changed == key) state.value = LoxyPrefs.getInt(key, def)
            }
        LoxyPrefs.addListener(listener)
        state.value = LoxyPrefs.getInt(key, def)
        onDispose { LoxyPrefs.removeListener(listener) }
    }
    return state
}

@Composable
fun rememberLoxyBool(key: String, def: Boolean): State<Boolean> {
    val context = LocalContext.current
    val state = remember(key) { mutableStateOf(LoxyPrefs.getBool(context, key, def)) }
    DisposableEffect(key, def) {
        val listener =
            LoxyPrefs.Listener { changed ->
                if (changed == key) state.value = LoxyPrefs.getBool(key, def)
            }
        LoxyPrefs.addListener(listener)
        state.value = LoxyPrefs.getBool(key, def)
        onDispose { LoxyPrefs.removeListener(listener) }
    }
    return state
}

/**
 * A counter that increases whenever any material related key changes. Reading it inside a
 * composable makes that composable recompute colours obtained through [LoxyPrefs.material].
 */
@Composable
fun rememberLoxyMaterialGeneration(): State<Int> {
    val context = LocalContext.current
    val state: MutableIntState = remember {
        LoxyPrefs.init(context)
        mutableIntStateOf(0)
    }
    DisposableEffect(Unit) {
        val listener =
            LoxyPrefs.Listener { changed ->
                if (LoxyPrefs.isMaterialKey(changed)) state.intValue = state.intValue + 1
            }
        LoxyPrefs.addListener(listener)
        onDispose { LoxyPrefs.removeListener(listener) }
    }
    return state
}
