package dev.updraft.android.data

import android.os.Build
import dev.updraft.android.BuildConfig
import dev.updraft.core.selftest.SafetyKey
import dev.updraft.core.selftest.SafetyStore
import dev.updraft.core.selftest.SelfTest

/** The one small file that remembers the last self-test (docs/NATIVE-APPS-SPEC.md 2.5). In `noBackupFilesDir`, so a restore cannot bring an old "passed" back. */
class FileSafetyStore(private val store: TextStore) : SafetyStore {
    override fun read(): String? = store.read()
    override fun write(text: String) = store.write(text)
}

/**
 * What a stored self-test result is valid for: this app (version name and code, flavor), this OS (build fingerprint, SDK level, security patch and the ICU
 * version, which a Mainline update changes without a new fingerprint) and the case file.
 */
object SafetyKeys {
    fun of(
        versionName: String, versionCode: Int, flavor: String, fingerprint: String, sdk: Int, patch: String, icu: String, cases: String?,
    ): SafetyKey = SafetyKey(
        app = "$versionName+$versionCode/$flavor",
        os = "$fingerprint/$sdk/$patch/icu$icu",
        cases = SelfTest.sha256(cases ?: ""),
    )

    /** The key of the running process. */
    fun current(cases: String?): SafetyKey = of(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.FLAVOR, Build.FINGERPRINT, Build.VERSION.SDK_INT,
        Build.VERSION.SECURITY_PATCH, android.icu.util.VersionInfo.ICU_VERSION.toString(), cases,
    )
}
