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

/**
 * What the service treats as the launcher (`home`): the one home app the person chose as the default, and nothing else. Every app may
 * declare a `MAIN`/`HOME` activity without any permission (Settings ships one, its fallback home), and `home` is always reachable and
 * needs no switch, so "every package that answers HOME" would let any installed app name itself the launcher. When the phone has no
 * default (the system's chooser would answer) there is no launcher: the home screen is then an app that is off, which fails closed.
 * Visible through the manifest's `<queries>`.
 */
class HomeLookup(private val pm: PackageManager, private val own: String = "") {
    fun packages(): Set<String> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val chosen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(query, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(query, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val pkg = chosen?.activityInfo?.packageName ?: return emptySet()
        // `android` is the chooser ("which home app?"): nobody was chosen.
        if (pkg == "android" || pkg == own) return emptySet()
        return setOf(pkg)
    }
}

/** The size of the default display in physical pixels. */
fun displaySize(context: Context): Pair<Int, Int> {
    val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    return b.width() to b.height()
}
