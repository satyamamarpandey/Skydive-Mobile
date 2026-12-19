package dev.updraft.android.data

import android.security.keystore.KeyProperties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app asks the Android Keystore for (spec 7.4). The hardware that answers is the owner's (device) check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class KeystoreSpecTest {
    private fun spec(strong: Boolean, auth: Boolean) = AndroidKeyProvider.buildSpec(KeySpecPlan(SealedVault.ALIAS, strong, auth))

    @Test fun theKeyIsAes256GcmWithNoPaddingAndARandomisedIv() {
        val s = spec(false, false)
        assertEquals(256, s.keySize)
        assertEquals(listOf(KeyProperties.BLOCK_MODE_GCM), s.blockModes.toList())
        assertEquals(listOf(KeyProperties.ENCRYPTION_PADDING_NONE), s.encryptionPaddings.toList())
        assertTrue(s.isRandomizedEncryptionRequired)
        assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, s.purposes)
    }

    @Test fun theKeyWorksOnlyWhileTheDeviceIsUnlocked() {
        assertTrue(spec(false, false).isUnlockedDeviceRequired)
        assertTrue(spec(true, true).isUnlockedDeviceRequired)
    }

    @Test fun strongBoxIsRequestedOnlyWhenAsked() {
        assertTrue(spec(true, false).isStrongBoxBacked)
        assertFalse(spec(false, false).isStrongBoxBacked)
    }

    @Test fun theOptionalLockNeedsTheUserAndIsValidForEightHours() {
        val plain = spec(false, false)
        assertFalse(plain.isUserAuthenticationRequired)
        val locked = spec(false, true)
        assertTrue(locked.isUserAuthenticationRequired)
        assertEquals(8 * 60 * 60, locked.userAuthenticationValidityDurationSeconds)
        assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL, locked.userAuthenticationType)
    }

    @Test fun theTwoVaultsUseTwoAliases() {
        assertEquals("updraft.keys.v1", SealedVault.ALIAS)
        assertEquals("updraft.keys.locked.v1", SealedVault.ALIAS_LOCKED)
        assertTrue(SealedVault.ALIAS != SealedVault.ALIAS_LOCKED)
    }
}
