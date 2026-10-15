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

package com.android.systemui.loxy.statusbar

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.res.R
import com.loxy.common.LoxyKeys

/**
 * Moves the (legacy View) status bar clock according to [LoxyKeys.SB_CLOCK_POSITION]:
 * - "left" (default): untouched AOSP position at the start of the bar.
 * - "center": an overlay container centred on the bar. Falls back to "left" whenever the display
 *   has a centred top cutout (the cutout space view is visible), so the clock never sits under a
 *   punch-hole. Start/end containers get matching inner padding so notification icons and system
 *   icons never slide under the clock.
 * - "right": appended to the end of the system icon area.
 *
 * The same Clock instance is re-parented; its tint (DarkReceiver), visibility (disable flags) and
 * seconds handling (Settings.Secure clock_seconds through TunerService) keep working because they
 * hold the view itself, not its parent.
 */
class LoxyClockPositioner private constructor(private val root: ViewGroup) :
    LoxyPrefs.Listener, View.OnAttachStateChangeListener {

    private val clock: View = root.requireViewById(R.id.clock)
    private val startParent: ViewGroup =
        root.requireViewById(R.id.status_bar_start_side_except_heads_up)
    private val startIndex: Int = startParent.indexOfChild(clock).coerceAtLeast(0)
    private val startLayoutParams: ViewGroup.LayoutParams = clock.layoutParams
    private val startPaddingStart = clock.paddingStart
    private val startPaddingEnd = clock.paddingEnd
    private val startSideContainer: View = root.requireViewById(R.id.status_bar_start_side_container)
    private val endSideContainer: View = root.requireViewById(R.id.status_bar_end_side_container)
    private val endContent: ViewGroup = root.requireViewById(R.id.status_bar_end_side_content)
    private val cutoutSpace: View? = root.findViewById(R.id.cutout_space_view)
    /** Created on first use so the stock (left) layout stays structurally untouched. */
    private var centerContainer: FrameLayout? = null

    private var applied: String = POSITION_LEFT
    private var listening = false
    private val sideGap = root.resources.getDimensionPixelSize(R.dimen.status_bar_left_clock_end_padding)

    private val clockLayoutListener =
        View.OnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) root.post { updateSideInsets() }
        }
    private val rootLayoutListener =
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> root.post { applyPosition() } }

    init {
        clock.addOnLayoutChangeListener(clockLayoutListener)
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        applyPosition()
    }

    override fun onViewAttachedToWindow(v: View) {
        if (!listening) {
            LoxyPrefs.init(root.context)
            LoxyPrefs.addListener(this)
            root.addOnLayoutChangeListener(rootLayoutListener)
            listening = true
        }
        applyPosition()
    }

    override fun onViewDetachedFromWindow(v: View) {
        if (listening) {
            LoxyPrefs.removeListener(this)
            root.removeOnLayoutChangeListener(rootLayoutListener)
            listening = false
        }
    }

    override fun onLoxySettingChanged(key: String) {
        if (key == LoxyKeys.SB_CLOCK_POSITION) applyPosition()
    }

    private fun desiredPosition(): String {
        val pos = LoxyPrefs.getString(LoxyKeys.SB_CLOCK_POSITION, POSITION_LEFT)
        return when (pos) {
            POSITION_CENTER -> if (hasCenteredCutout()) POSITION_LEFT else POSITION_CENTER
            POSITION_RIGHT -> POSITION_RIGHT
            else -> POSITION_LEFT
        }
    }

    private fun ensureCenterContainer(): FrameLayout {
        centerContainer?.let {
            return it
        }
        val container =
            FrameLayout(root.context).apply {
                id = View.generateViewId()
                clipChildren = false
                clipToPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setPadding(
                    0,
                    root.resources.getDimensionPixelSize(R.dimen.status_bar_padding_top),
                    0,
                    0,
                )
            }
        root.addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        centerContainer = container
        return container
    }

    private fun hasCenteredCutout(): Boolean {
        val space = cutoutSpace ?: return false
        return space.visibility == View.VISIBLE && (space.layoutParams?.width ?: 0) > 0
    }

    private fun applyPosition() {
        val pos = desiredPosition()
        if (pos != applied || clock.parent == null) {
            (clock.parent as? ViewGroup)?.removeView(clock)
            when (pos) {
                POSITION_CENTER -> {
                    clock.setPaddingRelative(sideGap, clock.paddingTop, sideGap, clock.paddingBottom)
                    ensureCenterContainer().addView(
                        clock,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.CENTER,
                        ),
                    )
                }
                POSITION_RIGHT -> {
                    clock.setPaddingRelative(sideGap, clock.paddingTop, 0, clock.paddingBottom)
                    endContent.addView(
                        clock,
                        LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { gravity = Gravity.CENTER_VERTICAL },
                    )
                }
                else -> {
                    clock.setPaddingRelative(
                        startPaddingStart,
                        clock.paddingTop,
                        startPaddingEnd,
                        clock.paddingBottom,
                    )
                    startParent.addView(
                        clock,
                        startIndex.coerceAtMost(startParent.childCount),
                        startLayoutParams,
                    )
                }
            }
            applied = pos
        }
        updateSideInsets()
    }

    /** Keeps the start/end content out from under a centred clock. */
    private fun updateSideInsets() {
        val inset =
            if (applied == POSITION_CENTER && clock.visibility != View.GONE && clock.width > 0) {
                clock.width / 2 + sideGap
            } else {
                0
            }
        if (startSideContainer.paddingEnd != inset) {
            startSideContainer.setPaddingRelative(
                startSideContainer.paddingStart,
                startSideContainer.paddingTop,
                inset,
                startSideContainer.paddingBottom,
            )
        }
        if (endSideContainer.paddingStart != inset) {
            endSideContainer.setPaddingRelative(
                inset,
                endSideContainer.paddingTop,
                endSideContainer.paddingEnd,
                endSideContainer.paddingBottom,
            )
        }
    }

    companion object {
        const val POSITION_LEFT = "left"
        const val POSITION_CENTER = "center"
        const val POSITION_RIGHT = "right"

        /** Installs the positioner on a freshly inflated PhoneStatusBarView. Idempotent. */
        @JvmStatic
        fun install(phoneStatusBarView: ViewGroup) {
            if (phoneStatusBarView.getTag(R.id.clock) is LoxyClockPositioner) return
            try {
                val positioner = LoxyClockPositioner(phoneStatusBarView)
                phoneStatusBarView.setTag(R.id.clock, positioner)
            } catch (e: RuntimeException) {
                android.util.Log.e("LoxyClockPositioner", "Unable to install", e)
            }
        }
    }
}
