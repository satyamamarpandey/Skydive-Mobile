package dev.updraft.core.policy

import dev.updraft.core.data.SharedData
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What `ApplicationInfo.category` says about an app, as a platform-free value (the Android layer maps the integer). Only the
 * categories that matter for the panel's groups and for "Allow recommended" are told apart.
 */
enum class AndroidCategory(val id: String) {
    UNDEFINED("undefined"), GAME("game"), AUDIO("audio"), VIDEO("video"), IMAGE("image"), SOCIAL("social"), NEWS("news"),
    MAPS("maps"), PRODUCTIVITY("productivity"), ACCESSIBILITY("accessibility"),
}

/** One launcher app found by the scan: package, label and the platform category. Never an icon (that is the UI's). */
data class InstalledApp(val pkg: String, val label: String, val category: AndroidCategory = AndroidCategory.UNDEFINED)

/** The groups the panel lists apps under (docs/NATIVE-APPS-SPEC.md 6.2). [SENSITIVE] is first and is a category of its own. */
enum class AppGroup(val id: String) {
    SENSITIVE("sensitive"), MEDIA("media"), NAVIGATION("navigation"), SOCIAL("social"), PRODUCTIVITY("productivity"), GAME("game"),
    OTHER("other"),
}

/**
 * The hand-kept lists of `shared/data/sensitive-packages.json` (spec 6.2): packages nobody may enable (protected), packages and
 * name patterns that make an app sensitive, and what "Allow recommended" may pick. Matching is on the lower-case package name.
 */
class SensitiveRules(root: JsonObject) {
    private val protectedPackages: Set<String> = strings(root, "protected", "packages")
    private val protectedPatterns: List<String> = strings(root, "protected", "patterns").toList()
    private val sensitivePackages: Set<String> = strings(root, "sensitive", "packages")
    private val sensitivePatterns: List<String> = strings(root, "sensitive", "patterns").toList()
    private val sensitiveSegments: Set<String> = strings(root, "sensitive", "segments")
    val recommendedCategories: Set<AndroidCategory> =
        strings(root, "recommended", "androidCategories").mapNotNull { id -> AndroidCategory.entries.firstOrNull { it.id == id } }.toSet()
    private val recommendedPatterns: List<String> = strings(root, "recommended", "patterns").toList()

    private fun low(pkg: String): String = pkg.lowercase(Locale.ROOT)

    /** Never in a table, never a target (6.2). Updraft's own package is protected too: the registry adds it. */
    fun isProtected(pkg: String): Boolean {
        val p = low(pkg)
        return p in protectedPackages || protectedPatterns.any { p.contains(it) }
    }

    fun isSensitive(pkg: String): Boolean {
        val p = low(pkg)
        return p in sensitivePackages || sensitivePatterns.any { p.contains(it) } || p.split('.', '_', '-').any { it in sensitiveSegments }
    }

    /** Named in the hand-kept list itself (not merely matching a pattern). */
    fun isListedSensitive(pkg: String): Boolean = low(pkg) in sensitivePackages

    /** A package that "Allow recommended" may pick on its name alone (clock and calculator); the category rule is [recommended]. */
    fun matchesRecommendedName(pkg: String): Boolean {
        val p = low(pkg)
        return recommendedPatterns.any { p.contains(it) }
    }

    companion object {
        private fun strings(root: JsonObject, section: String, key: String): Set<String> =
            ((root[section] as? JsonObject)?.get(key) as? JsonArray)?.map { it.jsonPrimitive.content.lowercase(Locale.ROOT) }?.toSet() ?: emptySet()

        fun load(): SensitiveRules = SensitiveRules(Json.parseToJsonElement(SharedData.text("sensitive-packages.json")).jsonObject)
    }
}

/**
 * The installed apps as the gate and the panel see them (an [AppRegistry] for a real phone, spec 2.4 and 6.1). Every app offers every
 * capability. A package that is not in the scan is unknown to [label] and is never `NORMAL`: nothing the model names can be enabled.
 *
 * [userSensitive] is the set of packages the person marked sensitive themselves.
 */
class DeviceRegistry(
    apps: List<InstalledApp>,
    val rules: SensitiveRules,
    val ownPackage: String,
    val userSensitive: Set<String> = emptySet(),
) : AppRegistry {
    /** Protected apps are not listed at all (they cannot be enabled, so a switch for them would be a lie). */
    val apps: List<InstalledApp> = apps.filter { !isProtectedPackage(it.pkg) }.distinctBy { it.pkg }
        .map { it.copy(label = cleanName(it.label).ifEmpty { it.pkg }) } // a label is another app's text: no control, hidden or direction characters
        .sortedWith(compareBy({ it.label.lowercase(Locale.ROOT) }, { it.pkg }))
    private val byPkg: Map<String, InstalledApp> = this.apps.associateBy { it.pkg }

    fun isProtectedPackage(pkg: String): Boolean = pkg == ownPackage || rules.isProtected(pkg)

    val ids: List<String> get() = apps.map { it.pkg }

    fun app(pkg: String): InstalledApp? = byPkg[pkg]

    override fun resolveApp(name: String): AppRef? {
        val n = name.trim().lowercase(Locale.ROOT)
        if (n == "home" || n == "home screen" || n == "launcher") return AppRef.Home
        val hits = apps.filter { it.label.lowercase(Locale.ROOT) == n }
        return if (hits.size == 1) AppRef.App(hits[0].pkg) else null
    }

    override fun offers(app: AppId, cap: Cap): Boolean = app == HOME || app in byPkg

    override fun label(app: AppId): String = if (app == HOME) "Home" else byPkg[app]?.label ?: app

    override fun category(app: AppId): AppCategory = when {
        app == HOME -> AppCategory.NORMAL
        isProtectedPackage(app) -> AppCategory.PROTECTED
        app in userSensitive || rules.isSensitive(app) -> AppCategory.SENSITIVE
        else -> AppCategory.NORMAL
    }

    fun groupOf(app: InstalledApp): AppGroup = when {
        category(app.pkg) != AppCategory.NORMAL -> AppGroup.SENSITIVE
        app.category == AndroidCategory.AUDIO || app.category == AndroidCategory.VIDEO || app.category == AndroidCategory.IMAGE -> AppGroup.MEDIA
        app.category == AndroidCategory.MAPS || app.category == AndroidCategory.NEWS -> AppGroup.NAVIGATION
        app.category == AndroidCategory.SOCIAL -> AppGroup.SOCIAL
        app.category == AndroidCategory.PRODUCTIVITY -> AppGroup.PRODUCTIVITY
        app.category == AndroidCategory.GAME -> AppGroup.GAME
        else -> AppGroup.OTHER
    }

    /** Spec 6.1: audio, video, image, maps or news apps, clock and calculator if present, and nothing sensitive or protected. */
    fun isRecommended(app: InstalledApp): Boolean =
        category(app.pkg) == AppCategory.NORMAL && (app.category in rules.recommendedCategories || rules.matchesRecommendedName(app.pkg))

    /** The apps grouped for display, groups in [AppGroup] order, empty groups left out. */
    fun grouped(): List<Pair<AppGroup, List<InstalledApp>>> =
        apps.groupBy { groupOf(it) }.toList().sortedBy { it.first.ordinal }
}
