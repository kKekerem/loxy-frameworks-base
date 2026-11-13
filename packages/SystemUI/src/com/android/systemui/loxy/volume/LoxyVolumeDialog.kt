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
import android.util.Log
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.LoxySysuiKeys
import com.android.systemui.loxy.LoxySpecularEdgeDrawable
import com.android.systemui.res.R
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxyMaterial

/**
 * Loxy tweaks for the (A17, View based) volume dialog:
 * - [LoxyKeys.VOLUME_POSITION] "left" docks the vertical dialog on the left edge. "right" is
 *   stock (Loxy UI offers only these two).
 * - VOLUME material: fill alpha of the dialog / ringer backgrounds, a real backdrop blur for
 *   glass where the device can blur, plus a glass rim.
 */
object LoxyVolumeDialog {
    private const val TAG = "LoxyVolumeDialog"
    const val POSITION_RIGHT = "right"
    const val POSITION_LEFT = "left"
    /** The level shows in the island; a tap there opens this dialog on the left (11 Nov). */
    const val POSITION_NOTCH = "notch"
    /** How long after the island's tap a show request opens the panel in notch mode. */
    private const val EXPAND_WINDOW_MS = 4000L

    @JvmStatic
    fun isLeft(context: Context): Boolean {
        // A dragged position (VOLUME_X) wins over the left/right preset.
        freeFraction(context, LoxySysuiKeys.VOLUME_X)?.let {
            return it < 0.5f
        }
        val position = LoxyPrefs.getString(context, LoxyKeys.VOLUME_POSITION, POSITION_NOTCH)
        return position == POSITION_LEFT || position == POSITION_NOTCH
    }

    /**
     * Notch mode with the island on screen: volume keys only change the level the island shows;
     * the dialog opens when the island asked for it ([LoxyKeys.VOLUME_EXPAND]) moments ago.
     */
    @JvmStatic
    fun suppressedForNotch(): Boolean {
        if (LoxyPrefs.getString(LoxyKeys.VOLUME_POSITION, POSITION_NOTCH) != POSITION_NOTCH) {
            return false
        }
        if (!LoxyPrefs.getBool(LoxySysuiKeys.ISLAND_VISIBLE, false)) return false
        val asked = LoxyPrefs.getString(LoxyKeys.VOLUME_EXPAND, "0").toLongOrNull() ?: 0L
        val suppressed = System.currentTimeMillis() - asked > EXPAND_WINDOW_MS
        if (suppressed) com.android.systemui.loxy.LoxyIslandBridge.pingVolume()
        return suppressed
    }

    /**
     * Re-anchors the vertical layout to the left edge: the main slider hugs the left side and the
     * floating sliders open to its right. The ringer drawer keeps its own constraints.
     */
    @JvmStatic
    fun mirrorToLeft(root: View) {
        val layout = root as? ConstraintLayout ?: return
        try {
            val set = ConstraintSet()
            set.clone(layout)
            val main = R.id.volume_dialog_main_slider_container
            val floating = R.id.volume_dialog_floating_sliders_container
            val margin =
                layout.resources.getDimensionPixelSize(R.dimen.volume_dialog_window_margin)
            set.clear(main, ConstraintSet.RIGHT)
            set.clear(main, ConstraintSet.END)
            set.connect(main, ConstraintSet.LEFT, ConstraintSet.PARENT_ID, ConstraintSet.LEFT, margin)
            set.clear(floating, ConstraintSet.RIGHT)
            set.clear(floating, ConstraintSet.END)
            set.connect(
                floating,
                ConstraintSet.LEFT,
                R.id.volume_dialog_background,
                ConstraintSet.RIGHT,
            )
            set.applyTo(layout)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to dock the volume dialog on the left", e)
        }
    }

    /**
     * Applies the VOLUME material to the dialog backgrounds. Stock look when uninitialised.
     * "Sıvı cam" really blurs what is behind the panel (a background blur of the dialog window,
     * clipped to the panel) where the device can blur; otherwise glass is the opaque acrylic
     * fallback of [LoxyMaterials.fillAlpha] (constitution: Kawase blur or opaque acrylic).
     */
    @JvmStatic
    fun applyMaterial(root: View) {
        if (LoxyPrefs.material(root.context, LoxyMaterial.VOLUME) == null) return
        val alpha = LoxyMaterials.fillAlpha(LoxyMaterial.VOLUME) / 255f
        val rim = LoxyMaterials.wantsSpecularEdge(LoxyMaterial.VOLUME)
        val radius =
            root.resources.getDimensionPixelSize(R.dimen.volume_dialog_background_corner_radius)
        val blur = LoxyMaterials.wantsBackdropBlur(LoxyMaterial.VOLUME)
        for (id in intArrayOf(R.id.volume_dialog_background, R.id.ringer_buttons_background)) {
            val v = root.findViewById<View>(id) ?: continue
            if (blur) {
                // The fill keeps its colour at the material's alpha over the blurred backdrop.
                v.alpha = 1f
                applyBackdropBlur(v, radius.toFloat(), (alpha * 255).toInt())
            } else {
                // These views draw only their background, so view alpha == fill alpha.
                removeBackdropBlur(v)
                v.alpha = alpha
            }
        }
        val background = root.findViewById<View>(R.id.volume_dialog_background) ?: return
        if (rim) {
            if (background.foreground !is LoxySpecularEdgeDrawable) {
                background.foreground = LoxySpecularEdgeDrawable(radius.toFloat())
            }
        } else if (background.foreground is LoxySpecularEdgeDrawable) {
            background.foreground = null
        }
    }

    /** Tag holding the view's own background while a backdrop blur layer is under it. */
    private val ORIGINAL_BACKGROUND = R.id.volume_dialog_background

    private fun applyBackdropBlur(v: View, radius: Float, fillAlpha: Int) {
        val install = Runnable {
            val vri = v.viewRootImpl ?: return@Runnable
            val original =
                (v.getTag(ORIGINAL_BACKGROUND) as? android.graphics.drawable.Drawable)
                    ?: v.background?.also { v.setTag(ORIGINAL_BACKGROUND, it) }
                    ?: return@Runnable
            try {
                val blurLayer = vri.createBackgroundBlurDrawable()
                blurLayer.setBlurRadius(LoxyMaterials.blurRadiusPx(LoxyMaterial.VOLUME, 0))
                blurLayer.setCornerRadius(radius)
                // AOSP's own volume blur already made the background [blur, GradientDrawable]
                // and casts those layers later (blur support changes, ringer drawer corners).
                // Wrapping that pair again made layer 1 a LayerDrawable: SystemUI crashed
                // (ClassCastException, 12 Nov) and the panel blurred twice. Fill with AOSP's
                // gradient layer instead, so the pair keeps its shape (item 110).
                val base =
                    (original as? android.graphics.drawable.LayerDrawable)
                        ?.takeIf { it.numberOfLayers == 2 }
                        ?.getDrawable(1) as? android.graphics.drawable.GradientDrawable
                        ?: original
                val fill = base.constantState?.newDrawable(v.resources)?.mutate() ?: base
                fill.alpha = fillAlpha
                v.background = android.graphics.drawable.LayerDrawable(arrayOf(blurLayer, fill))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Volume panel blur unavailable", e)
            }
        }
        if (v.isAttachedToWindow) {
            install.run()
        } else {
            v.addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        view.removeOnAttachStateChangeListener(this)
                        install.run()
                    }

                    override fun onViewDetachedFromWindow(view: View) {}
                }
            )
        }
    }

    private fun removeBackdropBlur(v: View) {
        val original = v.getTag(ORIGINAL_BACKGROUND) as? android.graphics.drawable.Drawable
            ?: return
        v.background = original
        v.setTag(ORIGINAL_BACKGROUND, null)
    }

    /** Sign of the slide-in translation: the dialog enters from the edge it is docked to. */
    @JvmStatic fun enterDirection(context: Context): Int = if (isLeft(context)) -1 else 1

    /** VOLUME_X / VOLUME_Y fraction (0..1) chosen by dragging in Loxy UI, or null when unset. */
    @JvmStatic
    fun freeFraction(context: Context, key: String): Float? =
        LoxyPrefs.getString(context, key, "").trim().toFloatOrNull()?.takeIf { !it.isNaN() }
            ?.coerceIn(0f, 1f)

    private val positionedRoots: MutableSet<View> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    /**
     * Free position: VOLUME_Y moves the slider column along the edge (vertical bias), VOLUME_X
     * moves the window horizontally (it docks to the nearer edge and slides in from there).
     */
    @JvmStatic
    fun applyFreePosition(dialog: android.app.Dialog, root: View) {
        val context = root.context
        val fy = freeFraction(context, LoxySysuiKeys.VOLUME_Y)
        val layout = root as? ConstraintLayout
        if (fy != null && layout != null) {
            try {
                val set = ConstraintSet()
                set.clone(layout)
                set.setVerticalBias(
                    R.id.volume_dialog_main_slider_container,
                    fy.coerceIn(0.12f, 0.88f),
                )
                set.applyTo(layout)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to apply the volume panel height", e)
            }
        }
        if (positionedRoots.add(root)) {
            root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> updateX(dialog, v) }
        }
        root.post { updateX(dialog, root) }
    }

    private fun updateX(dialog: android.app.Dialog, v: View) {
        val fx = freeFraction(v.context, LoxySysuiKeys.VOLUME_X) ?: return
        val window = dialog.window ?: return
        try {
            val screenW =
                v.context.getSystemService(android.view.WindowManager::class.java)
                    ?.currentWindowMetrics
                    ?.bounds
                    ?.width() ?: return
            val w = v.width
            if (w <= 0) return
            val left = fx < 0.5f
            val x = ((screenW - w).coerceAtLeast(0) * (if (left) fx else 1f - fx)).toInt()
            val gravity = if (left) android.view.Gravity.START else android.view.Gravity.END
            val attrs = window.attributes
            if (attrs.x != x || attrs.gravity != gravity) {
                attrs.x = x
                attrs.gravity = gravity
                window.attributes = attrs
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to move the volume panel", e)
        }
    }
}
