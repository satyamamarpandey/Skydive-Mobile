package dev.updraft.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreInfoTest {
    @Test
    fun settingsSchemaIsNativeOne() {
        assertEquals(1, CoreInfo.SETTINGS_SCHEMA)
    }

    @Test
    fun baselineMatchesThePwaVersionInPackageJson() {
        val pkg = File(repoRoot(), "package.json").readText()
        val version = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(pkg)!!.groupValues[1]
        assertEquals("bump CoreInfo.PWA_BASELINE after re-exporting shared/golden", version, CoreInfo.PWA_BASELINE)
    }

    @Test
    fun coreMainSourcesImportNothingFromAndroid() {
        val offenders = File("src/main").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .filter { f -> f.readLines().any { Regex("""^\s*import\s+(android|androidx|com\.android|dalvik)\.""").containsMatchIn(it) } }
            .map { it.path }
            .toList()
        assertTrue("android.* import in core: $offenders", offenders.isEmpty())
    }

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "package.json").exists()) dir = dir.parentFile
        return requireNotNull(dir) { "package.json not found above ${File("").absolutePath}" }
    }
}
