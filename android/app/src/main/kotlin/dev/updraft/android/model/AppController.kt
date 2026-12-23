package dev.updraft.android.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.updraft.android.data.Backing
import dev.updraft.android.data.DeviceCredential
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.SystemActions
import dev.updraft.android.data.SystemStatus
import dev.updraft.android.data.TextStore
import dev.updraft.android.data.VaultException
import dev.updraft.android.data.VaultLockedException
import dev.updraft.android.data.AppScanner
import dev.updraft.android.service.RunEvents
import dev.updraft.android.service.RunListener
import dev.updraft.core.agent.Blocked
import dev.updraft.core.agent.Utterance
import dev.updraft.core.provider.HostedHttp
import dev.updraft.core.provider.LanHttpClient
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.provider.ModelStreams
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.SpeechError
import dev.updraft.core.voice.VoiceUi
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.gate.Mode
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.i18n.I18n
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.Caps
import dev.updraft.core.policy.DevicePolicy
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.DeviceStateCodec
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.SensitiveRules
import dev.updraft.core.provider.Catalog
import dev.updraft.core.provider.HostRules
import dev.updraft.core.provider.ProviderException
import dev.updraft.core.provider.ProviderId
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.settings.AzureSettings
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import dev.updraft.core.settings.THEMES
import dev.updraft.core.confirm.HandsFreeSession
import dev.updraft.core.provider.AzureHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The version of the prominent disclosure text (spec 7.7). A test ties it to the text, so a changed text must change this. */
const val DISCLOSURE_VERSION: Int = 3

/** What the controller needs from the outside: storage, the OS, the vault. All of it is replaceable by a fake. */
class Env(
    val ownPackage: String,
    /** `Flavor.MODEL_PLANNED_DRIVE`: false in `play`, where the acting mode is the person's own commands only and never a model's plan (N6, 7.7). */
    val modelPlannedDrive: Boolean,
    val settingsStore: TextStore,
    val deviceStore: TextStore,
    val audit: AuditLog,
    val vaultFor: (locked: Boolean) -> KeyVault,
    val scanner: AppScanner,
    val credential: DeviceCredential,
    val system: SystemStatus,
    val actions: SystemActions,
    val rules: SensitiveRules,
    val deviceLanguages: () -> List<String> = { emptyList() },
    val clock: () -> Long = System::currentTimeMillis,
    val buildLabel: String = "",
    val stopRun: () -> Unit = {},
    /** "Revoke all" reaches the running agent: a pending confirmation is cancelled, the run stops, the service goes dormant and a hands-free session ends (4.6 rule 7). */
    val revokeAll: () -> Unit = {},
    /** The hands-free session of this process (6.3). Null in a build or a test that has none. */
    val handsFree: HandsFreeSession? = null,
    /** Tells the service what the panel now holds (spec 3.2): called after every change to the installed apps or the permissions. */
    val onWorld: (DeviceRegistry, Permissions) -> Unit = { _, _ -> },
    /** The one way a run starts from a screen (A14): the ask box turns what was typed into an [Utterance] and calls this. False when no run could start. */
    val startRun: (Utterance) -> Boolean = { false },
    /** Whether the accessibility service is connected in this process right now. The system's switch can be on while it is not (the service crashed or was stopped by the phone). */
    val serviceConnected: () -> Boolean = { true },
    /** Voice of this process (A10); null in a build or a test that has none. */
    val voice: VoicePort? = null,
    val runEvents: RunEvents? = null,
    /** Screenshots and recordings of this process (A12); null in a build or a test that has none. */
    val capture: CapturePort? = null,
    /** The controller tells the container where to get a model (the provider and the key in memory); the service uses it for a run. */
    val onModelSource: ((() -> ModelStream?)) -> Unit = {},
    /** The voice stages that have been timed, as "median / slowest ms" per stage id. Numbers only. */
    val voicePerf: () -> List<Pair<String, String>> = { emptyList() },
    /** The result of the on-device safety self-test in words (spec 2.5): which functions failed, never any text. Null in a build or a test that has none. */
    val safetySummary: (() -> String)? = null,
    /** The person's workflows (A13); null in a build or a test that has none. */
    val workflows: dev.updraft.core.workflow.WorkflowLibrary? = null,
    /** The system's document pickers for export and import of workflows (A13). */
    val workflowFiles: WorkflowFilePort? = null,
    /** A tap on Run in the workflow screen: the second argument asks for a dry run. False when none could start (A14: only a [dev.updraft.core.workflow.WorkflowStart] opens this). */
    val startWorkflow: (dev.updraft.core.workflow.WorkflowStart, Boolean) -> Boolean = { _, _ -> false },
    /** What the last task that acted did, for "save what I just did". */
    val lastRun: () -> dev.updraft.core.workflow.LastRun? = { null },
    /** A provider change forgets the follow-up memory (4.10). */
    val forgetFollowUp: () -> Unit = {},
    /** The realtime voice conversation of this process (A14); null in a build or a test that has none. */
    val realtime: RealtimePort? = null,
    /** The on-device model and its packs (A15); null in a build or a test that has none. */
    val offline: OfflinePort? = null,
    /** The account screens (docs/ACCOUNTS-SPEC.md): null in a build with no configuration (AC4), and then nothing of accounts exists. */
    val account: AccountController? = null,
)

/**
 * All state of the shell and every change to it. Settings, permissions, keys and the disclosure change here and nowhere else (D6,
 * D7): no function takes text that came from a model, a screen, an intent, a share or a notification, and the only callers are the
 * screens, on a tap of the person. Persistence happens on every change; there is no Save button.
 *
 * State is Compose state, so a screen that reads it redraws. The controller itself needs no Android class.
 */
class AppController(private val env: Env, private val scope: CoroutineScope) {
    // ----- settings, strings -----
    private var settingsReadOnly = false
    var settings: Settings by mutableStateOf(Settings())
        private set
    var strings: I18n by mutableStateOf(NativeStrings.create())
        private set

    // ----- workflows (A13) -----
    val workflows: WorkflowsModel = WorkflowsModel(
        env.workflows, env.lastRun, env.workflowFiles, env.startWorkflow, ::navigate, { back() },
    ) { key, params -> strings.t(key, params) }

    // ----- accounts (docs/ACCOUNTS-SPEC.md): null in a build with no configuration -----
    val account: AccountController? get() = env.account

    /** The wall of 7.1 is up: the task input, Talk live, a workflow's Run and the key field are replaced by a sign-in screen. It is a screen, never a check in a run path. */
    val walled: Boolean get() = env.account?.wallActive == true

    // ----- permissions -----
    private var policyState: DevicePolicy by mutableStateOf(DevicePolicy(DeviceRegistry(emptyList(), env.rules, env.ownPackage)))
    val policy: DevicePolicy get() = policyState
    val registry: DeviceRegistry get() = policyState.registry
    var permissions: Permissions by mutableStateOf(Permissions())
        private set
    var userSensitive: Set<String> by mutableStateOf(emptySet())
        private set
    var scanState: ScanState by mutableStateOf(ScanState.Idle)
        private set
    var revokeArmed: Boolean by mutableStateOf(false)
        private set
    private var revokeJob: Job? = null

    // ----- screens and messages -----
    var dest: Dest by mutableStateOf(Dest.Home)
        private set
    private val backStack = ArrayList<Dest>()
    var announcement: String by mutableStateOf("")
        private set
    var blocked: BlockedInfo? by mutableStateOf(null)
        private set
    var running: Boolean by mutableStateOf(false)
        private set
    var answer: String by mutableStateOf("")
        private set
    var accessibilityOn: Boolean by mutableStateOf(false)
        private set
    var restrictedHelp: Boolean by mutableStateOf(false)
        private set
    /** A request failed because the switch is on in the system's settings but the service is not running: Home says so and how to get it back. */
    var serviceDown: Boolean by mutableStateOf(false)
        private set
    private var awaitingEnable = false

    // ----- keys -----
    private val sessionKeys = LinkedHashMap<String, String>()
    /** Changes when the keys are replaced from outside the text field (unlock, forget), so a field shows the new value. */
    var keysEpoch: Int by mutableIntStateOf(0)
        private set
    var keysLocked: Boolean by mutableStateOf(false)
        private set

    init {
        val loaded = SettingsSanitizer.load(env.settingsStore.read(), env.modelPlannedDrive)
        settingsReadOnly = loaded.newer
        settings = loaded.settings
        // A `play` install from before the acting mode existed moves to it once; written now, so a later choice of Dry-run is a choice and stays.
        if (loaded.migrated && !settingsReadOnly) commitSettings(settings)
        applyLocale()
        val state = DeviceStateCodec.decode(env.deviceStore.read())
        userSensitive = state.userSensitive
        rebuildPolicy(emptyList())
        permissions = Permissions.fromJson(state.permissions) ?: Permissions()
        dest = if (settings.onboarded) Dest.Home else Dest.Onboarding(OnboardStep.WELCOME)
        accessibilityOn = env.system.accessibilityEnabled()
        openVaultAtStart()
    }

    // =========================================================================================================
    // settings
    // =========================================================================================================

    private fun applyLocale() {
        val tag = Catalogs.pickLocale(settings.uiLocale, env.deviceLanguages())
        strings = NativeStrings.create().also { it.setLocale(tag) }
    }

    /** The language in use, and whether it reads right to left. */
    val localeTag: String get() = strings.tag
    val rtl: Boolean get() = strings.isRtl

    private fun commitSettings(next: Settings) {
        settings = next
        env.realtime?.settingsChanged(next) // a live conversation whose provider or consent is gone ends (A14)
        if (!settingsReadOnly) {
            try {
                SettingsSanitizer.encode(next, env.settingsStore.read())?.let { env.settingsStore.write(it) }
            } catch (_: java.io.IOException) {
                // A full disk must not stop the app; the setting holds for this run.
            }
        }
    }

    /** The modes to choose from, in the order they are shown. In `play` the acting mode comes first: it is what the app is for and its default. */
    val availableModes: List<Mode> get() = if (env.modelPlannedDrive) Mode.entries else listOf(Mode.DRIVE, Mode.DRY_RUN, Mode.GUIDE)

    val modePlay: Boolean get() = !env.modelPlannedDrive
    fun modeLabel(m: Mode): String = ModeText.label(strings, m, env.modelPlannedDrive)
    fun modeDetail(m: Mode): String = ModeText.detail(strings, m, env.modelPlannedDrive)

    /** The name of the mode that acts, in this flavor's words (the button of the Dry-run card). */
    val actingModeLabel: String get() = modeLabel(Mode.DRIVE)

    /** While the mode is Dry-run nothing is tapped; Home says so and offers the way out. */
    val dryRunNotice: Boolean get() = settings.mode == Mode.DRY_RUN

    /** The card's button: switch to the mode that acts (a tap of the person; the same setting as in Settings). */
    fun switchToActing() = setMode(Mode.DRIVE)

    fun setMode(mode: Mode) {
        if (mode !in availableModes) return
        commitSettings(settings.copy(mode = mode))
    }

    fun setAskLevel(level: AskLevel) = commitSettings(settings.copy(askLevel = level))

    fun setTheme(theme: String) {
        if (theme in THEMES) commitSettings(settings.copy(theme = theme))
    }

    fun setUiLocale(tag: String) {
        if (tag != "" && tag !in Catalogs.SUPPORTED) return
        commitSettings(settings.copy(uiLocale = tag))
        applyLocale()
    }

    fun setSpeechLang(tag: String) = commitSettings(settings.copy(speechLang = dev.updraft.core.voice.validSpeechLang(tag)))

    fun setSpeakReplies(on: Boolean) = commitSettings(settings.copy(speakReplies = on))

    fun setScreenToModel(on: Boolean) = commitSettings(settings.copy(screenToModel = on))

    fun setNetworkRecognizer(on: Boolean) = commitSettings(settings.copy(networkRecognizer = on))
    fun setStreamVoice(on: Boolean) = commitSettings(settings.copy(streamVoice = on))
    fun setEarlyOpen(on: Boolean) = commitSettings(settings.copy(earlyOpen = on))
    fun setStreamTone(on: Boolean) = commitSettings(settings.copy(streamTone = on))

    // ----- the wake word (A11): the setting exists only when a verified model and an engine are present -----

    val wakeAvailable: Boolean get() = env.voice?.wakeAvailable == true
    val wakePhrase: String get() = env.voice?.wakePhrase.orEmpty()

    fun setWakeWord(on: Boolean) {
        if (!wakeAvailable) return
        commitSettings(settings.copy(wakeWord = on))
        env.voice?.wakeChanged()
    }

    fun setWakeScreenOff(on: Boolean) {
        if (!wakeAvailable) return
        commitSettings(settings.copy(wakeScreenOff = on))
        env.voice?.wakeChanged()
    }

    fun setLanSendKey(on: Boolean) = commitSettings(settings.copy(lanSendKey = on))

    fun dismissNotice(id: String) = commitSettings(settings.copy(notices = settings.notices - id))

    // =========================================================================================================
    // navigation
    // =========================================================================================================

    fun navigate(to: Dest) {
        if (to == dest) return
        backStack.add(dest)
        dest = to
    }

    /** Back: false when there is nothing to go back to (the activity then closes). */
    fun back(): Boolean {
        if (dest is Dest.Onboarding || backStack.isEmpty()) return false
        dest = backStack.removeAt(backStack.size - 1)
        announcement = "" // the line is shown on every screen: what was said about the screen that was left does not follow the person back
        return true
    }

    private fun goRoot(to: Dest) {
        backStack.clear()
        announcement = ""
        dest = to
    }

    fun onboardingNext() {
        val d = dest as? Dest.Onboarding ?: return
        when (d.step) {
            OnboardStep.WELCOME -> dest = Dest.Onboarding(OnboardStep.DISCLOSURE)
            // With `requireSignIn` the sign-in step comes before the provider step, so that the wall does not hide the key field; otherwise it is the last step (7).
            OnboardStep.DISCLOSURE -> dest = Dest.Onboarding(if (account?.let { it.requireSignIn && it.wallActive } == true) OnboardStep.ACCOUNT else OnboardStep.PROVIDER)
            OnboardStep.PROVIDER -> {
                dest = Dest.Onboarding(OnboardStep.APPS)
                if (permissions.scannedAt == null) scan(silent = true)
            }
            OnboardStep.APPS -> dest = Dest.Onboarding(OnboardStep.MODE)
            // The account choice, when it is offered and not required, is the last step; a required sign-in came before the provider step.
            OnboardStep.MODE -> if (account?.let { !it.requireSignIn && it.choiceOffered } == true) dest = Dest.Onboarding(OnboardStep.ACCOUNT) else finishOnboarding()
            OnboardStep.ACCOUNT -> if (account?.requireSignIn == true) dest = Dest.Onboarding(OnboardStep.PROVIDER) else finishOnboarding()
        }
    }

    private fun finishOnboarding() {
        commitSettings(settings.copy(onboarded = true))
        goRoot(Dest.Home)
    }

    /** The panel's "Done". The first close moves on to the next question of onboarding, which mode to start in (docs/ARCHITECTURE.md 6.3 step 4). */
    fun closeApps() {
        if (!settings.onboarded) { if (dest is Dest.Onboarding) onboardingNext() else finishOnboarding() } else if (!back()) goRoot(Dest.Home)
    }

    // =========================================================================================================
    // the prominent disclosure (spec 7.7)
    // =========================================================================================================

    val hasDisclosureConsent: Boolean get() = settings.disclosureVersion == DISCLOSURE_VERSION

    /**
     * "Turn on control". The system accessibility screen is opened only after the disclosure was agreed to, for the current text;
     * otherwise the disclosure is shown first. Called by a tap only.
     */
    fun requestControl() {
        if (!hasDisclosureConsent) {
            if (dest !is Dest.Onboarding) navigate(Dest.Disclosure)
            return
        }
        openAccessibilitySettings()
    }

    /** "Agree and continue": remember the version that was agreed to and go to the system screen. */
    fun agreeDisclosure() {
        commitSettings(settings.copy(disclosureVersion = DISCLOSURE_VERSION))
        env.onWorld(registry, permissions) // the service has no world until this is agreed to: hand it over now
        env.audit.record(AuditEntry(env.clock(), kind = "perm", outcome = "granted", desc = "Disclosure v$DISCLOSURE_VERSION agreed"))
        if (dest is Dest.Onboarding) onboardingNext() else back()
        openAccessibilitySettings()
    }

    /** "Not now": nothing is stored and nothing is opened; the app stays usable without control. */
    fun declineDisclosure() {
        if (dest is Dest.Onboarding) onboardingNext() else back()
    }

    private fun openAccessibilitySettings() {
        awaitingEnable = true
        restrictedHelp = false
        env.actions.openAccessibilitySettings()
    }

    /** Called when the app comes back to the front: re-read what the OS says, and notice a refused (greyed-out) permission (spec 7.6). */
    /** The activity is no longer visible. ACCOUNTS-SPEC AC9: a re-authentication does not outlive the foreground session it was made in. */
    fun onStop() {
        env.account?.onBackground()
    }

    fun onResume() {
        env.account?.onForeground()
        refreshHandsFree()
        accessibilityOn = env.system.accessibilityEnabled()
        if (!accessibilityOn || env.serviceConnected()) serviceDown = false
        if (accessibilityOn) {
            awaitingEnable = false
            restrictedHelp = false
        } else if (awaitingEnable) {
            restrictedHelp = true
        }
    }

    fun openAppInfo() = env.actions.openAppInfo()

    fun dismissRestrictedHelp() {
        restrictedHelp = false
        awaitingEnable = false
    }

    // =========================================================================================================
    // messages
    // =========================================================================================================

    fun announce(text: String) {
        announcement = text
    }

    /** `t(key, name = value, ...)` against the language in use. Reading it in a composable makes the screen follow a language change. */
    fun t(key: String, vararg p: Pair<String, Any?>): String = strings.t(key, mapOf(*p))

    // =========================================================================================================
    // provider, model and keys
    // =========================================================================================================

    fun selectProvider(p: ProviderId) {
        if (p != settings.provider) env.forgetFollowUp() // a provider change ends the follow-up memory (4.10)
        commitSettings(settings.copy(provider = p))
    }

    fun setModel(p: ProviderId, model: String) {
        val m = model.trim()
        val models = if (m.isEmpty()) settings.models - p.id else if (HostRules.validModel(p, m)) settings.models + (p.id to m) else return
        env.forgetFollowUp()
        commitSettings(settings.copy(models = models))
    }

    /** A typed address for `custom-https` or `lan`. Returns false (and stores nothing) when it is not allowed. Consent for the old address goes. */
    fun setBaseUrl(p: ProviderId, typed: String): Boolean {
        if (p != ProviderId.CUSTOM_HTTPS && p != ProviderId.LAN) return false
        val url = typed.trim().trimEnd('/')
        env.forgetFollowUp()
        if (url.isEmpty()) {
            commitSettings(settings.copy(baseUrls = settings.baseUrls - p.id, consented = settings.consented - p.id))
            return true
        }
        val probe = settings.copy(provider = p, baseUrls = settings.baseUrls + (p.id to url))
        val ok = try { HostRules.resolve(probe.providerConfig()); true } catch (_: ProviderException) { false }
        if (!ok) return false
        commitSettings(probe.copy(provider = settings.provider, consented = settings.consented - p.id))
        return true
    }

    /** Would [typed] be accepted as the address of [p]? No state is changed. */
    fun baseUrlAllowed(p: ProviderId, typed: String): Boolean {
        val url = typed.trim().trimEnd('/')
        if (url.isEmpty()) return true
        if (p != ProviderId.CUSTOM_HTTPS && p != ProviderId.LAN) return false
        val probe = settings.copy(provider = p, baseUrls = settings.baseUrls + (p.id to url))
        return try { HostRules.resolve(probe.providerConfig()); true } catch (_: ProviderException) { false }
    }

    fun setAzure(resource: String, host: AzureHost): Boolean {
        val r = resource.trim()
        if (r.isNotEmpty() && !HostRules.validAzureResource(r)) return false
        env.forgetFollowUp()
        commitSettings(settings.copy(azure = AzureSettings(r, host), consented = settings.consented - ProviderId.AZURE.id))
        return true
    }

    /** The host the current provider's requests would go to, for the consent text; null when there is none yet. */
    fun consentHost(): String? = settings.consentHost()

    /** "I understand, continue": consent bound to the exact host (A5). */
    fun grantConsent() {
        val host = settings.consentHost() ?: return
        commitSettings(settings.copy(consented = settings.consented + (settings.provider.id to host)))
    }

    fun revokeConsent() = commitSettings(settings.copy(consented = settings.consented - settings.provider.id))

    fun keyFor(p: ProviderId): String = sessionKeys[p.id] ?: ""

    fun hasKey(p: ProviderId): Boolean = sessionKeys[p.id]?.isNotEmpty() == true

    /** Keeps the key for this session; with "Remember" on it is sealed in the vault too. The key is never part of settings. */
    fun setKey(p: ProviderId, key: String) {
        val k = key.trim()
        if (k.isEmpty()) sessionKeys.remove(p.id) else sessionKeys[p.id] = k
        if (settings.rememberKeys) persistKeys()
    }

    private fun vault(): KeyVault = env.vaultFor(settings.requireUnlock)

    private fun persistKeys() {
        try {
            vault().save(sessionKeys.toMap())
        } catch (_: VaultException) {
            notice("vault-unavailable")
            commitSettings(settings.copy(rememberKeys = false))
            vault().let { v -> try { v.wipe() } catch (_: VaultException) { /* nothing more to do */ } }
        }
    }

    private fun notice(id: String) {
        if (id !in settings.notices) commitSettings(settings.copy(notices = settings.notices + id))
    }

    fun setRememberKeys(on: Boolean) {
        if (on == settings.rememberKeys) return
        commitSettings(settings.copy(rememberKeys = on))
        if (on) {
            persistKeys()
            if (settings.rememberKeys) announce(t("n.keys.rememberOn"))
        } else {
            try { vault().wipe() } catch (_: VaultException) { /* nothing to remove */ }
            announce(t("settings.rememberOff"))
        }
    }

    /** Turns the optional unlock on or off (spec 7.4). Needs the device credential; the keys move to the other Keystore key. */
    suspend fun setRequireUnlock(on: Boolean): Boolean {
        if (on == settings.requireUnlock) return true
        if (!env.credential.verify(t("n.credential.reasonKeys"))) {
            announce(t("n.credential.refused"))
            return false
        }
        val old = vault()
        val keys = try { if (keysLocked) old.load() else sessionKeys.toMap() } catch (_: VaultException) { return false }
        commitSettings(settings.copy(requireUnlock = on))
        if (settings.rememberKeys) {
            try {
                vault().save(keys)
                old.wipe()
            } catch (_: VaultException) {
                commitSettings(settings.copy(requireUnlock = !on))
                return false
            }
        }
        if (keysLocked) { sessionKeys.putAll(keys); keysLocked = false; keysEpoch++ }
        announce(t(if (on) "n.keys.unlockOn" else "n.keys.unlockOff"))
        return true
    }

    /** "Forget keys": the vault file and its Keystore key, and what is in memory. The lock goes with them. */
    fun forgetKeys() {
        for (locked in listOf(false, true)) try { env.vaultFor(locked).wipe() } catch (_: VaultException) { /* gone anyway */ }
        sessionKeys.clear()
        keysEpoch++
        keysLocked = false
        commitSettings(settings.copy(rememberKeys = false, requireUnlock = false, consented = emptyMap()))
        announce(t("ui.keys.removed"))
    }

    private fun openVaultAtStart() {
        if (!settings.rememberKeys) return
        val v = vault()
        try {
            if (!v.exists()) return
            sessionKeys.putAll(v.load())
            keysEpoch++
        } catch (_: VaultLockedException) {
            keysLocked = true
        } catch (_: VaultException) {
            // A tampered or unreadable file: say so, forget it, never use it.
            try { v.wipe() } catch (_: VaultException) { /* nothing */ }
            commitSettings(settings.copy(rememberKeys = false, notices = (settings.notices + "vault-unavailable").distinct()))
        }
    }

    /** "Unlock saved keys": the device credential, then the vault is read. */
    suspend fun unlockKeys(): Boolean {
        if (!keysLocked) return true
        if (!env.credential.verify(t("n.credential.reasonKeys"))) { announce(t("n.credential.refused")); return false }
        return try {
            sessionKeys.putAll(vault().load())
            keysLocked = false
            keysEpoch++
            true
        } catch (_: VaultException) {
            false
        }
    }

    val vaultBacking: Backing get() = try { vault().backing } catch (_: VaultException) { Backing.NONE }

    // =========================================================================================================
    // apps and permissions (docs/ARCHITECTURE.md 5.2 and 6.2, spec 6.1 and 6.2)
    // =========================================================================================================

    private fun rebuildPolicy(apps: List<InstalledApp>) {
        policyState = DevicePolicy(DeviceRegistry(apps, env.rules, env.ownPackage, userSensitive))
    }

    private fun saveDevice(next: Permissions) {
        permissions = next
        try {
            env.deviceStore.write(DeviceStateCodec.encode(next, userSensitive))
        } catch (_: java.io.IOException) {
            // keep the state for this run
        }
        // After the file: a service that reads the file at this moment (its first load) must not find the old state after this snapshot was published.
        env.onWorld(registry, next)
    }

    private fun log(app: String, on: Boolean, desc: String) {
        env.audit.record(AuditEntry(env.clock(), kind = "perm", app = app, outcome = if (on) "granted" else "revoked", desc = desc.take(120)))
    }

    private fun name(pkg: String): String = isolate(registry.label(pkg))

    /** The scan of the installed apps (the `Scan again` button, and once at start). Updates the status line the panel shows. */
    fun scan(silent: Boolean = false) {
        scope.launch {
            if (!silent) scanState = ScanState.Scanning
            val found = try {
                env.scanner.scan()
            } catch (_: RuntimeException) {
                emptyList()
            }
            val before = permissions
            val hadScan = before.scannedAt != null
            val previous = before.apps.keys
            rebuildPolicy(found)
            val next = policy.reconcile(policy.normalize(before.toJson()), env.clock())
            saveDevice(next)
            val newOnes = next.apps.keys.filter { it !in previous }
            val message = when {
                !hadScan -> t("apps.found.all", "count" to registry.apps.size)
                newOnes.isEmpty() -> t("apps.found.none", "count" to registry.apps.size)
                else -> t("apps.found.new", "count" to newOnes.size, "names" to newOnes.joinToString(", ") { name(it) })
            }
            scanState = if (silent) ScanState.Idle else ScanState.Done(message)
            if (!silent) announce(message)
        }
    }

    /** The switch of an app row. A sensitive app asks for the device credential first (6.2). */
    fun toggleApp(pkg: String, on: Boolean) {
        scope.launch { setApp(pkg, on) }
    }

    suspend fun setApp(pkg: String, on: Boolean): Boolean {
        val needs = on && policy.needsCredential(pkg)
        val ok = needs && env.credential.verify(t("n.credential.reasonApp", "name" to name(pkg)))
        if (needs && !ok) {
            announce(t("n.credential.refused"))
            return false
        }
        val next = policy.setApp(permissions, pkg, on, credentialOk = ok)
        if (next === permissions) return false
        saveDevice(next)
        log(pkg, on, t("apps.log.appState", "name" to registry.label(pkg), "state" to t(if (on) "apps.state.on" else "apps.state.off")))
        announce(t(if (on) "apps.announce.appOn" else "apps.announce.appOff", "name" to name(pkg)))
        return true
    }

    fun toggleCap(pkg: String, cap: Cap, on: Boolean) {
        scope.launch { setCap(pkg, cap, on) }
    }

    suspend fun setCap(pkg: String, cap: Cap, on: Boolean): Boolean {
        val needs = on && policy.needsCredential(pkg, true, cap)
        val ok = needs && env.credential.verify(t("n.credential.reasonApp", "name" to name(pkg)))
        if (needs && !ok) {
            announce(t("n.credential.refused"))
            return false
        }
        val next = policy.setCap(permissions, pkg, cap, on, credentialOk = ok)
        if (next === permissions) return false
        saveDevice(next)
        val state = t(if (on) "apps.state.on" else "apps.state.off")
        log(pkg, on, t("apps.log.capState", "name" to registry.label(pkg), "cap" to Caps.label(cap), "state" to state))
        var msg = t("apps.announce.cap", "name" to name(pkg), "cap" to Caps.label(cap), "state" to state)
        if (on && cap in Caps.highRisk) msg += " " + t("apps.announce.askAfter", "word" to t("apps.ask.${cap.id}"))
        announce(msg)
        return true
    }

    fun toggleDevice(which: String, on: Boolean) {
        val next = policy.setDevice(permissions, which, on)
        if (next === permissions) return
        saveDevice(next)
        val label = t("device.$which.label")
        log("", on, t("apps.log.appState", "name" to label, "state" to t(if (on) "apps.state.on" else "apps.state.off")))
        announce(t("apps.announce.app", "name" to label, "state" to t(if (on) "apps.state.on" else "apps.state.off")))
    }

    /**
     * A switch of "This phone" (docs/PHONE-COVERAGE-SPEC.md 5.2): a group of device actions, off until the person turns it on here by touch. A change makes
     * a new revision of the permissions, so a token issued before it is dead at the hands. Nothing but this screen calls it.
     */
    fun toggleControl(cap: DeviceCap, on: Boolean) {
        val next = policy.setControl(permissions, cap, on)
        if (next === permissions) return
        saveDevice(next)
        val label = t("n.controls.${cap.id}.label")
        log("", on, t("apps.log.appState", "name" to label, "state" to t(if (on) "apps.state.on" else "apps.state.off")))
        announce(t("apps.announce.app", "name" to label, "state" to t(if (on) "apps.state.on" else "apps.state.off")))
    }

    /** "Allow recommended". */
    fun allowRecommended() {
        val next = policy.applyRecommended(permissions, env.clock())
        saveDevice(next)
        log("", true, "Allow recommended")
        announce(t("n.apps.recommendedDone"))
    }

    /** Marks an app sensitive (always allowed; the app is switched off) or takes the mark off (needs the credential). */
    fun markSensitive(pkg: String, on: Boolean) {
        scope.launch {
            if (on == (pkg in userSensitive)) return@launch
            if (!on && !env.credential.verify(t("n.credential.reasonApp", "name" to name(pkg)))) {
                announce(t("n.credential.refused"))
                return@launch
            }
            userSensitive = if (on) userSensitive + pkg else userSensitive - pkg
            rebuildPolicy(registry.apps)
            var next = policy.normalize(permissions.toJson())
            if (on && next.appEnabled(pkg)) next = policy.setApp(next, pkg, false)
            saveDevice(next.copy(rev = permissions.rev + 1))
            announce(t(if (on) "n.apps.markedSensitive" else "n.apps.unmarkedSensitive", "name" to name(pkg)))
        }
    }

    /** First tap arms "Revoke all" for 4 seconds; the second tap does it, stops a running task and announces it. */
    fun revokeTap() {
        if (!revokeArmed) {
            revokeArmed = true
            revokeJob?.cancel()
            revokeJob = scope.launch {
                delay(REVOKE_WINDOW_MS)
                revokeArmed = false
            }
            return
        }
        revokeJob?.cancel()
        revokeArmed = false
        // First the agent: a confirmation that is up is cancelled and can no longer be allowed, before the permissions change.
        env.revokeAll()
        if (running) env.stopRun()
        running = false
        saveDevice(policy.revokeAll(permissions))
        refreshHandsFree()
        log("", false, t("apps.log.revokeAll"))
        announce(t("apps.revoked"))
    }

    // ----- the hands-free session (6.3): started only here, by a tap, after the device credential -----

    /** Minutes left of the session, 0 when it is off. A screen reads this; [refreshHandsFree] updates it. */
    var handsFreeMinutes: Int by mutableIntStateOf(0)
        private set

    fun refreshHandsFree() {
        handsFreeMinutes = env.handsFree?.minutesLeft() ?: 0
    }

    /** True when the session started. The screen lock (or fingerprint) is asked first; a "no", an error or no lock at all is no session. */
    suspend fun startHandsFree(minutes: Int): Boolean {
        val hf = env.handsFree ?: return false
        val ok = env.credential.verify(t("n.credential.reasonHandsFree"))
        if (!hf.start(minutes, ok)) {
            announce(t("n.handsFree.needCredential"))
            return false
        }
        log("", true, t("n.handsFree.started"))
        refreshHandsFree()
        announce(t("n.handsFree.started"))
        return true
    }

    fun endHandsFree() {
        val hf = env.handsFree ?: return
        if (!hf.active) return
        hf.endNow()
        log("", false, t("n.handsFree.ended"))
        refreshHandsFree()
        announce(t("n.handsFree.ended"))
    }

    /** The Stop button of the panel while a task runs (docs/ARCHITECTURE.md 6.2). */
    fun stopRun() {
        env.stopRun()
        running = false
        announce(t("ui.status.stopped"))
    }

    /** The run engine (A8) tells the shell whether a task is running. Not reachable from outside the process. */
    fun markRunning(on: Boolean) {
        running = on
        if (!on) workflows.runEnded()
    }

    /** Shows an answer (already text). It is only ever drawn through plain `Text` blocks. */
    fun showAnswer(text: String) {
        answer = text
    }

    fun closeAnswer() {
        answer = ""
    }

    // =========================================================================================================
    // A10: the ask box and the microphone. The only two ways a person's words start a run (A14).
    // =========================================================================================================

    /** What is in the ask box: typed, or the partial result while the microphone listens. */
    var askText: String by mutableStateOf("")
        private set

    /** The microphone of the ask box is listening. */
    var listening: Boolean by mutableStateOf(false)
        private set

    val voiceAvailable: Boolean get() = env.voice != null

    /** Voice is kept ready (the microphone service is on; the microphone itself is open only while listening). */
    var voiceReady: Boolean by mutableStateOf(false)
        private set

    fun editAsk(text: String) { askText = text.take(ASK_MAX) }

    /** The Send button of the ask box. The screen turns the typed text into an [Utterance] (A14: only the screens and the voice code may); this starts the run. True when it started. */
    fun submitAsk(u: Utterance): Boolean {
        if (u.text.isEmpty()) return false
        answer = ""
        if (!env.startRun(u)) {
            // The host may have said why (needs agreement, not ready) in the answer card already: keep that, else the general sentence.
            if (answer.isEmpty()) {
                // The switch is on and nothing answers: the service is not running. "Turn on control first" would send the person to a switch that is already on.
                serviceDown = accessibilityOn && !env.serviceConnected()
                if (serviceDown) showAnswer(t("n.run.serviceDown")) else announce(t("n.run.notStarted"))
            }
            return false
        }
        askText = ""
        return true
    }

    /** The microphone button of the ask box. */
    fun toggleMic() {
        val v = env.voice ?: return
        when (v.toggleAskMic()) {
            MicOutcome.NEEDS_PERMISSION -> env.actions.requestMicrophone()
            MicOutcome.SERVICE_REFUSED -> announce(t("n.voice.notStarted"))
            MicOutcome.NO_MICROPHONE -> announce(t("n.voice.noMic"))
            MicOutcome.LIVE_BUSY -> announce(t("n.live.busy"))
            MicOutcome.STARTED, MicOutcome.STOPPED, MicOutcome.LANGUAGE_UNAVAILABLE -> Unit // the voice listener says the rest
        }
    }

    /** The result of the system's microphone question. */
    fun onMicrophoneResult(granted: Boolean) {
        announce(t(if (granted) "n.voice.granted" else "n.voice.denied"))
    }

    /** The switch of the voice section: keeps the microphone service ready, or turns it off. */
    fun switchVoiceReady(on: Boolean) {
        val v = env.voice ?: return
        if (on && !v.microphoneGranted()) { env.actions.requestMicrophone(); return }
        val ok = v.setReady(on)
        voiceReady = if (ok) on else v.isReady
        if (on && !ok) announce(t("n.voice.notStarted"))
    }

    // ----- screenshots and recordings (A12) -----

    val captureAvailable: Boolean get() = env.capture != null

    var capturePhase: RecordPhase by mutableStateOf(RecordPhase.IDLE)
        private set

    /** What the person has made and not yet dealt with: a screenshot or a recording. */
    var capturePending: CaptureKind? by mutableStateOf(null)
        private set

    private val captureUi = CaptureUi {
        val c = env.capture ?: return@CaptureUi
        capturePhase = c.phase
        capturePending = c.pending()?.kind
    }

    /** A record button of a screen. The [RecordRequest] only a touch can make (A12); Android's own dialog then asks, every time. */
    fun record(r: RecordRequest) {
        val c = env.capture ?: return
        if (!c.record(r)) announce(t("n.capture.failed"))
    }

    fun stopRecording() { env.capture?.stopRecording() }

    fun shareCapture() { env.capture?.share() }

    fun deleteCapture() { env.capture?.delete() }

    private val voiceUi = object : VoiceUi {
        override fun listening(on: Boolean) { this@AppController.listening = on }
        override fun partial(text: String) { askText = text.take(ASK_MAX) }
        override fun unavailable(tag: String, availability: Availability) {
            // UNSUPPORTED: this phone has no on-device recogniser at all (every phone before Android 13, and some after), so "install the language" would
            // be advice nobody can follow. The way there is the network recogniser's switch, or typing.
            announce(
                when {
                    availability != Availability.UNSUPPORTED -> t("n.voice.langUnavailable", "name" to tag)
                    settings.networkRecognizer -> t("n.voice.noRecognizer")
                    else -> t("n.voice.unsupported")
                },
            )
        }
        override fun failed(error: SpeechError) {
            announce(t(if (error == SpeechError.DENIED) "n.voice.denied" else "n.voice.error"))
        }
    }

    private val runListener = object : RunListener {
        override fun running(on: Boolean) { markRunning(on) }
        override fun answer(text: String) { showAnswer(text) }
        // What the agent says (the numbers are on, there is no such number, a model's plain reply) is shown too, not only spoken: with spoken replies off it would be lost.
        override fun say(text: String) { if (text.isNotBlank()) showAnswer(text) }
        override fun error(message: String) { announce(t("n.run.failed")) }
        override fun blocked(b: Blocked) { blocked = BlockedInfo(b.reason, b.app) }
    }

    private val hosted by lazy { HostedHttp.client() }
    private val lan by lazy { LanHttpClient() }

    /** The model of the provider the person chose, with the key that is in memory. Null without consent or with a provider that cannot be reached. */
    private fun buildModel(): ModelStream? {
        val s = settings
        // The person's own switch for the on-device model (A15). When it is on and the model cannot be given, there is no model at all: never a quiet fall back to a hosted one.
        if (s.useOffline && env.offline?.visible == true) return env.offline.modelStream()
        if (s.provider == ProviderId.DEMO || !s.hasConsent()) return null
        return try { ModelStreams.create(s.providerConfig(keyFor(s.provider)), s.consented, hosted, lan) } catch (_: ProviderException) { null }
    }

    // ----- realtime voice (A14, spec 4.9) -----

    val liveAvailable: Boolean get() = env.realtime != null

    /** Whether the model may operate the phone in this build: the `full` flavor. The `play` flavor converses and explains only (7.7). */
    val liveCanAct: Boolean get() = env.realtime?.canAct == true

    /** A live conversation is on (or starting). */
    var liveOn: Boolean by mutableStateOf(false)
        private set

    /** How the last conversation ended, as one line. Empty before the first. */
    var liveNote: String by mutableStateOf("")
        private set

    val realtimeProviders: List<dev.updraft.core.realtime.RealtimeSpec> get() = dev.updraft.core.realtime.RealtimeCatalog.all

    /** The provider of the live conversation, or "" for none. A change ends a conversation that is on. */
    fun setRealtimeProvider(id: String) {
        val p = dev.updraft.core.realtime.RealtimeProviderId.of(id)?.id ?: ""
        if (p != settings.realtimeProvider) commitSettings(settings.copy(realtimeProvider = p))
    }

    val hasRealtimeConsent: Boolean
        get() = settings.realtime()?.let { dev.updraft.core.realtime.RealtimeConsent.isGiven(settings.consented, it) } == true

    /** The words of the consent sheet: the provider's host, and that the microphone and the screen text stream to it. Null while no provider is chosen. */
    fun realtimeConsentCopy(): String? = settings.realtime()?.let { dev.updraft.core.realtime.RealtimeConsent.copy(it) }

    /** "I understand, continue" on the sheet: consent for this provider's host, apart from the text provider's. */
    fun grantRealtimeConsent() {
        val p = settings.realtime() ?: return
        commitSettings(settings.copy(consented = settings.consented + (dev.updraft.core.realtime.RealtimeConsent.key(p) to dev.updraft.core.realtime.RealtimeConsent.hostOf(p))))
    }

    fun revokeRealtimeConsent() {
        val p = settings.realtime() ?: return
        commitSettings(settings.copy(consented = settings.consented - dev.updraft.core.realtime.RealtimeConsent.key(p)))
    }

    /** The "Talk live" button: a touch in Updraft's own screen. What stops it from starting is said, and where the person can fix it is opened. */
    fun talkLive() {
        val r = env.realtime ?: return
        liveNote = ""
        when (r.talk()) {
            TalkOutcome.NO_PROVIDER, TalkOutcome.NEEDS_CONSENT -> { announce(t("n.live.needSetup")); navigate(Dest.Realtime) }
            TalkOutcome.NEEDS_KEY -> { announce(t("n.live.needKey")); navigate(Dest.Realtime) }
            TalkOutcome.NEEDS_PERMISSION -> env.actions.requestMicrophone()
            TalkOutcome.SERVICE_REFUSED -> announce(t("n.voice.notStarted"))
            TalkOutcome.VOICE_BUSY -> announce(t("n.live.busy"))
            TalkOutcome.NO_MICROPHONE -> announce(t("n.voice.noMic"))
            TalkOutcome.FAILED -> announce(t("n.live.failed"))
            TalkOutcome.STARTED, TalkOutcome.STARTING, TalkOutcome.ALREADY_RUNNING -> Unit // the listener says the rest
        }
    }

    /** The End button of a live conversation. */
    fun endLive() { env.realtime?.end() }

    private val liveUi = object : LiveUi {
        override fun live(on: Boolean) { liveOn = on }
        override fun ended(reason: dev.updraft.core.realtime.EndReason, message: String) { liveNote = t("n.live.end.${reason.name}") }
        override fun failed(outcome: TalkOutcome) { announce(t(if (outcome == TalkOutcome.SERVICE_REFUSED) "n.voice.notStarted" else "n.live.failed")) }
    }

    // ----- the on-device model (A15, spec 4.15): hidden unless a runtime and a pinned model exist -----

    val offlineVisible: Boolean get() = env.offline?.visible == true

    var offlinePacks: List<PackView> by mutableStateOf(emptyList())
        private set

    var offlineRole: dev.updraft.core.offline.OfflineRole by mutableStateOf(dev.updraft.core.offline.OfflineRole.NONE)
        private set

    /** "", `download`, `evaluate`: what is running now. */
    var offlineBusy: String by mutableStateOf("")
        private set

    /** One line: progress while it runs, the result after. */
    var offlineNote: String by mutableStateOf("")
        private set

    fun refreshOffline() {
        val o = env.offline ?: return
        if (!o.visible) return
        scope.launch {
            offlinePacks = o.packs()
            offlineRole = o.role()
        }
    }

    /** The Download button: the [dev.updraft.core.offline.DownloadRequest] a tap made. The address, the size and the hash come from the pinned manifest. */
    fun downloadPack(r: dev.updraft.core.offline.DownloadRequest) {
        val o = env.offline ?: return
        if (!o.visible || offlineBusy.isNotEmpty()) return
        offlineBusy = "download"
        offlineNote = ""
        scope.launch {
            try {
                val res = o.download(r) { done, total -> offlineNote = t("n.offline.progress", "done" to (done / 1_000_000), "total" to (total / 1_000_000)) }
                offlineNote = when (res) {
                    is dev.updraft.core.offline.InstallResult.Installed -> t("n.offline.installed")
                    is dev.updraft.core.offline.InstallResult.Refused -> t("n.offline.refused.${res.why.name}")
                }
            } finally {
                offlineBusy = ""
                offlinePacks = o.packs()
                offlineRole = o.role()
            }
        }
    }

    fun deletePack(packId: String) {
        val o = env.offline ?: return
        if (offlineBusy.isNotEmpty()) return
        scope.launch {
            o.delete(packId)
            if (settings.useOffline && o.role() == dev.updraft.core.offline.OfflineRole.NONE) commitSettings(settings.copy(useOffline = false))
            offlineNote = t("n.offline.deleted")
            offlinePacks = o.packs()
            offlineRole = o.role()
        }
    }

    /** "Run the evaluation": the 40 tasks on this phone. The model is a planner only if at least 32 pass. */
    fun evaluateOffline() {
        val o = env.offline ?: return
        if (!o.visible || offlineBusy.isNotEmpty()) return
        offlineBusy = "evaluate"
        offlineNote = ""
        scope.launch {
            try {
                val r = o.evaluate { done, total -> offlineNote = t("n.offline.evalProgress", "done" to done, "total" to total) }
                offlineNote = if (r == null) t("n.offline.evalCannot") else t(if (r.gatePassed) "n.offline.evalPassed" else "n.offline.evalFailed", "passed" to r.passed, "total" to r.total)
            } finally {
                offlineBusy = ""
                offlinePacks = o.packs()
                offlineRole = o.role()
            }
        }
    }

    /** The switch "Use the on-device model": exists only with a model in a role; a helper only, until the evaluation passed. */
    fun setUseOffline(on: Boolean) {
        val o = env.offline ?: return
        if (!o.visible) return
        if (!on) { commitSettings(settings.copy(useOffline = false)); return }
        scope.launch {
            if (o.role() == dev.updraft.core.offline.OfflineRole.NONE) return@launch
            (o as? dev.updraft.android.offline.OfflineHost)?.prepare()
            commitSettings(settings.copy(useOffline = true))
        }
    }

    init {
        env.realtime?.setListener(liveUi)
        env.realtime?.setKeySource { id -> ProviderId.of(id.id)?.let(::keyFor).orEmpty() }
        liveOn = env.realtime?.active == true
        env.voice?.setListener(voiceUi)
        env.capture?.setListener(captureUi)
        voiceReady = env.voice?.isReady == true
        env.runEvents?.add(runListener)
        env.onModelSource { buildModel() }
    }

    /** The screen is gone: the container no longer calls into this controller. */
    fun close() {
        env.realtime?.setListener(null)
        env.realtime?.setKeySource(null)
        env.voice?.setListener(null)
        env.capture?.setListener(null)
        env.runEvents?.remove(runListener)
    }

    // ----- the Blocked card (D5, D6) -----

    fun showBlockedApp(pkg: String) {
        blocked = BlockedInfo(t("blocked.perm.app", "app" to name(pkg)), pkg)
    }

    fun showBlockedCap(pkg: String, cap: Cap) {
        blocked = BlockedInfo(t("blocked.perm.cap", "app" to name(pkg), "cap" to Caps.label(cap)), pkg)
    }

    /** The one button of the card. It opens the panel at the app; it grants nothing. */
    fun openBlocked() {
        val app = blocked?.app
        blocked = null
        navigate(Dest.Apps(app))
    }

    fun dismissBlocked() {
        blocked = null
    }

    // ----- helpers for screens -----

    fun appCategory(pkg: String): AppCategory = registry.category(pkg)

    fun recentActivity(app: String? = null, limit: Int = 50): List<AuditEntry> = env.audit.list(app, limit)

    fun clearActivity() {
        env.audit.clear()
        announce(t("apps.activity.empty"))
    }

    /** Counts and facts for the diagnostics screen. No key, no task text, no app names. */
    fun diagnostics(version: String, flavor: String): List<Pair<String, String>> = listOf(
        "app" to "$version ${env.buildLabel}".trim(),
        "flavor" to flavor,
        "android" to "API ${env.system.sdkInt}",
        "device" to env.system.deviceModel,
        "language" to localeTag,
        "direction" to if (rtl) "rtl" else "ltr",
        "theme" to settings.theme,
        "provider" to settings.provider.id,
        "mode" to settings.mode.id,
        "askLevel" to settings.askLevel.id,
        "keysInMemory" to sessionKeys.size.toString(),
        "vault" to (if (settings.rememberKeys) vaultBacking.id else "off"),
        "keyLock" to if (settings.requireUnlock) "on" else "off",
        "control" to if (accessibilityOn) "on" else "off",
        "microphone" to if (env.system.microphoneGranted()) "granted" else "not granted",
        "voiceLang" to dev.updraft.core.voice.speechTag(settings.speechLang, settings.uiLocale, env.deviceLanguages().firstOrNull() ?: ""),
        "voiceEngine" to if (settings.networkRecognizer) "on-device, network if needed" else "on-device",
        "appsFound" to registry.apps.size.toString(),
        "appsEnabled" to policy.enabledIds(permissions).size.toString(),
        "disclosure" to if (hasDisclosureConsent) "v$DISCLOSURE_VERSION" else "not agreed",
        "activityEntries" to env.audit.list(limit = 1000).size.toString(),
    ) + (env.safetySummary?.let { listOf("safety" to it()) } ?: emptyList()) + env.voicePerf().map { (stage, text) -> "perf.$stage" to text }

    companion object {
        const val REVOKE_WINDOW_MS = 4000L
        const val ASK_MAX = 2000
    }
}

/** Unicode isolates around text from another app, so that its direction cannot reorder the sentence it sits in. */
fun isolate(s: String): String = "\u2068$s\u2069"
