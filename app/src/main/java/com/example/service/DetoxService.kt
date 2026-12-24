package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.Vibrator
import android.os.VibratorManager
import android.os.VibrationEffect
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.data.SessionRepository
import com.example.data.UsageSession
import com.example.ui.WarningActivity
import com.example.ui.WarningOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class DetoxService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private val persistenceJob = SupervisorJob()
    private val persistenceScope = CoroutineScope(persistenceJob + Dispatchers.IO)
    private var timerJob: Job? = null
    private var warningOverlayCountdownJob: Job? = null
    private var warningOverlayView: WarningOverlayView? = null
    private var warningOverlayParams: WindowManager.LayoutParams? = null
    private var isSessionStoreReady = false

    private lateinit var repository: SessionRepository
    private var currentSessionId: Long = 0L
    private var currentSessionGeneration = 0L
    private val pendingSessionEndTimes = mutableMapOf<Long, Long>()
    private var screenReceiver: BroadcastReceiver? = null
    private var sessionStartedAtElapsedRealtime = 0L
    private var warningScheduleAnchorElapsedRealtime = 0L
    private var nextWarningAtElapsedRealtime = 0L

    companion object {
        private const val TAG = "DetoxService"
        private const val NOTIFICATION_CHANNEL_ID = "detox_service_channel"
        private const val WARNING_CHANNEL_ID = "detox_warning_channel"
        private const val NOTIFICATION_ID = 8888
        private const val WARNING_NOTIFICATION_ID = 9999
        private const val WARNING_DISMISS_DELAY_SECONDS = 3
        private const val PREFERENCES_NAME = "detox_settings"
        private const val KEY_DELAY_SECONDS = "delay_seconds"
        private const val KEY_SERVICE_ENABLED = "service_enabled"

        // Live status flows for real-time UI synchronization
        val isServiceRunning = MutableStateFlow(false)
        val currentCountdown = MutableStateFlow(60) // in seconds
        val selectedDelaySeconds = MutableStateFlow(60) // customizable (default 60s)
        val activeSessionSeconds = MutableStateFlow(0L) // active session duration
        val isScreenInteractive = MutableStateFlow(true)

        // Outcome of the most recent alert attempt. OEM ROMs can silently refuse
        // to display a background window, so the result is surfaced in the UI
        // instead of staying invisible in logcat.
        val lastAlertStatus = MutableStateFlow("尚无提醒记录")
        val lastAlertAtMillis = MutableStateFlow(0L)

        fun restoreSelectedDelaySeconds(context: Context) {
            val preferences = context.getSharedPreferences(
                PREFERENCES_NAME,
                Context.MODE_PRIVATE
            )
            val savedDelay = preferences.getInt(
                KEY_DELAY_SECONDS,
                selectedDelaySeconds.value
            )
            if (savedDelay > 0) {
                selectedDelaySeconds.value = savedDelay
            }
        }

        /** Whether the user left the guard on; restored after reboot/update. */
        fun isServiceEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SERVICE_ENABLED, false)
        }

        fun persistServiceEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SERVICE_ENABLED, enabled)
                .apply()
        }

        fun persistSelectedDelaySeconds(context: Context, seconds: Int) {
            if (seconds <= 0) return
            selectedDelaySeconds.value = seconds
            context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_DELAY_SECONDS, seconds)
                .apply()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate service")
        val database = AppDatabase.getDatabase(this)
        repository = SessionRepository(database.usageSessionDao())
        restoreSelectedDelaySeconds(this)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.service_running_desc, selectedDelaySeconds.value)))
        isServiceRunning.value = true

        registerScreenBroadcastReceiver()

        // If service is started when screen is already on, begin session immediately
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOnNow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            pm.isInteractive
        } else {
            @Suppress("DEPRECATION")
            pm.isScreenOn
        }
        
        isScreenInteractive.value = isScreenOnNow
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        serviceScope.launch {
            try {
                repository.closeOrphanedSessions(System.currentTimeMillis())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to close orphaned sessions", e)
            }
            isSessionStoreReady = true
            if (isScreenInteractive.value && !keyguardManager.isKeyguardLocked) {
                startTrackingSession()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand service")
        // Handle changes in configured delay
        intent?.let {
            val newDelay = it.getIntExtra("delay_seconds", -1)
            if (newDelay > 0 && newDelay != selectedDelaySeconds.value) {
                persistSelectedDelaySeconds(this, newDelay)
                // If counting down, reset countdown to new delay
                if (timerJob?.isActive == true) {
                    currentCountdown.value = newDelay
                    val now = SystemClock.elapsedRealtime()
                    warningScheduleAnchorElapsedRealtime = now
                    nextWarningAtElapsedRealtime = now + newDelay * 1_000L
                }
                updateForegroundNotification(getString(R.string.service_running_desc, newDelay))
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "onDestroy service")
        isServiceRunning.value = false
        unregisterScreenBroadcastReceiver()
        stopTrackingSession(saveSession = true)
        // The service is going away, so this window must not outlive it: the
        // next service instance would otherwise start a second window and leak
        // the hidden one.
        removeWarningOverlay()
        serviceJob.cancel()
        super.onDestroy()
    }

    private fun registerScreenBroadcastReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        Log.d(TAG, "Screen off received")
                        isScreenInteractive.value = false
                        stopTrackingSession(saveSession = true)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        Log.d(TAG, "Screen on received")
                        isScreenInteractive.value = true
                        // Devices without a secure lock screen may not send
                        // ACTION_USER_PRESENT. Start only when the keyguard is
                        // already gone; otherwise wait for the unlock broadcast.
                        val keyguardManager =
                            getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                        if (!keyguardManager.isKeyguardLocked) {
                            startTrackingSession()
                        }
                    }
                    Intent.ACTION_USER_PRESENT -> {
                        Log.d(TAG, "User present (unlocked) received")
                        isScreenInteractive.value = true
                        // Secure unlock completed, restart countdown to be precise
                        startTrackingSession()
                    }
                }
            }
        }
        registerReceiver(screenReceiver, filter)
    }

    private fun unregisterScreenBroadcastReceiver() {
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering receiver", e)
            }
        }
        screenReceiver = null
    }

    private fun startTrackingSession() {
        if (!isSessionStoreReady) return

        // SCREEN_ON and USER_PRESENT can both arrive for one unlock. Do not
        // restart the timer or insert a second database session.
        if (timerJob?.isActive == true) {
            return
        }

        activeSessionSeconds.value = 0L

        val unlockTime = System.currentTimeMillis()
        val sessionGeneration = ++currentSessionGeneration
        val startedAtElapsedRealtime = SystemClock.elapsedRealtime()
        sessionStartedAtElapsedRealtime = startedAtElapsedRealtime
        warningScheduleAnchorElapsedRealtime = startedAtElapsedRealtime
        nextWarningAtElapsedRealtime =
            startedAtElapsedRealtime + selectedDelaySeconds.value * 1_000L
        currentCountdown.value = selectedDelaySeconds.value

        // Record session start to database
        serviceScope.launch {
            try {
                val session = UsageSession(
                    unlockTime = unlockTime,
                    lockTime = 0,
                    durationSeconds = 0,
                    warned = false
                )
                val insertedSessionId = repository.insertSession(session)
                if (
                    currentSessionGeneration == sessionGeneration &&
                    timerJob?.isActive == true
                ) {
                    currentSessionId = insertedSessionId
                    Log.d(TAG, "Inserted session: $currentSessionId")
                } else {
                    // The screen was locked before Room returned. Close this
                    // late insert instead of leaving an orphan active session.
                    val endTime = pendingSessionEndTimes.remove(sessionGeneration)
                        ?: System.currentTimeMillis()
                    repository.closeSession(
                        id = insertedSessionId.toInt(),
                        lockTime = endTime,
                        durationSeconds =
                            ((endTime - unlockTime).coerceAtLeast(0L)) / 1_000L
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to insert session", e)
            }
        }

        // Start countdown timer and active duration tracker
        timerJob = serviceScope.launch {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                activeSessionSeconds.value =
                    ((now - sessionStartedAtElapsedRealtime).coerceAtLeast(0L)) / 1_000L

                if (currentSessionId != 0L &&
                    activeSessionSeconds.value > 0L &&
                    activeSessionSeconds.value % 15L == 0L
                ) {
                    val sessionId = currentSessionId
                    val elapsedSeconds = activeSessionSeconds.value
                    persistenceScope.launch {
                        try {
                            repository.updateSessionDuration(
                                sessionId.toInt(),
                                elapsedSeconds
                            )
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to heartbeat session duration", e)
                        }
                    }
                }

                if (now >= nextWarningAtElapsedRealtime) {
                    // An alert that fails once must never end the schedule: an
                    // uncaught exception here would cancel this coroutine and
                    // silently stop every later warning.
                    try {
                        triggerWarning()
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to raise detox warning", e)
                    }

                    // Stay aligned to real elapsed time from the unlock/configuration
                    // anchor. If Android delayed this coroutine, skip missed slots
                    // instead of drifting or showing several alerts at once.
                    val intervalMillis = selectedDelaySeconds.value * 1_000L
                    val elapsedFromAnchor =
                        (now - warningScheduleAnchorElapsedRealtime).coerceAtLeast(0L)
                    val nextInterval = elapsedFromAnchor / intervalMillis + 1L
                    nextWarningAtElapsedRealtime =
                        warningScheduleAnchorElapsedRealtime + nextInterval * intervalMillis
                }

                val remainingMillis =
                    (nextWarningAtElapsedRealtime - now).coerceAtLeast(0L)
                currentCountdown.value =
                    ((remainingMillis + 999L) / 1_000L).toInt()
                delay(remainingMillis.coerceIn(1L, 1_000L))
            }
        }
    }

    private fun stopTrackingSession(saveSession: Boolean) {
        timerJob?.cancel()
        timerJob = null

        // Hide the alert for this session but keep the window we already own:
        // once a ROM starts refusing background window adds, re-adding would
        // silently fail while showing the existing window still works.
        hideWarningOverlay()

        if (saveSession && currentSessionId == 0L && sessionStartedAtElapsedRealtime > 0L) {
            pendingSessionEndTimes[currentSessionGeneration] = System.currentTimeMillis()
        }

        if (saveSession && currentSessionId != 0L) {
            val sessionId = currentSessionId
            val activeSeconds = if (sessionStartedAtElapsedRealtime > 0L) {
                (SystemClock.elapsedRealtime() - sessionStartedAtElapsedRealtime)
                    .coerceAtLeast(0L) / 1_000L
            } else {
                activeSessionSeconds.value
            }
            val lockTime = System.currentTimeMillis()
            persistenceScope.launch {
                try {
                    repository.closeSession(
                        id = sessionId.toInt(),
                        lockTime = lockTime,
                        durationSeconds = activeSeconds
                    )
                    Log.d(
                        TAG,
                        "Closed session $sessionId with duration $activeSeconds seconds"
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to update session closure", e)
                }
            }
        }
        currentSessionId = 0L
        sessionStartedAtElapsedRealtime = 0L
        warningScheduleAnchorElapsedRealtime = 0L
        nextWarningAtElapsedRealtime = 0L
    }

    private fun triggerWarning() {
        Log.d(TAG, "Detox Warning Triggered!")
        
        // 1. Mark the session as warned and increment its warning count.
        if (currentSessionId != 0L) {
            val sessionId = currentSessionId
            persistenceScope.launch {
                try {
                    repository.markSessionWarned(sessionId.toInt())
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to update warning status in DB", e)
                }
            }
        }

        // 2. Play warning vibration
        triggerVibration()

        // 3. Prefer the overlay window. It is the only alert mechanism Android
        //    cannot silently refuse: background activity starts are blocked on
        //    Android 10+ (and by several OEM ROMs) and a full-screen intent is
        //    degraded to a heads-up notification while the device is unlocked.
        if (showWarningOverlay()) {
            Log.d(TAG, "Warning overlay displayed")
            return
        }

        Log.w(TAG, "Overlay permission missing; falling back to activity/notification")

        // 4. Without overlay permission, try the full-screen activity anyway:
        //    it still works while our own UI is in the foreground. Then keep the
        //    high-priority full-screen notification as the safety net, because
        //    `startActivity` gives no signal when the system blocks it.
        val warningIntent = Intent(this, WarningActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        launchWarningActivity(warningIntent)
        showHighPriorityWarningNotification(warningIntent)
    }

    private fun launchWarningActivity(warningIntent: Intent) {
        try {
            startActivity(warningIntent)
            Log.d(TAG, "WarningActivity launch requested")
        } catch (e: Exception) {
            Log.e(TAG, "Direct warning activity launch failed", e)
        }
    }

    /**
     * Puts the warning in front of the user, in a window this app owns.
     *
     * A window that is already attached is reused and only made visible again:
     * once an OEM ROM starts refusing background window additions it fails
     * silently (no exception, nothing on screen), while updating a window the
     * app already owns keeps working. A detached window is replaced.
     *
     * @return true when the alert is on screen.
     */
    @Suppress("DEPRECATION")
    private fun showWarningOverlay(): Boolean {
        val existingOverlay = warningOverlayView
        if (existingOverlay != null) {
            if (existingOverlay.isAttachedToWindow) {
                existingOverlay.visibility = View.VISIBLE
                if (setOverlayInteractive(true)) {
                    startWarningCountdown(existingOverlay)
                    reportAlert("悬浮窗提醒已弹出（复用窗口）")
                    return true
                }
            }
            // Either the window was taken away or it could not be made
            // interactive again: drop it and build a fresh one below.
            removeWarningOverlay()
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            reportAlert("系统版本过低，已改用全屏通知")
            return false
        }
        if (!Settings.canDrawOverlays(this)) {
            reportAlert("缺少悬浮窗权限，已改用全屏通知")
            return false
        }

        val windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (windowManager == null) {
            reportAlert("无法获取窗口服务，已改用全屏通知")
            return false
        }

        val overlayView = WarningOverlayView(this).apply {
            onDismiss = { hideWarningOverlay() }
        }
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )

        return try {
            windowManager.addView(overlayView, params)
            warningOverlayView = overlayView
            warningOverlayParams = params
            startWarningCountdown(overlayView)
            reportAlert("悬浮窗提醒已弹出（新窗口）")
            true
        } catch (e: Exception) {
            warningOverlayView = null
            warningOverlayParams = null
            Log.e(TAG, "Failed to show warning overlay", e)
            reportAlert("悬浮窗被系统拒绝：${e.message.orEmpty()}")
            false
        }
    }

    /**
     * Makes the window invisible without giving it up, so the next alert can
     * simply show it again. While hidden it must not consume touches or keep
     * the screen awake.
     *
     * @return true when the window could be hidden and kept for reuse.
     */
    private fun setOverlayInteractive(interactive: Boolean): Boolean {
        val overlayView = warningOverlayView ?: return false
        val params = warningOverlayParams ?: return false

        if (interactive) {
            params.flags = (params.flags or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON) and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() and
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags = (params.flags or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) and
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv() and
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON.inv()
        }

        val windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return false

        return try {
            windowManager.updateViewLayout(overlayView, params)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update the warning overlay window", e)
            false
        }
    }

    private fun startWarningCountdown(overlayView: WarningOverlayView) {
        warningOverlayCountdownJob?.cancel()
        warningOverlayCountdownJob = serviceScope.launch {
            for (remainingSeconds in WARNING_DISMISS_DELAY_SECONDS downTo 1) {
                overlayView.showCountdown(remainingSeconds)
                delay(1_000L)
            }
            overlayView.showDismissAction()
        }
    }

    /**
     * Hides the alert after the user acknowledged it. The window stays attached
     * so later alerts do not depend on a new background window addition; it is
     * dropped only when hiding it fails.
     */
    private fun hideWarningOverlay() {
        warningOverlayCountdownJob?.cancel()
        warningOverlayCountdownJob = null

        val overlayView = warningOverlayView ?: return
        overlayView.visibility = View.GONE
        overlayView.showCountdown(WARNING_DISMISS_DELAY_SECONDS)
        if (!setOverlayInteractive(false)) {
            removeWarningOverlay()
        }
    }

    private fun reportAlert(status: String) {
        Log.d(TAG, "Alert status: $status")
        lastAlertStatus.value = status
        lastAlertAtMillis.value = System.currentTimeMillis()
    }

    private fun removeWarningOverlay() {
        warningOverlayCountdownJob?.cancel()
        warningOverlayCountdownJob = null

        val overlayView = warningOverlayView ?: return
        warningOverlayView = null
        warningOverlayParams = null
        try {
            val windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (overlayView.isAttachedToWindow) {
                windowManager?.removeViewImmediate(overlayView)
            }
            Log.d(TAG, "Warning overlay removed")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove warning overlay", e)
        }
    }

    private fun triggerVibration() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                val vibrator = vibratorManager.defaultVibrator
                val effect = VibrationEffect.createWaveform(longArrayOf(0, 500, 200, 500, 200, 800), -1)
                vibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (vibrator.hasVibrator()) {
                    val effect = VibrationEffect.createWaveform(longArrayOf(0, 500, 200, 500, 200, 800), -1)
                    vibrator.vibrate(effect)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Vibration failed", e)
        }
    }

    private fun showHighPriorityWarningNotification(intent: Intent) {
        val pendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(this, 1001, intent, pendingIntentFlags)

        val warningNotification = NotificationCompat.Builder(this, WARNING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground) // fallback
            .setContentTitle(getString(R.string.warning_title))
            .setContentText(getString(R.string.warning_desc))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setDefaults(Notification.DEFAULT_ALL)
            .setAutoCancel(true)
            .setFullScreenIntent(pendingIntent, true)
            // Every interval re-posts this id; without this the system treats a
            // repeat as a silent update and the heads-up never alerts again.
            .setOnlyAlertOnce(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setTimeoutAfter(30_000)
            .build()

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(WARNING_NOTIFICATION_ID, warningNotification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "又玩手机守护服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持后台监测手机解锁状态，一分钟后提示放下手机。"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)

            val warningChannel = NotificationChannel(
                WARNING_CHANNEL_ID,
                "强制提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "到达设定使用时长时显示全屏提醒。"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(warningChannel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val pendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, pendingIntentFlags)

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("又玩手机・已开启防沉迷")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_foreground) // fallback
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateForegroundNotification(contentText: String) {
        val notification = buildNotification(contentText)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
