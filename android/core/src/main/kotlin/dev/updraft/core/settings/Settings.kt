package dev.updraft.core.settings

import dev.updraft.core.gate.Mode
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.provider.AzureHost
import dev.updraft.core.provider.HostRules
import dev.updraft.core.provider.LanTarget
import dev.updraft.core.provider.ProviderConfig
import dev.updraft.core.provider.ProviderException
import dev.updraft.core.provider.ProviderId
import dev.updraft.core.voice.STABLE_MAX_MS
import dev.updraft.core.voice.STABLE_MIN_MS
import dev.updraft.core.voice.STABLE_MS
import dev.updraft.core.voice.validSpeechLang
import dev.updraft.core.wake.WakeLimits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** The schema of the native settings file ("native 1"). There is no migration from the PWA's schema 6 (spec 2.2). */
const val SETTINGS_SCHEMA = 1

val THEMES = listOf("auto", "dark", "light", "contrast")
val KNOWN_NOTICES = listOf("keys-remembered", "vault-unavailable")

/**
 * The revision of the meaning of the stored `mode`. Revision 1 is the `play` flavor's acting mode ("Do what I say", stored as `drive`) becoming that
 * flavor's default: a `play` file written before it (revision 0) holds `dry-run` only because that was the one default there was, so it moves to
 * the acting mode once; a file at revision 1 keeps whatever the person chose, Dry-run included. Only `play` writes the revision (`full` writes 0), so
 * `full` can tell a `drive` that `play` stored and never takes it for a choice of model-planned Drive.
 */
const val MODE_REV = 1

/**
 * How often the app asks before acting (docs/NATIVE-APPS-SPEC.md 6.3). The *Hands-free session* is not a setting: it is time-bound,
 * started by touch with the device credential and gone after a reboot, so it can never be stored or restored from a file.
 */
enum class AskLevel(val id: String) {
    EVERY_ACTION("every"), WHEN_IT_MATTERS("matters"),
    ;

    companion object {
        fun of(id: String?): AskLevel? = entries.firstOrNull { it.id == id }
    }
}

data class AzureSettings(val resource: String = "", val host: AzureHost = AzureHost.OPENAI)

/**
 * The native settings. No key is ever part of it (keys live in the Keystore vault, A6) and no permission either (the apps and
 * permissions panel stores its own file). Everything here is the person's own choice, made in Updraft's settings screen: no
 * intent, share, notification, workflow or model output may change it (D6, A14).
 */
data class Settings(
    val provider: ProviderId = ProviderId.DEMO,
    val models: Map<String, String> = emptyMap(),
    /** The typed addresses of `custom-https` and `lan`. */
    val baseUrls: Map<String, String> = emptyMap(),
    val azure: AzureSettings = AzureSettings(),
    /** Per provider, the host the person agreed to send requests to. A different host has no consent. */
    val consented: Map<String, String> = emptyMap(),
    /** The realtime voice provider (A14, 4.9): `""` (none), `openai` or `gemini`. Its consent is kept in [consented] under `realtime:<id>`, apart from the text provider's. */
    val realtimeProvider: String = "",
    /** Use the on-device model (A15) for what its role allows. Nothing happens unless the setting exists (a runtime and a verified pack) and the person switched it on. */
    val useOffline: Boolean = false,
    val mode: Mode = Mode.DRY_RUN,
    /** [MODE_REV] once the mode has been through the one migration of the `play` flavor; see [MODE_REV]. */
    val modeRev: Int = 0,
    val askLevel: AskLevel = AskLevel.WHEN_IT_MATTERS,
    val uiLocale: String = "",
    val speechLang: String = "",
    val theme: String = "auto",
    val speechRate: Double = 1.0,
    val stableMs: Int = STABLE_MS,
    /**
     * The real-time voice layer (docs/REALTIME-VOICE-SPEC.md): a sentence is cut into clauses, the safe ones run while it is still being spoken and the
     * rest waits for its end. Off is exactly the earlier behaviour (a whole early command, or the whole sentence at its end).
     */
    val streamVoice: Boolean = true,
    /** Tier B (owner decision): an `open` of a permitted, non-sensitive app that is named by exactly one app may run before the sentence ends, behind every condition of the spec. */
    val earlyOpen: Boolean = true,
    /** The optional 40 ms tone when a clause was taken before the sentence ended. Off by default: the haptic tick is the default cue. */
    val streamTone: Boolean = false,
    val speakReplies: Boolean = false,
    val screenToModel: Boolean = true,
    val networkRecognizer: Boolean = false,
    /** The wake word (4.7). Off by default, and the setting is not shown at all unless a verified model set is present (A11); a stored true without one does nothing. */
    val wakeWord: Boolean = false,
    /** The score that counts as a detection, 0.3 to 0.9 (default 0.5). */
    val wakeThreshold: Double = WakeLimits.DEFAULT_THRESHOLD,
    /** Listen for the wake word while the display is off or the phone is locked. Off by default (4.7). */
    val wakeScreenOff: Boolean = false,
    val lanSendKey: Boolean = false,
    val rememberKeys: Boolean = false,
    /** The optional lock of 7.4: saved keys are opened only after the device credential (a second Keystore key). */
    val requireUnlock: Boolean = false,
    /** The version of the prominent disclosure text the person agreed to (7.7); 0 = never. A changed text asks again. */
    val disclosureVersion: Int = 0,
    val onboarded: Boolean = false,
    val notices: List<String> = emptyList(),
) {
    /** The configuration a request needs, with the key from the vault (never from this file). */
    fun providerConfig(key: String = ""): ProviderConfig = ProviderConfig(
        provider = provider, model = models[provider.id] ?: "", key = key, baseUrl = baseUrls[provider.id] ?: "",
        azureResource = azure.resource, azureHost = azure.host, lanSendKey = lanSendKey,
    )

    /** The host consent for the current provider is bound to, or null when there is nothing to send to yet. */
    fun consentHost(): String? = try {
        if (provider == ProviderId.DEMO) null else HostRules.resolve(providerConfig()).host
    } catch (_: ProviderException) {
        null
    }

    /** The realtime provider the person chose, or null for none. */
    fun realtime(): dev.updraft.core.realtime.RealtimeProviderId? = dev.updraft.core.realtime.RealtimeProviderId.of(realtimeProvider)

    fun hasConsent(): Boolean = provider == ProviderId.DEMO || (consentHost()?.let { consented[provider.id] == it } ?: false)

    fun toJson(): JsonObject = buildJsonObject {
        put("schema", SETTINGS_SCHEMA)
        put("provider", provider.id)
        put("models", JsonObject(models.mapValues { JsonPrimitive(it.value) }))
        put("baseUrls", JsonObject(baseUrls.mapValues { JsonPrimitive(it.value) }))
        put("azure", buildJsonObject { put("resource", azure.resource); put("host", azure.host.id) })
        put("consented", JsonObject(consented.mapValues { JsonPrimitive(it.value) }))
        put("realtimeProvider", realtimeProvider)
        put("useOffline", useOffline)
        put("mode", mode.id)
        put("modeRev", modeRev)
        put("askLevel", askLevel.id)
        put("uiLocale", uiLocale)
        put("speechLang", speechLang)
        put("theme", theme)
        put("speechRate", speechRate)
        put("stableMs", stableMs)
        put("streamVoice", streamVoice)
        put("earlyOpen", earlyOpen)
        put("streamTone", streamTone)
        put("speakReplies", speakReplies)
        put("screenToModel", screenToModel)
        put("networkRecognizer", networkRecognizer)
        put("wakeWord", wakeWord)
        put("wakeThreshold", wakeThreshold)
        put("wakeScreenOff", wakeScreenOff)
        put("lanSendKey", lanSendKey)
        put("rememberKeys", rememberKeys)
        put("requireUnlock", requireUnlock)
        put("disclosureVersion", disclosureVersion)
        put("onboarded", onboarded)
        put("notices", buildJsonArray { notices.forEach { add(JsonPrimitive(it)) } })
    }
}

/** The result of reading the file. [newer]: a newer app wrote it, so it must be left alone (never overwritten). */
class LoadedSettings(val settings: Settings, val newer: Boolean, val migrated: Boolean = false)

object SettingsSanitizer {
    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    /**
     * The sanitiser: run on every load, whatever wrote the file (the ported rules of js/store.js `sanitize`).
     * Only string values survive; an unknown provider falls back to the offline demo; a stored address is only ever a valid
     * HTTPS address (custom) or a local-network address shape (lan); consent survives only for the exact host it was given for;
     * a key is never read.
     *
     * [modelPlannedDrive] is false in the `play` flavor (N6). There the stored `drive` is the acting mode "Do what I say" (the person's own commands act, a
     * model never does, 7.7), it is the default, and a file from before that existed (no [MODE_REV]) holding `dry-run` moves to it once.
     */
    fun sanitize(raw: JsonElement?, modelPlannedDrive: Boolean = true): Settings = sanitized(raw, modelPlannedDrive).first

    /** The settings of a fresh install of the flavor: Dry-run in `full`, the acting mode in `play`. */
    fun defaults(modelPlannedDrive: Boolean = true): Settings = if (modelPlannedDrive) Settings() else Settings(mode = Mode.DRIVE, modeRev = MODE_REV)

    private fun sanitized(raw: JsonElement?, modelPlannedDrive: Boolean): Pair<Settings, Boolean> {
        val o = raw.obj() ?: return defaults(modelPlannedDrive) to false
        val provider = ProviderId.of(o["provider"].str()) ?: ProviderId.DEMO
        val models = LinkedHashMap<String, String>()
        o["models"].obj()?.forEach { (k, v) ->
            val p = ProviderId.of(k)
            val m = v.str()
            if (p != null && p != ProviderId.DEMO && m != null && HostRules.validModel(p, m)) models[k] = m
        }
        val urls = LinkedHashMap<String, String>()
        o["baseUrls"].obj()?.forEach { (k, v) ->
            val u = v.str() ?: return@forEach
            try {
                when (ProviderId.of(k)) {
                    ProviderId.CUSTOM_HTTPS -> { HostRules.customHttps(u); urls[k] = u.trim().trimEnd('/') }
                    ProviderId.LAN -> { LanTarget.parse(u); urls[k] = u.trim().trimEnd('/') }
                    else -> Unit
                }
            } catch (_: ProviderException) {
                // a bad address is dropped, and with it the consent given for it
            }
        }
        val az = o["azure"].obj()
        val resource = az?.get("resource").str()?.takeIf { HostRules.validAzureResource(it) } ?: ""
        val azureHost = AzureHost.of(az?.get("host").str()) ?: AzureHost.OPENAI
        val rate = o["speechRate"].num()?.let { Math.min(2.0, Math.max(0.5, Math.round(it * 10) / 10.0)) } ?: 1.0
        val stable = o["stableMs"].num()?.let { Math.min(STABLE_MAX_MS.toDouble(), Math.max(STABLE_MIN_MS.toDouble(), Math.round(it).toDouble())).toInt() } ?: STABLE_MS
        val askRaw = o["askLevel"]
        val ask = if (askRaw == null) AskLevel.WHEN_IT_MATTERS else AskLevel.of(askRaw.str()) ?: AskLevel.EVERY_ACTION // garbage fails closed
        val storedRev = o["modeRev"].num()?.let { if (it == Math.rint(it) && it >= 0 && it <= MODE_REV) it.toInt() else 0 } ?: 0
        val stored = Mode.of(o["mode"].str())
        // The two flavors share one application id and one file. A `drive` the `play` flavor wrote (it alone writes the revision) means "Do what I say"
        // and may be nothing more than that flavor's default: read by `full` it would be model-planned Drive that nobody chose, so there it is a dry run.
        val fromPlay = modelPlannedDrive && storedRev >= MODE_REV && stored == Mode.DRIVE
        val migrate = (!modelPlannedDrive && storedRev < MODE_REV && stored == Mode.DRY_RUN) || fromPlay
        val mode = when {
            fromPlay -> Mode.DRY_RUN
            modelPlannedDrive -> stored ?: Mode.DRY_RUN
            migrate -> Mode.DRIVE
            else -> stored ?: Mode.DRIVE
        }
        val base = Settings(
            provider = provider, models = models, baseUrls = urls, azure = AzureSettings(resource, azureHost), mode = mode,
            modeRev = if (modelPlannedDrive) 0 else MODE_REV, askLevel = ask,
            realtimeProvider = dev.updraft.core.realtime.RealtimeProviderId.of(o["realtimeProvider"].str())?.id ?: "",
            useOffline = o["useOffline"].bool() == true,
            uiLocale = o["uiLocale"].str()?.takeIf { it in Catalogs.SUPPORTED } ?: "",
            speechLang = validSpeechLang(o["speechLang"].str()),
            theme = o["theme"].str()?.takeIf { it in THEMES } ?: "auto",
            speechRate = rate, stableMs = stable,
            streamVoice = o["streamVoice"].bool() ?: true,
            earlyOpen = o["earlyOpen"].bool() ?: true,
            streamTone = o["streamTone"].bool() == true,
            speakReplies = o["speakReplies"].bool() == true,
            screenToModel = o["screenToModel"].bool() ?: true,
            networkRecognizer = o["networkRecognizer"].bool() == true,
            wakeWord = o["wakeWord"].bool() == true,
            wakeThreshold = o["wakeThreshold"].num()?.let { WakeLimits.clampThreshold(Math.round(it * 100) / 100.0) } ?: WakeLimits.DEFAULT_THRESHOLD,
            wakeScreenOff = o["wakeScreenOff"].bool() == true,
            lanSendKey = o["lanSendKey"].bool() == true,
            rememberKeys = o["rememberKeys"].bool() == true,
            requireUnlock = o["requireUnlock"].bool() == true,
            disclosureVersion = o["disclosureVersion"].num()?.let { if (it == Math.rint(it) && it >= 0 && it < 1000) it.toInt() else 0 } ?: 0,
            onboarded = o["onboarded"].bool() == true,
            notices = (o["notices"] as? JsonArray)?.mapNotNull { it.str() }?.filter { it in KNOWN_NOTICES }?.distinct() ?: emptyList(),
        )
        // Consent is bound to a host string: it survives only for the host the current configuration would send to.
        val consented = LinkedHashMap<String, String>()
        o["consented"].obj()?.forEach { (k, v) ->
            // Realtime consent (A14) is its own entry, bound to the provider's fixed host.
            if (k.startsWith("realtime:")) {
                val rp = dev.updraft.core.realtime.RealtimeProviderId.of(k.removePrefix("realtime:")) ?: return@forEach
                if (v.str() == dev.updraft.core.realtime.RealtimeConsent.hostOf(rp)) consented[k] = v.str()!!
                return@forEach
            }
            val p = ProviderId.of(k) ?: return@forEach
            val given = v.str() ?: return@forEach
            if (p == ProviderId.DEMO) return@forEach
            val host = try { HostRules.resolve(base.copy(provider = p).providerConfig()).host } catch (_: ProviderException) { null }
            if (host != null && host == given) consented[k] = given
        }
        return base.copy(consented = consented) to migrate
    }

    /** Reads the file's text. Anything unreadable is the defaults; a newer schema is the defaults and [LoadedSettings.newer]. */
    fun load(text: String?, modelPlannedDrive: Boolean = true): LoadedSettings {
        if (text.isNullOrBlank()) return LoadedSettings(defaults(modelPlannedDrive), false)
        val v = try { Json.parseToJsonElement(text) } catch (_: Exception) { return LoadedSettings(defaults(modelPlannedDrive), false) }
        val schema = (v as? JsonObject)?.get("schema").num()
        if (schema != null && schema > SETTINGS_SCHEMA) return LoadedSettings(defaults(modelPlannedDrive), true)
        val (settings, migrated) = sanitized(v, modelPlannedDrive)
        return LoadedSettings(settings, false, migrated)
    }

    /** The text to write, or null when [existing] was written by a newer app (never overwrite what a newer version wrote). */
    fun encode(settings: Settings, existing: String? = null): String? {
        if (existing != null && load(existing).newer) return null
        return settings.toJson().toString()
    }

}
