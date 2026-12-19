package dev.updraft.core.provider

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Thrown by every provider path. The message is built from our own words and a redacted server detail; it never has a cause. */
class ProviderException(message: String) : Exception(message, null)

/** The request and stream shape a provider speaks. */
enum class Family { OPENAI_COMPAT, ANTHROPIC, GEMINI }

/** Provider ids as stored in settings (docs/NATIVE-APPS-SPEC.md 4.10). `ondevice` arrives in A15. */
enum class ProviderId(val id: String) {
    DEMO("demo"), OPENAI("openai"), ANTHROPIC("anthropic"), GEMINI("gemini"), OPENROUTER("openrouter"), DEEPSEEK("deepseek"),
    VERCEL("vercel"), AZURE("azure"), CUSTOM_HTTPS("custom-https"), LAN("lan"),
    ;

    companion object {
        fun of(id: String?): ProviderId? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One provider's fixed facts. [base] is null where the person types the address (azure, custom-https, lan) or there is no network
 * (demo). Bases and default models were read from the providers' own documentation on [Catalog.PINNED_ON] and are pinned here;
 * the owner re-picks defaults (checklist step 6).
 */
class ProviderSpec(
    val id: ProviderId,
    val label: String,
    val family: Family,
    val base: String?,
    val defaultModel: String,
    val needsKey: Boolean,
    val images: Boolean,
    val keyUrl: String? = null,
    /** Tokens field of the request: hosted OpenAI wants `max_completion_tokens`, the others `max_tokens`. */
    val completionTokensField: String = "max_tokens",
)

object Catalog {
    /** The day the bases and model ids below were read from the providers' documentation. */
    const val PINNED_ON = "2026-12-19"

    const val ANTHROPIC_VERSION = "2023-06-01"

    val all: List<ProviderSpec> = listOf(
        ProviderSpec(ProviderId.DEMO, "Demo (offline, no key)", Family.OPENAI_COMPAT, null, "scripted", false, true),
        // developers.openai.com/api/docs/models: gpt-6-luna is "our most efficient model for focused, high-volume tasks".
        ProviderSpec(ProviderId.OPENAI, "OpenAI", Family.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-6-luna", true, true, "https://platform.openai.com/api-keys", "max_completion_tokens"),
        // platform.claude.com/docs/en/about-claude/models/overview: Claude Haiku 5.5, API id claude-haiku-5-5.
        ProviderSpec(ProviderId.ANTHROPIC, "Anthropic", Family.ANTHROPIC, "https://api.anthropic.com/v1", "claude-haiku-5-5", true, true, "https://platform.claude.com/settings/keys"),
        // aistudio.google.com/docs/models: gemini-3.8-flash (Stable). REST: generativelanguage.googleapis.com/v1beta.
        ProviderSpec(ProviderId.GEMINI, "Google Gemini", Family.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-3.8-flash", true, true, "https://aistudio.google.com/apikey"),
        // openrouter.ai/docs/quickstart (base) and GET /api/v1/models (slug anthropic/claude-haiku-5.5 is listed).
        ProviderSpec(ProviderId.OPENROUTER, "OpenRouter", Family.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "anthropic/claude-haiku-5.5", true, true, "https://openrouter.ai/keys"),
        // api-docs.deepseek.com: base https://api.deepseek.com, model deepseek-flash. No image input is documented.
        ProviderSpec(ProviderId.DEEPSEEK, "DeepSeek", Family.OPENAI_COMPAT, "https://api.deepseek.com", "deepseek-flash", true, false, "https://platform.deepseek.com/api_keys"),
        // vercel.com/docs/ai-gateway/sdks-and-apis/openai-chat-completions: base https://ai-gateway.vercel.sh/v1, ids are provider/model.
        ProviderSpec(ProviderId.VERCEL, "Vercel AI Gateway", Family.OPENAI_COMPAT, "https://ai-gateway.vercel.sh/v1", "anthropic/claude-haiku-5.5", true, true, "https://vercel.com/docs/ai-gateway/authentication-and-byok"),
        // learn.microsoft.com Azure OpenAI v1 API: https://<resource>.openai.azure.com/openai/v1/, no api-version, `api-key` header.
        ProviderSpec(ProviderId.AZURE, "Azure OpenAI", Family.OPENAI_COMPAT, null, "", true, true, null, "max_completion_tokens"),
        ProviderSpec(ProviderId.CUSTOM_HTTPS, "Custom server (HTTPS)", Family.OPENAI_COMPAT, null, "", false, true),
        ProviderSpec(ProviderId.LAN, "Server on my network (not encrypted)", Family.OPENAI_COMPAT, null, "", false, true),
    )

    private val byId = all.associateBy { it.id }
    fun spec(id: ProviderId): ProviderSpec = byId.getValue(id)

    /** The providers that talk to a fixed HTTPS base the person cannot edit (I14). */
    val fixedBase: List<ProviderId> = all.filter { it.base != null }.map { it.id }
}

/** Which Azure host family the person's resource lives on. */
enum class AzureHost(val id: String, val suffix: String) {
    OPENAI("openai", "openai.azure.com"), SERVICES("services", "services.ai.azure.com"),
    ;

    companion object {
        fun of(id: String?): AzureHost? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Everything a request needs. The key is kept in memory only and never printed ([toString] names the provider alone).
 * [baseUrl] is what the person typed for `custom-https` and `lan`; for a fixed provider it must be empty or the fixed base.
 */
class ProviderConfig(
    val provider: ProviderId,
    val model: String = "",
    val key: String = "",
    val baseUrl: String = "",
    val azureResource: String = "",
    val azureHost: AzureHost = AzureHost.OPENAI,
    /** `lan` only: send [key] to the local server. Set after the second warning (spec 4.10), never by default. */
    val lanSendKey: Boolean = false,
) {
    override fun toString(): String = "ProviderConfig(${provider.id})"
}

/** Where a request goes. [host] is what consent is bound to. */
class Endpoint(val base: String, val host: String, val lan: Boolean)

/** The address rules of I14a. Every function throws [ProviderException] with a message that holds no key. */
object HostRules {
    private val AZURE_RESOURCE = Regex("^[a-z0-9-]{2,64}$")
    private val MODEL_ID = Regex("^[A-Za-z0-9._:/@~+-]{1,128}$")
    private val DEPLOYMENT = Regex("^[A-Za-z0-9._~-]{1,64}$")

    fun validAzureResource(name: String): Boolean = AZURE_RESOURCE.matches(name) && !name.startsWith("-") && !name.endsWith("-")

    fun validModel(provider: ProviderId, model: String): Boolean =
        if (provider == ProviderId.AZURE) DEPLOYMENT.matches(model) else MODEL_ID.matches(model)

    /** `host` or `host:port` of a URL, for the consent binding (the port only when it is not the scheme's default). */
    fun bindingOf(url: HttpUrl): String {
        val defaultPort = if (url.isHttps) 443 else 80
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        return if (url.port == defaultPort) host else "$host:${url.port}"
    }

    /** A typed HTTPS address: https only, no user name or password, no query, no fragment. */
    fun customHttps(typed: String): HttpUrl {
        val u = typed.trim().toHttpUrlOrNull() ?: throw ProviderException("That server address is not a valid web address.")
        if (!u.isHttps) throw ProviderException("Only an address that starts with https:// is allowed here.")
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) throw ProviderException("The address must not contain a user name or password.")
        if (u.query != null || u.fragment != null) throw ProviderException("The address must not contain a query or a fragment.")
        return u
    }

    /** Resolves what a request goes to, or throws. This is the only place a base address is decided. */
    fun resolve(cfg: ProviderConfig): Endpoint {
        val spec = Catalog.spec(cfg.provider)
        if (cfg.key.isNotEmpty() && cfg.key.length < MIN_KEY_CHARS) throw ProviderException("The key is too short to be an API key.")
        val typed = cfg.baseUrl.trim().trimEnd('/')
        return when (cfg.provider) {
            ProviderId.DEMO -> throw ProviderException("The demo provider has no network address.")
            ProviderId.AZURE -> {
                if (typed.isNotEmpty()) throw ProviderException("The Azure address is built from the resource name; it cannot be typed.")
                if (!validAzureResource(cfg.azureResource)) throw ProviderException("The Azure resource name may hold only a-z, 0-9 and -, 2 to 64 characters.")
                val host = "${cfg.azureResource}.${cfg.azureHost.suffix}"
                Endpoint("https://$host/openai/v1", host, false)
            }
            ProviderId.CUSTOM_HTTPS -> {
                val u = customHttps(typed)
                Endpoint(u.toString().trimEnd('/'), bindingOf(u), false)
            }
            ProviderId.LAN -> {
                val t = LanTarget.parse(typed)
                Endpoint(typed, t.binding, true)
            }
            else -> {
                val fixed = spec.base!!
                if (typed.isNotEmpty() && typed != fixed) throw ProviderException("This provider's address cannot be changed.")
                Endpoint(fixed, requireNotNull(fixed.toHttpUrlOrNull()).host, false)
            }
        }
    }

    const val MIN_KEY_CHARS = 8
}
