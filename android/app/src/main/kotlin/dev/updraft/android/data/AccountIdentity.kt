package dev.updraft.android.data

import android.content.Context
import android.content.pm.PackageManager
import dev.updraft.core.account.ClientIdentity
import java.security.MessageDigest

/**
 * What the Android API key's application restriction needs (docs/ACCOUNTS-SPEC.md 6.4): the headers `X-Android-Package` and `X-Android-Cert` (the SHA-1 of the
 * signing certificate, upper-case hex, no colons), computed at run time from the package's signing information. They stop casual reuse of the key; they are
 * not a secret and not a defence against an attacker (Google says as much).
 */
class AccountIdentity(private val packageName: String, private val certs: () -> List<ByteArray>) : ClientIdentity {
    private val cached: Map<String, String> by lazy {
        val m = LinkedHashMap<String, String>()
        m["X-Android-Package"] = packageName
        val cert = try { certs().firstOrNull() } catch (_: RuntimeException) { null }
        if (cert != null) m["X-Android-Cert"] = sha1Hex(cert)
        m
    }

    override fun headers(): Map<String, String> = cached

    companion object {
        fun sha1Hex(bytes: ByteArray): String = dev.updraft.core.account.Hex.encode(MessageDigest.getInstance("SHA-1").digest(bytes), upper = true)

        @Suppress("DEPRECATION") // the flags overload of getPackageInfo needs API 33; minSdk is 31
        fun of(context: Context): AccountIdentity = AccountIdentity(context.packageName) {
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val si = info.signingInfo ?: return@AccountIdentity emptyList()
            // The current signer: after a key rotation the last certificate of the history is the one the APK is signed with now.
            val signers = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            val pick = if (si.hasMultipleSigners()) signers?.firstOrNull() else signers?.lastOrNull()
            listOfNotNull(pick?.toByteArray())
        }
    }
}
