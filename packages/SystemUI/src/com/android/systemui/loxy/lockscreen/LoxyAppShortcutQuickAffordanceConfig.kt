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

package com.android.systemui.loxy.lockscreen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.android.systemui.animation.Expandable
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.data.quickaffordance.KeyguardQuickAffordanceConfig
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * "Open any app" lock-screen shortcut for the two bottom slots. The app is chosen in Loxy UI and
 * stored in [settingKey] as a flattened activity component ("pkg/.Activity") or a package name
 * (its launcher activity is used). Unset or not installed: the shortcut is hidden.
 *
 * Two instances exist ([LoxyAppShortcut1QuickAffordanceConfig], [LoxyAppShortcut2...]) so both
 * bottom slots can hold a different app. Slot assignment uses the stock affordance selection
 * (CustomizationProvider "selections", slot ids "bottom_start" / "bottom_end").
 */
abstract class LoxyAppShortcutQuickAffordanceConfig(
    private val context: Context,
    final override val key: String,
    private val settingKey: String,
    private val nameRes: Int,
) : KeyguardQuickAffordanceConfig {

    override val pickerIconResourceId: Int = R.drawable.ic_open_in_new

    override fun pickerName(): String = context.getString(nameRes)

    override val lockScreenState: Flow<KeyguardQuickAffordanceConfig.LockScreenState> =
        callbackFlow {
            val listener =
                LoxyPrefs.Listener { changed -> if (changed == settingKey) trySend(state()) }
            LoxyPrefs.addListener(listener)
            trySend(state())
            awaitClose { LoxyPrefs.removeListener(listener) }
        }

    override fun onTriggered(
        expandable: Expandable?
    ): KeyguardQuickAffordanceConfig.OnTriggeredResult {
        val intent = launchIntent()
        return if (intent != null) {
            KeyguardQuickAffordanceConfig.OnTriggeredResult.StartActivity(
                intent = intent,
                canShowWhileLocked = false,
            )
        } else {
            KeyguardQuickAffordanceConfig.OnTriggeredResult.Handled(false)
        }
    }

    private fun launchIntent(): Intent? {
        val raw = LoxyPrefs.getString(context, settingKey, "").trim()
        if (raw.isEmpty()) return null
        return try {
            val pm = context.packageManager
            val component = ComponentName.unflattenFromString(raw)
            val intent =
                if (component != null) {
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(component)
                } else {
                    pm.getLaunchIntentForPackage(raw)
                }
            intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            intent?.takeIf { it.resolveActivity(pm) != null }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to resolve $raw", e)
            null
        }
    }

    private fun state(): KeyguardQuickAffordanceConfig.LockScreenState {
        val intent = launchIntent() ?: return KeyguardQuickAffordanceConfig.LockScreenState.Hidden
        return try {
            val pm = context.packageManager
            val info = pm.resolveActivity(intent, 0)?.activityInfo
                ?: return KeyguardQuickAffordanceConfig.LockScreenState.Hidden
            KeyguardQuickAffordanceConfig.LockScreenState.Visible(
                icon =
                    Icon.Loaded(
                        info.loadIcon(pm),
                        ContentDescription.Loaded(info.loadLabel(pm).toString()),
                    )
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to load shortcut icon", e)
            KeyguardQuickAffordanceConfig.LockScreenState.Hidden
        }
    }

    companion object {
        private const val TAG = "LoxyAppShortcut"
        const val KEY_1 = "loxy_app_1"
        const val KEY_2 = "loxy_app_2"
        /** Settings.Secure keys written by Loxy UI. */
        const val SETTING_1 = "loxy_lock_app_1"
        const val SETTING_2 = "loxy_lock_app_2"
    }
}

@SysUISingleton
class LoxyAppShortcut1QuickAffordanceConfig
@Inject
constructor(@ShadeDisplayAware context: Context) :
    LoxyAppShortcutQuickAffordanceConfig(
        context,
        KEY_1,
        SETTING_1,
        R.string.loxy_lock_app_shortcut_1,
    )

@SysUISingleton
class LoxyAppShortcut2QuickAffordanceConfig
@Inject
constructor(@ShadeDisplayAware context: Context) :
    LoxyAppShortcutQuickAffordanceConfig(
        context,
        KEY_2,
        SETTING_2,
        R.string.loxy_lock_app_shortcut_2,
    )
