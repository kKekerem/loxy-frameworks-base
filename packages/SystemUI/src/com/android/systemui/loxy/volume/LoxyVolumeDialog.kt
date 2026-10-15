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
 *   stock. "bottom" and "island" are not supported by this dialog yet and behave like "right".
 * - VOLUME material: fill alpha of the dialog / ringer backgrounds plus a glass rim.
 */
object LoxyVolumeDialog {
    private const val TAG = "LoxyVolumeDialog"
    const val POSITION_RIGHT = "right"
    const val POSITION_LEFT = "left"

    @JvmStatic
    fun isLeft(context: Context): Boolean {
        // A dragged position (VOLUME_X) wins over the left/right preset.
        freeFraction(context, LoxySysuiKeys.VOLUME_X)?.let {
            return it < 0.5f
        }
        return LoxyPrefs.getString(context, LoxyKeys.VOLUME_POSITION, POSITION_RIGHT) ==
            POSITION_LEFT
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

    /** Applies the VOLUME material to the dialog backgrounds. Stock look when uninitialised. */
    @JvmStatic
    fun applyMaterial(root: View) {
        if (LoxyPrefs.material(root.context, LoxyMaterial.VOLUME) == null) return
        val alpha = LoxyMaterials.fillAlpha(LoxyMaterial.VOLUME) / 255f
        val rim = LoxyMaterials.wantsSpecularEdge(LoxyMaterial.VOLUME)
        val radius =
            root.resources.getDimensionPixelSize(R.dimen.volume_dialog_background_corner_radius)
        for (id in intArrayOf(R.id.volume_dialog_background, R.id.ringer_buttons_background)) {
            val v = root.findViewById<View>(id) ?: continue
            // These views draw only their background, so view alpha == fill alpha.
            v.alpha = alpha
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
