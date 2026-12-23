import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonSlurper
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---------------------------------------------------------------------------------------------------------------
// Accounts (docs/ACCOUNTS-SPEC.md 6.3, 10.4): optional, absent by default (AC4). The one reader of the configuration is
// scripts/accounts-config.mjs; this build calls it and reads its JSON, and only when a configuration exists (the git-ignored
// config/accounts.json, or the file UPDRAFT_ACCOUNTS_CONFIG names). Without one every field is empty, `AccountConfig.fromFields`
// answers null, the Google source set is the no-op one and the resolved dependencies equal gradle/allowed-deps.txt.
// ---------------------------------------------------------------------------------------------------------------
val accountsRepoRoot: File = rootProject.projectDir.parentFile
val accountsConfigured: Boolean =
    providers.environmentVariable("UPDRAFT_ACCOUNTS_CONFIG").orNull?.isNotBlank() == true || File(accountsRepoRoot, "config/accounts.json").isFile
val accountsEmit: Map<*, *> =
    if (!accountsConfigured) {
        emptyMap<String, Any>()
    } else {
        val run = providers.exec {
            workingDir = accountsRepoRoot
            commandLine("node", "scripts/accounts-config.mjs", "--emit=android")
            isIgnoreExitValue = true
        }
        if (run.result.get().exitValue != 0) {
            throw GradleException("The accounts configuration is not valid. Run `node scripts/accounts-config.mjs --check` to see why.\n" + run.standardError.asText.get())
        }
        JsonSlurper().parseText(run.standardOutput.asText.get()) as Map<*, *>
    }
fun accountsField(name: String): String {
    val v = (accountsEmit[name] as? String).orEmpty()
    if (!Regex("[A-Za-z0-9._-]*").matches(v)) throw GradleException("The accounts configuration holds a value that cannot go in a build field: $name")
    return v
}
val accountsOn: Boolean = accountsEmit["configured"] == true
// Google sign-in (the one exception to N17) is compiled in only when the configuration asks for it; -Pupdraft.accounts.google=false turns it off for a build.
val accountsGoogle: Boolean =
    accountsOn && accountsField("googleServerClientId").isNotEmpty() && providers.gradleProperty("updraft.accounts.google").orNull != "false"
extra["updraft.accounts.google"] = accountsGoogle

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
        versionCode = 3
        versionName = "0.2.0"
        // ACCOUNTS-SPEC 6.3: all empty / false without a configuration (AC4).
        buildConfigField("String", "ACCOUNT_PROJECT_ID", "\"${if (accountsOn) accountsField("projectId") else ""}\"")
        buildConfigField("String", "ACCOUNT_API_KEY", "\"${if (accountsOn) accountsField("apiKey") else ""}\"")
        buildConfigField("String", "ACCOUNT_GOOGLE_SERVER_CLIENT_ID", "\"${if (accountsGoogle) accountsField("googleServerClientId") else ""}\"")
        buildConfigField("boolean", "ACCOUNT_REQUIRE_SIGN_IN", if (accountsOn && accountsEmit["requireSignIn"] == true) "true" else "false")
        buildConfigField("String", "ACCOUNT_SECOND_FACTOR", "\"${if (accountsOn && accountsEmit["secondFactor"] == "totp") "totp" else "off"}\"")
    }

    sourceSets {
        // 10.4: the one file that touches Credential Manager exists in two versions; exactly one is compiled.
        getByName("main").kotlin.directories.add(if (accountsGoogle) "src/googleSignIn/kotlin" else "src/noGoogleSignIn/kotlin")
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

    // ACCOUNTS-SPEC 10.4 (K7), the one documented exception to N17: only in a build whose configuration asks for Google sign-in, and used by one file.
    if (accountsGoogle) {
        implementation(libs.androidx.credentials)
        implementation(libs.androidx.credentials.play.services.auth)
        implementation(libs.googleid)
        // The compile classpath would otherwise carry fragment 1.2.5 (through biometric); the runtime one is 1.5.7 already.
        constraints { implementation(libs.androidx.fragment) }
    }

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

    /** True in a build with Google sign-in (ACCOUNTS-SPEC 10.4): the base list plus `gradle/allowed-deps-accounts.txt` is what must be resolved. */
    @get:Input abstract val withAccounts: Property<Boolean>

    protected fun renderSections(sections: Map<String, Collection<String>>): String = buildString {
        sections.toSortedMap().forEach { (name, modules) ->
            appendLine("# $name")
            modules.sorted().forEach { appendLine(it) }
            appendLine()
        }
    }.trimEnd() + "\n"

    protected fun parseSections(text: String): Map<String, Set<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        var current: MutableSet<String>? = null
        for (line in text.replace("\r\n", "\n").lines()) {
            when {
                line.startsWith("# ") -> current = out.getOrPut(line.removePrefix("# ").trim()) { LinkedHashSet() }
                line.isNotBlank() -> current?.add(line.trim())
            }
        }
        return out
    }

    protected fun actualSections(): Map<String, List<String>> = classpaths.get()
    protected fun render(): String = renderSections(actualSections())
}

abstract class VerifyDeps : DepsReport() {
    @get:InputFile abstract val allowed: RegularFileProperty
    @get:InputFile @get:Optional abstract val allowedAccounts: RegularFileProperty

    @TaskAction
    fun check() {
        val base = allowed.get().asFile.readText().replace("\r\n", "\n")
        val expected = if (withAccounts.get()) {
            val extra = allowedAccounts.orNull?.asFile?.takeIf { it.isFile }?.readText()
                ?: throw GradleException("verifyDeps: this build has Google sign-in, so gradle/allowed-deps-accounts.txt must exist (docs/ACCOUNTS-SPEC.md 10.4).")
            val merged = LinkedHashMap<String, MutableSet<String>>()
            parseSections(base).forEach { (k, v) -> merged.getOrPut(k) { LinkedHashSet() }.addAll(v) }
            parseSections(extra).forEach { (k, v) -> merged.getOrPut(k) { LinkedHashSet() }.addAll(v) }
            renderSections(merged)
        } else {
            base
        }
        val actual = render()
        if (expected != actual) {
            val e = expected.lines().toSet()
            val a = actual.lines().toSet()
            val added = (a - e).filter { it.isNotBlank() }
            val removed = (e - a).filter { it.isNotBlank() }
            throw GradleException(
                "verifyDeps: the resolved runtime dependencies differ from ${if (withAccounts.get()) "allowed-deps.txt + allowed-deps-accounts.txt" else allowed.get().asFile.name}.\n" +
                    "  added:   ${added.ifEmpty { listOf("(none; order or section changed)") }.joinToString(", ")}\n" +
                    "  removed: ${removed.ifEmpty { listOf("(none)") }.joinToString(", ")}\n" +
                    "A new dependency needs the architect's approval (docs/NATIVE-APPS-SPEC.md 1.3).",
            )
        }
    }
}

abstract class WriteAllowedDeps : DepsReport() {
    @get:OutputFile abstract val target: RegularFileProperty
    @get:InputFile @get:Optional abstract val base: RegularFileProperty

    @TaskAction
    fun write() {
        if (!withAccounts.get()) {
            target.get().asFile.writeText(render())
            return
        }
        // Google sign-in on: only what the three artifacts add on top of the base list goes to the accounts file (reviewed by a person, like the base).
        val have = parseSections(base.get().asFile.readText())
        val extra = actualSections().mapValues { (k, modules) -> modules.filter { it !in (have[k] ?: emptySet()) } }
        target.get().asFile.writeText(renderSections(extra))
    }
}

val allowedDepsFile = rootProject.layout.projectDirectory.file("gradle/allowed-deps.txt")
val allowedAccountsFile = rootProject.layout.projectDirectory.file("gradle/allowed-deps-accounts.txt")

tasks.register<VerifyDeps>("verifyDeps") {
    group = "verification"
    description = "Fails if the resolved release runtime classpaths differ from gradle/allowed-deps.txt (plus gradle/allowed-deps-accounts.txt in a build with Google sign-in)."
    allowed.set(allowedDepsFile)
    withAccounts.set(accountsGoogle)
    if (accountsGoogle) allowedAccounts.set(allowedAccountsFile)
    checkedClasspaths.forEach { classpaths.put(it, resolvedModules(it)) }
}
tasks.register<WriteAllowedDeps>("writeAllowedDeps") {
    group = "verification"
    description = "Rewrites gradle/allowed-deps.txt from the resolved release runtime classpaths (review the diff); with Google sign-in on it writes gradle/allowed-deps-accounts.txt, the difference."
    withAccounts.set(accountsGoogle)
    target.set(if (accountsGoogle) allowedAccountsFile else allowedDepsFile)
    if (accountsGoogle) base.set(allowedDepsFile)
    checkedClasspaths.forEach { classpaths.put(it, resolvedModules(it)) }
}

tasks.named("check") { dependsOn("verifyDeps") }
