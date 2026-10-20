/*
 * Copyright (C) 2021 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.statusbar.notification.row.wrapper

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.internal.widget.CachingIconView
import com.android.internal.widget.CallLayout
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.NotificationFadeAware
import com.android.systemui.statusbar.notification.NotificationUtils
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow

/** Wraps a notification containing a call template */
class NotificationCallTemplateViewWrapper
constructor(ctx: Context, view: View, row: ExpandableNotificationRow) :
    NotificationTemplateViewWrapper(ctx, view, row) {

    private val minHeightWithActions: Int =
        NotificationUtils.getFontScaledHeight(ctx, R.dimen.notification_max_height)
    private val callLayout: CallLayout = view as CallLayout

    private lateinit var conversationIconContainer: View
    private lateinit var conversationIconView: CachingIconView
    private lateinit var conversationBadgeBg: View
    private lateinit var expandBtn: View
    private lateinit var appName: View
    private lateinit var conversationTitleView: View

    private fun resolveViews() {
        with(callLayout) {
            conversationIconContainer =
                requireViewById(com.android.internal.R.id.conversation_icon_container)
            conversationIconView = requireViewById(com.android.internal.R.id.conversation_icon)
            conversationBadgeBg =
                requireViewById(com.android.internal.R.id.conversation_icon_badge_bg)
            expandBtn = requireViewById(com.android.internal.R.id.expand_button)
            appName = requireViewById(com.android.internal.R.id.app_name_text)
            conversationTitleView = requireViewById(com.android.internal.R.id.title)
        }
    }

    override fun onContentUpdated(row: ExpandableNotificationRow) {
        // Reinspect the notification. Before the super call, because the super call also updates
        // the transformation types and we need to have our values set by then.
        resolveViews()
        super.onContentUpdated(row)
        adjustCallLayout()
    }

    private fun adjustCallLayout() {
        val d = callLayout.resources.displayMetrics.density
        // 1. Ensure title and text do not overflow or clip
        if (::conversationTitleView.isInitialized && conversationTitleView is TextView) {
            val tv = conversationTitleView as TextView
            tv.isSingleLine = true
            tv.ellipsize = TextUtils.TruncateAt.END
        }
        val mainText = callLayout.findViewById<TextView>(com.android.internal.R.id.text)
        mainText?.let { tv ->
            tv.isSingleLine = true
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.maxLines = 1
        }

        // 2. Prevent right margin text clipping under expand / right icon
        val vanishingFrame = callLayout.findViewById<View>(com.android.internal.R.id.notification_main_column)
        vanishingFrame?.let { v ->
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
            val endMargin = (48f * d).toInt()
            if (lp != null && lp.marginEnd < endMargin) {
                lp.marginEnd = endMargin
                v.layoutParams = lp
            }
        }

        // 3. Gracefully fit action buttons without truncation or clipping
        val actionsLayout = callLayout.findViewById<ViewGroup>(com.android.internal.R.id.actions)
        if (actionsLayout != null) {
            val count = actionsLayout.childCount
            val hPad = if (count > 2) (6f * d).toInt() else (10f * d).toInt()
            val vPad = (8f * d).toInt()
            for (i in 0 until count) {
                val btn = actionsLayout.getChildAt(i)
                if (btn is TextView) {
                    btn.isSingleLine = true
                    btn.ellipsize = TextUtils.TruncateAt.END
                    btn.maxLines = 1
                    btn.setPadding(hPad, vPad, hPad, vPad)
                    if (count > 2) {
                        btn.textSize = 12f
                    }
                }
                val lp = btn.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.marginStart = (4f * d).toInt()
                    lp.marginEnd = (4f * d).toInt()
                    btn.layoutParams = lp
                }
            }
        }
    }

    override fun updateTransformedTypes() {
        // This also clears the existing types
        super.updateTransformedTypes()
        addTransformedViews(appName, conversationTitleView)
        addViewsTransformingToSimilar(conversationIconView, conversationBadgeBg, expandBtn)
    }

    override fun disallowSingleClick(x: Float, y: Float): Boolean {
        val isOnExpandButton = expandBtn.visibility == View.VISIBLE && isOnView(expandBtn, x, y)
        return isOnExpandButton || super.disallowSingleClick(x, y)
    }

    override fun getMinLayoutHeight(): Int = minHeightWithActions

    /**
     * Apply the faded state as a layer type change to the face pile view which needs to have
     * overlapping contents render precisely.
     */
    override fun setNotificationFaded(faded: Boolean) {
        // Do not call super
        NotificationFadeAware.setLayerTypeForFaded(expandBtn, faded)
        NotificationFadeAware.setLayerTypeForFaded(conversationIconContainer, faded)
    }
}
