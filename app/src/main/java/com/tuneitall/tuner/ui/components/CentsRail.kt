package com.tuneitall.tuner.ui.components

import android.content.res.Resources
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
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

@Composable
fun CentsRail(
    cents: Double?,
    inTune: Boolean,
    idleText: String,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val railColor = MaterialTheme.colorScheme.onBackground
    val markerColor = if (inTune) inTuneColor() else MaterialTheme.colorScheme.onBackground
    val displayText = cents?.let { stringResource(R.string.cents_value, it) } ?: idleText
    val labelWidth = RULER_LABEL_WIDTH * LocalDensity.current.fontScale
    val rulerPadding = labelWidth / 2

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier.semantics { stateDescription = resources.centsDescription(cents, inTune, idleText) },
        ) {
            Text(
                text = displayText,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.headlineSmall,
                // A separate layer keeps each new value from redrawing the rest of the screen.
                modifier = Modifier.graphicsLayer().testTag("signed_cents"),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .padding(horizontal = rulerPadding)
                    .testTag("cents_rail_canvas"),
            ) {
                RailTicks(railColor)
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

@Composable
private fun RailTicks(color: Color) {
    Canvas(Modifier.fillMaxSize()) {
        val centerY = size.height * RAIL_CENTER_RATIO
        drawLine(
            color = color,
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
                tick % 5 == 0 -> 14.dp.toPx()
                else -> 8.dp.toPx()
            }
            drawLine(
                color = color,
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
            cap = StrokeCap.Square,
        )
    }
}

// Read only by accessibility services, so ordinary readings skip the plural lookup.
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
private val RULER_LABEL_WIDTH = 32.dp

private val NEEDLE_LAYER_WIDTH = 8.dp

// Lags by less than one microphone hop and never overshoots the reading.
private val NEEDLE_SPRING = spring<Float>(Spring.DampingRatioNoBouncy, stiffness = 3_000f)
