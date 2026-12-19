package dev.updraft.core.policy

/**
 * One immutable snapshot of what the service needs to know about the phone: the installed apps and their categories
 * ([registry], an [AppRegistry]), what the person switched on ([permissions]) and which packages are launchers. A new snapshot
 * replaces the old one atomically; nothing here changes after it is built (docs/NATIVE-APPS-SPEC.md 3.2).
 */
class DeviceWorld(val registry: DeviceRegistry, val permissions: Permissions, val launchers: Set<String>) {
    fun isLauncher(pkg: String?): Boolean = pkg != null && pkg in launchers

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
        for (l in launchers) if (!isProtected(l)) out.add(l)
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
