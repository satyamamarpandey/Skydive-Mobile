package dev.updraft.android.service

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import dev.updraft.core.screen.ScreenState

/**
 * Whether anything may be read or done now (invariant A7): the display is on and the keyguard is not up. Queried every time, never
 * cached. No permission is needed for either call.
 */
class AndroidScreenState(context: Context) : ScreenState {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    // A phone that cannot say is treated as asleep: nothing is read.
    override val awake: Boolean get() = power?.isInteractive == true
    override val locked: Boolean get() = keyguard?.isKeyguardLocked != false
}

/** The packages that answer `MAIN`/`HOME`: what the service treats as the launcher (`home`). Visible through the manifest's `<queries>`. */
class HomeLookup(private val pm: PackageManager) {
    fun packages(): Set<String> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(query, 0)
        }
        return found.mapNotNull { it.activityInfo?.packageName }.toSet()
    }
}

/** The size of the default display in physical pixels. */
fun displaySize(context: Context): Pair<Int, Int> {
    val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    return b.width() to b.height()
}
