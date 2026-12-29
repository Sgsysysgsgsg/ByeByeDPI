package io.github.romanvht.byedpi.utility

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit

/** Enforces Android app-scoped VPN routing for Roblox only. */
object RobloxProfile {
    const val PACKAGE_NAME = "com.roblox.client"
    private const val KEY_ACTIVE = "roblox_profile_active"
    private const val KEY_PREVIOUS_MODE = "roblox_profile_previous_mode"
    private const val KEY_PREVIOUS_APP_LIST_TYPE = "roblox_profile_previous_app_list_type"
    private const val KEY_PREVIOUS_APPS = "roblox_profile_previous_apps"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getApplicationInfo(PACKAGE_NAME, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun isEnabled(context: Context): Boolean = context.getPreferences().getBoolean(KEY_ACTIVE, false)

    /** Save prior routing choices once, then enforce Roblox-only VPN mode every time. */
    fun enforce(context: Context) {
        val prefs = context.getPreferences()
        prefs.edit {
            if (!prefs.getBoolean(KEY_ACTIVE, false)) {
                putString(KEY_PREVIOUS_MODE, prefs.getString("byedpi_mode", "vpn") ?: "vpn")
                putString(KEY_PREVIOUS_APP_LIST_TYPE, prefs.getString("applist_type", "disable") ?: "disable")
                putStringSet(KEY_PREVIOUS_APPS, prefs.getStringSet("selected_apps", emptySet())?.toSet() ?: emptySet())
            }
            putBoolean(KEY_ACTIVE, true)
            putString("byedpi_mode", "vpn")
            putString("applist_type", "whitelist")
            putStringSet("selected_apps", setOf(PACKAGE_NAME))
        }
    }

    fun restore(context: Context) {
        val prefs = context.getPreferences()
        if (!isEnabled(context)) return
        prefs.edit {
            putString("byedpi_mode", prefs.getString(KEY_PREVIOUS_MODE, "vpn") ?: "vpn")
            putString("applist_type", prefs.getString(KEY_PREVIOUS_APP_LIST_TYPE, "disable") ?: "disable")
            putStringSet("selected_apps", prefs.getStringSet(KEY_PREVIOUS_APPS, emptySet())?.toSet() ?: emptySet())
            remove(KEY_PREVIOUS_MODE)
            remove(KEY_PREVIOUS_APP_LIST_TYPE)
            remove(KEY_PREVIOUS_APPS)
            putBoolean(KEY_ACTIVE, false)
        }
    }
}