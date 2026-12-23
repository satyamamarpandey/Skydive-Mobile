package dev.updraft.android.service

import dev.updraft.android.data.AppScanner
import dev.updraft.android.data.TextStore
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.DeviceStateCodec
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.SensitiveRules
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Hands the service the current [DeviceWorld]: the installed apps, what the person switched on and the launchers, as one immutable
 * snapshot swapped atomically (docs/NATIVE-APPS-SPEC.md 3.2). The panel publishes after every change it makes. When the service starts
 * before the panel ever ran (after a reboot, say), [load] builds the same snapshot from the stored file and a fresh scan. A file that
 * cannot be read gives no permission at all: the service then reads nothing.
 */
class WorldFeed(
    private val ownPackage: String,
    private val rules: SensitiveRules,
    private val launchers: () -> Set<String>,
    /**
     * Whether the person agreed to the current text of the prominent disclosure (spec 7.7). Until they have (and while the safety self-test has not passed), there is no world: the
     * service reads nothing and asks the OS for no events, also when it was switched on in the system settings without the app's own
     * screen ever being seen, and again after the text changed.
     */
    private val consented: () -> Boolean,
    /**
     * Whether the on-device safety self-test passed on this app and OS build (spec 2.5, A13). Until it has, there is no world either. The default is for
     * the tests of this class; `AppContainer` passes the real answer and `SafetyWiringScansTest` fails if it does not.
     */
    private val safe: () -> Boolean = { true },
) {
    @Volatile var world: DeviceWorld? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun onChange(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun publish(registry: DeviceRegistry, permissions: Permissions) {
        world = if (consented() && safe()) DeviceWorld(registry, permissions, launchers()) else null
        for (l in listeners) l()
    }

    /** The stored state and a scan, as the panel would have them. Returns the world it published (null before the disclosure was agreed to). */
    suspend fun load(scanner: AppScanner, store: TextStore): DeviceWorld? {
        val state = DeviceStateCodec.decode(try { store.read() } catch (_: java.io.IOException) { null })
        val apps = try { scanner.scan() } catch (_: RuntimeException) { emptyList() }
        val registry = DeviceRegistry(apps, rules, ownPackage, state.userSensitive)
        publish(registry, DevicePolicy(registry).normalize(state.permissions))
        return world
    }
}
