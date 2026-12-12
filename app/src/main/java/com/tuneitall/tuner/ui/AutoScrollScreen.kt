package com.tuneitall.tuner.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tuneitall.tuner.R
import com.tuneitall.tuner.ui.theme.mutedBackgroundColor
import com.tuneitall.tuner.autoscroll.AutoScrollOverlayService
import com.tuneitall.tuner.autoscroll.AutoScrollAccessibilityService
import com.tuneitall.tuner.autoscroll.AutoScrollPermissionState
import com.tuneitall.tuner.autoscroll.AutoScrollPreferences
import com.tuneitall.tuner.autoscroll.AutoScrollSpeed
import kotlin.math.roundToInt

@Composable
fun AutoScrollRoute() {
    val context = LocalContext.current
    val preferences = remember(context) { AutoScrollPreferences(context) }
    var overlayAllowed by rememberSaveable { mutableStateOf(AutoScrollPermissionState.canDrawOverlays(context)) }
    var accessibilityEnabled by rememberSaveable { mutableStateOf(AutoScrollPermissionState.isAccessibilityEnabled(context)) }
    val scrollState by AutoScrollAccessibilityService.state.collectAsStateWithLifecycle()
    val speed = scrollState.speed ?: preferences.speed
    var disclosureAccepted by remember { mutableStateOf(preferences.disclosureAccepted) }
    val controlsVisible by AutoScrollOverlayService.visible.collectAsStateWithLifecycle()

    LifecycleResumeEffect(context) {
        val wasReady = overlayAllowed && accessibilityEnabled
        overlayAllowed = AutoScrollPermissionState.canDrawOverlays(context)
        accessibilityEnabled = AutoScrollPermissionState.isAccessibilityEnabled(context)
        if (!wasReady && overlayAllowed && accessibilityEnabled) {
            AutoScrollOverlayService.showIfReady(context)
        }
        disclosureAccepted = preferences.disclosureAccepted
        AutoScrollAccessibilityService.updateSpeed(preferences.speed)
        onPauseOrDispose { }
    }

    AutoScrollScreen(
        overlayAllowed = overlayAllowed,
        accessibilityEnabled = accessibilityEnabled,
        disclosureAccepted = disclosureAccepted,
        speed = speed,
        onSpeedChanged = {
            preferences.speed = AutoScrollSpeed.clamp(it)
            AutoScrollAccessibilityService.updateSpeed(preferences.speed)
        },
        onOpenOverlaySettings = {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri(),
                ),
            )
        },
        onOpenAccessibilitySettings = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        onDisclosureAccepted = {
            disclosureAccepted = true
            preferences.disclosureAccepted = true
        },
        onShowControls = {
            if (controlsVisible) {
                context.stopService(Intent(context, AutoScrollOverlayService::class.java))
            } else {
                AutoScrollOverlayService.showIfReady(context)
            }
        },
        controlsVisible = controlsVisible,
        running = scrollState.running,
        showAppBubbleInstructions = LocalResources.current.getBoolean(R.bool.auto_scroll_app_bubbles),
        onOpenHome = {
            context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        },
    )
}

@Composable
fun AutoScrollScreen(
    overlayAllowed: Boolean,
    accessibilityEnabled: Boolean,
    disclosureAccepted: Boolean = false,
    speed: Int,
    onSpeedChanged: (Int) -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onDisclosureAccepted: () -> Unit = {},
    onShowControls: () -> Unit,
    showAppBubbleInstructions: Boolean = false,
    controlsVisible: Boolean = false,
    running: Boolean = false,
    onOpenHome: () -> Unit = {},
) {
    val decreaseSpeedDescription = stringResource(R.string.auto_scroll_decrease_speed)
    val increaseSpeedDescription = stringResource(R.string.auto_scroll_increase_speed)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("auto_scroll_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.auto_scroll_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.auto_scroll_description), style = MaterialTheme.typography.bodyMedium)
        AutoScrollAccessibilityPermission(
            accessibilityEnabled, disclosureAccepted, onDisclosureAccepted, onOpenAccessibilitySettings,
        )
        PermissionRow(
            title = stringResource(R.string.auto_scroll_overlay_permission),
            granted = overlayAllowed,
            action = stringResource(R.string.auto_scroll_allow_overlay),
            onClick = onOpenOverlaySettings,
            tag = "auto_scroll_overlay_permission",
            actionTag = "auto_scroll_overlay_action",
        )
        Text(
            stringResource(R.string.auto_scroll_speed),
            modifier = Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { onSpeedChanged(AutoScrollSpeed.stepDown(speed)) },
                enabled = speed > AutoScrollSpeed.MIN_LEVEL,
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = decreaseSpeedDescription
                },
            ) { Text("−") }
            Text(
                AutoScrollSpeed.clamp(speed).toString(),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("auto_scroll_speed"),
            )
            OutlinedButton(
                onClick = { onSpeedChanged(AutoScrollSpeed.stepUp(speed)) },
                enabled = speed < AutoScrollSpeed.MAX_LEVEL,
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = increaseSpeedDescription
                },
            ) { Text("+") }
        }
        AutoScrollSpeedSlider(speed, onSpeedChanged)
        Button(
            onClick = onShowControls,
            enabled = controlsVisible || (overlayAllowed && accessibilityEnabled && !running),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("auto_scroll_show_controls"),
        ) {
            Icon(painterResource(R.drawable.ic_auto_scroll), null, Modifier.padding(end = 8.dp).size(24.dp))
            Text(stringResource(when {
                controlsVisible -> R.string.auto_scroll_close_bubble
                running -> R.string.auto_scroll_running
                else -> R.string.auto_scroll_show_controls
            }))
        }
        Text(
            stringResource(R.string.auto_scroll_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = mutedBackgroundColor(),
        )
        if (showAppBubbleInstructions) {
            var expanded by rememberSaveable { mutableStateOf(false) }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.align(Alignment.CenterHorizontally).testTag("auto_scroll_system_bubble"),
            ) {
                Text(stringResource(R.string.auto_scroll_system_bubble))
                Icon(painterResource(R.drawable.ic_expand_more), null)
            }
            if (expanded) {
                Text(stringResource(R.string.auto_scroll_bubble_instructions))
                OutlinedButton(
                    onClick = onOpenHome,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auto_scroll_open_home"),
                ) {
                    Text(stringResource(R.string.auto_scroll_open_home))
                }
            }
        }
    }
}

@Composable
internal fun AutoScrollBubbleControls(
    taskId: Int,
    startWhenHidden: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember(context) { AutoScrollPreferences(context) }
    var accessibilityEnabled by remember { mutableStateOf(AutoScrollPermissionState.isAccessibilityEnabled(context)) }
    var disclosureAccepted by remember { mutableStateOf(preferences.disclosureAccepted) }
    val state by AutoScrollAccessibilityService.state.collectAsStateWithLifecycle()
    val speed = state.speed ?: preferences.speed
    val active = state.bubbleTaskId == taskId || startWhenHidden
    LifecycleResumeEffect(context) {
        accessibilityEnabled = AutoScrollPermissionState.isAccessibilityEnabled(context)
        disclosureAccepted = preferences.disclosureAccepted
        onPauseOrDispose { }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.auto_scroll_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        if (!accessibilityEnabled) {
            AutoScrollAccessibilityPermission(
                enabled = false,
                disclosureAccepted = disclosureAccepted,
                onDisclosureAccepted = {
                    preferences.disclosureAccepted = true
                    disclosureAccepted = true
                },
                onOpenSettings = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            )
        }
        if (startWhenHidden) Text(stringResource(R.string.auto_scroll_bubble_hide_to_start))
        Text(stringResource(R.string.auto_scroll_speed_level, speed))
        AutoScrollSpeedSlider(speed) {
            preferences.speed = it
            AutoScrollAccessibilityService.updateSpeed(it)
        }
        Button(
            onClick = if (active) onStop else onStart,
            enabled = active || accessibilityEnabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (active) R.string.auto_scroll_stop else R.string.auto_scroll_start))
        }
    }
}

@Composable
private fun AutoScrollSpeedSlider(speed: Int, onSpeedChanged: (Int) -> Unit) {
    val speedDescription = stringResource(R.string.auto_scroll_speed)
    val level = AutoScrollSpeed.clamp(speed)
    Slider(
        value = level.toFloat(),
        onValueChange = { onSpeedChanged(it.roundToInt()) },
        valueRange = AutoScrollSpeed.MIN_LEVEL.toFloat()..AutoScrollSpeed.MAX_LEVEL.toFloat(),
        steps = AutoScrollSpeed.MAX_LEVEL - AutoScrollSpeed.MIN_LEVEL - 1,
        modifier = Modifier.fillMaxWidth().testTag("auto_scroll_speed_slider").semantics {
            contentDescription = speedDescription
            stateDescription = level.toString()
        },
    )
}

@Composable
private fun AutoScrollAccessibilityPermission(
    enabled: Boolean,
    disclosureAccepted: Boolean,
    onDisclosureAccepted: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var showDisclosure by rememberSaveable { mutableStateOf(false) }
    if (showDisclosure) {
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            title = { Text(stringResource(R.string.auto_scroll_disclosure_title)) },
            text = { Text(stringResource(R.string.auto_scroll_disclosure_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDisclosureAccepted()
                        showDisclosure = false
                        onOpenSettings()
                    },
                    modifier = Modifier.testTag("auto_scroll_disclosure_continue"),
                    colors = dialogTextButtonColors(),
                ) {
                    Text(stringResource(R.string.auto_scroll_disclosure_continue))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDisclosure = false },
                    modifier = Modifier.testTag("auto_scroll_disclosure_cancel"),
                    colors = dialogTextButtonColors(),
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
            modifier = Modifier.testTag("auto_scroll_disclosure"),
        )
    }
    PermissionRow(
        title = stringResource(R.string.auto_scroll_accessibility_permission),
        granted = enabled,
        action = stringResource(R.string.auto_scroll_enable_accessibility),
        onClick = { if (disclosureAccepted) onOpenSettings() else showDisclosure = true },
        tag = "auto_scroll_accessibility_permission",
        actionTag = "auto_scroll_accessibility_action",
    )
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    action: String,
    onClick: () -> Unit,
    tag: String,
    actionTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (granted) {
            Icon(
                painterResource(R.drawable.ic_setting_check_circle),
                stringResource(R.string.auto_scroll_permission_ready),
                Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        } else {
            OutlinedButton(
                onClick = onClick,
                modifier = Modifier.heightIn(min = 48.dp).testTag(actionTag),
            ) {
                Text(action)
            }
        }
    }
}
