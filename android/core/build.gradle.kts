import java.util.Locale
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

// The core reads the generated data of shared/data at run time and never keeps its own copy (N3). Only what the core
// loads is copied; a changed file in shared/data is picked up by the next build.
tasks.named<ProcessResources>("processResources") {
    from(rootDir.resolve("../shared/data")) {
        include(
            "unicode-sets.json", "confusables.json", "risk-words.json", "back-words.json", "practice-apps.json", "prompts.json",
            "locales/*.json", "instant-grammar/*.json", "stream-grammar/*.json", "device-grammar/*.json", "sensitive-packages.json", "app-profiles.json", "native-locales/*.json", "common-passwords.json", "clipboard-words.json",
        )
        into("updraft/shared")
    }
}

tasks.withType<Test>().configureEach {
    // Tests find the golden files and the JS sources through this path.
    systemProperty("updraft.repoRoot", rootDir.resolve("..").canonicalPath)
    // `./gradlew :core:test -Pupdraft.testLocale=tr-TR` runs every test with a Turkish default locale (spec 2.3 rule 2).
    providers.gradleProperty("updraft.testLocale").orNull?.let { tag ->
        val l = Locale.forLanguageTag(tag)
        systemProperty("user.language", l.language)
        systemProperty("user.country", l.country)
    }
}

dependencies {
    // No android.* import is allowed in this module (docs/NATIVE-APPS-SPEC.md 1.1).
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    // Providers (A5): the hosted-provider client. OkHttp is pure JVM, so the core stays free of android.* imports.
    api(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
