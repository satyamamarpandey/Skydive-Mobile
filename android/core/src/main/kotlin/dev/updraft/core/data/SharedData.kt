package dev.updraft.core.data

/**
 * Reads the generated files of `shared/data`. Gradle copies them into the module's resources at build time
 * (`processResources` in core/build.gradle.kts), so the core never keeps its own copy of the data (N3).
 */
object SharedData {
    private const val DIR = "/updraft/shared/"

    fun text(name: String): String {
        val stream = SharedData::class.java.getResourceAsStream(DIR + name)
            ?: error("shared data file missing from the build: $name")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
