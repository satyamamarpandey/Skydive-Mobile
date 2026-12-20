package dev.updraft.core.kill

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyCodesPinnedTest {
    /** The values of `KeyEvent.KEYCODE_VOLUME_DOWN` (25) and `KEYCODE_VOLUME_UP` (24); `:app` pins them against the SDK constants. */
    @Test fun theVolumeKeyCodesAreTheAndroidOnes() {
        assertEquals(25, VolumeKeys.DOWN)
        assertEquals(24, VolumeKeys.UP)
    }
}
