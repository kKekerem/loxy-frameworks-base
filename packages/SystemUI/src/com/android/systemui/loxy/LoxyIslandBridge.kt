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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.util.Log

/**
 * Mirrors volume and brightness changes into the live capsule (LoxyServices' IslandController)
 * while the capsule is on screen ([LoxySysuiKeys.ISLAND_VISIBLE] == 1).
 *
 * Contract (explicit broadcast to [ISLAND_PACKAGE]; the receiver must only accept it from
 * SystemUI, i.e. register with `registerReceiver(r, filter,
 * "android.permission.STATUS_BAR_SERVICE", handler, RECEIVER_EXPORTED)`):
 * - action [ACTION_LEVEL]
 * - [EXTRA_KIND] "volume" | "brightness"
 * - [EXTRA_LEVEL] float 0..1
 * - [EXTRA_STREAM] int AudioManager stream (volume only)
 * - [EXTRA_MUTED] boolean (volume only)
 *
 * Updates are coalesced to at most one broadcast every [MIN_INTERVAL_MS] per kind; the final
 * value is always delivered.
 */
object LoxyIslandBridge {
    private const val TAG = "LoxyIslandBridge"
    const val ISLAND_PACKAGE = "com.loxy.services"
    const val ACTION_LEVEL = "com.loxy.services.action.ISLAND_LEVEL"
    const val EXTRA_KIND = "kind"
    const val EXTRA_LEVEL = "level"
    const val EXTRA_STREAM = "stream"
    const val EXTRA_MUTED = "muted"
    private const val MIN_INTERVAL_MS = 48L

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var appContext: Context? = null
    private val lastSent = HashMap<String, Long>()
    private val pending = HashMap<String, Intent>()

    /** Starts observing volume and the brightness setting. Called from LoxyCoreStartable. */
    @JvmStatic
    fun start(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext ?: context
        appContext = app
        LoxyPrefs.init(app)
        try {
            val filter =
                IntentFilter("android.media.VOLUME_CHANGED_ACTION").apply {
                    addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
                }
            app.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        onVolumeIntent(c, intent)
                    }
                },
                filter,
                null,
                handler,
                Context.RECEIVER_EXPORTED,
            )
            app.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        onBrightnessSetting(app)
                    }
                },
                UserHandle.USER_ALL,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Island bridge unavailable", e)
        }
    }

    private fun islandVisible(): Boolean = LoxyPrefs.getBool(LoxySysuiKeys.ISLAND_VISIBLE, false)

    private fun onVolumeIntent(context: Context, intent: Intent) {
        if (!islandVisible()) return
        val stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
        if (stream < 0) return
        sendVolume(context, stream)
    }

    /**
     * The volume UI was asked for while the panel lives in the notch: send the level of the
     * stream the keys change (media while something plays, the ringer otherwise). The volume
     * broadcast alone did not reach the island on begonia (11 Nov).
     */
    @JvmStatic
    fun pingVolume() {
        val ctx = appContext ?: return
        if (!islandVisible()) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val stream = if (am.isMusicActive) AudioManager.STREAM_MUSIC else AudioManager.STREAM_RING
        // The show request comes with the key press; the new level is set right after.
        handler.postDelayed({ sendVolume(ctx, stream) }, 40L)
    }

    private fun sendVolume(context: Context, stream: Int) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        try {
            val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
            val min = am.getStreamMinVolume(stream)
            val v = am.getStreamVolume(stream)
            val level = ((v - min).toFloat() / (max - min).coerceAtLeast(1)).coerceIn(0f, 1f)
            val muted = am.isStreamMute(stream)
            send(
                "volume",
                Intent(ACTION_LEVEL)
                    .putExtra(EXTRA_KIND, "volume")
                    .putExtra(EXTRA_LEVEL, level)
                    .putExtra(EXTRA_STREAM, stream)
                    .putExtra(EXTRA_MUTED, muted),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read stream $stream", e)
        }
    }

    private fun onBrightnessSetting(context: Context) {
        if (!islandVisible()) return
        try {
            val v =
                Settings.System.getIntForUser(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    -1,
                    UserHandle.USER_CURRENT,
                )
            if (v < 0) return
            onBrightness(context, v / 255f)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read brightness", e)
        }
    }

    /** Brightness slider callback (live while dragging), [fraction] 0..1. */
    @JvmStatic
    fun onBrightness(context: Context, fraction: Float) {
        if (appContext == null) start(context)
        if (!islandVisible()) return
        send(
            "brightness",
            Intent(ACTION_LEVEL)
                .putExtra(EXTRA_KIND, "brightness")
                .putExtra(EXTRA_LEVEL, fraction.coerceIn(0f, 1f)),
        )
    }

    private fun send(kind: String, intent: Intent) {
        val ctx = appContext ?: return
        intent.setPackage(ISLAND_PACKAGE).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val now = SystemClock.uptimeMillis()
        val last = lastSent[kind] ?: 0L
        if (now - last >= MIN_INTERVAL_MS && !pending.containsKey(kind)) {
            lastSent[kind] = now
            deliver(ctx, intent)
            return
        }
        val scheduled = pending.containsKey(kind)
        pending[kind] = intent
        if (!scheduled) {
            handler.postDelayed(
                {
                    val next = pending.remove(kind)
                    if (next != null) {
                        lastSent[kind] = SystemClock.uptimeMillis()
                        deliver(ctx, next)
                    }
                },
                (MIN_INTERVAL_MS - (now - last)).coerceIn(1L, MIN_INTERVAL_MS),
            )
        }
    }

    private fun deliver(ctx: Context, intent: Intent) {
        try {
            ctx.sendBroadcastAsUser(intent, UserHandle.ALL)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to reach the capsule", e)
        }
    }
}
