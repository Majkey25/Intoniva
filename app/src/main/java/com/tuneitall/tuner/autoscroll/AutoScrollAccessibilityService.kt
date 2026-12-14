package com.tuneitall.tuner.autoscroll

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoScrollState(
    val running: Boolean = false,
    val speed: Int? = null,
    val connected: Boolean = false,
)

class AutoScrollAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var runGeneration = 0L
    private var lastCancelledAt = -1L
    private var speedLevel = AutoScrollSpeed.DEFAULT_LEVEL
    private val nextBatch = Runnable(::dispatchNextBatch)
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stop()
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onServiceConnected() {
        instance = this
        speedLevel = AutoScrollPreferences(this).speed
        publishState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = stop()

    override fun onDestroy() {
        unregisterReceiver(screenOffReceiver)
        stop()
        if (instance === this) {
            instance = null
            mutableState.value = mutableState.value.copy(connected = false)
        }
        super.onDestroy()
    }

    fun start(speed: Int): Boolean {
        stop()
        speedLevel = AutoScrollSpeed.clamp(speed)
        running = true
        publishState()
        return dispatchNextBatch()
    }

    fun stop() {
        runGeneration++
        lastCancelledAt = -1L
        running = false
        handler.removeCallbacks(nextBatch)
        publishState()
    }

    // A real touch can cancel Android's injected swipe before the overlay receives ACTION_DOWN.
    fun cancelledDuringTouch(downTime: Long): Boolean = lastCancelledAt >= downTime

    private fun dispatchNextBatch(): Boolean {
        if (!running) return false
        val screenAvailable = getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!screenAvailable || !AutoScrollPermissionState.canDrawOverlays(this)) {
            stop()
            return false
        }
        val generation = runGeneration
        val profile = AutoScrollGestureProfileFactory.create(AutoScrollSettings.defaults, speedLevel)
        val width = resources.displayMetrics.widthPixels
        val height = resources.displayMetrics.heightPixels
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val startY = height * profile.startYFraction
        val endY = profile.endYPixels(height, touchSlop, maxOf(width, height))
        // Cross both ordinary and paging slop before the long-press deadline.
        val durationMs = profile.durationForTravelMs(startY - endY, touchSlop, ViewConfiguration.getLongPressTimeout())
        val path = Path().apply {
            moveTo(width * GESTURE_X_FRACTION, startY)
            lineTo(width * GESTURE_X_FRACTION, endY)
        }
        val builder = GestureDescription.Builder()
        gestureStartTimes(profile, GestureDescription.getMaxStrokeCount()).forEach { startTime ->
            builder.addStroke(GestureDescription.StrokeDescription(path, startTime, durationMs))
        }
        val accepted = dispatchGesture(
            builder.build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (generation == runGeneration && running) {
                        handler.postDelayed(nextBatch, profile.gestureDurationMs - durationMs)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (generation == runGeneration) {
                        stop()
                        lastCancelledAt = SystemClock.uptimeMillis()
                    }
                }
            },
            null,
        )
        if (!accepted) stop()
        return accepted
    }

    private fun publishState() {
        if (instance === this) mutableState.value = AutoScrollState(running, speedLevel, connected = true)
    }

    companion object {
        private val mutableState = MutableStateFlow(AutoScrollState())
        val state: StateFlow<AutoScrollState> = mutableState.asStateFlow()

        fun updateSpeed(speed: Int) {
            val level = AutoScrollSpeed.clamp(speed)
            instance?.speedLevel = level
            mutableState.value = mutableState.value.copy(speed = level)
        }

        @Volatile
        var instance: AutoScrollAccessibilityService? = null
            private set
    }
}
