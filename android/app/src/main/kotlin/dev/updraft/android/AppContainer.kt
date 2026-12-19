package dev.updraft.android

import android.content.Context
import dev.updraft.android.data.AndroidKeyProvider
import dev.updraft.android.data.AndroidSystemStatus
import dev.updraft.android.data.FileAuditStore
import dev.updraft.android.data.FileTextStore
import dev.updraft.android.data.FrameworkCredential
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.PackageManagerScanner
import dev.updraft.android.data.SealedVault
import dev.updraft.android.data.SystemActions
import dev.updraft.android.model.Env
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.policy.SensitiveRules
import java.io.File

/** The ring of the activity log (docs/NATIVE-APPS-SPEC.md 7.4). */
const val AUDIT_RING: Int = 1000

/**
 * Manual wiring (no dependency injection library, spec 1.3). Everything lives in app-private storage: settings and the permission
 * state in `filesDir`, the sealed key file in `noBackupFilesDir`. [actions] is set by the activity that is on screen.
 */
class AppContainer(private val context: Context) {
    @Volatile var actions: SystemActions = object : SystemActions {
        override fun openAccessibilitySettings() = Unit
        override fun openAppInfo() = Unit
    }

    private fun vaultFor(locked: Boolean): KeyVault {
        val alias = if (locked) SealedVault.ALIAS_LOCKED else SealedVault.ALIAS
        return SealedVault(File(context.noBackupFilesDir, if (locked) "keys.locked.vault" else SealedVault.FILE_NAME), AndroidKeyProvider(context, alias, userAuthenticated = locked))
    }

    fun env(): Env = Env(
        ownPackage = context.packageName,
        modelPlannedDrive = Flavor.MODEL_PLANNED_DRIVE,
        settingsStore = FileTextStore(File(context.filesDir, "settings.json")),
        deviceStore = FileTextStore(File(context.filesDir, "permissions.json")),
        audit = AuditLog(FileAuditStore(FileTextStore(File(context.filesDir, "activity.jsonl"))), AUDIT_RING),
        vaultFor = ::vaultFor,
        scanner = PackageManagerScanner(context.packageManager),
        credential = FrameworkCredential(context),
        system = AndroidSystemStatus(context),
        actions = object : SystemActions {
            override fun openAccessibilitySettings() = actions.openAccessibilitySettings()
            override fun openAppInfo() = actions.openAppInfo()
        },
        rules = SensitiveRules.load(),
        deviceLanguages = { context.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it].toLanguageTag() } } },
        buildLabel = "(${BuildConfig.FLAVOR})",
    )
}
