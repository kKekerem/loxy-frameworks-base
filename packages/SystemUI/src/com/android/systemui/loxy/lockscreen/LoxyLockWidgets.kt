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

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.runtime.mutableStateOf
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.keyguard.domain.interactor.KeyguardBlueprintInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.LoxySquircleDrawable
import com.android.systemui.loxy.LoxyTheme
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.loxy.common.LoxyCanvasLayout
import com.loxy.common.LoxyCanvasStore
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial
import com.loxy.common.LoxySprings
import dagger.Lazy
import java.util.concurrent.Executors
import javax.inject.Inject
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Loxy UI glass place of the lock screen widgets (com.android.internal.loxy.LoxyMaterial.PLACES). */
private const val LOXY_WIDGET_PLACE = "widget"

/**
 * Item 223 (16 Dec): a widget on the glass is part of the system material, not a card glued on top of it. Its own
 * opaque background (Android 12+ `android:id/background`, the view launchers theme) would cover the glass: it goes
 * transparent, the content stays, the corners come from the glass frame. An image there that is a photo stays
 * (only plain colour / shape fills go). Called after every layout: RemoteViews updates may set it again.
 */
internal fun loxyClearWidgetBackground(hostView: View) {
    val bg = hostView.findViewById<View>(android.R.id.background) ?: return
    if (bg.background != null) bg.background = null
    if (bg is android.widget.ImageView) {
        val d = bg.drawable
        if (
            d is android.graphics.drawable.ColorDrawable ||
                d is android.graphics.drawable.GradientDrawable ||
                d is android.graphics.drawable.ShapeDrawable
        ) {
            bg.setImageDrawable(null)
        }
    }
}

/**
 * Item 223: a widget comes in on the system's spring (Anayasa Madde 24 baseline) when the lock screen wakes:
 * from 94 % and transparent to its place, like the rest of the lock screen; it goes at once (the screen dims).
 */
internal object LoxyWidgetSpring {
    private val springs = java.util.WeakHashMap<View, com.loxy.common.LoxySpringValue>()
    private val BASELINE = floatArrayOf(900f, 0.85f)

    fun show(frame: View, alpha: Float) {
        if (frame.visibility == View.VISIBLE && springs[frame] == null) {
            frame.alpha = alpha
            return
        }
        if (frame.visibility != View.VISIBLE) {
            frame.visibility = View.VISIBLE
            frame.alpha = 0f
            frame.scaleX = 0.94f
            frame.scaleY = 0.94f
        }
        val s =
            springs.getOrPut(frame) {
                com.loxy.common.LoxySpringValue(0f, BASELINE) { v, _, settled ->
                    val t = v.coerceIn(0f, 1.2f)
                    frame.alpha = alpha * t.coerceAtMost(1f)
                    frame.scaleX = 0.94f + 0.06f * t
                    frame.scaleY = 0.94f + 0.06f * t
                    if (settled) springs.remove(frame)
                }
            }
        s.animateTo(1f)
    }

    fun hide(frame: View) {
        springs.remove(frame)?.stop()
        frame.visibility = View.INVISIBLE
        frame.scaleX = 1f
        frame.scaleY = 1f
    }
}

/**
 * Lock-screen widgets ([LoxyKeys.LOCK_WIDGETS]): up to [MAX_WIDGETS] app widgets placed on a
 * [GRID] x [GRID] grid below the clock/smartspace, hosted by SystemUI with its own
 * [AppWidgetHost] (SystemUI holds BIND_APPWIDGET, so binding needs no user prompt).
 *
 * JSON written by Loxy UI (the editor lives there; a long-press on the lock screen already opens
 * that page after unlocking):
 * ```
 * [ {"provider":"com.example/.ClockWidget","x":0,"y":0,"w":3,"h":2},
 *   {"provider":"com.example/.Weather","x":3,"y":0,"w":2,"h":2} ]
 * ```
 * - provider: flattened ComponentName of the AppWidgetProviderInfo (getInstalledProviders()).
 * - x, y: top-left cell (0..4); w, h: span in cells (1..5). Cells must fit inside the grid.
 * - Order = z-order and identity: the n-th entry of the same provider keeps its widget id.
 * The grid is only as tall as the rows in use; notifications move below it.
 */
object LoxyLockWidgets {
    const val GRID = 5
    const val MAX_WIDGETS = 4
    /** "LOXY" */
    const val HOST_ID = 0x4C4F5859
    private const val TAG = "LoxyLockWidgets"
    private const val PREFS = "loxy_lock_widgets"

    data class Entry(val provider: ComponentName, val x: Int, val y: Int, val w: Int, val h: Int) {
        val bottom: Int
            get() = y + h
    }

    @JvmStatic
    fun parse(raw: String): List<Entry> {
        if (raw.isBlank()) return emptyList()
        return try {
            val trimmed = raw.trim()
            val array =
                if (trimmed.startsWith("{")) {
                    JSONObject(trimmed).optJSONArray("widgets") ?: JSONArray()
                } else {
                    JSONArray(trimmed)
                }
            val result = ArrayList<Entry>()
            for (i in 0 until array.length()) {
                if (result.size >= MAX_WIDGETS) break
                val o = array.optJSONObject(i) ?: continue
                val provider =
                    ComponentName.unflattenFromString(o.optString("provider", "")) ?: continue
                val w = o.optInt("w", 2).coerceIn(1, GRID)
                val h = o.optInt("h", 2).coerceIn(1, GRID)
                val x = o.optInt("x", 0).coerceIn(0, GRID - w)
                val y = o.optInt("y", 0).coerceIn(0, GRID - h)
                result.add(Entry(provider, x, y, w, h))
            }
            result
        } catch (e: JSONException) {
            Log.w(TAG, "Malformed ${LoxyKeys.LOCK_WIDGETS}", e)
            emptyList()
        }
    }

    /**
     * The entries to show. Empty while the lock / AOD editor's document has widget elements:
     * those are shown at their own cells ([LoxyCanvasWidgetsArea]), never twice.
     */
    @JvmStatic
    fun current(context: Context): List<Entry> =
        if (LoxyCanvasWidgets.docHasWidgets.value) {
            emptyList()
        } else {
            parse(LoxyPrefs.getString(context, LoxyKeys.LOCK_WIDGETS, ""))
        }

    /**
     * Returns (entry, appWidgetId) for every entry that could be bound; allocates and binds new
     * ids, deletes ids that are no longer used. Ids are kept in device-protected storage so the
     * mapping is readable before the first unlock.
     */
    @JvmStatic
    fun bindAll(context: Context, host: AppWidgetHost, entries: List<Entry>): List<Pair<Entry, Int>> {
        val wanted = LinkedHashMap<String, Entry>()
        val seen = HashMap<String, Int>()
        for (e in entries) {
            val flat = e.provider.flattenToString()
            val n = seen.getOrDefault(flat, 0)
            seen[flat] = n + 1
            wanted["$flat#$n"] = e
        }
        val ids = bindKeyed(context, host, PREFS, wanted.mapValues { it.value.provider })
        return wanted.mapNotNull { (key, entry) -> ids[key]?.let { entry to it } }
    }

    /**
     * Binds one widget id per key of [wanted] (key -> provider) on [host]: keeps the ids whose
     * provider still matches, allocates and binds new ones, deletes the ids of keys that are
     * gone and the host's orphan ids. Returns key -> id for the ones that could be bound, in
     * the order of [wanted]. The ids live in device-protected storage ([prefsName]) so the
     * mapping is readable before the first unlock.
     */
    @JvmStatic
    fun bindKeyed(
        context: Context,
        host: AppWidgetHost,
        prefsName: String,
        wanted: Map<String, ComponentName>,
    ): Map<String, Int> {
        val prefs =
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val manager = AppWidgetManager.getInstance(context) ?: return emptyMap()
        val editor = prefs.edit()
        // Delete ids of widgets that were removed from the layout.
        for ((key, value) in prefs.all) {
            if (key !in wanted) {
                (value as? Int)?.let { safeDelete(host, it) }
                editor.remove(key)
            }
        }
        val result = LinkedHashMap<String, Int>()
        for ((key, provider) in wanted) {
            var id = prefs.getInt(key, -1)
            if (id != -1 && manager.getAppWidgetInfo(id)?.provider != provider) {
                safeDelete(host, id)
                id = -1
            }
            if (id == -1) {
                id = host.allocateAppWidgetId()
                val ok =
                    try {
                        manager.bindAppWidgetIdIfAllowed(id, provider)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Unable to bind $provider", e)
                        false
                    }
                if (!ok) {
                    safeDelete(host, id)
                    editor.remove(key)
                    continue
                }
                editor.putInt(key, id)
            }
            result[key] = id
        }
        editor.apply()
        // Drop orphan ids of this host (e.g. after a crash between allocate and save).
        val known = result.values.toSet()
        try {
            host.appWidgetIds?.forEach { if (it !in known) safeDelete(host, it) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to clean widget ids", e)
        }
        return result
    }

    private fun safeDelete(host: AppWidgetHost, id: Int) {
        try {
            host.deleteAppWidgetId(id)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to delete widget $id", e)
        }
    }
}

/**
 * Widgets placed by the lock / AOD editor (LOXY_KILIT_AOD_DUZENLEYICI.md): the "widget"
 * elements of the layout document's lock canvas, each at its own grid cells
 * ([LoxyCanvasWidgetsArea]). Widgets are lock-only (the editor does not offer them on the AOD
 * canvas). SystemUI hosts them with its own [AppWidgetHost] ([HOST_ID], separate from
 * [LoxyLockWidgets.HOST_ID] so neither host cleans the other's ids); the ids are keyed by the
 * element id. The editor stores only the provider: an id belongs to the host that allocated it.
 */
object LoxyCanvasWidgets {
    /** "LOXC" */
    const val HOST_ID = 0x4C4F5843
    private const val PREFS = "loxy_canvas_widgets"

    /** The document has widget elements on the lock canvas (the older grid then stays empty). */
    @JvmField val docHasWidgets = mutableStateOf(false)

    class Item(
        val element: LoxyCanvasLayout.Element,
        val provider: ComponentName,
        /** props.background: "glass" (default) or "none". */
        val glass: Boolean,
    ) {
        val key: String
            get() = "canvas:${element.id}"
    }

    @JvmStatic
    fun items(layout: LoxyCanvasLayout?): List<Item> {
        if (layout == null) return emptyList()
        val result = ArrayList<Item>()
        for (e in layout.canvas(LoxyCanvasLayout.LOCK)) {
            if (e.type != LoxyCanvasLayout.WIDGET || e.id.isNullOrEmpty()) continue
            val provider =
                ComponentName.unflattenFromString(e.props.optString("provider", "")) ?: continue
            result.add(Item(e, provider, e.props.optString("background", "glass") != "none"))
        }
        return result
    }

    @JvmStatic
    fun bindAll(context: Context, host: AppWidgetHost, items: List<Item>): Map<String, Int> =
        LoxyLockWidgets.bindKeyed(
            context,
            host,
            PREFS,
            items.associateTo(LinkedHashMap()) { it.key to it.provider },
        )
}

/**
 * Keeps the editor's widget elements bound and their frames alive for
 * [LoxyCanvasWidgetsArea]: reads the layout document (again when it changes and when the user
 * unlocks), binds the widgets on its own host and builds one frame per element (glass backing
 * or none). [awake] is false while dozing: the widgets belong to the lock canvas only.
 */
class LoxyCanvasWidgetController(
    private val context: Context,
    activityStarter: ActivityStarter,
) {
    class Shown(val item: LoxyCanvasWidgets.Item, val widgetId: Int, val frame: View)

    val shown = mutableStateOf<List<Shown>>(emptyList())
    val awake = mutableStateOf(true)

    private val host = AppWidgetHost(context, LoxyCanvasWidgets.HOST_ID)
    private val main = Handler(Looper.getMainLooper())
    private var listening = false
    private var started = false
    private var generation = 0

    private val observer =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = reload()
        }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_UNLOCKED) reload() else updateAwake()
            }
        }

    init {
        try {
            host.setInteractionHandler(
                RemoteViews.InteractionHandler { view, pendingIntent, response ->
                    if (pendingIntent.isActivity) {
                        activityStarter.startPendingIntentDismissingKeyguard(pendingIntent)
                        true
                    } else {
                        RemoteViews.startPendingIntent(
                            view,
                            pendingIntent,
                            response.getLaunchOptions(view),
                        )
                    }
                }
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Default widget click handling", e)
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            context.contentResolver.registerContentObserver(LoxyCanvasStore.URI, false, observer)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to watch the layout document", e)
        }
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        try {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to watch the screen", e)
        }
        updateAwake()
        reload()
    }

    fun stop() {
        if (!started) return
        started = false
        generation++
        try {
            context.contentResolver.unregisterContentObserver(observer)
        } catch (e: RuntimeException) {
            // not registered
        }
        try {
            context.unregisterReceiver(receiver)
        } catch (e: RuntimeException) {
            // not registered
        }
        if (listening) {
            try {
                host.stopListening()
            } catch (e: RuntimeException) {
                Log.w(TAG, "stopListening failed", e)
            }
            listening = false
        }
        shown.value = emptyList()
    }

    private fun updateAwake() {
        val pm = context.getSystemService(PowerManager::class.java)
        awake.value = pm == null || pm.isInteractive
    }

    private fun reload() {
        val gen = ++generation
        loader.execute {
            val layout =
                try {
                    LoxyCanvasStore.read(context.contentResolver)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Layout document not available", e)
                    null
                }
            val items = LoxyCanvasWidgets.items(layout)
            main.post { if (gen == generation && started) apply(items) }
        }
    }

    private fun apply(items: List<LoxyCanvasWidgets.Item>) {
        LoxyCanvasWidgets.docHasWidgets.value = items.isNotEmpty()
        if (items.isEmpty()) {
            shown.value = emptyList()
            return
        }
        if (!listening) {
            try {
                host.startListening()
                listening = true
            } catch (e: RuntimeException) {
                // AppWidgetService is unavailable until the user is unlocked.
                Log.w(TAG, "Widget host not ready", e)
            }
        }
        val ids =
            try {
                LoxyCanvasWidgets.bindAll(context, host, items)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Widgets not available yet", e)
                emptyMap()
            }
        val manager = AppWidgetManager.getInstance(context)
        val old = shown.value.associateBy { it.item.key }
        val result = ArrayList<Shown>()
        for (item in items) {
            val id = ids[item.key] ?: continue
            val prev = old[item.key]
            if (prev != null && prev.widgetId == id && prev.item.glass == item.glass) {
                result.add(Shown(item, id, prev.frame))
                continue
            }
            try {
                val info = manager?.getAppWidgetInfo(id) ?: continue
                val hostView = host.createView(context, id, info)
                result.add(Shown(item, id, frame(hostView, item.glass)))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to show widget ${item.provider}", e)
            }
        }
        shown.value = result
    }

    private fun frame(hostView: AppWidgetHostView, glass: Boolean): View {
        val frame =
            object : FrameLayout(context) {
                override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                    super.onLayout(changed, l, t, r, b)
                    if (glass) loxyClearWidgetBackground(hostView)
                }

                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    if (w <= 0 || h <= 0) return
                    val density = resources.displayMetrics.density
                    try {
                        hostView.updateAppWidgetSize(
                            Bundle(),
                            listOf(SizeF(w / density, h / density)),
                        )
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Unable to size widget", e)
                    }
                }
            }
        if (glass) {
            val fill =
                com.android.internal.graphics.ColorUtils.setAlphaComponent(
                    LoxyTheme.card(context),
                    LoxyMaterials.fillAlpha(LoxyMaterial.LOCK_WIDGET),
                )
            val shape =
                LoxySquircleDrawable(
                    fill,
                    LoxyDesign.dp(context, LoxyDesign.RADIUS_L),
                    specular = LoxyMaterials.wantsSpecularEdge(LoxyMaterial.LOCK_WIDGET),
                )
            frame.background = shape
            frame.clipToOutline = true
            // item 215e: the "widget" place of Loxy UI is system glass (shape from the drawable, body by the framework)
            shape.systemGlass = LoxyMaterials.systemGlass(frame, LOXY_WIDGET_PLACE)
        }
        frame.addView(
            hostView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        return frame
    }

    companion object {
        private const val TAG = "LoxyCanvasWidgets"
        private val loader = Executors.newSingleThreadExecutor()
    }
}

/** Lays the bound widgets out on the 5 x 5 grid; height = rows in use. */
class LoxyLockWidgetGrid(
    context: Context,
    private val activityStarter: ActivityStarter,
    private val onPresenceChanged: () -> Unit,
) : ViewGroup(context), LoxyPrefs.Listener {
    private val host = AppWidgetHost(context, LoxyLockWidgets.HOST_ID)
    private val gap = LoxyDesign.dpi(context, 8f)
    private var lastRaw: String? = null
    private var listening = false
    /** Last size (px key) sent to each widget frame, to avoid re-sending on every measure. */
    private val sentSizes = java.util.WeakHashMap<View, Int>()

    private val unlockReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                // Widgets become available after the first unlock: rebuild.
                lastRaw = null
                refresh()
            }
        }

    init {
        try {
            host.setInteractionHandler(
                RemoteViews.InteractionHandler { view, pendingIntent, response ->
                    if (pendingIntent.isActivity) {
                        activityStarter.startPendingIntentDismissingKeyguard(pendingIntent)
                        true
                    } else {
                        RemoteViews.startPendingIntent(
                            view,
                            pendingIntent,
                            response.getLaunchOptions(view),
                        )
                    }
                }
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Default widget click handling", e)
        }
    }

    /** The charging animation draws its level / wattage here: the widgets fade out meanwhile. */
    private val chargeFade =
        androidx.dynamicanimation.animation.SpringAnimation(
                this,
                androidx.dynamicanimation.animation.DynamicAnimation.ALPHA,
            )
            .setSpring(
                androidx.dynamicanimation.animation.SpringForce()
                    .setStiffness(LoxySprings.BASELINE[0])
                    .setDampingRatio(1f)
            )

    private val chargeListener =
        com.android.systemui.charging.LoxyChargeEffectState.Listener { active ->
            chargeFade.animateToFinalPosition(if (active) 0f else 1f)
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LoxyPrefs.addListener(this)
        com.android.systemui.charging.LoxyChargeEffectState.addListener(chargeListener)
        alpha = if (com.android.systemui.charging.LoxyChargeEffectState.active) 0f else 1f
        try {
            context.registerReceiver(
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                Context.RECEIVER_EXPORTED,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to watch unlocks", e)
        }
        startListening()
        refresh()
    }

    override fun onDetachedFromWindow() {
        LoxyPrefs.removeListener(this)
        com.android.systemui.charging.LoxyChargeEffectState.removeListener(chargeListener)
        chargeFade.cancel()
        try {
            context.unregisterReceiver(unlockReceiver)
        } catch (e: RuntimeException) {
            // not registered
        }
        if (listening) {
            try {
                host.stopListening()
            } catch (e: RuntimeException) {
                Log.w(TAG, "stopListening failed", e)
            }
            listening = false
        }
        super.onDetachedFromWindow()
    }

    private fun startListening() {
        if (listening) return
        try {
            host.startListening()
            listening = true
        } catch (e: RuntimeException) {
            // AppWidgetService is unavailable until the user is unlocked.
            Log.w(TAG, "Widget host not ready", e)
        }
    }

    override fun onLoxySettingChanged(key: String) {
        if (key == LoxyKeys.LOCK_WIDGETS || LoxyPrefs.isMaterialKey(key)) {
            if (key != LoxyKeys.LOCK_WIDGETS) lastRaw = null
            refresh()
        }
    }

    fun refresh() {
        val raw = LoxyPrefs.getString(context, LoxyKeys.LOCK_WIDGETS, "")
        if (raw == lastRaw) return
        lastRaw = raw
        val hadWidgets = childCount > 0
        removeAllViews()
        val entries = LoxyLockWidgets.parse(raw)
        if (entries.isNotEmpty()) {
            startListening()
            val bound =
                try {
                    LoxyLockWidgets.bindAll(context, host, entries)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Widgets not available yet", e)
                    lastRaw = null
                    emptyList()
                }
            val manager = AppWidgetManager.getInstance(context)
            val radius = LoxyDesign.dp(context, LoxyDesign.RADIUS_L)
            val fill =
                com.android.internal.graphics.ColorUtils.setAlphaComponent(
                    LoxyTheme.card(context),
                    LoxyMaterials.fillAlpha(LoxyMaterial.LOCK_WIDGET),
                )
            for ((entry, id) in bound) {
                try {
                    val info = manager.getAppWidgetInfo(id) ?: continue
                    val hostView: AppWidgetHostView = host.createView(context, id, info)
                    val frame =
                        object : FrameLayout(context) {
                                override fun onLayout(
                                    changed: Boolean,
                                    l: Int,
                                    t: Int,
                                    r: Int,
                                    b: Int,
                                ) {
                                    super.onLayout(changed, l, t, r, b)
                                    loxyClearWidgetBackground(hostView)
                                }
                            }
                            .apply {
                            tag = entry
                            val shape =
                                LoxySquircleDrawable(
                                    fill,
                                    radius,
                                    specular =
                                        LoxyMaterials.wantsSpecularEdge(LoxyMaterial.LOCK_WIDGET),
                                )
                            background = shape
                            clipToOutline = true
                            // item 215e: system glass of the "widget" place
                            shape.systemGlass = LoxyMaterials.systemGlass(this, LOXY_WIDGET_PLACE)
                            addView(
                                hostView,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                        }
                    addView(frame)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Unable to show widget ${entry.provider}", e)
                }
            }
        }
        if (hadWidgets != (childCount > 0)) onPresenceChanged()
        requestLayout()
    }

    private fun cellSize(width: Int): Int =
        ((width - gap * (LoxyLockWidgets.GRID - 1)) / LoxyLockWidgets.GRID).coerceAtLeast(0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cell = cellSize(width)
        var rows = 0
        val density = resources.displayMetrics.density
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val e = child.tag as? LoxyLockWidgets.Entry ?: continue
            rows = maxOf(rows, e.bottom)
            val w = e.w * cell + (e.w - 1) * gap
            val h = e.h * cell + (e.h - 1) * gap
            child.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
            )
            val hostView = (child as? ViewGroup)?.getChildAt(0) as? AppWidgetHostView
            val key = w * 100003 + h
            if (hostView != null && sentSizes[child] != key) {
                sentSizes[child] = key
                try {
                    hostView.updateAppWidgetSize(
                        Bundle(),
                        listOf(SizeF(w / density, h / density)),
                    )
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Unable to size widget", e)
                }
            }
        }
        val height = if (rows == 0) 0 else rows * cell + (rows - 1) * gap
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cell = cellSize(r - l)
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val e = child.tag as? LoxyLockWidgets.Entry ?: continue
            val left0 = e.x * (cell + gap)
            val left = if (rtl) (r - l) - left0 - child.measuredWidth else left0
            val top = e.y * (cell + gap)
            child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
        }
    }

    companion object {
        private const val TAG = "LoxyLockWidgetGrid"
    }
}

/**
 * Keyguard blueprint section that hosts [LoxyLockWidgetGrid] under the smartspace and moves the
 * notification placeholder below it while widgets are shown.
 */
class LoxyLockWidgetsSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    private val activityStarter: ActivityStarter,
    private val blueprintInteractor: Lazy<KeyguardBlueprintInteractor>,
) : KeyguardSection() {
    private val viewId = View.generateViewId()
    private var grid: LoxyLockWidgetGrid? = null

    override fun addViews(constraintLayout: ConstraintLayout) {
        if (constraintLayout.findViewById<View>(viewId) != null) return
        val g =
            LoxyLockWidgetGrid(context, activityStarter) {
                try {
                    blueprintInteractor.get().refreshBlueprint()
                } catch (e: RuntimeException) {
                    Log.w("LoxyLockWidgetsSection", "Unable to refresh the lock screen", e)
                }
            }
        g.id = viewId
        constraintLayout.addView(g)
        grid = g
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        grid?.refresh()
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        val margin = LoxyDesign.dpi(context, LoxyDesign.PAGE_MARGIN)
        constraintSet.apply {
            constrainWidth(viewId, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(viewId, ConstraintSet.WRAP_CONTENT)
            connect(viewId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin)
            connect(viewId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin)
            connect(
                viewId,
                ConstraintSet.TOP,
                R.id.smart_space_barrier_bottom,
                ConstraintSet.BOTTOM,
                LoxyDesign.dpi(context, 12f),
            )
            if (LoxyLockWidgets.current(context).isNotEmpty()) {
                connect(
                    R.id.nssl_placeholder,
                    ConstraintSet.TOP,
                    viewId,
                    ConstraintSet.BOTTOM,
                    LoxyDesign.dpi(context, 8f),
                )
            }
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        grid?.let { constraintLayout.removeView(it) }
        grid = null
    }
}
