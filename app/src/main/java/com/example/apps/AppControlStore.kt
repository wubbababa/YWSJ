package com.example.apps

import android.content.Context

class AppControlStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    fun getLaunchCount(packageName: String): Int {
        return preferences.getInt(launchCountKey(packageName), 0)
    }

    fun getLastLaunchTime(packageName: String): Long {
        return preferences.getLong(lastLaunchKey(packageName), 0L)
    }

    fun recordAppLaunch(packageName: String, launchedAt: Long = System.currentTimeMillis()) {
        val count = getLaunchCount(packageName) + 1
        preferences.edit()
            .putInt(launchCountKey(packageName), count)
            .putLong(lastLaunchKey(packageName), launchedAt)
            .apply()
    }

    fun getNetworkWhitelist(): Set<String> {
        return preferences.getStringSet(KEY_NETWORK_WHITELIST, emptySet())
            ?.toSet()
            .orEmpty()
    }

    /**
     * Persists the whitelist only after the root rules were applied successfully.
     * Pending checkbox changes must stay local to the UI until then.
     */
    fun saveActiveFirewallState(enabled: Boolean, packageNames: Set<String>) {
        preferences.edit()
            .putBoolean(KEY_FIREWALL_ENABLED, enabled)
            .putStringSet(KEY_NETWORK_WHITELIST, HashSet(packageNames))
            .apply()
    }

    fun isFirewallEnabled(): Boolean {
        return preferences.getBoolean(KEY_FIREWALL_ENABLED, false)
    }

    fun setFirewallEnabled(enabled: Boolean) {
        preferences.edit()
            .putBoolean(KEY_FIREWALL_ENABLED, enabled)
            .apply()
    }

    fun setLastFirewallStatus(message: String, isError: Boolean) {
        preferences.edit()
            .putString(KEY_FIREWALL_MESSAGE, message)
            .putBoolean(KEY_FIREWALL_STATUS_ERROR, isError)
            .apply()
    }

    fun getLastFirewallMessage(): String {
        return preferences.getString(KEY_FIREWALL_MESSAGE, "").orEmpty()
    }

    fun getLastFirewallStatusIsError(): Boolean {
        return preferences.getBoolean(KEY_FIREWALL_STATUS_ERROR, false)
    }

    fun getPinnedPackages(): List<String> {
        return preferences.getString(KEY_PINNED, "")
            .orEmpty()
            .split(",")
            .filter { it.isNotBlank() }
    }

    fun setPinned(packageName: String, pinned: Boolean) {
        val current = getPinnedPackages().toMutableList()
        if (pinned) {
            if (packageName !in current) current.add(packageName)
        } else {
            current.remove(packageName)
        }
        preferences.edit().putString(KEY_PINNED, current.joinToString(",")).apply()
    }

    fun getHiddenPackages(): Set<String> {
        return preferences.getStringSet(KEY_HIDDEN, emptySet())?.toSet().orEmpty()
    }

    fun setHidden(packageName: String, hidden: Boolean) {
        val current = getHiddenPackages().toMutableSet()
        if (hidden) current.add(packageName) else current.remove(packageName)
        preferences.edit().putStringSet(KEY_HIDDEN, HashSet(current)).apply()
    }

    /**
     * The frozen launcher order. It only changes when the user taps the
     * refresh button; launch counts keep accumulating silently meanwhile.
     */
    fun getSavedOrder(): List<String> {
        return preferences.getString(KEY_ORDER, "")
            .orEmpty()
            .split(",")
            .filter { it.isNotBlank() }
    }

    fun saveOrder(packageNames: List<String>) {
        preferences.edit().putString(KEY_ORDER, packageNames.joinToString(",")).apply()
    }

    private fun launchCountKey(packageName: String) = "launch_count_$packageName"

    private fun lastLaunchKey(packageName: String) = "last_launch_$packageName"

    private companion object {
        const val PREFERENCES_NAME = "app_control_settings"
        const val KEY_NETWORK_WHITELIST = "network_whitelist"
        const val KEY_FIREWALL_ENABLED = "firewall_enabled"
        const val KEY_FIREWALL_MESSAGE = "firewall_message"
        const val KEY_FIREWALL_STATUS_ERROR = "firewall_status_error"
        const val KEY_PINNED = "launcher_pinned"
        const val KEY_HIDDEN = "launcher_hidden"
        const val KEY_ORDER = "launcher_order"
    }
}

/**
 * Orders [packages] by the frozen [savedOrder]; packages not in the saved
 * order (newly installed) keep their relative order at the end, and saved
 * entries for uninstalled packages drop out.
 */
fun applySavedOrder(packages: List<String>, savedOrder: List<String>): List<String> {
    if (savedOrder.isEmpty()) return packages
    val indexByPackage = savedOrder.withIndex().associate { it.value to it.index }
    return packages.sortedWith(
        compareBy<String> { indexByPackage[it] ?: Int.MAX_VALUE }
            .thenBy { packages.indexOf(it) }
    )
}
