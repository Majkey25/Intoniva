package com.tuneitall.tuner.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun <T> MusicChoiceGrid(
    choices: List<T>,
    columns: Int,
    selected: (T) -> Boolean,
    label: @Composable (T) -> String,
    tag: (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: (T) -> Boolean = { true },
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        choices.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { choice ->
                    val active = selected(choice)
                    val available = enabled(choice)
                    val colors = MaterialTheme.colorScheme
                    val outlined = colors.background != colors.surface || colors.surfaceContainerHigh == colors.surface
                    val foreground = if (outlined) LocalContentColor.current else colors.onSurface
                    Surface(
                        selected = active,
                        enabled = available,
                        onClick = { onSelected(choice) },
                        shape = MaterialTheme.shapes.small,
                        color = if (active) colors.primary else if (outlined) Color.Transparent else colors.surfaceContainerHigh,
                        contentColor = if (active) colors.onPrimary else foreground.copy(alpha = if (available) 1f else 0.38f),
                        border = if (!active && outlined) BorderStroke(1.dp, colors.outline) else null,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag(choice)),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(label(choice), Modifier.padding(4.dp), textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun <T> MusicTabs(
    choices: List<T>, selected: T, label: @Composable (T) -> String,
    tag: (T) -> String, onSelected: (T) -> Unit,
) {
    SecondaryTabRow(selectedTabIndex = choices.indexOf(selected), modifier = Modifier.fillMaxWidth()) {
        choices.forEach { choice ->
            Tab(
                selected = selected == choice, onClick = { onSelected(choice) },
                text = { Text(label(choice), textAlign = TextAlign.Center) },
                modifier = Modifier.heightIn(min = 48.dp).testTag(tag(choice)),
            )
        }
    }
}
