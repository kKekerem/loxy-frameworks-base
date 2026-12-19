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

package com.android.systemui.loxy.power

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxySquircleDrawable
import com.android.systemui.res.R
import com.loxy.common.LoxyMaterial
import com.loxy.common.LoxySprings
import com.loxy.common.LoxySquircle
import kotlin.math.max
import kotlin.math.min

/**
 * Loxy power menu for [com.loxy.common.LoxyKeys.POWER_MENU_STYLE] "slide" (the default since
 * 10 Nov) and "side"; "pills" keeps the AOSP GlobalActionsDialogLite (with Loxy material).
 *
 * - slide: iOS-like "slide to power off" track, the other actions as Material 3 style tonal
 *   squircle tiles with their label, and a cancel pill at the bottom; everything springs in and
 *   gives a little when pressed.
 * - side: a vertical list of glass pills docked to the right edge.
 *
 * All motion uses springs (constitution Madde 24); shapes are superellipses.
 */
class LoxyPowerMenu(
    private val context: Context,
    private val style: String,
    entries: List<Entry>,
    private val onDismissed: Runnable,
) {
    /** One power menu action. [kind] is one of the KIND_* constants. */
    class Entry(
        @JvmField val icon: Drawable?,
        @JvmField val label: CharSequence,
        @JvmField val kind: Int,
        @JvmField val action: Runnable,
    )

    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val powerOff: Entry? = entries.firstOrNull { it.kind == KIND_POWER_OFF }
    private val others: List<Entry> =
        entries.filter { it !== powerOff }.sortedBy { if (it.kind == KIND_RESTART) 0 else 1 }
    private val dialog = Dialog(context, R.style.Theme_SystemUI_Dialog_GlobalActionsLite)

    val isShowing: Boolean
        get() = dialog.isShowing

    fun show() {
        val root = FrameLayout(context)
        root.setOnClickListener { dismiss() }
        if (style == STYLE_SIDE) buildSide(root) else buildSlide(root)
        dialog.setContentView(root)
        dialog.setOnDismissListener { onDismissed.run() }
        configureWindow()
        dialog.show()
    }

    fun dismiss() {
        if (dialog.isShowing) dialog.dismiss()
    }

    private fun configureWindow() {
        val window = dialog.window ?: return
        window.setType(WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL)
        window.addPrivateFlags(WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val attrs = window.attributes
        attrs.title = "LoxyPowerMenu"
        attrs.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        attrs.dimAmount = LoxyMaterials.dimAmount(LoxyMaterial.POWER, 0.6f)
        window.attributes = attrs
        // 215e-3 (16 Dec): the blur is the window's lowest child layer, not FLAG_BLUR_BEHIND, so the system
        // glass of the pills (one layer above it) bends the blurred scene instead of being frosted by it.
        com.android.internal.loxy.LoxyMaterial.setWindowBlur(
            window.decorView,
            if (LoxyMaterials.wantsBackdropBlur(LoxyMaterial.POWER)) {
                LoxyMaterials.blurRadiusPx(LoxyMaterial.POWER, 0)
            } else {
                0
            },
        )
    }

    // ------------------------------------------------------------------------------------ side

    private fun buildSide(root: FrameLayout) {
        val column =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
        val ordered = listOfNotNull(powerOff) + others
        ordered.forEachIndexed { index, entry ->
            val pill = makePill(entry)
            val lp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            if (index > 0) lp.topMargin = dp(10f)
            column.addView(pill, lp)
            springIn(pill, DynamicAnimation.TRANSLATION_X, dp(160f).toFloat(), index)
        }
        root.addView(
            column,
            FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL,
                )
                .apply { marginEnd = dp(16f) },
        )
    }

    private fun makePill(entry: Entry): View {
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56f)
                setPaddingRelative(dp(18f), dp(10f), dp(22f), dp(10f))
                systemGlassOn(this, dp(28f).toFloat())
                isClickable = true
                isFocusable = true
                contentDescription = entry.label
                setOnClickListener { runEntry(entry) }
            }
        row.addView(icon(entry, dp(24f), Color.WHITE))
        row.addView(
            label(entry.label, 15f, Color.WHITE),
            LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                .apply { marginStart = dp(14f) },
        )
        return row
    }

    // ----------------------------------------------------------------------------------- slide

    private fun buildSlide(root: FrameLayout) {
        val column =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
        val screenWidth = context.resources.displayMetrics.widthPixels
        var index = 0
        powerOff?.let { entry ->
            val track = SlideToPowerView(context, entry)
            val width = min(screenWidth - dp(64f), dp(340f))
            column.addView(track, LinearLayout.LayoutParams(width, dp(64f)))
            springIn(track, DynamicAnimation.TRANSLATION_Y, -dp(80f).toFloat(), index++)
        }
        if (others.isNotEmpty()) {
            val perRow = 4
            var rowView: LinearLayout? = null
            others.forEachIndexed { i, entry ->
                if (i % perRow == 0) {
                    rowView =
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_HORIZONTAL
                        }
                    column.addView(
                        rowView,
                        LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { topMargin = dp(if (i == 0) 36f else 18f) },
                    )
                }
                val button = makeRoundButton(entry)
                rowView?.addView(
                    button,
                    LinearLayout.LayoutParams(dp(78f), ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                springIn(button, DynamicAnimation.TRANSLATION_Y, dp(40f).toFloat(), index++)
            }
        }
        root.addView(
            column,
            FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                )
                .apply { topMargin = (context.resources.displayMetrics.heightPixels * 0.18f).toInt() },
        )

        val cancel =
            TextView(context).apply {
                text = context.getString(R.string.loxy_power_cancel)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minWidth = dp(140f)
                minHeight = dp(52f)
                setPaddingRelative(dp(28f), 0, dp(28f), 0)
                systemGlassOn(this, dp(26f).toFloat())
                isClickable = true
                isFocusable = true
                setOnClickListener { dismiss() }
            }
        pressSpring(cancel, cancel)
        root.addView(
            cancel,
            FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                )
                .apply { bottomMargin = dp(56f) },
        )
        springIn(cancel, DynamicAnimation.TRANSLATION_Y, dp(60f).toFloat(), index)
    }

    private fun makeRoundButton(entry: Entry): View {
        val column =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                contentDescription = entry.label
                setOnClickListener { runEntry(entry) }
            }
        // A tonal tile (M3 shape family "large", drawn as a Loxy squircle) rather than a disc.
        val tile =
            FrameLayout(context).apply { systemGlassOn(this, dp(24f).toFloat()) }
        tile.addView(
            icon(entry, dp(28f), Color.WHITE),
            FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER),
        )
        column.addView(tile, LinearLayout.LayoutParams(dp(68f), dp(68f)))
        pressSpring(column, tile)
        column.addView(
            label(entry.label, 12f, 0xD9FFFFFF.toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 2
            },
            LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                .apply { topMargin = dp(6f) },
        )
        return column
    }

    // ---------------------------------------------------------------------------------- shared

    private fun runEntry(entry: Entry) {
        dismiss()
        // Let the window go away first (screenshots, shutdown UI...).
        handler.post { entry.action.run() }
    }

    /**
     * 215e-3 (16 Dec): the system glass of the "dugme" place on [v] (the user's kind for buttons in Loxy UI); the
     * drawn tint stays only where that place is off.
     */
    private fun systemGlassOn(v: View, radius: Float) {
        val d = glass(radius)
        v.background = d
        (d as? LoxySquircleDrawable)?.systemGlass = LoxyMaterials.systemGlass(v, POWER_GLASS_PLACE)
    }

    private fun glass(radius: Float): Drawable =
        LoxySquircleDrawable(
            LoxyMaterials.glassTint(LoxyMaterial.POWER),
            radius,
            LoxySquircle.N_CARD,
            LoxyMaterials.wantsSpecularEdge(LoxyMaterial.POWER) ||
                !LoxyMaterials.deviceSupportsBlur(),
        )

    private fun icon(entry: Entry, size: Int, tint: Int): ImageView =
        ImageView(context).apply {
            val d = entry.icon?.constantState?.newDrawable()?.mutate() ?: entry.icon?.mutate()
            d?.setTint(tint)
            setImageDrawable(d)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(size, size)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    private fun label(text: CharSequence, sizeSp: Float, color: Int): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    /** Spring entrance from [offset] along [property]; later items start slightly later. */
    private fun springIn(
        view: View,
        property: DynamicAnimation.ViewProperty,
        offset: Float,
        order: Int,
    ) {
        property.setValue(view, offset)
        view.alpha = 0f
        val stiffness = LoxySprings.ISLAND[0]
        val damping = LoxySprings.ISLAND[1]
        handler.postDelayed(
            {
                view.alpha = 1f
                SpringAnimation(view, property, 0f)
                    .setSpring(
                        SpringForce(0f).setStiffness(stiffness).setDampingRatio(damping)
                    )
                    .start()
            },
            order * 28L,
        )
    }

    /** Pressing [target] swells [view] like the system button; letting go it springs back past its size. */
    private fun pressSpring(target: View, view: View) {
        val force = SpringForce(1f).setStiffness(PRESS_STIFFNESS).setDampingRatio(PRESS_DAMPING)
        val sx = SpringAnimation(view, DynamicAnimation.SCALE_X).setSpring(force)
        val sy = SpringAnimation(view, DynamicAnimation.SCALE_Y).setSpring(force)
        target.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx.animateToFinalPosition(PRESS_SCALE)
                    sy.animateToFinalPosition(PRESS_SCALE)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    sx.animateToFinalPosition(1f)
                    sy.animateToFinalPosition(1f)
                }
            }
            false // the click still goes to the view
        }
    }

    private fun dp(value: Float): Int = (value * density + 0.5f).toInt()

    /** "slide to power off" track. Releasing past 85 % powers off; otherwise springs back. */
    private inner class SlideToPowerView(context: Context, private val entry: Entry) :
        View(context) {
        private val trackPath = Path()
        private val thumbPath = Path()
        private val rect = RectF()
        private val thumbRect = RectF()
        private val trackPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = LoxyMaterials.glassTint(LoxyMaterial.POWER)
            }
        private val rimPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f
                color = 0x40FFFFFF
            }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val textPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 17f * density
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }
        private val labelText = context.getString(R.string.loxy_power_slide_to_power_off)
        private val iconDrawable: Drawable? =
            entry.icon?.constantState?.newDrawable()?.mutate()?.apply {
                setTint(0xFFFF453A.toInt())
            }
        private var progress = 0f
        private var dragging = false
        private var downX = 0f
        private var downProgress = 0f
        private var completed = false
        private val holder = FloatValueHolder(0f)
        private val spring =
            SpringAnimation(holder)
                .setSpring(
                    SpringForce(0f)
                        .setStiffness(LoxySprings.BASELINE[0])
                        .setDampingRatio(LoxySprings.BASELINE[1])
                )
                .addUpdateListener { _, value, _ ->
                    progress = value.coerceIn(0f, 1f)
                    invalidate()
                }

        // 215e-3: the track is system glass (a capsule outline); the drawn track only when the place is off
        private val trackGlass: Boolean

        init {
            isClickable = true
            isFocusable = true
            contentDescription = entry.label
            outlineProvider =
                object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                    }
                }
            trackGlass = LoxyMaterials.systemGlass(this, POWER_GLASS_PLACE)
        }

        private val inset: Float
            get() = 4f * density

        private val thumbSize: Float
            get() = height - 2 * inset

        private val travel: Float
            get() = max(1f, width - 2 * inset - thumbSize)

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rect.set(0f, 0f, w.toFloat(), h.toFloat())
            trackPath.reset()
            LoxySquircle.addRect(trackPath, rect, h / 2f, LoxySquircle.N_CARD)
        }

        override fun onDraw(canvas: Canvas) {
            if (!trackGlass) {
                canvas.drawPath(trackPath, trackPaint)
                canvas.drawPath(trackPath, rimPaint)
            }
            textPaint.alpha = ((1f - progress * 1.6f).coerceIn(0f, 1f) * 200).toInt()
            val fm = textPaint.fontMetrics
            canvas.drawText(
                labelText,
                width / 2f + thumbSize / 3f,
                height / 2f - (fm.ascent + fm.descent) / 2f,
                textPaint,
            )
            val left = inset + travel * progress
            thumbRect.set(left, inset, left + thumbSize, inset + thumbSize)
            thumbPath.reset()
            LoxySquircle.addRect(thumbPath, thumbRect, thumbSize / 2f, LoxySquircle.N_CARD)
            canvas.drawPath(thumbPath, thumbPaint)
            iconDrawable?.let {
                val s = (thumbSize * 0.42f).toInt()
                val cx = thumbRect.centerX().toInt()
                val cy = thumbRect.centerY().toInt()
                it.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
                it.draw(canvas)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (completed) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val thumbLeft = inset + travel * progress
                    dragging = event.x in (thumbLeft - inset)..(thumbLeft + thumbSize + inset)
                    if (dragging) {
                        spring.cancel()
                        downX = event.x
                        downProgress = progress
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        progress = (downProgress + (event.x - downX) / travel).coerceIn(0f, 1f)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        if (event.actionMasked == MotionEvent.ACTION_UP && progress >= 0.85f) {
                            complete()
                        } else {
                            holder.value = progress
                            spring.animateToFinalPosition(0f)
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        /** Accessibility / keyboard activation powers off directly. */
        override fun performClick(): Boolean {
            super.performClick()
            complete()
            return true
        }

        private fun complete() {
            if (completed) return
            completed = true
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            holder.value = progress
            spring.animateToFinalPosition(1f)
            runEntry(entry)
        }
    }

    companion object {
        /** The system button's press (Stüdyo düğme v7, LoxyButton): swells 8.5 %, springs back past its size. */
        private const val PRESS_SCALE = 1.085f
        private const val PRESS_STIFFNESS = 700f
        private const val PRESS_DAMPING = 0.56f

        /** 215e-3: the glass place of the power menu's buttons (LoxyMaterial.PLACES). */
        private const val POWER_GLASS_PLACE = "dugme"

        const val STYLE_PILLS = "pills"
        const val STYLE_SLIDE = "slide"
        const val STYLE_SIDE = "side"

        const val KIND_OTHER = 0
        const val KIND_POWER_OFF = 1
        const val KIND_RESTART = 2

        @JvmStatic
        fun isCustomStyle(style: String?): Boolean = style == STYLE_SLIDE || style == STYLE_SIDE
    }
}
