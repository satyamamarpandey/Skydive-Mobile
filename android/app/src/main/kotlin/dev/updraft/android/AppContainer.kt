package dev.updraft.android

import android.content.Context
import dev.updraft.android.account.AccountAudit
import dev.updraft.android.account.AccountBuild
import dev.updraft.android.account.CredentialManagerGoogle
import dev.updraft.android.capture.CaptureRuntime
import dev.updraft.android.data.AccountIdentity
import dev.updraft.android.data.AccountVault
import dev.updraft.android.data.FileLimiterStorage
import dev.updraft.android.model.AccountController
import dev.updraft.core.account.AccountConfig
import dev.updraft.core.account.AccountSession
import dev.updraft.core.account.AttemptLimiter
import dev.updraft.core.account.AuthApi
import dev.updraft.core.account.AuthLatch
import dev.updraft.core.account.Clock
import dev.updraft.core.account.GoogleCredentialPort
import dev.updraft.core.act.ActionHold
import dev.updraft.android.data.AndroidKeyProvider
import dev.updraft.android.data.AndroidSystemStatus
import dev.updraft.android.data.FileAuditStore
import dev.updraft.android.data.FileTextStore
import dev.updraft.android.data.FrameworkCredential
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.AppScanner
import dev.updraft.android.data.PackageManagerScanner
import dev.updraft.android.data.SealedVault
import dev.updraft.android.data.SystemActions
import dev.updraft.android.model.DISCLOSURE_VERSION
import dev.updraft.android.model.Env
import dev.updraft.android.service.HomeLookup
import dev.updraft.android.service.HostLink
import dev.updraft.android.service.RunEvents
import dev.updraft.android.voice.VoiceRuntime
import dev.updraft.android.offline.AssetEval
import dev.updraft.android.offline.FileRecordSlot
import dev.updraft.android.offline.OfflineHost
import dev.updraft.android.offline.OnDeviceRuntimes
import dev.updraft.android.voice.AssetWakeModels
import dev.updraft.core.offline.FilePackStore
import dev.updraft.core.offline.HttpsPackFetcher
import dev.updraft.android.realtime.AudioTrackSink
import dev.updraft.android.realtime.QueuedRealtimePlayer
import dev.updraft.android.realtime.RealtimeHost
import dev.updraft.android.service.AndroidScreenState
import dev.updraft.core.realtime.RealtimeHttp
import dev.updraft.core.realtime.WsRealtimeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.settings.Settings
import dev.updraft.android.service.WorldFeed
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.agent.FollowUpMemory
import dev.updraft.core.workflow.WorkflowLibrary
import dev.updraft.android.data.FileWorkflowFiles
import dev.updraft.android.data.WorkflowPicker
import dev.updraft.core.confirm.HandsFreeSession
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.i18n.I18n
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.policy.SensitiveRules
import dev.updraft.core.selftest.SafetyCheck
import dev.updraft.core.selftest.SelfTest
import dev.updraft.android.data.FileSafetyStore
import dev.updraft.android.data.SafetyKeys
import dev.updraft.core.settings.SettingsSanitizer
import java.io.File

/** The ring of the activity log (docs/NATIVE-APPS-SPEC.md 7.4). */
const val AUDIT_RING: Int = 1000

/**
 * Manual wiring (no dependency injection library, spec 1.3). Everything lives in app-private storage: settings and the permission
 * state in `filesDir`, the sealed key file in `noBackupFilesDir`. [actions] is set by the activity that is on screen.
 */
class AppContainer(private val context: Context) {
    /** Where the app touches the OS. Replaced only by a test, before anything else of the container is used; the shipped app uses the Android classes. */
    internal var seams: OsSeams = OsSeams()

    @Volatile var actions: SystemActions = object : SystemActions {
        override fun openAccessibilitySettings() = Unit
        override fun openAppInfo() = Unit
    }

    /** The one file of the permission state, shared by the panel and the service. */
    val deviceStore: FileTextStore by lazy { FileTextStore(File(context.filesDir, "permissions.json")) }
    val scanner: AppScanner by lazy { seams.scanner ?: PackageManagerScanner(context.packageManager) }
    private val rules: SensitiveRules by lazy { SensitiveRules.load() }

    /**
     * The on-device safety self-test (spec 2.5, A13): 300 golden cases replayed on this phone once per install, app update and OS update. Until it has
     * passed there is no world for the service and the device gate refuses every acting command with `perm:policy`. Reading [SafetyCheck.actingAllowed]
     * runs it, so the order in which the application, the panel and the service start does not matter.
     */
    val safetyCheck: SafetyCheck by lazy {
        SafetyCheck(FileSafetyStore(FileTextStore(File(context.noBackupFilesDir, "safety-check.json"))), SelfTest::bundled, SafetyKeys::current)
    }

    /** What the service reads about the phone; the panel publishes to it after every change (spec 3.2). */
    val worldFeed: WorldFeed by lazy {
        WorldFeed(
            context.packageName, rules, seams.launchers ?: HomeLookup(context.packageManager, context.packageName)::packages, consented = ::disclosureAgreed,
            safe = safetyCheck::actingAllowed,
        )
    }

    /** The one hands-free session of the process. In memory only: it is never written to a file, so a reboot or a new process ends it (6.3). */
    val handsFree: HandsFreeSession by lazy { HandsFreeSession() }

    /** The activity log of the process (the pill logs what a hands-free session answered). */
    val auditLog: AuditLog by lazy { AuditLog(FileAuditStore(FileTextStore(File(context.filesDir, "activity.jsonl"))), AUDIT_RING) }

    /** Voice (A10): the hub, the recogniser, the speaker and the controller of this process. Nothing in it starts until a person touches a microphone control. */
    val voice: VoiceRuntime by lazy { VoiceRuntime(context, this) }

    /**
     * The realtime voice conversation (A14, spec 4.9): the controller, the session, the settings, the key and the consent of this process. Nothing starts until the
     * "Talk live" button is touched. In the `play` flavor the `act` tool is not declared at all ([Flavor.MODEL_PLANNED_DRIVE] is false).
     */
    val realtime: RealtimeHost by lazy {
        val screen = AndroidScreenState(context)
        RealtimeHost(
            voice = voice, settings = ::settings, actAllowedByFlavor = Flavor.MODEL_PLANNED_DRIVE, act = { mode -> host?.realtimeAct(mode) }, onActive = { on -> host?.liveState(on) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            openPlayer = { QueuedRealtimePlayer(AudioTrackSink()) }, closePlayer = { (it as? QueuedRealtimePlayer)?.release() },
            newSession = { cfg, consent, instructions, withAct -> WsRealtimeSession.create(cfg, consent, RealtimeHttp.client(), instructions, withAct) },
            screenProbe = { (screen.awake && !actionHold.held()) to screen.locked }, stopRun = { host?.stopRun() }, // a held latch (an account screen is open) reads as no screen: a live conversation cannot start or go on (AC8)
            speaker = voice::liveSpeaker, langs = { voice.grammarLangs() },
            language = { java.util.Locale.forLanguageTag(voice.tag()).getDisplayLanguage(java.util.Locale.ENGLISH) },
        )
    }

    /**
     * The on-device model (A15): the packs pinned in `models.lock.json`, stored in the app-private `noBackupFilesDir/packs`, downloaded over TLS only on a
     * tap, and hashed again before a runtime opens them. This build holds no runtime ([OnDeviceRuntimes.AVAILABLE]), so the setting is hidden.
     */
    val offline: OfflineHost by lazy {
        val eval = AssetEval(context)
        OfflineHost(
            runtime = OnDeviceRuntimes.NONE, lockText = { AssetWakeModels(context).lock() },
            store = FilePackStore(File(context.noBackupFilesDir, "packs")), fetcher = HttpsPackFetcher(),
            record = FileRecordSlot(FileTextStore(File(context.noBackupFilesDir, "offline-eval.json"))), assets = eval::load,
        )
    }

    /** Screenshots and recordings (A12): the private cache folder, the recorder, the share. Created at start, which empties whatever an earlier process left. */
    val capture: CaptureRuntime by lazy { CaptureRuntime(context) }

    /** Follow-up memory (4.10): in memory only, cleared on Stop-all, Revoke all, screen lock and a provider change. */
    val followUp: FollowUpMemory by lazy { FollowUpMemory() }

    /** The person's workflows (4.11): one JSON file each in `filesDir/workflows`, at most 30. */
    val workflows: WorkflowLibrary by lazy { WorkflowLibrary(FileWorkflowFiles(File(context.filesDir, "workflows"))) }

    /** The system's document pickers for exporting and importing a workflow (A13). The activity that is on screen gives it its launchers. */
    val workflowPicker: WorkflowPicker by lazy { WorkflowPicker(context) }

    // ----- accounts (docs/ACCOUNTS-SPEC.md): everything here is null, absent or a no-op in a build with no configuration (AC4) -----

    /** What this build was configured with; null: no account UI, no account string, no request to a sign-in host. */
    val accountConfig: AccountConfig? by lazy { AccountBuild.config() }

    /** The one sign-in latch of the process. Created only when something asks for it, and nothing does in a build with no configuration. */
    val authLatch: AuthLatch by lazy { AuthLatch() }

    /** What the Actor, the run entry points, the prefetch and the voice layer read (AC8): the latch, or nothing at all when accounts are absent. */
    val actionHold: ActionHold get() = holdOverride ?: if (accountConfig != null) authLatch else ActionHold.NONE

    /** A test seam: a hold the tests can close while the build has no accounts. Never set by production code. */
    @Volatile internal var holdOverride: ActionHold? = null

    /** The activity on screen, for the Google account sheet (Credential Manager needs one). Set and cleared by [MainActivity]; never kept past it. */
    @Volatile var hostActivity: java.lang.ref.WeakReference<android.app.Activity>? = null

    /**
     * The normal Stop path of the whole agent, for the account code (section 5, 7.1): the run, a confirmation, speech, the follow-up memory, a live conversation,
     * the microphone and a hands-free session all end. Runs before the latch is granted and before a sign-out takes effect.
     */
    internal fun stopEverything() {
        followUp.clear()
        val controls = UpdraftAccessibilityService.controls
        if (controls != null) controls.off() else { realtime.stop(); voice.closeMic() }
        handsFree.revoke()
    }

    /** The audit log gets the event name and a fixed phrase, never an identifier (4.2). */
    private fun auditAccount(name: String) {
        auditLog.record(AccountAudit.entry(System.currentTimeMillis(), name) { key -> overlayStrings().t(key) })
    }

    /** The account screens' model; null without a configuration. Reads its sealed session once and follows the session's state. */
    val account: AccountController? by lazy {
        val cfg = accountConfig ?: return@lazy null
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val google: GoogleCredentialPort = if (cfg.googleEnabled && CredentialManagerGoogle.AVAILABLE) CredentialManagerGoogle({ hostActivity?.get() }, cfg.googleServerClientId) else GoogleCredentialPort.UNAVAILABLE
        val langs = context.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it].toLanguageTag() } }
        val api = AuthApi(cfg.apiKey, AccountIdentity.of(context), locale = { Catalogs.pickLocale(settings().uiLocale, langs) })
        val session = AccountSession(
            cfg, api, AccountVault.create(context), authLatch, AttemptLimiter(Clock.SYSTEM, FileLimiterStorage(FileTextStore(File(context.noBackupFilesDir, "account.limiter.json")))),
            Clock.SYSTEM, google, isRunActive = { host?.running() == true }, onEvent = ::auditAccount, onSigningOut = ::stopEverything,
        )
        AccountController(cfg, session, authLatch, uiScope, ::stopEverything, googleOffered = cfg.googleEnabled && CredentialManagerGoogle.AVAILABLE).also { it.start() }
    }

    /** The connected accessibility service as the voice code and the screens reach it (A14); null while the service is not connected. */
    @Volatile var host: HostLink? = null

    /** What a run tells the screens. */
    val runEvents = RunEvents()

    /** The model of the provider the person chose, with the key that is in memory; set by the controller of the screens. Null: instant commands only. */
    @Volatile var modelSource: (() -> ModelStream?)? = null

    /** Words the overlay speaks aloud (a hands-free answer, 6.3): a catalog string, spoken whatever the other switches say. */
    internal fun announce(text: String) = voice.announce(text)

    /** The stored settings, read from the file each time. */
    fun settings(): Settings = SettingsSanitizer.load(settingsStore.read(), Flavor.MODEL_PLANNED_DRIVE).settings

    /** The strings of the overlay, in the language the person chose in settings (read from the file each time, so a change shows at once). */
    fun overlayStrings(): I18n {
        val s = settings()
        val langs = context.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it].toLanguageTag() } }
        return NativeStrings.create().also { it.setLocale(Catalogs.pickLocale(s.uiLocale, langs)) }
    }

    private val settingsStore: FileTextStore by lazy { FileTextStore(File(context.filesDir, "settings.json")) }

    /** Read from the stored settings each time the world is published: the answer is the file's, never a cached yes. */
    /** The system's accessibility switch for Updraft, read now. It can be on while no service is connected. */
    internal fun controlSwitchedOn(): Boolean = (seams.system ?: AndroidSystemStatus(context)).accessibilityEnabled()

    internal fun disclosureAgreed(): Boolean =
        SettingsSanitizer.load(settingsStore.read(), Flavor.MODEL_PLANNED_DRIVE).settings.disclosureVersion == DISCLOSURE_VERSION

    private fun vaultFor(locked: Boolean): KeyVault {
        val alias = if (locked) SealedVault.ALIAS_LOCKED else SealedVault.ALIAS
        return SealedVault(File(context.noBackupFilesDir, if (locked) "keys.locked.vault" else SealedVault.FILE_NAME), AndroidKeyProvider(context, alias, userAuthenticated = locked))
    }

    fun env(): Env = Env(
        ownPackage = context.packageName,
        modelPlannedDrive = Flavor.MODEL_PLANNED_DRIVE,
        settingsStore = settingsStore,
        deviceStore = deviceStore,
        audit = auditLog,
        vaultFor = ::vaultFor,
        scanner = scanner,
        credential = seams.credential ?: FrameworkCredential(context),
        system = seams.system ?: AndroidSystemStatus(context),
        actions = object : SystemActions {
            override fun openAccessibilitySettings() = actions.openAccessibilitySettings()
            override fun openAppInfo() = actions.openAppInfo()
            override fun requestMicrophone() = actions.requestMicrophone()
        },
        rules = rules,
        onWorld = worldFeed::publish,
        deviceLanguages = { context.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it].toLanguageTag() } } },
        buildLabel = "(${BuildConfig.FLAVOR})",
        stopRun = { followUp.clear(); UpdraftAccessibilityService.controls?.stop() },
        revokeAll = { followUp.clear(); UpdraftAccessibilityService.controls?.kill?.revoke() ?: handsFree.revoke(); capture.abort() },
        handsFree = handsFree,
        startRun = { u -> host?.start(u) == true },
        serviceConnected = { host != null },
        voice = voice,
        capture = capture,
        runEvents = runEvents,
        onModelSource = { modelSource = it },
        workflows = workflows,
        workflowFiles = workflowPicker,
        startWorkflow = { s, dry -> host?.startWorkflow(s, dry) == true },
        lastRun = { host?.lastRun() },
        forgetFollowUp = { followUp.clear(); host?.forgetFollowUp() },
        realtime = realtime,
        offline = offline,
        voicePerf = { voice.perf.summary().map { it.stage.id to "${it.medianMs} / ${it.p95Ms} ms" } },
        safetySummary = { safetyCheck.also { it.ensure() }.summary() },
        account = account,
    )
}
