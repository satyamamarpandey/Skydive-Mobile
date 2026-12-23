package dev.updraft.android

import dev.updraft.android.data.AppScanner
import dev.updraft.android.data.Backing
import dev.updraft.android.data.DeviceCredential
import dev.updraft.android.data.KeyProvider
import dev.updraft.android.data.KeyVault
import dev.updraft.android.data.SealedVault
import dev.updraft.android.data.SystemActions
import dev.updraft.android.data.SystemStatus
import dev.updraft.android.data.TextStore
import dev.updraft.android.data.VaultLockedException
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Env
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.InstalledApp
import dev.updraft.core.policy.SensitiveRules
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope

class MemoryTextStore(var text: String? = null) : TextStore {
    var writes = 0
    override fun read(): String? = text
    override fun write(text: String) { this.text = text; writes++ }
    override fun delete() { text = null }
}

open class FakeAppScanner(var apps: List<InstalledApp>) : AppScanner {
    var scans = 0
    override suspend fun scan(): List<InstalledApp> { scans++; return apps }
}

class FakeCredential(var answer: Boolean = true) : DeviceCredential {
    val reasons = ArrayList<String>()
    override suspend fun verify(reason: String): Boolean { reasons.add(reason); return answer }
}

class FakeStatus(var accessibility: Boolean = false, var mic: Boolean = false) : SystemStatus {
    override fun accessibilityEnabled() = accessibility
    override fun microphoneGranted() = mic
    override val sdkInt: Int = 37
    override val deviceModel: String = "Test phone"
}

class RecordingActions : SystemActions {
    var accessibility = 0
    var appInfo = 0
    var microphone = 0
    override fun openAccessibilitySettings() { accessibility++ }
    override fun openAppInfo() { appInfo++ }
    override fun requestMicrophone() { microphone++ }
}

/** The voice of the process as a controller sees it. */
class FakeVoicePort(var granted: Boolean = true, var next: dev.updraft.android.model.MicOutcome = dev.updraft.android.model.MicOutcome.STARTED) : dev.updraft.android.model.VoicePort {
    var ui: dev.updraft.core.voice.VoiceUi? = null
    var toggles = 0
    var ready = false
    var readyCalls = ArrayList<Boolean>()
    override fun setListener(l: dev.updraft.core.voice.VoiceUi?) { ui = l }
    override fun microphoneGranted() = granted
    override var listening: Boolean = false
    override fun toggleAskMic(): dev.updraft.android.model.MicOutcome { toggles++; return next }
    override fun setReady(on: Boolean): Boolean { readyCalls.add(on); ready = on; return true }
    override val isReady: Boolean get() = ready
    var wake = false
    var wakeChanges = 0
    override val wakeAvailable: Boolean get() = wake
    override val wakePhrase: String get() = if (wake) "Hey Updraft" else ""
    override fun wakeChanged() { wakeChanges++ }
}

/** Screenshots and recordings as a controller sees them. */
class FakeCapturePort : dev.updraft.android.model.CapturePort {
    var ui: dev.updraft.android.model.CaptureUi? = null
    override var phase: dev.updraft.core.capture.RecordPhase = dev.updraft.core.capture.RecordPhase.IDLE
    var made: dev.updraft.core.capture.Capture? = null
    val requests = ArrayList<dev.updraft.core.capture.RecordRequest>()
    var accept = true
    var stops = 0
    var shares = 0
    var deletes = 0
    override fun setListener(l: dev.updraft.android.model.CaptureUi?) { ui = l }
    override fun pending(): dev.updraft.core.capture.Capture? = made
    override fun record(r: dev.updraft.core.capture.RecordRequest): Boolean { requests.add(r); return accept }
    override fun stopRecording() { stops++ }
    override fun share(): Boolean { shares++; return made != null }
    override fun delete() { deletes++; made = null }
}

/** A plain JVM AES-256-GCM key standing in for the Keystore. [locked] makes decryption ask for an unlock first. */
class JvmKeyProvider(private var key: SecretKey = newKey(), override val backing: Backing = Backing.TEE) : KeyProvider {
    var locked = false
    var destroyed = 0
    override fun encryptCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    override fun decryptCipher(iv: ByteArray): Cipher {
        if (locked) throw VaultLockedException()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
    }
    override fun destroy() { destroyed++; key = newKey() }
    companion object {
        fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
    }
}

class MemoryVault : KeyVault {
    var data: Map<String, String>? = null
    var wipes = 0
    var failSave = false
    override val backing: Backing = Backing.TEE
    override fun exists() = data != null
    override fun load(): Map<String, String> = data ?: emptyMap()
    override fun save(secrets: Map<String, String>) { if (failSave) throw dev.updraft.android.data.VaultException("no"); data = secrets }
    override fun wipe() { data = null; wipes++ }
}

/** Everything a controller needs, as fakes, with the references a test wants to look at. */
class Rig(
    apps: List<InstalledApp> = TestApps.all,
    scope: CoroutineScope,
    val settingsStore: MemoryTextStore = MemoryTextStore(),
    val deviceStore: MemoryTextStore = MemoryTextStore(),
    val credential: FakeCredential = FakeCredential(),
    val status: FakeStatus = FakeStatus(),
    val actions: RecordingActions = RecordingActions(),
    val scanner: FakeAppScanner = FakeAppScanner(apps),
    val vaults: Map<Boolean, KeyVault> = mapOf(false to MemoryVault(), true to MemoryVault()),
    modelPlannedDrive: Boolean = true,
    var now: Long = 1_700_000_000_000L,
    val stops: MutableList<String> = ArrayList(),
    /** What the controller told the service after each change (`Env.onWorld`). */
    val published: MutableList<Pair<dev.updraft.core.policy.DeviceRegistry, dev.updraft.core.policy.Permissions>> = ArrayList(),
    val handsFree: dev.updraft.core.confirm.HandsFreeSession? = null,
    val revokes: MutableList<String> = ArrayList(),
    val runs: MutableList<dev.updraft.core.agent.Utterance> = ArrayList(),
    var runStarts: Boolean = true,
    val voice: FakeVoicePort? = null,
    val capture: FakeCapturePort? = null,
    val runEvents: dev.updraft.android.service.RunEvents? = null,
    val modelSources: MutableList<() -> dev.updraft.core.provider.ModelStream?> = ArrayList(),
    val workflows: dev.updraft.core.workflow.WorkflowLibrary? = null,
    val workflowFiles: FakeWorkflowFiles? = null,
    var lastRun: dev.updraft.core.workflow.LastRun? = null,
    val workflowStarts: MutableList<Pair<dev.updraft.core.workflow.WorkflowStart, Boolean>> = ArrayList(),
    var workflowStarts_ok: Boolean = true,
    val forgets: MutableList<String> = ArrayList(),
    val realtime: dev.updraft.android.model.RealtimePort? = null,
    val offline: dev.updraft.android.model.OfflinePort? = null,
    safetySummary: (() -> String)? = null,
    val account: dev.updraft.android.model.AccountController? = null,
) {
    val auditStore = MemoryAuditStore()
    val audit = AuditLog(auditStore, 1000)
    val env = Env(
        ownPackage = TestApps.OWN, modelPlannedDrive = modelPlannedDrive, settingsStore = settingsStore, deviceStore = deviceStore, audit = audit,
        vaultFor = { vaults.getValue(it) }, scanner = scanner, credential = credential, system = status, actions = actions,
        rules = SensitiveRules.load(), clock = { now }, stopRun = { stops.add("stop") }, revokeAll = { revokes.add("revoke") }, handsFree = handsFree, onWorld = { r, p -> published.add(r to p) },
        startRun = { u -> runs.add(u); runStarts }, voice = voice, capture = capture, runEvents = runEvents, onModelSource = { modelSources.add(it) },
        workflows = workflows, workflowFiles = workflowFiles, startWorkflow = { w, dry -> workflowStarts.add(w to dry); workflowStarts_ok },
        lastRun = { lastRun }, forgetFollowUp = { forgets.add("forget") }, realtime = realtime, offline = offline, safetySummary = safetySummary, account = account,
    )
    val controller = AppController(env, scope)
}

/** The system's document pickers as a controller sees them: nothing happens until a test answers. */
class FakeWorkflowFiles : dev.updraft.android.model.WorkflowFilePort {
    val exports = ArrayList<Pair<String, String>>()
    var pendingImport: ((dev.updraft.core.workflow.WorkflowResult<String>?) -> Unit)? = null
    var imports = 0
    override fun export(suggestedName: String, text: String) { exports.add(suggestedName to text) }
    override fun import(onText: (dev.updraft.core.workflow.WorkflowResult<String>?) -> Unit) { imports++; pendingImport = onText }
    fun answer(r: dev.updraft.core.workflow.WorkflowResult<String>?) { pendingImport?.invoke(r); pendingImport = null }
}

object TestApps {
    const val OWN = "dev.updraft.android"
    val music = InstalledApp("com.example.music", "Music", AndroidCategory.AUDIO)
    val maps = InstalledApp("com.example.maps", "Maps", AndroidCategory.MAPS)
    val chat = InstalledApp("com.example.chat", "Chat", AndroidCategory.SOCIAL)
    val clock = InstalledApp("com.google.android.deskclock", "Clock")
    val bank = InstalledApp("com.bigbank.mobile", "Big Bank")
    val settings = InstalledApp("com.android.settings", "Settings")
    val installer = InstalledApp("com.android.packageinstaller", "Package installer")
    val self = InstalledApp(OWN, "Updraft")
    val all = listOf(music, maps, chat, clock, bank, settings, installer, self)
}

fun tempDir(): File = java.nio.file.Files.createTempDirectory("updraft-test").toFile().also { it.deleteOnExit() }
