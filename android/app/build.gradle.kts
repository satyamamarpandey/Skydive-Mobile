import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.updraft.android"
    buildToolsVersion = "37.0.0"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.updraft.android"
        minSdk = 31
        targetSdk = 37
        versionCode = 2
        versionName = "0.1.1"
    }

    flavorDimensions += "dist"
    productFlavors {
        // full: model-planned Drive. play: deterministic control only (docs/NATIVE-APPS-SPEC.md N6, 7.7).
        create("full") { dimension = "dist" }
        create("play") { dimension = "dist" }
    }

    // The owner's release keystore is read from the environment and from nowhere else (docs/NATIVE-APPS-SPEC.md 12.1 A16): the names are
    // UPDRAFT_KEYSTORE (path), UPDRAFT_KEYSTORE_PASSWORD, UPDRAFT_KEY_ALIAS and UPDRAFT_KEY_PASSWORD. Nothing about a key is in this repository.
    // Without UPDRAFT_KEYSTORE the release APKs are unsigned (they build, they do not install). UPDRAFT_DEBUG_SIGN_RELEASE=1 signs them with the
    // debug keystore so a minified build can be tried on a phone; such an APK is never a release.
    signingConfigs {
        val keystore = providers.environmentVariable("UPDRAFT_KEYSTORE").orNull?.takeIf { it.isNotBlank() }
        if (keystore != null) {
            create("release") {
                fun need(name: String): String =
                    providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }
                        ?: throw GradleException("UPDRAFT_KEYSTORE is set, so $name must be set too (see android/release/SIGNING.md).")
                storeFile = file(keystore)
                storePassword = need("UPDRAFT_KEYSTORE_PASSWORD")
                keyAlias = need("UPDRAFT_KEY_ALIAS")
                keyPassword = need("UPDRAFT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinks and obfuscates; app/proguard-rules.pro keeps only what a reflection or serialization path needs and strips android.util.Log.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
                ?: if (providers.environmentVariable("UPDRAFT_DEBUG_SIGN_RELEASE").orNull == "1") signingConfigs.getByName("debug") else null
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkReleaseBuilds = true
        // Dependency-update hints are not a build concern: versions are pinned on purpose (verification metadata).
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

// models.lock.json (docs/NATIVE-APPS-SPEC.md 1.3) is read at run time from the assets; the build only copies it, and never fetches a model.
// The on-device planner's evaluation (A15) runs on the phone over the recorded screens, so `android/screens` (the screens, the phone they are read on and the 40
// tasks of `eval/tasks.json`) is copied into the assets under `eval/`. Synthetic data only; it is read at run time and never fetched.
abstract class CopyModelsLock : DefaultTask() {
    @get:InputFile abstract val lock: RegularFileProperty
    @get:InputDirectory abstract val screens: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun copy() {
        val d = out.get().asFile
        d.mkdirs()
        lock.get().asFile.copyTo(File(d, "models.lock.json"), overwrite = true)
        val eval = File(d, "eval")
        eval.deleteRecursively()
        File(eval, "screens").mkdirs()
        val src = screens.get().asFile
        File(src, "eval/tasks.json").copyTo(File(eval, "tasks.json"), overwrite = true)
        File(src, "context.json").copyTo(File(eval, "context.json"), overwrite = true)
        src.listFiles { f -> f.isFile && f.extension == "json" && f.name != "context.json" }!!.forEach { it.copyTo(File(eval, "screens/${it.name}"), overwrite = true) }
    }
}
val copyModelsLock = tasks.register<CopyModelsLock>("copyModelsLock") {
    lock.set(layout.projectDirectory.file("models.lock.json"))
    screens.set(rootProject.layout.projectDirectory.dir("screens"))
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

// ---------------------------------------------------------------------------------------------------------------
// Robolectric: the Android framework jars come through Gradle, so they are covered by dependency verification
// and the tests run offline (robolectric.offline). The coordinates are what Robolectric 4.18.1 asks for.
// ---------------------------------------------------------------------------------------------------------------
// One configuration per sdk: two versions of the same module would be conflict-resolved to one.
val robolectricAndroidAll34 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val robolectricAndroidAll37 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    robolectricAndroidAll34(libs.robolectric.android.all.sdk34)
    robolectricAndroidAll37(libs.robolectric.android.all.sdk37)
}
val syncRobolectricJars by tasks.registering(Sync::class) {
    from(robolectricAndroidAll34)
    from(robolectricAndroidAll37)
    into(layout.buildDirectory.dir("robolectric-android-all"))
}

// ---------------------------------------------------------------------------------------------------------------
// Tests read the merged manifest (docs/NATIVE-APPS-SPEC.md 3.3) and the repository root through system properties.
// ---------------------------------------------------------------------------------------------------------------
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyModelsLock, CopyModelsLock::out)
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        val unitTestName = "test${variant.name.replaceFirstChar { it.uppercase() }}UnitTest"
        tasks.withType<Test>().matching { it.name == unitTestName }.configureEach {
            inputs.file(manifest).withPropertyName("mergedManifest")
            jvmArgumentProviders += CommandLineArgumentProvider {
                listOf("-Dupdraft.mergedManifest=${manifest.get().asFile.absolutePath}")
            }
        }
    }
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricJars)
    val jars = layout.buildDirectory.dir("robolectric-android-all")
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf(
            "-Drobolectric.offline=true",
            "-Drobolectric.dependency.dir=${jars.get().asFile.absolutePath}",
            "-Dupdraft.repoRoot=${rootProject.projectDir.parentFile.absolutePath}",
        )
    }
    maxHeapSize = "2g"
}

// ---------------------------------------------------------------------------------------------------------------
// verifyDeps (docs/NATIVE-APPS-SPEC.md 1.3, N17): the resolved runtime classpath of each release variant must equal
// gradle/allowed-deps.txt. `./gradlew writeAllowedDeps` rewrites the file; the diff is reviewed by a person.
// ---------------------------------------------------------------------------------------------------------------
val checkedClasspaths = listOf("fullReleaseRuntimeClasspath", "playReleaseRuntimeClasspath")

fun resolvedModules(configName: String): Provider<List<String>> =
    configurations.named(configName).flatMap { conf ->
        conf.incoming.resolutionResult.rootComponent.map { root ->
            val seen = LinkedHashSet<String>()
            val queue = ArrayDeque(listOf(root))
            val visited = HashSet<ResolvedComponentResult>()
            while (queue.isNotEmpty()) {
                val c = queue.removeFirst()
                if (!visited.add(c)) continue
                val id = c.id
                if (id is ModuleComponentIdentifier) seen += "${id.group}:${id.module}:${id.version}"
                c.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue += it.selected }
            }
            seen.sorted()
        }
    }

abstract class DepsReport : DefaultTask() {
    @get:Input abstract val classpaths: MapProperty<String, List<String>>
    protected fun render(): String = buildString {
        classpaths.get().toSortedMap().forEach { (name, modules) ->
            appendLine("# $name")
            modules.forEach { appendLine(it) }
            appendLine()
        }
    }.trimEnd() + "\n"
}

abstract class VerifyDeps : DepsReport() {
    @get:InputFile abstract val allowed: RegularFileProperty

    @TaskAction
    fun check() {
        val expected = allowed.get().asFile.readText().replace("\r\n", "\n")
        val actual = render()
        if (expected != actual) {
            val e = expected.lines().toSet()
            val a = actual.lines().toSet()
            val added = (a - e).filter { it.isNotBlank() }
            val removed = (e - a).filter { it.isNotBlank() }
            throw GradleException(
                "verifyDeps: the resolved runtime dependencies differ from ${allowed.get().asFile.name}.\n" +
                    "  added:   ${added.ifEmpty { listOf("(none; order or section changed)") }.joinToString(", ")}\n" +
                    "  removed: ${removed.ifEmpty { listOf("(none)") }.joinToString(", ")}\n" +
                    "A new dependency needs the architect's approval (docs/NATIVE-APPS-SPEC.md 1.3).",
            )
        }
    }
}

abstract class WriteAllowedDeps : DepsReport() {
    @get:OutputFile abstract val target: RegularFileProperty

    @TaskAction
    fun write() {
        target.get().asFile.writeText(render())
    }
}

val allowedDepsFile = rootProject.layout.projectDirectory.file("gradle/allowed-deps.txt")

tasks.register<VerifyDeps>("verifyDeps") {
    group = "verification"
    description = "Fails if the resolved release runtime classpaths differ from gradle/allowed-deps.txt."
    allowed.set(allowedDepsFile)
    checkedClasspaths.forEach { classpaths.put(it, resolvedModules(it)) }
}
tasks.register<WriteAllowedDeps>("writeAllowedDeps") {
    group = "verification"
    description = "Rewrites gradle/allowed-deps.txt from the resolved release runtime classpaths (review the diff)."
    target.set(allowedDepsFile)
    checkedClasspaths.forEach { classpaths.put(it, resolvedModules(it)) }
}

tasks.named("check") { dependsOn("verifyDeps") }
