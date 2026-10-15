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

package com.android.systemui.loxy.volume

import android.content.Context
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.constraintlayout.widget.ConstraintLayout
import com.android.compose.theme.PlatformTheme
import com.android.compose.ui.graphics.painter.rememberDrawablePainter
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.rememberLoxyBool
import com.android.systemui.loxy.ui.LoxyLineSlider
import com.android.systemui.loxy.ui.LoxySquircleShape
import com.android.systemui.loxy.ui.rememberLoxyColors
import com.android.systemui.loxy.ui.rememberLoxyFillAlpha
import com.android.systemui.res.R
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Per-app volume mixer ([LoxyKeys.VOLUME_MIXER], default off). Shows one LTD slider per app that
 * is currently playing, next to the volume dialog. Levels are applied to the app's players
 * through the system API [AudioPlaybackConfiguration.getPlayerProxy] (SystemUI holds
 * MODIFY_AUDIO_ROUTING, so it receives the privileged, non-anonymised configurations), are
 * re-applied to players the app creates later, and are forgotten once the app stops playing.
 *
 * Limitation: the proxy sets the player's own volume, so an app that later calls
 * setVolume() itself overrides the mixer value until the next change.
 */
object LoxyVolumeMixer {
    private const val TAG = "LoxyVolumeMixer"
    private const val VIEW_TAG = "loxy_volume_mixer"

    data class App(val uid: Int, val label: String, val icon: Drawable?, val level: Float)

    private val _apps = MutableStateFlow<List<App>>(emptyList())
    val apps: StateFlow<List<App>> = _apps

    private val levels = ConcurrentHashMap<Int, Float>()
    private val describeCache = HashMap<Int, Pair<String, Drawable?>>()
    private var callback: AudioManager.AudioPlaybackCallback? = null

    /** Adds the mixer next to the floating sliders of the vertical volume dialog. */
    @JvmStatic
    fun attach(root: ViewGroup, vertical: Boolean, isLeft: Boolean): View? {
        if (!vertical) return null
        val layout = root as? ConstraintLayout ?: return null
        layout.findViewWithTag<View>(VIEW_TAG)?.let {
            return it
        }
        return try {
            val view =
                ComposeView(root.context).apply {
                    tag = VIEW_TAG
                    id = View.generateViewId()
                    setContent { PlatformTheme { MixerPanel() } }
                }
            val margin = LoxyDesign.dpi(root.context, 8f)
            val lp =
                ConstraintLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0).apply {
                    topToTop = R.id.volume_dialog_main_slider_container
                    bottomToBottom = R.id.volume_dialog_main_slider_container
                    if (isLeft) {
                        leftToRight = R.id.volume_dialog_floating_sliders_container
                        leftMargin = margin
                    } else {
                        rightToLeft = R.id.volume_dialog_floating_sliders_container
                        rightMargin = margin
                    }
                }
            layout.addView(view, lp)
            view
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to add the volume mixer", e)
            null
        }
    }

    @Composable
    private fun MixerPanel() {
        val context = LocalContext.current
        val enabled by rememberLoxyBool(LoxyKeys.VOLUME_MIXER, false)
        if (!enabled) return
        LaunchedEffect(Unit) { ensureStarted(context) }
        val list by apps.collectAsState()
        if (list.isEmpty()) return
        val colors = rememberLoxyColors()
        val alpha = rememberLoxyFillAlpha(LoxyMaterial.VOLUME)
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier =
                Modifier.fillMaxHeight()
                    .clip(LoxySquircleShape(LoxyDesign.RADIUS_L.dp))
                    .background(colors.card.copy(alpha = alpha))
                    .padding(horizontal = 6.dp, vertical = 14.dp),
        ) {
            list.forEach { app ->
                key(app.uid) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(40.dp).fillMaxHeight(),
                    ) {
                        LoxyLineSlider(
                            value = app.level,
                            onValueChange = { setLevel(context, app.uid, it) },
                            vertical = true,
                            contentDescription = app.label,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        val icon = app.icon
                        if (icon != null) {
                            Image(
                                painter = rememberDrawablePainter(icon),
                                contentDescription = app.label,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    /** Starts tracking playback (idempotent). Main thread. */
    @JvmStatic
    fun ensureStarted(context: Context) {
        if (callback != null) return
        val app = context.applicationContext ?: context
        LoxyPrefs.init(app)
        val am = app.getSystemService(AudioManager::class.java) ?: return
        val cb =
            object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(
                    configs: MutableList<AudioPlaybackConfiguration>
                ) {
                    update(app, configs)
                }
            }
        try {
            am.registerAudioPlaybackCallback(cb, Handler(Looper.getMainLooper()))
            callback = cb
            update(app, am.activePlaybackConfigurations)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Playback monitoring unavailable", e)
        }
    }

    private fun isPlaying(c: AudioPlaybackConfiguration): Boolean =
        try {
            c.isActive && c.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
        } catch (e: RuntimeException) {
            false
        }

    private fun update(context: Context, configs: List<AudioPlaybackConfiguration>) {
        val byUid =
            configs
                .filter { isPlaying(it) }
                .groupBy { it.clientUid }
                .filterKeys { UserHandle.getAppId(it) >= Process.FIRST_APPLICATION_UID }
        // "Remember while the app plays": forget apps that stopped.
        levels.keys.retainAll(byUid.keys)
        for ((uid, list) in byUid) {
            val level = levels[uid] ?: continue
            list.forEach { apply(it, level) }
        }
        _apps.value =
            byUid.keys.sorted().map { uid ->
                val (label, icon) = describe(context, uid)
                App(uid, label, icon, levels[uid] ?: 1f)
            }
    }

    @JvmStatic
    fun setLevel(context: Context, uid: Int, level: Float) {
        val v = level.coerceIn(0f, 1f)
        levels[uid] = v
        try {
            val am = context.getSystemService(AudioManager::class.java)
            am?.activePlaybackConfigurations
                ?.filter { it.clientUid == uid && isPlaying(it) }
                ?.forEach { apply(it, v) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to set the volume of $uid", e)
        }
        _apps.value = _apps.value.map { if (it.uid == uid) it.copy(level = v) else it }
    }

    private fun apply(c: AudioPlaybackConfiguration, level: Float) {
        try {
            c.playerProxy?.setVolume(level)
        } catch (e: RuntimeException) {
            // Player already released or does not support remote volume.
        }
    }

    private fun describe(context: Context, uid: Int): Pair<String, Drawable?> {
        describeCache[uid]?.let {
            return it
        }
        val pm = context.packageManager
        val result =
            try {
                val pkg = pm.getPackagesForUid(uid)?.firstOrNull()
                if (pkg == null) {
                    uid.toString() to null
                } else {
                    val ai = pm.getApplicationInfoAsUser(pkg, 0, UserHandle.getUserId(uid))
                    pm.getApplicationLabel(ai).toString() to pm.getApplicationIcon(ai)
                }
            } catch (e: Exception) {
                uid.toString() to null
            }
        describeCache[uid] = result
        return result
    }
}
