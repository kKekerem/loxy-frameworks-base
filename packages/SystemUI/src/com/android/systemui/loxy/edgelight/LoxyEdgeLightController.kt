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

package com.android.systemui.loxy.edgelight

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.ViewGroup
import android.view.WindowManager
import androidx.palette.graphics.Palette
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.loxy.LoxyAppStyles
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.loxy.common.LoxyKeys
import java.util.concurrent.Executor
import javax.inject.Inject

/**
 * Edge lighting ([LoxyKeys.EDGE_LIGHT]): when an alerting notification is posted while the screen
 * is on or dozing (AOD / pulse), a glow runs around the display edge for
 * [LoxyKeys.EDGE_LIGHT_DURATION] ms in the app's colour.
 *
 * Colour priority: APP_STYLES "edge", APP_STYLES "color", the notification's own colour, the app
 * icon's vibrant colour, and finally the system accent.
 */
@SysUISingleton
class LoxyEdgeLightController
@Inject
constructor(
    private val context: Context,
    private val notifPipeline: NotifPipeline,
    @Main private val mainHandler: Handler,
    @Background private val bgExecutor: Executor,
) {
    private val windowManager: WindowManager? = context.getSystemService(WindowManager::class.java)
    private val powerManager: PowerManager? = context.getSystemService(PowerManager::class.java)
    private val displayManager: DisplayManager? =
        context.getSystemService(DisplayManager::class.java)

    private var view: LoxyEdgeLightView? = null
    private var attached = false
    private val iconColorCache = HashMap<String, Int>()
    private val hideRunnable = Runnable { view?.hide() }

    private val collectionListener =
        object : NotifCollectionListener {
            override fun onEntryAdded(entry: NotificationEntry) {
                onNotificationPosted(entry)
            }
        }

    /**
     * NotiStar "highlight" keyword filters (Settings > Bildirimler > Anahtar kelime filtreleri):
     * LoxyServices' notification listener asks for a flash when a matching notification arrives.
     * The filter is the user's explicit request, so it flashes even with edge lighting off.
     */
    private val highlightReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val pkg = intent.getStringExtra("pkg") ?: return
                if (!isScreenOnOrDozing()) return
                val color = intent.getIntExtra("color", 0)
                resolveColor(pkg, color) { resolved -> show(resolved) }
            }
        }

    fun start() {
        notifPipeline.addCollectionListener(collectionListener)
        // Only senders holding STATUS_BAR_SERVICE (LoxyServices, platform signed) are heard.
        context.registerReceiver(
            highlightReceiver,
            IntentFilter(ACTION_EDGE_HIGHLIGHT),
            android.Manifest.permission.STATUS_BAR_SERVICE,
            mainHandler,
            Context.RECEIVER_EXPORTED,
        )
    }

    private fun onNotificationPosted(entry: NotificationEntry) {
        if (!LoxyPrefs.getBool(context, LoxyKeys.EDGE_LIGHT, false)) return
        try {
            val sbn = entry.sbn
            val notification = sbn.notification
            if (sbn.isOngoing || notification.isGroupSummary) return
            if ((notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return
            val ranking = entry.ranking
            if (ranking.importance < NotificationManager.IMPORTANCE_DEFAULT) return
            if (!ranking.matchesInterruptionFilter()) return
            if (!isScreenOnOrDozing()) return
            resolveColor(sbn.packageName, notification.color) { color -> show(color) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Edge light skipped", e)
        }
    }

    private fun isScreenOnOrDozing(): Boolean {
        if (powerManager?.isInteractive == true) return true
        val state = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: return false
        return state == Display.STATE_DOZE ||
            state == Display.STATE_DOZE_SUSPEND ||
            state == Display.STATE_ON
    }

    private fun resolveColor(pkg: String, notificationColor: Int, callback: (Int) -> Unit) {
        val styled = LoxyAppStyles.edgeColor(pkg)
        if (styled != 0) return callback(styled)
        if (notificationColor != Notification.COLOR_DEFAULT && notificationColor != 0) {
            return callback(notificationColor or 0xFF000000.toInt())
        }
        iconColorCache[pkg]?.let {
            return callback(it)
        }
        val fallback = context.getColor(android.R.color.system_accent1_300)
        bgExecutor.execute {
            val color =
                try {
                    iconColor(pkg) ?: fallback
                } catch (e: Exception) {
                    fallback
                }
            mainHandler.post {
                iconColorCache[pkg] = color
                callback(color)
            }
        }
    }

    private fun iconColor(pkg: String): Int? {
        val drawable = context.packageManager.getApplicationIcon(pkg)
        val bitmap =
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                drawable.bitmap
            } else {
                val size = 48
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)
                }
            }
        val palette = Palette.from(bitmap).maximumColorCount(12).generate()
        val swatch = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.dominantSwatch
        return swatch?.rgb
    }

    private fun show(color: Int) {
        val wm = windowManager ?: return
        val style = LoxyPrefs.getString(LoxyKeys.EDGE_LIGHT_STYLE, LoxyEdgeLightView.STYLE_LINE)
        val widthDp = LoxyPrefs.getInt(LoxyKeys.EDGE_LIGHT_WIDTH, 4).coerceIn(1, 24)
        val durationMs = LoxyPrefs.getInt(LoxyKeys.EDGE_LIGHT_DURATION, 2400).coerceIn(500, 15000)

        val v =
            view
                ?: LoxyEdgeLightView(context).also { created ->
                    created.onHidden = { removeWindow() }
                    view = created
                }
        v.style = style
        v.strokeWidthPx = widthDp * context.resources.displayMetrics.density
        v.color = color
        if (!attached) {
            try {
                wm.addView(v, layoutParams())
                attached = true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to add edge light window", e)
                return
            }
        }
        v.show()
        mainHandler.removeCallbacks(hideRunnable)
        mainHandler.postDelayed(hideRunnable, durationMs.toLong())
    }

    private fun removeWindow() {
        mainHandler.removeCallbacks(hideRunnable)
        val v = view ?: return
        if (attached) {
            try {
                windowManager?.removeViewImmediate(v)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to remove edge light window", e)
            }
            attached = false
        }
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        val lp =
            WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
        lp.privateFlags =
            lp.privateFlags or
                WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS or
                WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION or
                WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                WindowManager.LayoutParams.PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY
        lp.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.setFitInsetsTypes(0)
        lp.title = "LoxyEdgeLight"
        return lp
    }

    companion object {
        private const val TAG = "LoxyEdgeLight"
        /** LoxyServices LiveActivityListener.ACTION_EDGE_HIGHLIGHT. */
        private const val ACTION_EDGE_HIGHLIGHT = "com.loxy.services.action.EDGE_LIGHT_HIGHLIGHT"
    }
}
