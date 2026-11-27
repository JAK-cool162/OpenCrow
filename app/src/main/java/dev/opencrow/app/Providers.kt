package dev.opencrow.app

import android.content.Context
import dev.opencrow.agent.DeepSeekModels
import dev.opencrow.cost.DeepSeekPricing
import dev.opencrow.cost.PriceTable
import dev.opencrow.cost.Pricer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A provider people can add with one tap. All speak the OpenAI-compatible chat API. */
data class ProviderPreset(val id: String, val name: String, val baseUrl: String, val keyHint: String, val note: String = "")

val PROVIDER_PRESETS = listOf(
    ProviderPreset("openai", "OpenAI", "https://api.openai.com/v1", "sk-…"),
    ProviderPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "sk-or-…", "Hundreds of models through one key"),
    ProviderPreset("anthropic", "Anthropic", "https://api.anthropic.com/v1", "sk-ant-…", "Claude, through its OpenAI-compatible API"),
    ProviderPreset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "AIza…"),
    ProviderPreset("groq", "Groq", "https://api.groq.com/openai/v1", "gsk_…", "Very fast open models"),
    ProviderPreset("mistral", "Mistral", "https://api.mistral.ai/v1", "…"),
    ProviderPreset("xai", "xAI", "https://api.x.ai/v1", "xai-…"),
    ProviderPreset("moonshot", "Moonshot (Kimi)", "https://api.moonshot.ai/v1", "sk-…"),
    ProviderPreset("qwen", "Qwen (Alibaba)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "sk-…"),
    ProviderPreset("together", "Together AI", "https://api.together.xyz/v1", "…"),
    ProviderPreset("ollama", "Ollama / LM Studio", "http://192.168.1.10:11434/v1", "(none)", "A model server on your network; set its address"),
)

/** One configured provider. Its key lives encrypted in [KeyVault] under "provider:<id>". */
data class ProviderEntry(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<String> = emptyList(),
    /** USD per 1M tokens per model: cached input, input, output. Unset means the spending limit can't count it. */
    val prices: Map<String, PriceTable> = emptyMap(),
)

/** Saves providers as JSON in preferences. */
class ProviderStore(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("providers", Context.MODE_PRIVATE)

    fun load(): List<ProviderEntry> = runCatching {
        Json.parseToJsonElement(prefs.getString("list", "[]")!!).jsonArray.map { e ->
            val o = e.jsonObject
            ProviderEntry(
                id = o.str("id")!!, name = o.str("name") ?: o.str("id")!!, baseUrl = o.str("baseUrl")!!,
                models = o["models"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                prices = (o["prices"] as? JsonObject)?.mapValues { (_, v) ->
                    val p = v.jsonObject
                    PriceTable(p.num("hit"), p.num("miss"), p.num("out"))
                }.orEmpty(),
            )
        }
    }.getOrDefault(emptyList())

    fun save(list: List<ProviderEntry>) {
        val json = buildJsonArray {
            list.forEach { p ->
                add(buildJsonObject {
                    put("id", p.id); put("name", p.name); put("baseUrl", p.baseUrl)
                    put("models", JsonArray(p.models.map { JsonPrimitive(it) }))
                    put("prices", buildJsonObject {
                        p.prices.forEach { (m, t) ->
                            put(m, buildJsonObject { put("hit", t.inputCacheHitPerMillion); put("miss", t.inputCacheMissPerMillion); put("out", t.outputPerMillion) })
                        }
                    })
                })
            }
        }
        prefs.edit().putString("list", json.toString()).apply()
    }

    fun key(id: String): String? = KeyVault(ctx, "provider:$id").get()
    fun setKey(id: String, key: String?) = KeyVault(ctx, "provider:$id").set(key)

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.num(k: String) = this[k]?.jsonPrimitive?.doubleOrNull ?: 0.0
}

/** Model ids: DeepSeek models are plain ("deepseek-flash"); others are "providerId|model". */
object ModelIds {
    fun provider(id: String): String? = id.substringBefore('|', "").ifEmpty { null }
    fun name(id: String): String = id.substringAfter('|')
    fun isDeepSeek(id: String) = provider(id) == null
    fun of(provider: String, model: String) = "$provider|$model"

    fun label(id: String, providers: List<ProviderEntry>): String = when (id) {
        DeepSeekPricing.FLASH -> "DeepSeek Flash"
        DeepSeekPricing.PRO -> "DeepSeek V4 Pro"
        else -> provider(id)?.let { p -> name(id).substringAfterLast('/') + " · " + (providers.firstOrNull { it.id == p }?.name ?: p) } ?: id
    }

    /** Short label for the composer chip. */
    fun short(id: String): String = when (id) {
        DeepSeekPricing.FLASH -> "Flash"
        DeepSeekPricing.PRO -> "V4 Pro"
        else -> name(id).substringAfterLast('/').take(22)
    }
}

/** DeepSeek's built-in prices; for other providers, the prices the user entered (or zero if none). */
class AppPricer(private val providers: () -> List<ProviderEntry>) : Pricer {
    override fun price(model: String, at: java.time.Instant): PriceTable {
        val p = ModelIds.provider(model) ?: return DeepSeekPricing.price(model, at)
        return providers().firstOrNull { it.id == p }?.prices?.get(ModelIds.name(model)) ?: PriceTable(0.0, 0.0, 0.0)
    }

    fun hasPrices(model: String) = ModelIds.isDeepSeek(model) ||
        providers().firstOrNull { it.id == ModelIds.provider(model) }?.prices?.containsKey(ModelIds.name(model)) == true
}

/** Lists a provider's models through its /models endpoint (same shape as DeepSeek's). */
fun fetchModels(baseUrl: String, key: String): List<String> = DeepSeekModels.list(key, baseUrl).sorted()
