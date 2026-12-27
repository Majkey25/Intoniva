package com.tuneitall.tuner.ui.components

import android.content.res.Resources
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tuneitall.tuner.R
import com.tuneitall.tuner.ui.theme.inTuneColor
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/** A null [tolerance] hides the target band, because there is no known target to hit. */
@Composable
fun CentsRail(
    cents: Double?,
    inTune: Boolean,
    idleText: String,
    modifier: Modifier = Modifier,
    tolerance: Int? = 3,
) {
    val resources = LocalResources.current
    val displayText = cents?.let { stringResource(R.string.cents_value, it) } ?: idleText
    val spoken = rememberSpokenCents(SpokenCents(displayText, resources.centsDescription(cents, inTune, idleText)))
    val railColor = MaterialTheme.colorScheme.onBackground
    val markerColor = if (inTune) inTuneColor() else MaterialTheme.colorScheme.onBackground
    val labelWidth = RULER_LABEL_WIDTH * LocalDensity.current.fontScale
    val rulerPadding = labelWidth / 2

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier.semantics { stateDescription = spoken.description },
        ) {
            val valueStyle = MaterialTheme.typography.headlineSmall.copy(
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
            )
            if (cents == null) {
                Text(text = idleText, style = valueStyle, modifier = Modifier.testTag("signed_cents"))
            } else {
                CentsValue(displayText, spoken.value, valueStyle)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .padding(horizontal = rulerPadding)
                    .testTag("cents_rail_canvas"),
            ) {
                RailTicks(railColor, inTuneColor(), tolerance)
                if (cents != null) RailNeedle(normalizedCentsPosition(cents), markerColor)
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 16.dp)
                    .padding(horizontal = rulerPadding)
                    .testTag("cents_ruler"),
            ) {
                val labelStep = when {
                    maxWidth / 10 >= labelWidth * 0.75f -> 10
                    maxWidth / 4 >= labelWidth * 0.75f -> 25
                    else -> 50
                }
                (-50..50 step labelStep).forEach { tick ->
                    val x = maxWidth * normalizedCentsPosition(tick.toDouble()) - labelWidth / 2
                    Text(
                        text = if (tick > 0) "+$tick" else "$tick",
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .width(labelWidth)
                            .absoluteOffset(x = x)
                            .testTag("cents_ruler_label_$tick"),
                    )
                }
            }
        }
    }
}

/** Draws the changing number in its own layer. A new value needs no layout, semantics or screen redraw. */
@Composable
private fun CentsValue(value: String, spokenValue: String, style: TextStyle) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val height = remember(measurer, style, density) { with(density) { measurer.measure(value, style).size.height.toDp() } }
    val currentValue = rememberUpdatedState(value)
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(height)
            .testTag("signed_cents")
            .semantics {
                text = AnnotatedString(spokenValue)
                getTextLayoutResult { results -> results.add(measurer.measure(currentValue.value, style)) }
            }
            .graphicsLayer()
            .drawBehind {
                val line = measurer.measure(value, style, softWrap = false, maxLines = 1)
                // Very large text shrinks to the screen width instead of losing its sign or unit.
                scale(minOf(1f, size.width / line.size.width)) {
                    drawText(line, topLeft = Offset((size.width - line.size.width) / 2f, 0f))
                }
            },
    )
}

private data class SpokenCents(val value: String, val description: String)

/**
 * Compose walks the whole screen for accessibility services after each semantics change, and Auto-scroll is one.
 * Speech cannot follow every reading, so it gets the latest value at most four times a second.
 */
@Composable
private fun rememberSpokenCents(current: SpokenCents): SpokenCents {
    val latest by rememberUpdatedState(current)
    var spoken by remember { mutableStateOf(current) }
    LaunchedEffect(Unit) {
        snapshotFlow { latest }.conflate().collect {
            spoken = it
            delay(SPOKEN_CENTS_MILLIS)
        }
    }
    return spoken
}

@Composable
private fun RailTicks(color: Color, accent: Color, tolerance: Int?) {
    Canvas(Modifier.fillMaxSize()) {
        val centerY = size.height * RAIL_CENTER_RATIO
        if (tolerance != null) {
            val radius = size.width * tolerance / 100f
            drawRoundRect(
                color = accent.copy(alpha = 0.16f),
                topLeft = Offset(size.width / 2f - radius, centerY - 18.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(radius * 2f, 36.dp.toPx()),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
            )
        }
        drawLine(
            color = color.copy(alpha = 0.4f),
            start = Offset(0f, centerY),
            end = Offset(size.width, centerY),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
        for (tick in -50..50) {
            val x = normalizedCentsPosition(tick.toDouble()) * size.width
            val height = when {
                tick == 0 -> 28.dp.toPx()
                tick % 10 == 0 -> 20.dp.toPx()
                tick % 5 == 0 -> 13.dp.toPx()
                else -> 6.dp.toPx()
            }
            drawLine(
                color = if (tick % 10 == 0) color else color.copy(alpha = 0.55f),
                start = Offset(x, centerY - height / 2f),
                end = Offset(x, centerY + height / 2f),
                strokeWidth = if (tick % 10 == 0) 2.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Glides between readings at the display rate. A new needle starts at its first reading instead of sweeping in. */
@Composable
private fun RailNeedle(position: Float, color: Color) {
    val shownPosition by animateFloatAsState(
        targetValue = position,
        animationSpec = NEEDLE_SPRING,
        // The default threshold is a whole cent. Movement below one pixel ends at once and draws no extra frames.
        visibilityThreshold = 0.001f,
        label = "tuner needle",
    )
    // Moving only this narrow layer keeps the static ticks out of every animation frame.
    Canvas(
        Modifier.layout { measurable, constraints ->
            val needle = measurable.measure(Constraints.fixed(NEEDLE_LAYER_WIDTH.roundToPx(), constraints.maxHeight))
            layout(constraints.maxWidth, constraints.maxHeight) {
                needle.placeWithLayer(-needle.width / 2, 0) { translationX = shownPosition * constraints.maxWidth }
            }
        },
    ) {
        val centerY = size.height * RAIL_CENTER_RATIO
        drawLine(
            color = color,
            start = Offset(size.width / 2f, centerY - 14.dp.toPx()),
            end = Offset(size.width / 2f, centerY + 14.dp.toPx()),
            strokeWidth = 4.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

private fun Resources.centsDescription(cents: Double?, inTune: Boolean, idleText: String): String = when {
    cents == null -> idleText
    inTune -> getString(R.string.in_tune)
    else -> abs(cents).roundToInt().let { value ->
        getQuantityString(if (cents < 0.0) R.plurals.cents_flat else R.plurals.cents_sharp, value, value)
    }
}

internal fun normalizedCentsPosition(cents: Double): Float {
    require(cents.isFinite()) { "Cents must be finite" }
    return ((cents.coerceIn(MIN_CENTS, MAX_CENTS) - MIN_CENTS) / (MAX_CENTS - MIN_CENTS)).toFloat()
}

private const val MIN_CENTS = -50.0
private const val MAX_CENTS = 50.0
private const val RAIL_CENTER_RATIO = 0.55f
private const val SPOKEN_CENTS_MILLIS = 250L
private val RULER_LABEL_WIDTH = 32.dp

private val NEEDLE_LAYER_WIDTH = 8.dp

// Lags by less than one microphone hop and does not bounce around a steady reading.
private val NEEDLE_SPRING = spring<Float>(Spring.DampingRatioNoBouncy, stiffness = 3_000f)
