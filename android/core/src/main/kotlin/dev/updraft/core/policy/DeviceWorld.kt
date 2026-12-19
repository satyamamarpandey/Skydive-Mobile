package dev.updraft.core.policy

/**
 * One immutable snapshot of what the service needs to know about the phone: the installed apps and their categories
 * ([registry], an [AppRegistry]), what the person switched on ([permissions]) and which packages are launchers. A new snapshot
 * replaces the old one atomically; nothing here changes after it is built (docs/NATIVE-APPS-SPEC.md 3.2).
 */
class DeviceWorld(val registry: DeviceRegistry, val permissions: Permissions, val launchers: Set<String>) {
    /**
     * The launcher is `home`: always reachable and never switched on by anyone, so what counts as one is kept narrow. A package that is
     * protected, that the lists name as sensitive (Settings answers `MAIN`/`HOME` with its fallback home), or that the person marked
     * sensitive is never a launcher, whatever the lookup said.
     */
    fun isLauncher(pkg: String?): Boolean =
        pkg != null && pkg in launchers && !registry.isProtectedPackage(pkg) && !registry.rules.isListedSensitive(pkg) && pkg !in registry.userSensitive

    /** The id the gate knows: `home` for a launcher, otherwise the package. */
    fun appIdOf(pkg: String): AppId = if (isLauncher(pkg)) HOME else pkg

    /** Updraft itself and every protected package (6.2): never read, never acted on. */
    fun isProtected(pkg: String): Boolean = registry.isProtectedPackage(pkg)

    /** On, and not protected. The launcher is always reachable and is not a package the person switches on. */
    fun permitted(pkg: String): Boolean = !isProtected(pkg) && permissions.appEnabled(pkg)

    fun permittedOrHome(pkg: String): Boolean = isLauncher(pkg) || permitted(pkg)

    fun canRead(app: AppId): Boolean = permissions.can(registry, app, Cap.READ)

    /** The packages events may be requested for: the enabled apps and the launchers, protected ones removed. */
    fun eventPackages(): Set<String> {
        val out = LinkedHashSet<String>()
        for (id in registry.ids) if (permitted(id)) out.add(id)
        for (l in launchers) if (isLauncher(l)) out.add(l)
        return out
    }

    /** The enabled apps by unique folded label, for the launcher table: a label two apps share names neither. */
    fun enabledByLabel(): Map<String, String> {
        val byLabel = HashMap<String, MutableList<String>>()
        for (id in registry.ids) if (permitted(id)) byLabel.getOrPut(dev.updraft.core.text.fold(registry.label(id))) { ArrayList() }.add(id)
        val unique = HashMap<String, String>()
        for ((label, ids) in byLabel) if (ids.size == 1) unique[label] = ids[0]
        return unique
    }
}
