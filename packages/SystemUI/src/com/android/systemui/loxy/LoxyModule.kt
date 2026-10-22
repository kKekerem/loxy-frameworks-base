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
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.loxy.edgelight.LoxyEdgeLightController
import com.android.systemui.loxy.fx.LoxyBiometricFx
import com.android.systemui.loxy.fx.LoxyButtonFx
import com.android.systemui.loxy.fx.LoxyUnlockFx
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject

/**
 * Starts the Loxy SystemUI services: initialises the [LoxyPrefs] cache early (so every hook sees
 * the user's choices from the first frame) and starts edge lighting, the fingerprint / face and
 * hardware key effects and the lock screen unlock effects.
 */
@SysUISingleton
class LoxyCoreStartable
@Inject
constructor(
    private val context: Context,
    private val edgeLightController: LoxyEdgeLightController,
    private val biometricFx: LoxyBiometricFx,
    private val buttonFx: LoxyButtonFx,
    private val unlockFx: LoxyUnlockFx,
) : CoreStartable {
    override fun start() {
        LoxyPrefs.init(context)
        try {
            LoxyIslandBridge.start(context)
        } catch (e: RuntimeException) {
            Log.e("LoxyCoreStartable", "Capsule bridge unavailable", e)
        }
        try {
            edgeLightController.start()
        } catch (e: RuntimeException) {
            Log.e("LoxyCoreStartable", "Edge lighting unavailable", e)
        }
        try {
            biometricFx.start()
        } catch (e: RuntimeException) {
            Log.e("LoxyCoreStartable", "Fingerprint / face effects unavailable", e)
        }
        try {
            buttonFx.start()
        } catch (e: RuntimeException) {
            Log.e("LoxyCoreStartable", "Button effects unavailable", e)
        }
        try {
            unlockFx.start()
        } catch (e: RuntimeException) {
            Log.e("LoxyCoreStartable", "Unlock effects unavailable", e)
        }
    }
}

/** Included from ReferenceSystemUIModule. */
@Module
interface LoxyModule {
    @Binds
    @IntoMap
    @ClassKey(LoxyCoreStartable::class)
    fun bindLoxyCoreStartable(impl: LoxyCoreStartable): CoreStartable
}
