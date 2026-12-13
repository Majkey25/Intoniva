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
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import com.tuneitall.tuner.MainActivity
import com.tuneitall.tuner.R
import com.tuneitall.tuner.localizedContext
import com.tuneitall.tuner.storage.UserPreferences
import com.tuneitall.tuner.ui.theme.appearanceColorScheme
import com.tuneitall.tuner.ui.theme.resolveDarkTheme
import kotlin.math.abs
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
    private var panel: View? = null
    private var bubble: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleMoved = false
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
        if (panel == null && !visible.value) {
            if (!AutoScrollPermissionState.isAccessibilityEnabled(this)) {
                showMessage(R.string.auto_scroll_accessibility_missing)
                shutdown()
            } else {
                // Retry a show request whose first window never drew.
                remove(bubble)
                bubble = null
                showBubble()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mutableVisible.value = false
        serviceScope.cancel()
        stopScrolling()
        remove(panel)
        remove(bubble)
        panel = null
        bubble = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        panel?.takeIf { it.isAttachedToWindow }?.let { view ->
            val params = requireNotNull(panelParams)
            placePanel(view, params, params.x, params.y)
            stylePanel(view)
            update(view, params)
        }
        bubble?.takeIf { it.isAttachedToWindow }?.let { view ->
            val params = requireNotNull(bubbleParams)
            val size = screenSize()
            val leftEdge = params.x == 0
            params.width = dp(BUBBLE_SIZE_DP)
            params.height = params.width
            params.x = if (leftEdge) 0 else (size.x - params.width).coerceAtLeast(0)
            params.y = bubbleY(params, size)
            styleBubble(view)
            update(view, params)
        }
    }

    private fun showPanel() {
        AutoScrollAccessibilityService.instance?.stop()
        val anchor = requireNotNull(bubbleParams)
        remove(bubble)
        bubble = null
        val view = inflate(R.layout.auto_scroll_overlay).also(::bindPanel)
        panel = view
        stylePanel(view)
        val params = baseLayoutParams(dp(PANEL_WIDTH_DP), WindowManager.LayoutParams.WRAP_CONTENT)
        panelParams = params
        placePanel(view, params, anchor.x, anchor.y)
        if (!add(view, params)) return
        animateIn(view)
        render()
    }

    private fun placePanel(view: View, params: WindowManager.LayoutParams, x: Int, y: Int) {
        val size = screenSize()
        val margin = dp(OVERLAY_MARGIN_DP)
        params.width = minOf(dp(PANEL_WIDTH_DP), (size.x - 2 * margin).coerceAtLeast(1))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.AT_MOST),
        )
        params.x = AutoScrollOverlayPositioning.clampX(x, size.x, params.width, margin)
        params.y = AutoScrollOverlayPositioning.clampY(y, size.y, view.measuredHeight, margin)
    }

    private fun bindPanel(view: View) {
        view.findViewById<View>(R.id.autoScrollDragHandle).setOnTouchListener(dragListener(isBubble = false))
        view.findViewById<Button>(R.id.autoScrollMinus).setOnClickListener {
            updateSpeed(AutoScrollSpeed.stepDown(speed))
        }
        view.findViewById<Button>(R.id.autoScrollPlus).setOnClickListener {
            updateSpeed(AutoScrollSpeed.stepUp(speed))
        }
        view.findViewById<Button>(R.id.autoScrollStartStop).setOnClickListener { startScrolling() }
        view.findViewById<Button>(R.id.autoScrollHide).setOnClickListener { showBubble() }
        view.findViewById<Button>(R.id.autoScrollClose).setOnClickListener { shutdown() }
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
        if (!showBubble()) return
        if (!service.start(speed)) {
            showPanel()
            showMessage(R.string.auto_scroll_start_failed)
        }
        render()
    }

    private fun stopScrolling() {
        AutoScrollAccessibilityService.instance?.stop()
        render()
    }

    private fun updateSpeed(next: Int) {
        speed = AutoScrollSpeed.clamp(next)
        preferences.speed = speed
        AutoScrollAccessibilityService.updateSpeed(speed)
        render()
    }

    private fun render() {
        val running = AutoScrollAccessibilityService.state.value.running
        bubble?.let {
            it.contentDescription = it.context.getString(
                if (running) R.string.auto_scroll_stop else R.string.auto_scroll_open_controls,
            )
            it.findViewById<ImageView>(R.id.autoScrollBubbleIcon).setImageResource(
                if (running) R.drawable.ic_auto_scroll_stop else R.drawable.ic_auto_scroll,
            )
        }
        panel?.findViewById<TextView>(R.id.autoScrollSpeed)?.text = speed.toString()
    }

    private fun overlayColors(): ColorScheme {
        val settings = UserPreferences(this)
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return appearanceColorScheme(settings.appearance, resolveDarkTheme(settings.themeMode, systemDark), this)
    }

    private fun stylePanel(view: View) {
        val colors = overlayColors()
        (view.background.mutate() as GradientDrawable).apply {
            setColor(colors.surface.toArgb())
            setStroke(dp(1), colors.primary.toArgb())
        }
        view.findViewById<TextView>(R.id.autoScrollDragHandle).setTextColor(colors.onSurface.toArgb())
        view.findViewById<TextView>(R.id.autoScrollStatus).setTextColor(colors.onSurface.toArgb())
        view.findViewById<TextView>(R.id.autoScrollSpeed).setTextColor(colors.onSurface.toArgb())
        for (id in listOf(R.id.autoScrollMinus, R.id.autoScrollPlus, R.id.autoScrollHide, R.id.autoScrollClose)) {
            view.findViewById<Button>(id).apply {
                backgroundTintList = ColorStateList.valueOf(colors.surfaceContainerHigh.toArgb())
                setTextColor(colors.onSurface.toArgb())
            }
        }
        view.findViewById<Button>(R.id.autoScrollStartStop).apply {
            backgroundTintList = ColorStateList.valueOf(colors.primary.toArgb())
            setTextColor(colors.onPrimary.toArgb())
        }
    }

    private fun showBubble(): Boolean {
        remove(panel)
        panel = null
        if (bubble == null) {
            bubble = inflate(R.layout.auto_scroll_bubble).apply {
                styleBubble(this)
                setOnClickListener { showPanel() }
                setOnTouchListener(dragListener(isBubble = true))
            }
        }
        val target = bubble ?: return false
        val bubbleLayout = bubbleParams ?: bubbleLayoutParams().also { bubbleParams = it }
        bubbleLayout.width = dp(BUBBLE_SIZE_DP)
        bubbleLayout.height = bubbleLayout.width
        val size = screenSize()
        panelParams = null
        bubbleLayout.x = AutoScrollOverlayPositioning.snapBubbleToEdge(bubbleLayout.x, size.x, bubbleLayout.width)
        bubbleLayout.y = bubbleY(bubbleLayout, size)
        if (!target.isAttachedToWindow) {
            if (!add(target, bubbleLayout)) return false
            animateIn(target)
        }
        render()
        return true
    }

    private fun styleBubble(view: View) {
        val colors = overlayColors()
        (view.background.mutate() as GradientDrawable).apply {
            setColor(colors.primary.toArgb())
            setStroke(dp(1), colors.surface.toArgb())
        }
        view.findViewById<ImageView>(R.id.autoScrollBubbleIcon).setColorFilter(colors.onPrimary.toArgb())
    }

    private fun dragListener(isBubble: Boolean): View.OnTouchListener {
        val touchSlop = dp(8)
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        return View.OnTouchListener { view, event ->
            val params = if (isBubble) bubbleParams else panelParams
            val target = if (isBubble) bubble else panel
            if (params == null || target == null) return@OnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaX = (event.rawX - touchX).toInt()
                    val deltaY = (event.rawY - touchY).toInt()
                    dragging = dragging || abs(deltaX) > touchSlop || abs(deltaY) > touchSlop
                    val size = screenSize()
                    val width = params.width
                    val height = if (isBubble) params.height else target.height
                    params.x = AutoScrollOverlayPositioning.clampX(
                        startX + deltaX,
                        size.x,
                        width,
                        dp(OVERLAY_MARGIN_DP),
                    )
                    params.y = AutoScrollOverlayPositioning.clampY(
                        startY + deltaY,
                        size.y,
                        height,
                        dp(OVERLAY_MARGIN_DP),
                    )
                    if (!update(target, params)) return@OnTouchListener true
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) bubbleMoved = true
                    if (isBubble) {
                        params.x = AutoScrollOverlayPositioning.snapBubbleToEdge(params.x, screenSize().x, params.width)
                        if (!update(target, params)) return@OnTouchListener true
                    } else if (dragging) {
                        // Opening a panel near the bottom can shift it up. Only a drag moves the bubble.
                        bubbleParams?.let { anchor ->
                            anchor.x = params.x + (params.width - anchor.width) / 2
                            anchor.y = params.y
                        }
                    }
                    if (!dragging) view.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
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

    private fun bubbleLayoutParams(): WindowManager.LayoutParams =
        baseLayoutParams(dp(BUBBLE_SIZE_DP), dp(BUBBLE_SIZE_DP)).apply {
            x = screenSize().x - width
        }

    private fun bubbleY(params: WindowManager.LayoutParams, size: Point): Int =
        AutoScrollOverlayPositioning.clampY(
            if (bubbleMoved) params.y else (size.y - params.height) / 2,
            size.y, params.height, dp(OVERLAY_MARGIN_DP),
        )

    private fun baseLayoutParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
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
                if (view === bubble || view === panel) mutableVisible.value = true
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
        // Switching between the bubble and panel is an intentional detach.
        view?.removeOnAttachStateChangeListener(windowListener)
        if (view?.parent != null) runCatching { windowManager.removeView(view) }
    }

    private fun shutdown() {
        stopScrolling()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun screenSize(): Point = resources.displayMetrics.let { Point(it.widthPixels, it.heightPixels) }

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
        private const val PANEL_WIDTH_DP = 248
        private const val BUBBLE_SIZE_DP = 56
    }
}
