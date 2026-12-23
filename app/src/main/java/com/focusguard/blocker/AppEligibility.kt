package com.focusguard.blocker

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.inputmethod.InputMethodManager

/** Android-side lookups that decide which installed packages FocusGuard may block. */
object AppEligibility {

    /** Packages of every installed home-screen launcher and every enabled keyboard. */
    fun launcherAndKeyboardPackages(context: Context): Set<String> {
        val pm = context.packageManager
        val launchers = runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.queryIntentActivities(home, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }
        }.getOrDefault(emptyList())
        return launchers.toSet() + keyboardPackages(context)
    }

    /** Packages of every enabled keyboard. */
    fun keyboardPackages(context: Context): Set<String> = runCatching {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.enabledInputMethodList.orEmpty().map { it.packageName }.toSet()
    }.getOrDefault(emptySet())

    fun isSystemApp(info: ApplicationInfo): Boolean = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
}
