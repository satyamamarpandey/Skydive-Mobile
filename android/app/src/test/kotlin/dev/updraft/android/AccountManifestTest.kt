package dev.updraft.android

import dev.updraft.android.ManifestSupport.attr
import dev.updraft.android.ManifestSupport.children
import dev.updraft.android.ManifestSupport.elements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected additions of a build with Google sign-in (docs/ACCOUNTS-SPEC.md 10.4): one list, composed with the base list of [ManifestSurfaceTest]. */
object GoogleManifest {
    /** True in a build made with a configuration that has a Google client id (and so the Credential Manager libraries). */
    val enabled: Boolean = BuildConfig.ACCOUNT_GOOGLE_SERVER_CLIENT_ID.isNotEmpty()

    /** The non-exported services Credential Manager needs: the provider metadata holder. */
    val services: Set<String> = if (enabled) setOf("androidx.credentials.playservices.CredentialProviderMetadataHolder") else emptySet()

    /** Its hidden activities and the Play services client's resolution activity: all non-exported. */
    val activities: Set<String> = if (enabled) setOf(
        "androidx.credentials.playservices.controllers.identityauth.HiddenActivity",
        "androidx.credentials.playservices.controllers.identitycredentials.IdentityCredentialApiHiddenActivity",
        "com.google.android.gms.common.api.GoogleApiActivity",
    ) else emptySet()

    /** What the libraries must not bring: a permission, an exported component, a provider, a receiver, a deep link. Removed by `tools:node="remove"` in the source manifest. */
    val removed: Set<String> = setOf(
        "com.google.android.gms.auth.api.signin.RevocationBoundService", "com.google.android.gms.auth.api.signin.internal.SignInHubActivity",
    )
}

class AccountManifestTest {
    private val doc = ManifestSupport.merged()

    @Test fun aBuildWithoutGoogleSignInHasNoComponentOfTheLibrariesAtAll() {
        if (GoogleManifest.enabled) return
        val names = listOf("service", "activity", "receiver", "provider", "meta-data").flatMap { doc.elements(it) }.mapNotNull { it.attr("name") }
        assertEquals(emptyList<String>(), names.filter { it.startsWith("androidx.credentials") || it.startsWith("com.google.android.gms") || it.contains("googleid") })
        assertFalse(doc.elements("uses-permission").any { it.attr("name") == "android.permission.USE_FINGERPRINT" })
    }

    @Test fun aBuildWithGoogleSignInAddsExactlyTheListedNonExportedComponentsAndNoPermission() {
        if (!GoogleManifest.enabled) return
        val services = doc.elements("service").mapNotNull { it.attr("name") }.filter { it.startsWith("androidx.credentials") || it.startsWith("com.google.android.gms") }.toSet()
        val activities = doc.elements("activity").mapNotNull { it.attr("name") }.filter { it.startsWith("androidx.credentials") || it.startsWith("com.google.android.gms") }.toSet()
        assertEquals(GoogleManifest.services, services)
        assertEquals(GoogleManifest.activities, activities)
        for (e in doc.elements("service") + doc.elements("activity")) {
            val n = e.attr("name") ?: continue
            if (n in GoogleManifest.services || n in GoogleManifest.activities) {
                assertEquals("$n states exported explicitly", "false", e.attr("exported"))
                assertTrue("$n has no intent filter", e.children("intent-filter").isEmpty())
            }
        }
        val all = (doc.elements("service") + doc.elements("activity")).mapNotNull { it.attr("name") }.toSet()
        for (r in GoogleManifest.removed) assertFalse("$r must be removed", r in all)
        // no permission, no provider, no receiver, no deep link came with them (the permission list itself is ManifestSurfaceTest's)
        assertFalse(doc.elements("uses-permission").any { it.attr("name") == "android.permission.USE_FINGERPRINT" })
        assertEquals(listOf("androidx.core.content.FileProvider"), doc.elements("provider").map { it.attr("name") })
        assertTrue(doc.elements("receiver").isEmpty())
        assertTrue(doc.elements("intent-filter").all { it.children("data").isEmpty() })
        val meta = doc.elements("meta-data").mapNotNull { it.attr("name") }.toSet()
        assertEquals(setOf("android.accessibilityservice", "android.support.FILE_PROVIDER_PATHS", "androidx.credentials.CREDENTIAL_PROVIDER_KEY", "com.google.android.gms.version"), meta)
    }

    @Test fun theSourceManifestNamesTheRemovalsAndOnlyThose() {
        val src = java.io.File("src/main/AndroidManifest.xml").readText()
        for (r in GoogleManifest.removed) assertTrue(r, src.contains("android:name=\"$r\"") && src.substringAfter("android:name=\"$r\"").substringBefore("/>").contains("tools:node=\"remove\""))
        assertTrue(src.contains("android.permission.USE_FINGERPRINT\" tools:node=\"remove\""))
        assertFalse("the source manifest declares no account component, scheme or filter of its own", src.contains("androidx.credentials") && !src.contains("tools:node=\"remove\""))
    }
}
