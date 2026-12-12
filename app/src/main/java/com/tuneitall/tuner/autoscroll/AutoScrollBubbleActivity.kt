package com.tuneitall.tuner.autoscroll

import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.tuneitall.tuner.R
import com.tuneitall.tuner.storage.UserPreferences
import com.tuneitall.tuner.ui.AutoScrollBubbleControls
import com.tuneitall.tuner.ui.AutoScrollRoute
import com.tuneitall.tuner.ui.theme.AppearanceSettings
import com.tuneitall.tuner.ui.theme.ThemeMode
import com.tuneitall.tuner.ui.theme.TuneItAllTheme
import com.tuneitall.tuner.ui.theme.resolveDarkTheme

class AutoScrollBubbleActivity : ComponentActivity() {
    private var inFloatingWindow by mutableStateOf(false)
    private var startWhenHidden by mutableStateOf(false)
    private var themeMode by mutableStateOf(ThemeMode.SYSTEM)
    private var appearance by mutableStateOf(AppearanceSettings())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inFloatingWindow = isInMultiWindowMode
        setContent {
            TuneItAllTheme(darkTheme = resolveDarkTheme(themeMode, isSystemInDarkTheme()), appearance = appearance) {
                Surface(Modifier.fillMaxSize()) {
                    if (!inFloatingWindow) {
                        AutoScrollRoute()
                    } else AutoScrollBubbleControls(
                        taskId = taskId,
                        startWhenHidden = startWhenHidden,
                        onStart = {
                            if (AutoScrollAccessibilityService.instance != null) {
                                startWhenHidden = true
                            } else {
                                Toast.makeText(this, R.string.auto_scroll_start_failed, Toast.LENGTH_LONG).show()
                            }
                        },
                        onStop = ::stopScrolling,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Opening the controls stops the run, even between swipe batches.
        AutoScrollAccessibilityService.instance?.stopBubble(taskId)
    }

    override fun onResume() {
        super.onResume()
        val preferences = UserPreferences(this)
        themeMode = preferences.themeMode
        appearance = preferences.appearance
    }

    override fun onUserLeaveHint() {
        stopScrolling()
        super.onUserLeaveHint()
    }

    override fun onStop() {
        super.onStop()
        // The target app can receive gestures once the control window is hidden.
        if (isFinishing || isChangingConfigurations || !inFloatingWindow) {
            stopScrolling()
        } else if (startWhenHidden) {
            startWhenHidden = false
            AutoScrollAccessibilityService.instance?.startFromBubble(AutoScrollPreferences(this).speed, taskId)
        }
    }

    override fun onDestroy() {
        stopScrolling()
        super.onDestroy()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        inFloatingWindow = isInMultiWindowMode
        if (!isInMultiWindowMode) stopScrolling()
    }

    private fun stopScrolling() {
        startWhenHidden = false
        AutoScrollAccessibilityService.instance?.stopBubble(taskId)
    }
}
