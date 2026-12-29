package com.tuneitall.tuner.autoscroll

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.IBinder
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import com.tuneitall.tuner.MainActivity
import com.tuneitall.tuner.R
import com.tuneitall.tuner.localizedContext
import com.tuneitall.tuner.storage.UserPreferences
import com.tuneitall.tuner.ui.theme.appearanceColorScheme
import com.tuneitall.tuner.ui.theme.resolveDarkTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AutoScrollOverlayService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var preferences: AutoScrollPreferences
    private var icons: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var dockSize: Point
    private var drag: Drag? = null
    private var dismissTarget: FrameLayout? = null
    private val targetLocation = IntArray(2)
    private var speed = AutoScrollSpeed.DEFAULT_LEVEL

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        preferences = AutoScrollPreferences(this)
        speed = preferences.speed
        AutoScrollAccessibilityService.updateSpeed(speed)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, notification())
        serviceScope.launch {
            AutoScrollAccessibilityService.state.collect { state ->
                speed = state.speed ?: preferences.speed
                render()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            shutdown()
            return START_NOT_STICKY
        }
        if (!AutoScrollPermissionState.canDrawOverlays(this)) {
            showMessage(R.string.auto_scroll_overlay_missing)
            shutdown()
            return START_NOT_STICKY
        }
        if (!visible.value) {
            if (!AutoScrollPermissionState.isAccessibilityEnabled(this)) {
                showMessage(R.string.auto_scroll_accessibility_missing)
                shutdown()
            } else {
                // Retry a show request whose first window never drew.
                remove(icons)
                showIcons()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mutableVisible.value = false
        serviceScope.cancel()
        AutoScrollAccessibilityService.instance?.stop()
        clearDrag()
        remove(icons)
        icons = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = icons ?: return
        val size = screenSize()
        val centerX = (drag?.startX ?: params.x) + params.width / 2
        val centerY = (drag?.startY ?: params.y) + params.height / 2
        clearDrag()
        placeIcons(
            view, size, centerX * size.x / dockSize.x.coerceAtLeast(1),
            centerY * size.y / dockSize.y.coerceAtLeast(1), view.orientation == LinearLayout.HORIZONTAL,
        )
        styleIcons(view)
        update(view, params)
    }

    private fun showIcons() {
        val view = inflate(R.layout.auto_scroll_overlay) as LinearLayout
        icons = view
        val size = screenSize()
        params = baseLayoutParams(0, 0)
        placeIcons(view, size, size.x, size.y / 2, top = false)
        styleIcons(view)
        bindIcons(view)
        render()
        if (!add(view, params)) return
        animateIn(view)
    }

    private fun placeIcons(view: LinearLayout, size: Point, centerX: Int, centerY: Int, top: Boolean) {
        dockSize = size
        val margin = dp(OVERLAY_MARGIN_DP)
        view.orientation = if (top) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(natural, natural)
        if (top && view.measuredWidth > size.x) {
            view.orientation = LinearLayout.VERTICAL
            view.measure(natural, natural)
        }
        params.width = view.measuredWidth
        params.height = view.measuredHeight
        val x = centerX - params.width / 2
        if (view.orientation == LinearLayout.HORIZONTAL) {
            params.x = AutoScrollOverlayPositioning.clampX(x, size.x, params.width, 0)
            params.y = margin
        } else {
            params.x = AutoScrollOverlayPositioning.snapToEdge(x, size.x, params.width)
            params.y = AutoScrollOverlayPositioning.columnY(centerY, size.y, params.height, margin, dp(TOP_SNAP_DP))
        }
    }

    private fun bindIcons(view: LinearLayout) {
        view.isMotionEventSplittingEnabled = false
        if (Build.VERSION.SDK_INT >= 29) {
            // An inward drag from the docked icons must not navigate back in the app underneath.
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
            }
        }
        val listener = View.OnTouchListener(::onTouch)
        view.children.forEach { icon ->
            icon.setOnTouchListener(listener)
            ViewCompat.replaceAccessibilityAction(
                icon, AccessibilityActionCompat.ACTION_DISMISS, view.context.getString(R.string.auto_scroll_close_controls),
            ) { _, _ ->
                shutdown()
                true
            }
        }
        view.findViewById<Button>(R.id.autoScrollMinus).setOnClickListener {
            updateSpeed(AutoScrollSpeed.stepDown(speed))
        }
        view.findViewById<Button>(R.id.autoScrollPlus).setOnClickListener {
            updateSpeed(AutoScrollSpeed.stepUp(speed))
        }
        view.findViewById<ImageButton>(R.id.autoScrollStartStop).setOnClickListener {
            if (AutoScrollAccessibilityService.state.value.running) {
                AutoScrollAccessibilityService.instance?.stop()
            } else {
                startScrolling()
            }
        }
    }

    private fun startScrolling() {
        val service = AutoScrollAccessibilityService.instance
        if (!AutoScrollPermissionState.isAccessibilityEnabled(this)) {
            showMessage(R.string.auto_scroll_accessibility_missing)
            return
        }
        if (service == null) {
            showMessage(R.string.auto_scroll_reconnect)
            return
        }
        if (!service.start(speed)) {
            showMessage(R.string.auto_scroll_start_failed)
        }
    }

    private fun updateSpeed(next: Int) {
        if (next == speed) return
        speed = AutoScrollSpeed.clamp(next)
        preferences.speed = speed
        AutoScrollAccessibilityService.updateSpeed(speed)
    }

    private fun render() {
        val view = icons ?: return
        val running = AutoScrollAccessibilityService.state.value.running
        view.findViewById<ImageButton>(R.id.autoScrollStartStop).let {
            it.contentDescription = it.context.getString(
                if (running) R.string.auto_scroll_stop else R.string.auto_scroll_start,
            )
            it.setImageResource(
                if (running) R.drawable.ic_auto_scroll_stop else R.drawable.ic_auto_scroll_start,
            )
        }
        view.findViewById<TextView>(R.id.autoScrollSpeed).apply {
            text = context.getString(R.string.auto_scroll_level, speed)
            contentDescription = context.getString(R.string.auto_scroll_speed) + " " + text
        }
        view.findViewById<Button>(R.id.autoScrollMinus).alpha = if (speed == AutoScrollSpeed.MIN_LEVEL) 0.4f else 1f
        view.findViewById<Button>(R.id.autoScrollPlus).alpha = if (speed == AutoScrollSpeed.MAX_LEVEL) 0.4f else 1f
    }

    private fun overlayColors(): ColorScheme {
        val settings = UserPreferences(this)
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return appearanceColorScheme(settings.appearance, resolveDarkTheme(settings.themeMode, systemDark), this)
    }

    private fun styleIcons(view: View) {
        val colors = overlayColors()
        (view.background.mutate() as GradientDrawable).apply {
            setColor(colors.surface.toArgb())
            setStroke(dp(1), colors.primary.toArgb())
        }
        view.findViewById<TextView>(R.id.autoScrollSpeed).setTextColor(colors.onSurface.toArgb())
        for (id in listOf(R.id.autoScrollMinus, R.id.autoScrollPlus)) {
            view.findViewById<Button>(id).setTextColor(colors.onSurface.toArgb())
        }
        view.findViewById<ImageButton>(R.id.autoScrollStartStop).apply {
            val fill = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colors.primary.toArgb())
            }
            val ripple = ColorStateList.valueOf(colors.onPrimary.copy(alpha = 0.2f).toArgb())
            background = RippleDrawable(ripple, fill, null)
            setColorFilter(colors.onPrimary.toArgb())
        }
    }

    private class Drag(
        val source: View,
        val startX: Int,
        val startY: Int,
        val downX: Float,
        val downY: Float,
        val size: Point,
        val slop: Int,
        val running: Boolean,
    )

    private fun onTouch(source: View, event: MotionEvent): Boolean {
        val view = icons ?: return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val running = AutoScrollAccessibilityService.state.value.running
            drag = Drag(
                source, params.x, params.y, event.rawX, event.rawY, screenSize(),
                ViewConfiguration.get(this).scaledTouchSlop, running,
            )
            // Stop immediately, even if the current swipe interrupts delivery of ACTION_UP.
            if (running && source.id == R.id.autoScrollStartStop) AutoScrollAccessibilityService.instance?.stop()
            source.isPressed = true
            return true
        }
        val touch = drag ?: return true
        val dx = event.rawX - touch.downX
        val dy = event.rawY - touch.downY
        val moved = dx * dx + dy * dy > touch.slop * touch.slop
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val released = event.actionMasked == MotionEvent.ACTION_UP
                if (dismissTarget == null && !moved) {
                    if (released) {
                        clearDrag()
                        if (source.isClickable) tapIcon(touch, event.downTime)
                    }
                    return true
                }
                if (!released && dismissTarget == null) {
                    source.isPressed = false
                    if (!showDismissTarget(view)) return true
                }
                val overTarget = hitsDismissTarget(event.rawX, event.rawY)
                if (released) {
                    clearDrag()
                    if (overTarget) {
                        shutdown()
                        return true
                    }
                } else {
                    highlightTarget(view, overTarget)
                }
                val x = touch.startX + dx.toInt()
                val y = touch.startY + dy.toInt()
                if (released) {
                    // Change shape only on release so the control stays under the dragging finger.
                    val top = AutoScrollOverlayPositioning.dockAtTop(
                        y, dp(OVERLAY_MARGIN_DP), dp(TOP_SNAP_DP), view.orientation == LinearLayout.HORIZONTAL,
                    )
                    placeIcons(view, touch.size, x + params.width / 2, y + params.height / 2, top)
                } else {
                    params.x = AutoScrollOverlayPositioning.clampX(x, touch.size.x, params.width, 0)
                    params.y = AutoScrollOverlayPositioning.clampY(y, touch.size.y, params.height, dp(OVERLAY_MARGIN_DP))
                }
                update(view, params)
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                clearDrag()
                params.x = touch.startX
                params.y = touch.startY
                update(view, params)
            }
        }
        return true
    }

    private fun tapIcon(touch: Drag, downTime: Long) {
        val running = AutoScrollAccessibilityService.state.value.running
        val interrupted = AutoScrollAccessibilityService.instance?.cancelledDuringTouch(downTime) == true
        if (touch.source.id == R.id.autoScrollStartStop) {
            if (!touch.running && !running && !interrupted) touch.source.performClick()
        } else {
            touch.source.performClick()
            // Replace the previous gesture batch so a late cancellation cannot stop the new speed.
            if (interrupted || (touch.running && running)) startScrolling()
        }
    }

    private fun showDismissTarget(view: View): Boolean {
        val target = FrameLayout(view.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val cross = ImageView(view.context).apply {
            setImageResource(R.drawable.ic_auto_scroll_dismiss)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val padding = dp(18)
            setPadding(padding, padding, padding, padding)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        }
        // Keep the drop area forgiving even when the visible cross is small.
        target.addView(cross, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        dismissTarget = target
        val layout = baseLayoutParams(dp(TARGET_SIZE_DP), dp(TARGET_SIZE_DP)).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            y = dp(24)
        }
        if (!windowOperation { windowManager.addView(target, layout) }) return false
        styleTarget(cross, false)
        return true
    }

    private fun hitsDismissTarget(x: Float, y: Float): Boolean {
        val target = dismissTarget?.takeIf { it.isLaidOut } ?: return false
        target.getLocationOnScreen(targetLocation)
        val radius = target.width / 2f
        return AutoScrollOverlayPositioning.insideDismissTarget(
            x - targetLocation[0] - radius, y - targetLocation[1] - radius, radius,
        )
    }

    private fun highlightTarget(view: View, active: Boolean) {
        val cross = dismissTarget?.getChildAt(0) as? ImageView ?: return
        if (cross.isActivated == active) return
        if (active) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        styleTarget(cross, active)
    }

    private fun styleTarget(cross: ImageView, active: Boolean) {
        cross.isActivated = active
        val colors = overlayColors()
        (cross.background as GradientDrawable).apply {
            setColor(if (active) colors.error.toArgb() else colors.surface.toArgb())
            setStroke(dp(2), if (active) colors.onError.toArgb() else colors.error.toArgb())
        }
        cross.setColorFilter(if (active) colors.onError.toArgb() else colors.error.toArgb())
        val scale = if (active) 1f else 0.75f
        cross.animate().scaleX(scale).scaleY(scale).setDuration(160L).start()
    }

    private fun clearDrag() {
        drag?.source?.isPressed = false
        drag = null
        remove(dismissTarget)
        dismissTarget = null
    }

    private fun notification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AutoScrollOverlayService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val context = localizedContext(this)
        return NotificationCompat.Builder(context, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.auto_scroll_notification_title))
            .setContentText(context.getString(R.string.auto_scroll_notification_text))
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_auto_scroll, context.getString(R.string.auto_scroll_close), exitIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                localizedContext(this).getString(R.string.auto_scroll_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun baseLayoutParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun inflate(layout: Int): View {
        val themedContext = ContextThemeWrapper(localizedContext(this), R.style.Theme_TuneItAll)
        return LayoutInflater.from(themedContext).inflate(layout, FrameLayout(themedContext), false)
    }

    private fun animateIn(view: View) {
        view.alpha = 0.8f
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
    }

    private val windowListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.doOnPreDraw {
                if (view === icons) mutableVisible.value = true
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            shutdown()
        }
    }

    private fun add(view: View, params: WindowManager.LayoutParams): Boolean = windowOperation {
        view.addOnAttachStateChangeListener(windowListener)
        windowManager.addView(view, params)
    }

    private fun update(view: View, params: WindowManager.LayoutParams): Boolean = windowOperation {
        windowManager.updateViewLayout(view, params)
    }

    private fun showMessage(message: Int) {
        Toast.makeText(localizedContext(this), message, Toast.LENGTH_LONG).show()
    }

    private inline fun windowOperation(operation: () -> Unit): Boolean = try {
        operation()
        true
    } catch (_: SecurityException) {
        showMessage(R.string.auto_scroll_overlay_missing)
        shutdown()
        false
    } catch (_: WindowManager.BadTokenException) {
        showMessage(R.string.auto_scroll_start_failed)
        shutdown()
        false
    } catch (_: IllegalArgumentException) {
        showMessage(R.string.auto_scroll_start_failed)
        shutdown()
        false
    }

    private fun remove(view: View?) {
        view?.removeOnAttachStateChangeListener(windowListener)
        if (view?.parent != null) runCatching { windowManager.removeView(view) }
    }

    private fun shutdown() {
        clearDrag()
        AutoScrollAccessibilityService.instance?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun screenSize(): Point {
        if (Build.VERSION.SDK_INT < 30) return resources.displayMetrics.let { Point(it.widthPixels, it.heightPixels) }
        val metrics = windowManager.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        return Point(metrics.bounds.width() - bars.left - bars.right, metrics.bounds.height() - bars.top - bars.bottom)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val mutableVisible = MutableStateFlow(false)
        val visible = mutableVisible.asStateFlow()

        fun show(context: Context) {
            if (visible.value) return
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, AutoScrollOverlayService::class.java).setAction(ACTION_SHOW),
                )
            } catch (_: SecurityException) {
                Toast.makeText(context, R.string.auto_scroll_start_failed, Toast.LENGTH_LONG).show()
            } catch (_: IllegalStateException) {
                Toast.makeText(context, R.string.auto_scroll_start_failed, Toast.LENGTH_LONG).show()
            }
        }

        const val ACTION_SHOW = "com.tuneitall.tuner.autoscroll.SHOW"
        const val ACTION_EXIT = "com.tuneitall.tuner.autoscroll.EXIT"

        private const val NOTIFICATION_CHANNEL = "auto_scroll"
        private const val NOTIFICATION_ID = 2201
        private const val OVERLAY_MARGIN_DP = 12
        private const val TOP_SNAP_DP = 24
        private const val TARGET_SIZE_DP = 88
    }
}
