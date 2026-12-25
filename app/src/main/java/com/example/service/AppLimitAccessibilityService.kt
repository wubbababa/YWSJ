package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.apps.AppLimitStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Watches which app is in the foreground and enforces per-app daily limits.
 *
 * When a limited app's accumulated usage for today reaches its limit, a
 * countdown banner is shown for [GRACE_SECONDS]. Leaving the app cancels the
 * countdown; staying in it until the countdown ends locks the screen via
 * [GLOBAL_ACTION_LOCK_SCREEN]. Reopening an already over-limit app starts a
 * fresh countdown.
 */
class AppLimitAccessibilityService : AccessibilityService() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private lateinit var store: AppLimitStore

    private var currentPackage: String? = null
    private var tickJob: Job? = null
    private var gracePackage: String? = null
    private var graceDeadlineElapsedRealtime = 0L
    private var bannerView: LinearLayout? = null
    private var bannerText: TextView? = null
    private var screenReceiver: BroadcastReceiver? = null

    companion object {
        private const val TAG = "AppLimitService"
        const val GRACE_SECONDS = 60

        val isRunning = MutableStateFlow(false)

        @Volatile
        private var instance: AppLimitAccessibilityService? = null

        /**
         * Locks the screen now (double-tap on the launcher). Returns false
         * when the accessibility service is not running or Android is too
         * old for GLOBAL_ACTION_LOCK_SCREEN.
         */
        fun lockScreen(): Boolean {
            val service = instance ?: return false
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
                return false
            }
            return service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }
        val lastStatus = MutableStateFlow("尚无限时记录")

        /** Packages that are never treated as the foreground app. */
        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android"
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = AppLimitStore(this)
        instance = this
        isRunning.value = true
        registerScreenReceiver()
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val packageName = event.packageName?.toString() ?: return
        if (packageName == currentPackage) return
        if (packageName == this.packageName || packageName in IGNORED_PACKAGES) return
        // Dialogs, keyboards and permission sheets belong to packages without
        // a launcher entry; they must not look like the user left the app.
        if (packageManager.getLaunchIntentForPackage(packageName) == null) return

        onForegroundAppChanged(packageName)
    }

    override fun onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        isRunning.value = false
        tickJob?.cancel()
        hideBanner()
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering screen receiver", e)
            }
        }
        screenReceiver = null
        serviceJob.cancel()
        super.onDestroy()
    }

    private fun onForegroundAppChanged(packageName: String) {
        currentPackage = packageName
        if (gracePackage != null && gracePackage != packageName) {
            cancelGrace("已离开超限应用，取消锁屏倒计时")
        }
        ensureTicking()
    }

    private fun ensureTicking() {
        if (tickJob?.isActive == true) return
        tickJob = serviceScope.launch {
            while (true) {
                delay(1_000L)
                onSecondTick()
            }
        }
    }

    private fun onSecondTick() {
        val packageName = currentPackage ?: return
        val limitMinutes = store.getEffectiveLimitMinutes(packageName)

        if (limitMinutes != null) {
            store.addUsedSeconds(packageName, 1L)
            if (gracePackage == null && store.isLimitReached(packageName)) {
                startGrace(packageName, limitMinutes)
            }
        }

        val gracePkg = gracePackage ?: return
        if (gracePkg != packageName) {
            cancelGrace("已离开超限应用，取消锁屏倒计时")
            return
        }
        val remainingMillis = graceDeadlineElapsedRealtime - SystemClock.elapsedRealtime()
        if (remainingMillis <= 0L) {
            lockScreenNow(gracePkg)
        } else {
            updateBannerText(gracePkg, ((remainingMillis + 999L) / 1_000L).toInt())
        }
    }

    private fun startGrace(packageName: String, limitMinutes: Int) {
        gracePackage = packageName
        graceDeadlineElapsedRealtime =
            SystemClock.elapsedRealtime() + GRACE_SECONDS * 1_000L
        val label = appLabel(packageName)
        lastStatus.value = "「$label」今日已用满 $limitMinutes 分钟，$GRACE_SECONDS 秒后锁屏"
        Log.d(TAG, lastStatus.value)
        vibrate()
        showBanner(packageName, GRACE_SECONDS)
    }

    /**
     * The user tapped "add time" on the countdown banner: grant extra minutes
     * for today, cancel the lock countdown and keep counting usage.
     */
    private fun extendGraceTime(packageName: String, extraMinutes: Int) {
        val totalExtra = store.addExtraMinutesToday(packageName, extraMinutes)
        val label = appLabel(packageName)
        gracePackage = null
        hideBanner()
        lastStatus.value =
            "「$label」已增加 $extraMinutes 分钟（今日累计增加 $totalExtra 分钟）"
        Log.d(TAG, lastStatus.value)
    }

    private fun cancelGrace(reason: String) {
        if (gracePackage == null) return
        gracePackage = null
        hideBanner()
        lastStatus.value = reason
        Log.d(TAG, reason)
    }

    private fun lockScreenNow(packageName: String) {
        val label = appLabel(packageName)
        gracePackage = null
        hideBanner()
        // The next unlock must not immediately re-lock: forget the foreground
        // app until a new window event reports what the user opened.
        currentPackage = null

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            lastStatus.value = "「$label」已超限，但锁屏需要 Android 9 以上系统"
            Log.w(TAG, lastStatus.value)
            return
        }
        val locked = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        lastStatus.value = if (locked) {
            "「$label」超限，已锁屏"
        } else {
            "「$label」超限，但系统拒绝了锁屏请求"
        }
        Log.d(TAG, lastStatus.value)
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    currentPackage = null
                    cancelGrace("屏幕已锁定，取消锁屏倒计时")
                }
            }
        }
        registerReceiver(screenReceiver, filter)
    }

    private fun appLabel(packageName: String): String {
        return try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            packageName
        }
    }

    private fun vibrate() {
        try {
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager =
                    getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator.vibrate(effect)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).vibrate(effect)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Vibration failed", e)
        }
    }

    // --- Countdown banner (accessibility overlay, needs no extra permission) ---

    private fun showBanner(packageName: String, remainingSeconds: Int) {
        if (bannerView != null) {
            updateBannerText(packageName, remainingSeconds)
            return
        }
        val density = resources.displayMetrics.density
        val padding = (12 * density).toInt()

        val textView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        fun bannerButton(label: String, action: (String) -> Unit): Button {
            return Button(this).apply {
                text = label
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    gracePackage?.let(action)
                }
            }
        }
        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(bannerButton("增加5分钟") { extendGraceTime(it, 5) })
            addView(bannerButton("增加15分钟") { extendGraceTime(it, 15) })
            addView(bannerButton("立即锁屏") { lockScreenNow(it) })
        }
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xE6B71C1C.toInt())
            setPadding(padding, padding, padding, padding)
            addView(textView)
            addView(buttonRow)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
        }

        try {
            val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager.addView(banner, params)
            bannerView = banner
            bannerText = textView
            updateBannerText(packageName, remainingSeconds)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show countdown banner", e)
        }
    }

    private fun updateBannerText(packageName: String, remainingSeconds: Int) {
        val label = appLabel(packageName)
        bannerText?.text =
            "「$label」今日使用时间已到上限，$remainingSeconds 秒后锁屏。" +
                "点「增加时间」可延长，离开这个应用也可取消。"
    }

    private fun hideBanner() {
        val banner: View = bannerView ?: return
        bannerView = null
        bannerText = null
        try {
            val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (banner.isAttachedToWindow) {
                windowManager.removeViewImmediate(banner)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide countdown banner", e)
        }
    }
}
