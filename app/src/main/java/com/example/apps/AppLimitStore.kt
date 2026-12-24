package com.example.apps

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Per-app daily usage limits.
 *
 * A limit is a number of minutes per calendar day (local time). Usage is
 * accumulated in whole seconds under a date-stamped key, so a new day starts
 * from zero without any cleanup job.
 */
class AppLimitStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    /** Limit in minutes, or null when the app is not limited. */
    fun getLimitMinutes(packageName: String): Int? {
        val minutes = preferences.getInt(limitKey(packageName), 0)
        return minutes.takeIf { it > 0 }
    }

    /** Sets a limit, or clears it when [minutes] is null or not positive. */
    fun setLimitMinutes(packageName: String, minutes: Int?) {
        val editor = preferences.edit()
        if (minutes == null || minutes <= 0) {
            editor.remove(limitKey(packageName))
        } else {
            editor.putInt(limitKey(packageName), minutes.coerceAtMost(MAX_LIMIT_MINUTES))
        }
        editor.apply()
    }

    fun getAllLimits(): Map<String, Int> {
        return preferences.all.entries
            .filter { it.key.startsWith(KEY_LIMIT_PREFIX) }
            .mapNotNull { entry ->
                val minutes = (entry.value as? Int)?.takeIf { it > 0 } ?: return@mapNotNull null
                entry.key.removePrefix(KEY_LIMIT_PREFIX) to minutes
            }
            .toMap()
    }

    /** Extra minutes granted for today only, via the countdown banner. */
    fun getExtraMinutesToday(packageName: String, today: String = todayKey()): Int {
        return preferences.getInt(extraKey(today, packageName), 0)
    }

    /**
     * Grants more time for today without changing the standing daily limit,
     * so tomorrow the original limit applies again.
     */
    fun addExtraMinutesToday(
        packageName: String,
        minutes: Int,
        today: String = todayKey()
    ): Int {
        if (minutes <= 0) return getExtraMinutesToday(packageName, today)
        val key = extraKey(today, packageName)
        val updated = preferences.getInt(key, 0) + minutes
        preferences.edit().putInt(key, updated).apply()
        return updated
    }

    /** Standing limit plus today's extensions, or null when not limited. */
    fun getEffectiveLimitMinutes(
        packageName: String,
        today: String = todayKey()
    ): Int? {
        val base = getLimitMinutes(packageName) ?: return null
        return base + getExtraMinutesToday(packageName, today)
    }

    fun getUsedSecondsToday(packageName: String, today: String = todayKey()): Long {
        return preferences.getLong(usedKey(today, packageName), 0L)
    }

    fun addUsedSeconds(packageName: String, seconds: Long, today: String = todayKey()) {
        if (seconds <= 0L) return
        val key = usedKey(today, packageName)
        preferences.edit()
            .putLong(key, preferences.getLong(key, 0L) + seconds)
            .apply()
    }

    /** True once today's accumulated usage reaches the app's limit. */
    fun isLimitReached(packageName: String, today: String = todayKey()): Boolean {
        val limitMinutes = getEffectiveLimitMinutes(packageName, today) ?: return false
        return getUsedSecondsToday(packageName, today) >= limitMinutes * 60L
    }

    private fun limitKey(packageName: String) = "$KEY_LIMIT_PREFIX$packageName"

    private fun usedKey(today: String, packageName: String) =
        "$KEY_USED_PREFIX${today}_$packageName"

    private fun extraKey(today: String, packageName: String) =
        "$KEY_EXTRA_PREFIX${today}_$packageName"

    companion object {
        const val PREFERENCES_NAME = "app_limit_settings"
        const val MAX_LIMIT_MINUTES = 24 * 60
        private const val KEY_LIMIT_PREFIX = "limit_minutes_"
        private const val KEY_USED_PREFIX = "used_seconds_"
        private const val KEY_EXTRA_PREFIX = "extra_minutes_"

        fun todayKey(nowMillis: Long = System.currentTimeMillis()): String {
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMillis))
        }
    }
}
