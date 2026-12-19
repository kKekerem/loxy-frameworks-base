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
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Process wide cache of the Loxy Settings.Secure contract ([LoxyKeys]) for SystemUI.
 *
 * The Loxy Settings pages write the keys; SystemUI only reads them. Every key that is read once is
 * observed with a [ContentObserver] (for all users, values are read for the current user) and the
 * cached value is refreshed on the main thread, after which every [Listener] is told which key
 * changed. Reads never block on Binder after the first one.
 *
 * Until [init] ran, reads return the supplied default, so a missing initialisation can only ever
 * fall back to stock AOSP behaviour.
 */
object LoxyPrefs {
    private const val TAG = "LoxyPrefs"

    /** Called on the main thread after [key] changed. */
    fun interface Listener {
        fun onLoxySettingChanged(key: String)
    }

    @Volatile private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Cached raw values; "" means "not set" (same convention as [LoxyKeys.getString]). */
    private val cache = ConcurrentHashMap<String, String>()
    private val watched: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val materialCache = ConcurrentHashMap<String, LoxyMaterial.Spec>()

    /** Keys that influence [LoxyMaterial.resolve]. */
    private val materialGlobalKeys =
        listOf(
            LoxyKeys.QUALITY_TIER,
            LoxyKeys.GLASS_BLUR_RADIUS,
            LoxyKeys.GLASS_TINT_ALPHA,
            LoxyKeys.TRANSLUCENT_ALPHA,
            // "Cam yoğunluğu": LoxyMaterial.resolve scales glass blur and tint by it.
            LoxyKeys.GLASS_LIQUID,
        )

    private val observer =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val key = uri?.lastPathSegment ?: return
                if (watched.contains(key)) {
                    reload(key)
                }
            }
        }

    private val userSwitchReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                for (key in watched) {
                    reload(key)
                }
            }
        }

    /** Must be called once with any SystemUI context; safe to call repeatedly. */
    @JvmStatic
    fun init(context: Context) {
        if (appContext != null) return
        synchronized(this) {
            if (appContext != null) return
            val app = context.applicationContext ?: context
            appContext = app
            try {
                app.contentResolver.registerContentObserver(
                    Settings.Secure.CONTENT_URI,
                    true,
                    systemMaterialObserver,
                    UserHandle.USER_ALL,
                )
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to observe the system material", e)
            }
            try {
                app.registerReceiver(
                    userSwitchReceiver,
                    IntentFilter(Intent.ACTION_USER_SWITCHED),
                    null,
                    mainHandler,
                    Context.RECEIVER_EXPORTED,
                )
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to listen for user switches", e)
            }
        }
    }

    @JvmStatic fun isInitialized(): Boolean = appContext != null

    /** The application context [init] was given (null before it). */
    @JvmStatic fun context(): Context? = appContext

    @JvmStatic fun addListener(listener: Listener) = listeners.add(listener)

    @JvmStatic fun removeListener(listener: Listener) = listeners.remove(listener)

    /** String value of [key], or [def] when unset/empty or before [init]. */
    @JvmStatic
    fun getString(key: String, def: String): String {
        val raw = raw(key) ?: return def
        return raw.ifEmpty { def }
    }

    @JvmStatic
    fun getInt(key: String, def: Int): Int {
        val raw = raw(key)
        if (raw.isNullOrEmpty()) return def
        return try {
            raw.trim().toInt()
        } catch (e: NumberFormatException) {
            try {
                // Colours are sometimes written as unsigned 32-bit values.
                raw.trim().toLong().toInt()
            } catch (e2: NumberFormatException) {
                def
            }
        }
    }

    @JvmStatic fun getBool(key: String, def: Boolean): Boolean = getInt(key, if (def) 1 else 0) != 0

    /** Convenience overloads that lazily initialise the cache with [context]. */
    @JvmStatic
    fun getString(context: Context, key: String, def: String): String {
        init(context)
        return getString(key, def)
    }

    @JvmStatic
    fun getInt(context: Context, key: String, def: Int): Int {
        init(context)
        return getInt(key, def)
    }

    @JvmStatic
    fun getBool(context: Context, key: String, def: Boolean): Boolean {
        init(context)
        return getBool(key, def)
    }

    /**
     * The resolved material for a Loxy surface (see [LoxyMaterial]), or `null` before [init] (the
     * caller must then keep its stock AOSP look). Results are cached until one of the material
     * keys changes.
     */
    @JvmStatic
    fun material(surface: String): LoxyMaterial.Spec? {
        val ctx = appContext ?: return null
        materialCache[surface]?.let {
            return it
        }
        watch(LoxyKeys.MATERIAL_PREFIX + surface)
        for (k in materialGlobalKeys) watch(k)
        return try {
            val spec =
                LoxyMaterial.resolve(
                    ctx.contentResolver,
                    surface,
                    ctx.resources.displayMetrics.density,
                )
            materialCache[surface] = spec
            spec
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to resolve material for $surface", e)
            null
        }
    }

    @JvmStatic
    fun material(context: Context, surface: String): LoxyMaterial.Spec? {
        init(context)
        return material(surface)
    }

    /** True when [key] is one of the keys that change a [material] result. */
    @JvmStatic
    fun isMaterialKey(key: String): Boolean =
        key.startsWith(LoxyKeys.MATERIAL_PREFIX) || materialGlobalKeys.contains(key) ||
            key.startsWith(SYSTEM_MATERIAL_PREFIX)

    /**
     * The system material (com.android.internal.loxy.LoxyMaterial, Settings → Loxy UI → Malzemeler → Sıvı cam):
     * its keys are read by the framework itself; SystemUI surfaces that draw their own shape (notification cards)
     * only need to hear that one changed, so they redraw with the new kind / blur / tint / strip.
     */
    private const val SYSTEM_MATERIAL_PREFIX = "loxy_cam_"

    private val systemMaterialObserver =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val key = uri?.lastPathSegment ?: return
                if (!key.startsWith(SYSTEM_MATERIAL_PREFIX)) return
                // pieces resolved through LoxyMaterial.resolve follow the place's kind: drop the cache first
                materialCache.clear()
                dispatch(key)
            }
        }

    private fun raw(key: String): String? {
        val ctx = appContext ?: return null
        cache[key]?.let {
            return it
        }
        watch(key)
        val value = read(ctx, key)
        cache[key] = value
        return value
    }

    private fun read(ctx: Context, key: String): String {
        return try {
            Settings.Secure.getStringForUser(ctx.contentResolver, key, UserHandle.USER_CURRENT)
                ?: ""
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read $key", e)
            ""
        }
    }

    private fun watch(key: String) {
        val ctx = appContext ?: return
        if (!watched.add(key)) return
        try {
            ctx.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to observe $key", e)
        }
    }

    private fun reload(key: String) {
        val ctx = appContext ?: return
        val value = read(ctx, key)
        val old = cache.put(key, value)
        if (isMaterialKey(key)) {
            materialCache.clear()
        }
        if (old == value) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch(key)
        } else {
            mainHandler.post { dispatch(key) }
        }
    }

    private fun dispatch(key: String) {
        for (l in listeners) {
            try {
                l.onLoxySettingChanged(key)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Listener failed for $key", e)
            }
        }
    }
}
