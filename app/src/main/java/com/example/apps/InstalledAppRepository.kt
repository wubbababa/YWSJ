package com.example.apps

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LauncherAppInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap,
    val launchCount: Int,
    val usageTimeMillis: Long,
    val lastUsedTime: Long,
    val todayUsageMillis: Long = 0L
)

data class NetworkAppInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap,
    val isSystem: Boolean
)

class InstalledAppRepository(private val context: Context) {
    private val packageManager = context.packageManager
    private val usageStatsManager =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    fun hasUsageAccess(): Boolean {
        val appOpsManager = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOpsManager.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOpsManager.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Loads launcher apps. Order is frozen: it follows the saved order and
     * only changes when [resort] is true (the user tapped refresh), which
     * re-ranks by launch count / usage and saves the new order. Newly
     * installed apps are appended at the end either way.
     */
    suspend fun loadLauncherApps(
        store: AppControlStore,
        resort: Boolean = false
    ): List<LauncherAppInfo> {
        return withContext(Dispatchers.IO) {
            val usageByPackage = if (hasUsageAccess()) {
                queryUsageByPackage()
            } else {
                emptyMap()
            }
            val todayByPackage = if (hasUsageAccess()) {
                queryTodayUsageByPackage()
            } else {
                emptyMap()
            }

            @Suppress("DEPRECATION")
            val resolvedApps = packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                0
            )

            val ranked = resolvedApps.asSequence()
                .mapNotNull { resolveInfo ->
                    buildLauncherApp(resolveInfo, usageByPackage, todayByPackage, store)
                }
                .distinctBy { it.packageName }
                .sortedWith(Comparator<LauncherAppInfo> { first, second ->
                    compareLauncherRank(
                        firstLaunchCount = first.launchCount,
                        firstUsageTimeMillis = first.usageTimeMillis,
                        firstLastUsedTime = first.lastUsedTime,
                        firstLabel = first.label,
                        secondLaunchCount = second.launchCount,
                        secondUsageTimeMillis = second.usageTimeMillis,
                        secondLastUsedTime = second.lastUsedTime,
                        secondLabel = second.label
                    )
                })
                .toList()

            val savedOrder = store.getSavedOrder()
            val ordered = if (resort || savedOrder.isEmpty()) {
                ranked
            } else {
                val byPackage = ranked.associateBy { it.packageName }
                applySavedOrder(ranked.map { it.packageName }, savedOrder)
                    .mapNotNull { byPackage[it] }
            }
            // Persist so new installs stay at the end and removed apps drop.
            store.saveOrder(ordered.map { it.packageName })
            ordered
        }
    }

    suspend fun loadNetworkApps(): List<NetworkAppInfo> {
        return withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            val applications = packageManager.getInstalledApplications(
                PackageManager.GET_META_DATA
            )

            applications.asSequence()
                .mapNotNull { appInfo -> buildNetworkApp(appInfo) }
                .sortedWith(
                    compareBy<NetworkAppInfo> { it.isSystem }
                        .thenBy { it.label.lowercase(Locale.getDefault()) }
                )
                .toList()
        }
    }

    private fun buildLauncherApp(
        resolveInfo: ResolveInfo,
        usageByPackage: Map<String, UsageStatsSummary>,
        todayByPackage: Map<String, Long>,
        store: AppControlStore
    ): LauncherAppInfo? {
        val appInfo = resolveInfo.activityInfo?.applicationInfo ?: return null
        val packageName = appInfo.packageName
        if (packageName == context.packageName) return null

        val usage = usageByPackage[packageName] ?: UsageStatsSummary()
        return try {
            LauncherAppInfo(
                packageName = packageName,
                label = resolveInfo.loadLabel(packageManager).toString(),
                icon = cachedIcon(packageName) {
                    resolveInfo.loadIcon(packageManager)
                },
                launchCount = maxOf(
                    usage.launchCount,
                    store.getLaunchCount(packageName)
                ),
                usageTimeMillis = usage.totalTimeInForeground,
                lastUsedTime = maxOf(usage.lastTimeUsed, store.getLastLaunchTime(packageName)),
                todayUsageMillis = todayByPackage[packageName] ?: 0L
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildNetworkApp(appInfo: ApplicationInfo): NetworkAppInfo? {
        val packageName = appInfo.packageName
        if (packageName == context.packageName) return null
        if (!requestsInternet(packageName)) return null

        val systemFlags = ApplicationInfo.FLAG_SYSTEM or
            ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        val isSystem = appInfo.flags and systemFlags != 0

        return try {
            NetworkAppInfo(
                packageName = packageName,
                label = appInfo.loadLabel(packageManager).toString(),
                icon = iconToImageBitmap(appInfo.loadIcon(packageManager)),
                isSystem = isSystem
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun requestsInternet(packageName: String): Boolean {
        return try {
            @Suppress("DEPRECATION")
            val packageInfo = packageManager.getPackageInfo(
                packageName,
                PackageManager.GET_PERMISSIONS
            )
            packageInfo.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun queryUsageByPackage(): Map<String, UsageStatsSummary> {
        val endTime = System.currentTimeMillis()
        val startTime = endTime - USAGE_WINDOW_MILLIS
        val summaries = mutableMapOf<String, UsageStatsSummary>()

        @Suppress("DEPRECATION")
        val stats = usageStatsManager.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            startTime,
            endTime
        ).orEmpty()

        stats.forEach { stat ->
            val current = summaries[stat.packageName] ?: UsageStatsSummary()
            summaries[stat.packageName] = UsageStatsSummary(
                totalTimeInForeground = current.totalTimeInForeground +
                    stat.totalTimeInForeground.coerceAtLeast(0L),
                lastTimeUsed = maxOf(current.lastTimeUsed, stat.lastTimeUsed),
                launchCount = current.launchCount
            )
        }

        val events = usageStatsManager.queryEvents(startTime, endTime) ?: return summaries
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (!event.isLaunchEvent()) continue
            val packageName = event.packageName ?: continue
            val current = summaries[packageName] ?: UsageStatsSummary()
            summaries[packageName] = current.copy(launchCount = current.launchCount + 1)
        }
        return summaries
    }

    @Suppress("DEPRECATION")
    private fun UsageEvents.Event.isLaunchEvent(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
        }
    }

    /**
     * Foreground time since local midnight, computed from usage events so
     * the header total matches "today" instead of a rolling daily bucket.
     */
    private fun queryTodayUsageByPackage(): Map<String, Long> {
        val calendar = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startTime = calendar.timeInMillis
        val endTime = System.currentTimeMillis()
        val totals = mutableMapOf<String, Long>()
        val resumedAt = mutableMapOf<String, Long>()
        val events = usageStatsManager.queryEvents(startTime, endTime)
            ?: return totals
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val packageName = event.packageName ?: continue
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED ->
                    resumedAt[packageName] = event.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val since = resumedAt.remove(packageName) ?: continue
                    totals[packageName] = (totals[packageName] ?: 0L) +
                        (event.timeStamp - since).coerceAtLeast(0L)
                }
            }
        }
        resumedAt.forEach { (packageName, since) ->
            totals[packageName] = (totals[packageName] ?: 0L) +
                (endTime - since).coerceAtLeast(0L)
        }
        return totals
    }

    private fun cachedIcon(packageName: String, load: () -> Drawable): ImageBitmap {
        return iconCache.getOrPut(packageName) { iconToImageBitmap(load()) }
    }

    private fun iconToImageBitmap(drawable: Drawable): ImageBitmap {
        return drawable.toBitmap(width = ICON_SIZE_PX, height = ICON_SIZE_PX).asImageBitmap()
    }

    private data class UsageStatsSummary(
        val totalTimeInForeground: Long = 0L,
        val lastTimeUsed: Long = 0L,
        val launchCount: Int = 0
    )

    private companion object {
        // Icons rarely change; caching them makes returning to the home
        // screen instant instead of re-rendering every icon.
        val iconCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()
        const val USAGE_WINDOW_MILLIS = 30L * 24L * 60L * 60L * 1000L
        const val ICON_SIZE_PX = 128
    }
}
