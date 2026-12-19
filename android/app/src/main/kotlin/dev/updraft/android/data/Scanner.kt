package dev.updraft.android.data

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.InstalledApp

/** Finds the apps the person could ask Updraft to use. */
interface AppScanner {
    suspend fun scan(): List<InstalledApp>
}

/**
 * The installed-app scan (docs/NATIVE-APPS-SPEC.md 6.1, 3.3). It asks the package manager for the activities that answer
 * `MAIN`/`LAUNCHER`, which is what the `<queries>` element of the manifest makes visible; it never lists all packages (no
 * `QUERY_ALL_PACKAGES`). The label is whatever the app calls itself, so it is untrusted text: the registry cleans it.
 */
class PackageManagerScanner(private val pm: PackageManager) : AppScanner {
    override suspend fun scan(): List<InstalledApp> {
        val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = queryLaunchers(launcherQuery)
        val out = LinkedHashMap<String, InstalledApp>()
        for (r in found) {
            val info = r.activityInfo ?: continue
            val pkg = info.packageName ?: continue
            if (pkg in out) continue
            val label = r.loadLabel(pm).toString()
            out[pkg] = InstalledApp(pkg, label.ifBlank { pkg }, categoryOf(info.applicationInfo?.category ?: ApplicationInfo.CATEGORY_UNDEFINED))
        }
        return out.values.toList()
    }

    private fun queryLaunchers(query: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(query, 0)
        }

    companion object {
        fun categoryOf(c: Int): AndroidCategory = when (c) {
            ApplicationInfo.CATEGORY_GAME -> AndroidCategory.GAME
            ApplicationInfo.CATEGORY_AUDIO -> AndroidCategory.AUDIO
            ApplicationInfo.CATEGORY_VIDEO -> AndroidCategory.VIDEO
            ApplicationInfo.CATEGORY_IMAGE -> AndroidCategory.IMAGE
            ApplicationInfo.CATEGORY_SOCIAL -> AndroidCategory.SOCIAL
            ApplicationInfo.CATEGORY_NEWS -> AndroidCategory.NEWS
            ApplicationInfo.CATEGORY_MAPS -> AndroidCategory.MAPS
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> AndroidCategory.PRODUCTIVITY
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> AndroidCategory.ACCESSIBILITY
            else -> AndroidCategory.UNDEFINED
        }
    }
}
