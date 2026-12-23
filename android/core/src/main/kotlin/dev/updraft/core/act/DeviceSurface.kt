package dev.updraft.core.act

import dev.updraft.core.commands.Command
import kotlinx.serialization.json.intOrNull
import dev.updraft.core.driver.DeviceGate
import dev.updraft.core.driver.ExecOpts
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.Frame
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.GateToken
import dev.updraft.core.driver.ImageReason
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.Surface
import dev.updraft.core.driver.Target
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.AppId
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.AppRegistry
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.HOME
import dev.updraft.core.policy.ModelView
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.Surface as GateSurface
import dev.updraft.core.screen.ReaderSnapshot
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.screen.ScreenState
import dev.updraft.core.screen.Unread
import dev.updraft.core.screen.UiWindows
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.text.isTruthy
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The agent's view of an Android phone: [Surface] built on the accessibility reader (the `Eyes`) and the Actor with its hands.
 * `gateSurface` is null, so the ported gate does not apply E22 and [NativeDeviceGate] adds the narrowed rule (driver.md 4.1).
 *
 * Everything that reads is live and never cached beyond one call; everything that acts goes through the [actor] only. The model sees
 * `ModelView.of(snapshot, policy, registry)` and the surface itself keeps the set of apps whose sensitive content entered that view, for
 * the cross-app rule (6.5).
 */
class DeviceSurface(
    val reader: ScreenReader,
    private val windows: UiWindows,
    private val world: () -> DeviceWorld?,
    private val state: ScreenState,
    private val actuators: Actuators,
    ask: () -> AskLevel,
    modelMayAct: Boolean,
    private val shots: ScreenshotSource = ScreenshotSource.None,
    val secure: SecureWindows = SecureWindows(),
    private val clock: () -> Long = System::currentTimeMillis,
    inkWindows: () -> Set<Int> = { emptySet() },
    /** The one-a-second budget of the OS, shared by the model's frames and the person's screenshot. */
    private val limiter: ShotLimiter = ShotLimiter(clock),
    /** A13: the answer of the on-device safety self-test (spec 2.5). While it is false, no acting command runs. */
    safetyOk: () -> Boolean = { true },
    /** ACCOUNTS-SPEC AC8: while it is held (a sign-in or account screen is open) the Actor and the hands refuse every command. */
    private val actionHold: ActionHold = ActionHold.NONE,
) : Surface {
    private val book = ResolutionBook()
    private val actorRef = java.util.concurrent.atomic.AtomicReference<Actor?>()
    private val readSet = CopyOnWriteArraySet<AppId>()

    @Volatile private var lastCredential = true

    @Volatile private var lastProtected = false

    @Volatile private var lastUnreadable = false

    /** Why a dictation must end though nothing was said (5.6): "call" while the phone rings or is in a call (G11), "held" while the account's `ActionHold` is held, else null. */
    fun busy(): String? = when {
        actionHold.held() -> "held"
        actuators.device.callState() != dev.updraft.core.device.CallState.NONE -> "call"
        else -> null
    }

    /** The apps that were in front earlier in this listening session, for `device previous` (spec 5.3). It belongs to the actuators, so a new surface for a new run keeps it. */
    val history: dev.updraft.core.device.FrontHistory get() = actuators.history

    private val liveRegistry: AppRegistry = LiveRegistry { world()?.registry }

    internal val hands = AccessibilityHands(
        reader, windows, world, state, { world()?.permissions?.rev }, actuators, book,
        pending = { actorRef.get()?.awaitingUser == true || actionHold.held() }, clock = clock, inkWindows = inkWindows, history = actuators.history,
    )

    /** The one Actor of this surface: the only caller of the hands. */
    val actor: Actor = Actor(hands).also { it.hold = actionHold; actorRef.set(it) }

    override val gateSurface: GateSurface? get() = null
    override val fidelity: Fidelity get() = Fidelity.TREE
    override val registry: AppRegistry get() = liveRegistry

    override val deviceGate: DeviceGate = NativeDeviceGate(ask, { readSet.toSet() },
        object : ScreenFacts {
            override fun credential(): Boolean = lastCredential
            override fun protectedSurface(): Boolean = lastProtected
            override fun unreadable(): Boolean = lastUnreadable
        },
        modelMayAct,
        canRead = { app -> world()?.canRead(app) == true },
        safetyOk = safetyOk,
        deviceOn = { cap -> world()?.permissions?.controls?.has(cap) == true },
        callState = { actuators.device.callState() },
        handOffTarget = { call -> actuators.device.resolve(call) },
    )

    /** The apps whose sensitive content has been in the model's view this run. */
    val readFrom: Set<AppId> get() = readSet.toSet()

    /**
     * A new run: the per-run memory of the cross-app rule starts empty, unless the run [followsUp] on earlier ones. A run that is shown the follow-up
     * memory (the summaries and notes a model wrote about the tasks before it) can carry what was read then into another app now, so the apps that were
     * read stay remembered for as long as that memory lasts (driver.md section 16 rule 5).
     */
    fun newRun(followsUp: Boolean = false) {
        if (!followsUp) readSet.clear()
        book.clear()
    }

    /** Wraps the agent's window to the person so the Actor knows when a confirmation is up. */
    fun ui(inner: dev.updraft.core.agent.AgentUi): dev.updraft.core.agent.AgentUi = ActorUi(inner, actor)

    private fun note(snap: ReaderSnapshot): ReaderSnapshot {
        lastCredential = snap.screen.credential
        lastProtected = snap.unread == Unread.PROTECTED
        lastUnreadable = snap.unread == Unread.ASLEEP || snap.unread == Unread.NO_WINDOW || snap.unread == Unread.NO_WORLD
        return snap
    }

    override suspend fun snapshot(): Screen {
        val snap = note(reader.snapshot())
        val raw = snap.screen
        val w = world()
        // What enters the model view, and so the cross-app rule: a sensitive row that is shown (read is on for this app).
        val view = ModelView.of(raw, w?.permissions, liveRegistry)
        if (!view.blocked && view.elements.any { it.json["sens"].isTruthy() && !it.json["hidden"].isTruthy() }) readSet.add(raw.appId)
        return raw
    }

    override fun currentApp(): FrontApp {
        val f = reader.frontApp()
        // Only an app the person switched on is remembered for "previous app": nothing else could be launched back to.
        val w = world()
        if (f is dev.updraft.core.driver.FrontApp.Known && f.id.isNotEmpty() && f.id != HOME && w != null && w.permitted(f.id)) history.note(f.id)
        return f
    }

    override fun resolve(cmd: Command): Target? {
        val snap = note(reader.read())
        val el = Targets.resolve(reader, snap, cmd)
        val focus = reader.focusedIn(snap)
        // A hand-off also records who would handle it now: the hands start it only for that package.
        val full = (cmd.args.device as? dev.updraft.core.device.LaunchCall)?.let { AccessibilityHands.handOffKey(actuators.device.resolve(it)) } ?: Targets.full(el)
        book.put(Resolution(cmd, snap.pkg, snap.windowId, snap.screen.appId, Targets.rectOf(el), full, Targets.full(focus), Targets.rectOf(focus), clock(), (el?.json?.get("windowId") as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull))
        return el
    }

    override fun focused(): Target? = reader.focusedIn(note(reader.read()))

    override suspend fun execute(cmd: Command, token: GateToken, opts: ExecOpts): ExecResult = actor.execute(cmd, token)

    /**
     * A frame of the window in front, or null (4.12, A4). Never while the display is off or the phone is locked, for a credential screen, a window
     * the OS called secure, an app that is not permitted for reading, a sensitive or protected app, the launcher, or while the screen-capture switch
     * is off. A secure-window error from the OS marks the window secure for good and is never retried. At most one request a second reaches the OS:
     * a request inside that gap returns null and the turn goes on with the table.
     */
    override suspend fun image(reason: ImageReason): Frame? {
        if (!state.awake || state.locked) return null
        val w = world() ?: return null
        if (!w.permissions.device.screenCapture) return null // the cheap refusal first: no tree walk for a switch that is off
        val snap = note(reader.snapshot())
        val app = snap.screen.appId
        if (snap.screen.credential || snap.windowId < 0 || secure.isSecure(snap.windowId)) return null
        if (app.isEmpty() || app == HOME) return null
        if (!w.permitted(snap.pkg ?: return null) || !w.canRead(app) || w.registry.category(app) != AppCategory.NORMAL) return null
        if (!limiter.tryTake()) return null
        return when (val r = shots.capture(snap.windowId)) {
            // A frame is content of this app in the model's view, whatever the table held (a canvas or a picture has no rows): 6.5.
            is ShotResult.Ok -> { readSet.add(app); r.frame }
            ShotResult.SecureWindow -> { secure.mark(snap.windowId); null }
            is ShotResult.Failed -> null
        }
    }

    /**
     * The person's own screenshot command ("take a screenshot", 4.12): a full-quality picture of the window in front, which goes only to
     * Updraft's private cache and then to the share sheet by the person's touch; it is never given to a model and does not enter the cross-app rule.
     * Refused while the display is off or the phone is locked, for a credential screen, a secure window, a protected surface (Updraft's own windows,
     * system prompts) and a sensitive or protected app. The `read` and screen-capture switches are about the model and do not apply.
     */
    suspend fun userShot(): UserShot {
        if (!state.awake || state.locked) return UserShot.Refused(ShotRefusal.LOCKED)
        val w = world() ?: return UserShot.Refused(ShotRefusal.NO_WINDOW)
        val snap = note(reader.snapshot())
        val app = snap.screen.appId
        if (snap.unread == Unread.PROTECTED) return UserShot.Refused(ShotRefusal.PROTECTED)
        if (snap.unread == Unread.ASLEEP) return UserShot.Refused(ShotRefusal.LOCKED)
        if (snap.windowId < 0 || snap.unread == Unread.NO_WINDOW || snap.unread == Unread.NO_WORLD) return UserShot.Refused(ShotRefusal.NO_WINDOW)
        if (snap.screen.credential) return UserShot.Refused(ShotRefusal.CREDENTIAL)
        if (secure.isSecure(snap.windowId)) return UserShot.Refused(ShotRefusal.SECURE)
        if (app.isNotEmpty() && app != HOME && w.registry.category(app) != AppCategory.NORMAL) return UserShot.Refused(ShotRefusal.SENSITIVE)
        if (!limiter.tryTake()) return UserShot.Refused(ShotRefusal.TOO_SOON)
        return when (val r = shots.captureFull(snap.windowId)) {
            is FullShotResult.Png -> UserShot.Taken(r.bytes)
            FullShotResult.SecureWindow -> { secure.mark(snap.windowId); UserShot.Refused(ShotRefusal.SECURE) }
            is FullShotResult.Failed -> UserShot.Refused(ShotRefusal.FAILED)
        }
    }

    /** The containment retreat (6.6 rule 6): the launcher, nothing else. */
    override suspend fun home() { hands.containHome() }

    /** Stops what is in flight (a gesture) at once and makes the one after it check again (A9). */
    fun stop() = actor.stop()

    fun permissions(): Permissions? = world()?.permissions

    /** The "apps you may use" line of the turn message for the model (advisory; the gate is the control). */
    fun deviceAccess(p: Permissions): String {
        val reg = world()?.registry ?: return "Apps you may use: none."
        return dev.updraft.core.policy.DevicePolicy(reg).accessSummary(p)
    }
}

/** The registry of the current world; when there is none every app is unknown and protected, so nothing can be enabled or acted on. */
internal class LiveRegistry(private val of: () -> AppRegistry?) : AppRegistry {
    override fun resolveApp(name: String): AppRef? = of()?.resolveApp(name)
    override fun offers(app: AppId, cap: Cap): Boolean = of()?.offers(app, cap) ?: false
    override fun label(app: AppId): String = of()?.label(app) ?: app
    override fun category(app: AppId): AppCategory = of()?.category(app) ?: AppCategory.PROTECTED
}
