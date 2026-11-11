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

package com.android.systemui.loxy.ui

import android.content.Context
import android.graphics.RectF
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.systemui.loxy.LoxyMaterials
import com.android.systemui.loxy.LoxyTheme
import com.android.systemui.loxy.rememberLoxyBool
import com.android.systemui.loxy.rememberLoxyMaterialGeneration
import com.android.systemui.loxy.rememberLoxyString
import com.loxy.common.LoxyDesign
import com.loxy.common.LoxyKeys
import com.loxy.common.LoxySquircle

/*
 * Loxy Tasarım Dili building blocks for SystemUI Compose surfaces: G2 squircle shape, theme
 * colours, the LTD spring, the slider knob/track for Material sliders and two self-contained
 * sliders (thin line slider, thick column slider). Spring physics only; no durations.
 */

/** The LTD baseline spring (k = 900, zeta = 0.85). */
fun <T> loxySpring(): SpringSpec<T> =
    spring(dampingRatio = LoxyDesign.SPRING[1], stiffness = LoxyDesign.SPRING[0])

/**
 * G2-continuous superellipse corners ([LoxySquircle]) as a Compose [CornerBasedShape]. Produces a
 * generic outline: do not hand it to code that requires [Outline.Rounded] (e.g. Expandable
 * transitions); use [roundedFallback] there.
 */
class LoxySquircleShape(
    corner: CornerSize,
    private val exponent: Float = LoxySquircle.N_CARD,
) : CornerBasedShape(corner, corner, corner, corner) {

    constructor(
        radius: Dp,
        exponent: Float = LoxySquircle.N_CARD,
    ) : this(CornerSize(radius), exponent)

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): CornerBasedShape = LoxySquircleShape(topStart, exponent)

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        val radius = maxOf(topStart, topEnd, bottomEnd, bottomStart)
        if (radius <= 0f || size.width <= 0f || size.height <= 0f) {
            return Outline.Rectangle(Rect(Offset.Zero, size))
        }
        val path = android.graphics.Path()
        LoxySquircle.addRect(path, RectF(0f, 0f, size.width, size.height), radius, exponent)
        return Outline.Generic(path.asComposePath())
    }

    override fun equals(other: Any?): Boolean =
        other is LoxySquircleShape && other.topStart == topStart && other.exponent == exponent

    override fun hashCode(): Int = topStart.hashCode() * 31 + exponent.hashCode()
}

/** Resolved LTD colours for the current theme (light / dark / extra dark) and accent. */
@Immutable
data class LoxyColors(
    val accent: Color,
    val onAccent: Color,
    val card: Color,
    val cardPressed: Color,
    val switchOff: Color,
    val text1: Color,
    val text2: Color,
    /** Clear glass over the blurred wallpaper (quick settings tiles); never the accent. */
    val glass: Color = Color.Transparent,
    val glassPressed: Color = Color.Transparent,
)

fun loxyColorsOf(context: Context): LoxyColors {
    val accent = LoxyTheme.accent(context)
    return LoxyColors(
        accent = Color(accent),
        onAccent = Color(LoxyTheme.onColor(accent)),
        card = Color(LoxyTheme.card(context)),
        cardPressed = Color(LoxyTheme.cardPressed(context)),
        switchOff = Color(LoxyTheme.switchOff(context)),
        text1 = Color(LoxyTheme.textPrimary(context)),
        text2 = Color(LoxyTheme.textSecondary(context)),
        glass = loxyGlass(context, pressed = false),
        glassPressed = loxyGlass(context, pressed = true),
    )
}

/**
 * Glass fill of the quick settings tiles (user, 11 Nov: the panels are always transparent, no
 * black and no accent): a veil of the text colour, white on the dark theme, black on the light.
 */
private fun loxyGlass(context: Context, pressed: Boolean): Color {
    val text = Color(LoxyTheme.textPrimary(context))
    val dark = text.red + text.green + text.blue > 1.5f
    val a = if (dark) (if (pressed) 0.24f else 0.14f) else (if (pressed) 0.13f else 0.07f)
    return text.copy(alpha = a)
}

/** LTD colours; recomposes when the theme, Monet overlay, accent or extra-dark flag change. */
@Composable
fun rememberLoxyColors(): LoxyColors {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val accentKey by rememberLoxyString(LoxyKeys.ACCENT_COLOR, "")
    val extraDark by rememberLoxyBool(LoxyKeys.EXTRA_DARK_ACTIVE, false)
    return remember(context, configuration, accentKey, extraDark) { loxyColorsOf(context) }
}

/** Fill alpha (0..1) of a [com.loxy.common.LoxyMaterial] surface, opaque before init. */
@Composable
fun rememberLoxyFillAlpha(surface: String): Float {
    val generation by rememberLoxyMaterialGeneration()
    return remember(surface, generation) { LoxyMaterials.fillAlpha(surface) / 255f }
}

/** LTD slider knob: 22 dp white disc that springs to 26 dp while pressed or dragged. */
@Composable
fun LoxySliderThumb(
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val pressed by interactionSource.collectIsPressedAsState()
    val dragged by interactionSource.collectIsDraggedAsState()
    val knob by
        animateDpAsState(
            targetValue =
                if (enabled && (pressed || dragged)) LoxyDesign.SLIDER_KNOB_PRESSED.dp
                else LoxyDesign.SLIDER_KNOB.dp,
            animationSpec = loxySpring(),
            label = "LoxySliderKnob",
        )
    Box(modifier.size(LoxyDesign.SLIDER_KNOB_PRESSED.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(knob)
                .shadow(if (enabled) 3.dp else 0.dp, CircleShape)
                .background(if (enabled) Color.White else Color.White.copy(alpha = 0.38f), CircleShape)
        )
    }
}

/** Material slider colours in LTD: accent fill, neutral rail, white knob, no ticks. */
@Composable
fun loxySliderColors(colors: LoxyColors = rememberLoxyColors()): SliderColors =
    SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = colors.accent,
        activeTickColor = Color.Transparent,
        inactiveTrackColor = colors.switchOff,
        inactiveTickColor = Color.Transparent,
        disabledThumbColor = Color.White.copy(alpha = 0.38f),
        disabledActiveTrackColor = colors.accent.copy(alpha = 0.38f),
        disabledActiveTickColor = Color.Transparent,
        disabledInactiveTrackColor = colors.switchOff.copy(alpha = 0.38f),
        disabledInactiveTickColor = Color.Transparent,
    )

/**
 * LTD track for Material (Vertical)Slider: a 6 dp rail centred in a [touchSize] band so the
 * slider keeps its stock touch target and layout.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoxySliderTrack(
    sliderState: SliderState,
    colors: SliderColors,
    enabled: Boolean,
    vertical: Boolean,
    touchSize: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            if (vertical) modifier.width(touchSize).fillMaxHeight()
            else modifier.fillMaxWidth().height(touchSize),
        contentAlignment = Alignment.Center,
    ) {
        SliderDefaults.Track(
            sliderState = sliderState,
            colors = colors,
            enabled = enabled,
            trackCornerSize = (LoxyDesign.SLIDER_TRACK / 2f).dp,
            trackInsideCornerSize = (LoxyDesign.SLIDER_TRACK / 2f).dp,
            drawStopIndicator = null,
            thumbTrackGapSize = 0.dp,
            drawTick = { _, _ -> },
            modifier =
                if (vertical) Modifier.width(LoxyDesign.SLIDER_TRACK.dp)
                else Modifier.height(LoxyDesign.SLIDER_TRACK.dp),
        )
    }
}

/**
 * Self-contained LTD line slider (6 dp rail, accent fill, 22 -> 26 dp knob). [value] is 0..1;
 * the position under the finger becomes the value. Vertical sliders grow upwards.
 */
@Composable
fun LoxyLineSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    onValueChangeFinished: ((Float) -> Unit)? = null,
    contentDescription: String? = null,
) {
    val colors = rememberLoxyColors()
    val onChange by rememberUpdatedState(onValueChange)
    val onFinish by rememberUpdatedState(onValueChangeFinished)
    var pressed by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(value) }
    val knob by
        animateDpAsState(
            if (pressed) LoxyDesign.SLIDER_KNOB_PRESSED.dp else LoxyDesign.SLIDER_KNOB.dp,
            loxySpring(),
            label = "LoxyLineKnob",
        )
    val springValue by
        animateFloatAsState(
            (if (pressed) dragValue else value).coerceIn(0f, 1f),
            loxySpring(),
            label = "LoxyLineValue",
        )
    val shown = if (pressed) dragValue else springValue
    val view = LocalView.current
    Box(
        modifier
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .pointerInput(vertical) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    val pad = LoxyDesign.SLIDER_KNOB_PRESSED.dp.toPx() / 2f
                    fun valueAt(p: Offset): Float {
                        val f =
                            if (vertical) {
                                1f - (p.y - pad) / (size.height - 2 * pad).coerceAtLeast(1f)
                            } else {
                                (p.x - pad) / (size.width - 2 * pad).coerceAtLeast(1f)
                            }
                        return f.coerceIn(0f, 1f)
                    }
                    var v = valueAt(down.position)
                    dragValue = v
                    pressed = true
                    onChange(v)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.positionChanged()) {
                            v = valueAt(change.position)
                            dragValue = v
                            onChange(v)
                            change.consume()
                        }
                    }
                    pressed = false
                    onFinish?.invoke(v)
                }
            }
            .drawBehind {
                val pad = LoxyDesign.SLIDER_KNOB_PRESSED.dp.toPx() / 2f
                val rail = LoxyDesign.SLIDER_TRACK.dp.toPx()
                val r = knob.toPx() / 2f
                val f = shown.coerceIn(0f, 1f)
                val knobCenter: Offset
                if (vertical) {
                    val x = size.width / 2f
                    val top = pad
                    val bottom = size.height - pad
                    val y = bottom - (bottom - top) * f
                    drawLine(colors.switchOff, Offset(x, top), Offset(x, bottom), rail, StrokeCap.Round)
                    drawLine(colors.accent, Offset(x, y), Offset(x, bottom), rail, StrokeCap.Round)
                    knobCenter = Offset(x, y)
                } else {
                    val y = size.height / 2f
                    val start = pad
                    val end = size.width - pad
                    val x = start + (end - start) * f
                    drawLine(colors.switchOff, Offset(start, y), Offset(end, y), rail, StrokeCap.Round)
                    drawLine(colors.accent, Offset(start, y), Offset(x, y), rail, StrokeCap.Round)
                    knobCenter = Offset(x, y)
                }
                drawCircle(
                    Color.Black.copy(alpha = 0.16f),
                    r + 1.dp.toPx(),
                    knobCenter + Offset(0f, 1.dp.toPx()),
                )
                drawCircle(Color.White, r, knobCenter)
            }
    )
}

/**
 * Thick vertical column slider (control-centre style) used for brightness and volume in the
 * panel. Dragging changes the value relative to the finger movement; the fill is the accent
 * colour, the column body follows the [com.loxy.common.LoxyMaterial.SLIDER] material.
 */
@Composable
fun LoxyColumnSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDisabledClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    icon: @Composable (tint: Color) -> Unit,
) {
    val colors = rememberLoxyColors()
    val fill = rememberLoxyFillAlpha(com.loxy.common.LoxyMaterial.SLIDER)
    val currentValue by rememberUpdatedState(value)
    val onChange by rememberUpdatedState(onValueChange)
    val onFinish by rememberUpdatedState(onValueChangeFinished)
    val onDisabled by rememberUpdatedState(onDisabledClick)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(value) }
    val springValue by
        animateFloatAsState(
            (if (dragging) dragValue else value).coerceIn(0f, 1f),
            loxySpring(),
            label = "LoxyColumnValue",
        )
    val shown = if (dragging) dragValue else springValue
    val scale by
        animateFloatAsState(if (dragging) 1.03f else 1f, loxySpring(), label = "LoxyColumnScale")
    val shape = remember { LoxySquircleShape(LoxyDesign.RADIUS_L.dp) }
    val view = LocalView.current
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(colors.card.copy(alpha = fill))
            .drawBehind {
                val h = size.height * shown.coerceIn(0f, 1f)
                drawRect(colors.accent, Offset(0f, size.height - h), Size(size.width, h))
            }
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .pointerInput(enabled) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!enabled) {
                        if (waitForUpOrCancellation() != null) onDisabled?.invoke()
                        return@awaitEachGesture
                    }
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    var v = currentValue.coerceIn(0f, 1f)
                    var moved = false
                    dragValue = v
                    dragging = true
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dy = change.position.y - change.previousPosition.y
                        if (dy != 0f) {
                            moved = true
                            v = (v - dy / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            dragValue = v
                            onChange(v)
                            change.consume()
                        }
                    }
                    dragging = false
                    if (moved) onFinish(v)
                }
            }
    ) {
        val tint = if (shown > 0.16f) colors.onAccent else colors.text1
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) { icon(tint) }
    }
}
