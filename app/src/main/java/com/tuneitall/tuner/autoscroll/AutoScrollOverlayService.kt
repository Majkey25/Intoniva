package com.tuneitall.tuner.autoscroll

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import com.tuneitall.tuner.MainActivity
import com.tuneitall.tuner.R
import com.tuneitall.tuner.storage.UserPreferences
import com.tuneitall.tuner.ui.theme.appearanceColorScheme
import com.tuneitall.tuner.ui.theme.resolveDarkTheme
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class AutoScrollOverlayService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var preferences: AutoScrollPreferences
    private var panel: View? = null
    private var bubble: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var lastPanelX: Int? = null
    private var lastPanelY: Int? = null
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
        speed = preferences.speed
        AutoScrollAccessibilityService.updateSpeed(speed)
        if (intent?.action == ACTION_EXIT) {
            shutdown()
            return START_NOT_STICKY
        }
        if (!AutoScrollPermissionState.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.auto_scroll_overlay_missing, Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        showPanel()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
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
            lastPanelX = params.x
            lastPanelY = params.y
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
            params.y = AutoScrollOverlayPositioning.clampY(params.y, size.y, params.height, dp(OVERLAY_MARGIN_DP))
            styleBubble(view)
            update(view, params)
        }
    }

    private fun showPanel() {
        AutoScrollAccessibilityService.instance?.stopOverlay()
        remove(bubble)
        bubble = null
        if (panel == null) panel = inflate(R.layout.auto_scroll_overlay).also(::bindPanel)
        val view = panel ?: return
        stylePanel(view)
        val params = panelParams ?: panelLayoutParams().also { panelParams = it }
        placePanel(view, params, lastPanelX ?: params.x, lastPanelY ?: params.y)
        if (!view.isAttachedToWindow) {
            if (!add(view, params)) return
            animateIn(view)
        } else if (!update(view, params)) {
            return
        }
        render()
    }

    private fun placePanel(view: View, params: WindowManager.LayoutParams, x: Int, y: Int) {
        val size = screenSize()
        val margin = dp(OVERLAY_MARGIN_DP)
        params.width = minOf(dp(PANEL_WIDTH_DP), (size.x - 2 * margin).coerceAtLeast(1))
        params.x = AutoScrollOverlayPositioning.clampX(x, size.x, params.width, margin)
        params.y = AutoScrollOverlayPositioning.clampY(y, size.y, panelHeight(view), margin)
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
        view.findViewById<Button>(R.id.autoScrollHide).setOnClickListener { collapseToBubble() }
        view.findViewById<Button>(R.id.autoScrollClose).setOnClickListener { shutdown() }
    }

    private fun startScrolling() {
        if (!AutoScrollPermissionState.isAccessibilityEnabled(this)) {
            Toast.makeText(this, R.string.auto_scroll_accessibility_missing, Toast.LENGTH_LONG).show()
            return
        }
        val service = AutoScrollAccessibilityService.instance
        if (!collapseToBubble()) return
        if (service?.start(speed) != true) {
            showPanel()
            Toast.makeText(this, R.string.auto_scroll_start_failed, Toast.LENGTH_LONG).show()
        }
        render()
    }

    private fun stopScrolling() {
        AutoScrollAccessibilityService.instance?.stopOverlay()
        render()
    }

    private fun isOverlayScrolling(): Boolean =
        AutoScrollAccessibilityService.state.value.let { it.running && it.bubbleTaskId == null }

    private fun updateSpeed(next: Int) {
        speed = AutoScrollSpeed.clamp(next)
        preferences.speed = speed
        AutoScrollAccessibilityService.updateSpeed(speed)
        render()
    }

    private fun render() {
        val running = isOverlayScrolling()
        bubble?.contentDescription = getString(
            if (running) R.string.auto_scroll_stop else R.string.auto_scroll_open_controls,
        )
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

    private fun collapseToBubble(): Boolean {
        val params = panelParams ?: return false
        val view = panel ?: return false
        lastPanelX = params.x
        lastPanelY = params.y
        remove(view)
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
        bubbleLayout.x = AutoScrollOverlayPositioning.snapBubbleToEdge(
            params.x,
            screenSize().x,
            bubbleLayout.width,
        )
        bubbleLayout.y = AutoScrollOverlayPositioning.clampY(
            params.y,
            screenSize().y,
            bubbleLayout.height,
            dp(OVERLAY_MARGIN_DP),
        )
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
                    val height = if (isBubble) params.height else panelHeight(target)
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
                    if (isBubble) {
                        params.x = AutoScrollOverlayPositioning.snapBubbleToEdge(params.x, screenSize().x, params.width)
                        if (!update(target, params)) return@OnTouchListener true
                    } else {
                        lastPanelX = params.x
                        lastPanelY = params.y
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
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.auto_scroll_notification_title))
            .setContentText(getString(R.string.auto_scroll_notification_text))
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_auto_scroll, getString(R.string.auto_scroll_close), exitIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                getString(R.string.auto_scroll_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun panelLayoutParams(): WindowManager.LayoutParams {
        val width = dp(PANEL_WIDTH_DP)
        val margin = dp(OVERLAY_MARGIN_DP)
        return baseLayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            x = (screenSize().x - width - margin).coerceAtLeast(margin)
            y = (screenSize().y * 0.18f).toInt()
        }
    }

    private fun bubbleLayoutParams(): WindowManager.LayoutParams =
        baseLayoutParams(dp(BUBBLE_SIZE_DP), dp(BUBBLE_SIZE_DP)).apply {
            x = screenSize().x - width
            y = (screenSize().y * 0.18f).toInt()
        }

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
        val themedContext = ContextThemeWrapper(this, R.style.Theme_TuneItAll)
        return LayoutInflater.from(themedContext).inflate(layout, FrameLayout(themedContext), false)
    }

    private fun animateIn(view: View) {
        view.alpha = 0f
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
    }

    private fun add(view: View, params: WindowManager.LayoutParams): Boolean = windowOperation {
        windowManager.addView(view, params)
    }

    private fun update(view: View, params: WindowManager.LayoutParams): Boolean = windowOperation {
        windowManager.updateViewLayout(view, params)
    }

    private inline fun windowOperation(operation: () -> Unit): Boolean = try {
        operation()
        true
    } catch (_: SecurityException) {
        shutdown()
        false
    } catch (_: WindowManager.BadTokenException) {
        shutdown()
        false
    } catch (_: IllegalArgumentException) {
        shutdown()
        false
    }

    private fun remove(view: View?) {
        if (view?.isAttachedToWindow == true) runCatching { windowManager.removeView(view) }
    }

    private fun shutdown() {
        stopScrolling()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun screenSize(): Point = resources.displayMetrics.let { Point(it.widthPixels, it.heightPixels) }

    private fun panelHeight(view: View): Int = view.height.takeIf { it > 0 } ?: dp(PANEL_HEIGHT_DP)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_SHOW = "com.tuneitall.tuner.autoscroll.SHOW"
        const val ACTION_EXIT = "com.tuneitall.tuner.autoscroll.EXIT"

        private const val NOTIFICATION_CHANNEL = "auto_scroll"
        private const val NOTIFICATION_ID = 2201
        private const val OVERLAY_MARGIN_DP = 12
        private const val PANEL_WIDTH_DP = 248
        private const val PANEL_HEIGHT_DP = 224
        private const val BUBBLE_SIZE_DP = 48
    }
}
