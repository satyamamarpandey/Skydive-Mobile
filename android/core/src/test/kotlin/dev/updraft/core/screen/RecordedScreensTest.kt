package dev.updraft.core.screen

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * T3: every recorded screen is read and its table is compared with the golden under `android/screens/golden`. Run with
 * `UPDRAFT_UPDATE_GOLDENS=1` to rewrite the goldens (and read the diff).
 */
@RunWith(Parameterized::class)
class RecordedScreensTest(private val id: String) {
    @Test fun tableMatchesTheGolden() {
        val got = ScreenFx.render(ScreenFx.read(id))
        val file = File(ScreenFx.goldenDir, "$id.table.txt")
        if (System.getenv("UPDRAFT_UPDATE_GOLDENS") == "1") {
            file.parentFile.mkdirs()
            file.writeText(got)
        }
        assertTrue("missing golden for $id: run with UPDRAFT_UPDATE_GOLDENS=1", file.isFile)
        assertEquals(file.readText(), got)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun ids(): List<String> = ScreenFx.ids()
    }
}
