package io.github.ipmonitor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var runtime: MonitorRuntime
    private lateinit var windowManager: WindowManager
    private var engine: MonitorEngine? = null
    private var root: LinearLayout? = null
    private lateinit var dot: TextView
    private lateinit var text: TextView
    private lateinit var params: WindowManager.LayoutParams
    private var destroying = false
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        runtime = MonitorRuntime.get(this)
        windowManager = getSystemService(WindowManager::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.foreground_channel), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANGES, getString(R.string.changes_channel), NotificationManager.IMPORTANCE_DEFAULT))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            engine?.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (engine != null) return START_NOT_STICKY
        val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status).setContentTitle(getString(R.string.monitor_running))
            .setContentText(getString(R.string.monitor_hint)).setContentIntent(openAppIntent())
            .setOngoing(true).addAction(R.drawable.ic_status, getString(R.string.stop), stop).build()
        try {
            ServiceCompat.startForeground(this, 1, notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
            foreground = true
            addOverlay()
            engine = MonitorEngine(this, runtime, ::notifyChange).also { it.start() }
            runtime.mutableRunning.value = true
            scope.launch {
                combine(runtime.state, runtime.prefs.settings) { state, prefs -> state to prefs }
                    .collect { (state, prefs) -> render(state, prefs) }
            }
            // 權限撤回時停止。僅在變色到期時額外重繪。
            scope.launch {
                while (true) {
                    delay(1_000)
                    if (!Settings.canDrawOverlays(this@OverlayService)) {
                        engine?.stop()
                        stopSelf()
                        break
                    }
                    val state = runtime.state.value
                    if (state.lastIpChangeAtMillis?.let { System.currentTimeMillis() - it >= 60_000 } == true &&
                        dot.currentTextColor != StatusText.color(state, runtime.prefs.settings.value, System.currentTimeMillis())) {
                        render(state, runtime.prefs.settings.value)
                    }
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.overlay_failed, Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun notifyChange() {
        if (!runtime.prefs.settings.value.queryIp || !runtime.prefs.settings.value.ipChangeAlert) return
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(this, CHANGES).setSmallIcon(R.drawable.ic_status)
            .setContentTitle(getString(R.string.ip_changed)).setContentText(getString(R.string.hidden))
            .setContentIntent(openAppIntent()).setAutoCancel(true).build()
        try { getSystemService(NotificationManager::class.java).notify(2, n) }
        catch (_: SecurityException) { /* 通知權限可在服務執行中撤回。 */ }
    }
    private fun addOverlay() {
        val prefs = runtime.prefs.settings.value
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(18, 25, 31)); cornerRadius = dp(14).toFloat()
            }
        }
        dot = TextView(this).apply { text = "●"; setPadding(0, 0, dp(8), 0) }
        text = TextView(this).apply {
            setTextColor(Color.WHITE); typeface = Typeface.MONOSPACE
        }
        row.addView(dot)
        row.addView(text)
        params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.x; y = prefs.y
        }
        root = row
        render(runtime.state.value, prefs)
        setupTouch(row)
        row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> clampPosition() }
        windowManager.addView(row, params)
        row.post { clampPosition() }
    }
    private fun render(state: NetState, prefs: MonitorSettings) {
        val row = root ?: return
        // 僅調整背景透明度，文字維持清晰；視窗以外的觸控不攔截。
        (row.background as GradientDrawable).alpha = (prefs.opacity * 255).toInt()
        text.textSize = prefs.textSize.sp
        dot.textSize = prefs.textSize.sp
        dot.setTextColor(StatusText.color(state, prefs, System.currentTimeMillis()))
        text.maxLines = if (prefs.overlayStyle == OverlayStyle.FULL && prefs.expanded) Int.MAX_VALUE else 1
        text.ellipsize = android.text.TextUtils.TruncateAt.END
        text.maxHeight = (screenHeight() - dp(20)).coerceAtLeast(dp(20))
        text.text = if (prefs.overlayStyle == OverlayStyle.SIMPLE) StatusText.simple(this, state, prefs)
            else if (prefs.expanded) StatusText.expanded(this, state, prefs) else StatusText.compact(this, state, prefs)
        text.maxWidth = (screenWidth() - dp(70)).coerceAtLeast(dp(30))
        if (row.isAttachedToWindow) safeUpdate(row)
    }
    private fun setupTouch(row: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        row.setOnClickListener {
            val prefs = runtime.prefs.settings.value
            if (prefs.overlayStyle == OverlayStyle.FULL) runtime.prefs.setExpanded(!prefs.expanded)
        }
        row.setOnLongClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }
        val longPress = Runnable {
            if (row.isAttachedToWindow && !dragging && !destroying) {
                longPressed = true
                row.performLongClick()
            }
        }
        row.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragging = false; longPressed = false
                    row.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        row.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                        clampPosition(save = false)
                        safeUpdate(row)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    row.removeCallbacks(longPress)
                    if (dragging) clampPosition() else if (!longPressed) row.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    row.removeCallbacks(longPress)
                    if (dragging) clampPosition()
                    true
                }
                else -> false
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun screenWidth(): Int = if (Build.VERSION.SDK_INT >= 30)
        windowManager.currentWindowMetrics.let { metrics ->
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            metrics.bounds.width() - insets.left - insets.right
        } else resources.displayMetrics.widthPixels
    @Suppress("DEPRECATION")
    private fun screenHeight(): Int = if (Build.VERSION.SDK_INT >= 30)
        windowManager.currentWindowMetrics.let { metrics ->
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            metrics.bounds.height() - insets.top - insets.bottom
        } else resources.displayMetrics.heightPixels
    private fun clampPosition(save: Boolean = true) {
        val row = root ?: return
        val x = params.x.coerceIn(0, (screenWidth() - row.width).coerceAtLeast(0))
        val y = params.y.coerceIn(0, (screenHeight() - row.height).coerceAtLeast(0))
        if (x != params.x || y != params.y) {
            params.x = x; params.y = y
            if (row.isAttachedToWindow) safeUpdate(row)
        }
        if (save) {
            val p = runtime.prefs.settings.value
            if (p.x != x || p.y != y) runtime.prefs.setPosition(x, y)
        }
    }
    private fun safeUpdate(row: View) {
        if (destroying) return
        try { windowManager.updateViewLayout(row, params) }
        catch (_: RuntimeException) { stopSelf() }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root?.post { render(runtime.state.value, runtime.prefs.settings.value); clampPosition() }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    override fun onDestroy() {
        destroying = true
        scope.cancel()
        engine?.stop()
        runtime.mutableRunning.value = false
        root?.let {
            try { if (it.isAttachedToWindow) windowManager.removeView(it) }
            catch (_: IllegalArgumentException) { /* 系統可能已先移除視窗。 */ }
        }
        root = null
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object {
        const val ACTION_STOP = "io.github.ipmonitor.STOP"
        private const val CHANNEL = "monitor"
        private const val CHANGES = "ip_changes"
    }
}
