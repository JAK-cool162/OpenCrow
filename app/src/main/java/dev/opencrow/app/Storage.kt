package dev.opencrow.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.opencrow.cost.DeepSeekPricing
import dev.opencrow.cost.Usage
import java.io.File
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets (DeepSeek API key, GitHub sign-in token) encrypted with a hardware-backed
 * Android Keystore key. Never stored in plain text.
 */
class KeyVault(context: Context, private val entry: String = KEY) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    fun get(): String? {
        val blob = prefs.getString(entry, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
            String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    fun set(value: String?) {
        if (value.isNullOrBlank()) { prefs.edit().remove(entry).apply(); return }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val blob = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        prefs.edit().putString(entry, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    companion object {
        const val GITHUB = "github_token"
        private const val KEY = "deepseek_api_key"
        private const val ALIAS = "opencrow_api_key"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}

/** DeepSeek's thinking levels in the order shown, with a one-line explanation each. */
object Thinking {
    class Level(val id: String, val label: String, val blurb: String)

    val levels = listOf(
        Level("off", "Off", "No thinking: cheapest and fastest, weaker on hard tasks."),
        Level("low", "Low", "Thinks briefly: fewer output tokens, cheaper."),
        Level("high", "High", "Thinks fully before acting: best results (DeepSeek's default)."),
        Level("max", "Max", "Thinks as long as it can: for the hardest problems, and the most output tokens."),
    )

    fun of(id: String): Level = levels.firstOrNull { it.id == id } ?: levels[2]
}

data class AppSettings(
    val model: String = DeepSeekPricing.FLASH,
    val limitUsd: Double = 1.0,
    val autoApproveShell: Boolean = false,
    val autoApproveWrites: Boolean = true,
    /** Let the agent reach /storage (phone storage, USB drives). Needs the all-files permission too. */
    val storageAccess: Boolean = false,
    /** Thinking level sent to DeepSeek, one of [Thinking.levels]. "high" is DeepSeek's default. */
    val thinking: String = "high",
    /** Never ask before any action (DSH's danger-full-access). */
    val fullAccess: Boolean = false,
    /** "system", "light", "dark" or "amoled" (pure black). */
    val theme: String = "system",
    /** Accent colour name, see [ACCENTS]. */
    val accent: String = "blue",
    /** Text size multiplier. */
    val textScale: Float = 1f,
    /** Auto router: pick [routerFast] or [routerSmart] per message. */
    val router: Boolean = false,
    val routerFast: String = DeepSeekPricing.FLASH,
    val routerSmart: String = DeepSeekPricing.PRO,
) {
    companion object {
        const val BASE_URL = "https://api.deepseek.com"

        /**
         * Client ID of the "OpenCrow" GitHub OAuth app (device flow enabled). Public, not a
         * secret. Empty until the app is registered; Sign in with GitHub stays unavailable then.
         */
        const val GITHUB_CLIENT_ID = ""
    }
}

class SettingsStore(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        model = p.getString("model", null) ?: AppSettings().model,
        limitUsd = p.getFloat("limitUsd", 1f).toDouble(),
        autoApproveShell = p.getBoolean("autoApproveShell", false),
        autoApproveWrites = p.getBoolean("autoApproveWrites", true),
        storageAccess = p.getBoolean("storageAccess", false),
        thinking = p.getString("thinking", null) ?: "high",
        fullAccess = p.getBoolean("fullAccess", false),
        theme = p.getString("theme", null) ?: "system",
        accent = p.getString("accent", null) ?: "blue",
        textScale = p.getFloat("textScale", 1f),
        router = p.getBoolean("router", false),
        routerFast = p.getString("routerFast", null) ?: DeepSeekPricing.FLASH,
        routerSmart = p.getString("routerSmart", null) ?: DeepSeekPricing.PRO,
    )

    fun save(s: AppSettings) = p.edit()
        .putString("model", s.model)
        .putFloat("limitUsd", s.limitUsd.toFloat())
        .putBoolean("autoApproveShell", s.autoApproveShell).putBoolean("autoApproveWrites", s.autoApproveWrites)
        .putBoolean("storageAccess", s.storageAccess)
        .putString("thinking", s.thinking)
        .putBoolean("fullAccess", s.fullAccess)
        .putString("theme", s.theme).putString("accent", s.accent).putFloat("textScale", s.textScale)
        .putBoolean("router", s.router).putString("routerFast", s.routerFast).putString("routerSmart", s.routerSmart)
        .apply()
}

data class UsageEntry(
    val sessionId: String,
    val usage: Usage,
    val model: String,
    val at: Instant,
    /** DeepSeek's response id; lets duplicates be dropped and lines matched to the dashboard. */
    val requestId: String? = null,
)

/**
 * Every request's token usage, one CSV line each:
 * `sessionId,hit,miss,output,model,epochSeconds[,requestId]`.
 * The provider's raw usage objects go to a separate `*-raw.jsonl` file for checking.
 */
class UsageLog(private val file: File) {
    private val raw = File(file.parentFile, file.nameWithoutExtension + "-raw.jsonl")

    fun load(): List<UsageEntry> {
        if (!file.exists()) return emptyList()
        val seen = HashSet<String>()
        return file.readLines().mapNotNull { line ->
            val p = line.split(',')
            if (p.size != 6 && p.size != 7) return@mapNotNull null
            val e = runCatching {
                UsageEntry(p[0], Usage(p[1].toLong(), p[2].toLong(), p[3].toLong()), p[4], Instant.ofEpochSecond(p[5].toLong()), p.getOrNull(6)?.ifBlank { null })
            }.getOrNull() ?: return@mapNotNull null
            if (e.requestId != null && !seen.add(e.requestId)) null else e
        }
    }

    fun append(e: UsageEntry, rawUsage: String?) {
        file.appendText(
            "${e.sessionId},${e.usage.cacheHitTokens},${e.usage.cacheMissTokens},${e.usage.outputTokens},${e.model},${e.at.epochSecond},${e.requestId.orEmpty()}\n",
        )
        if (rawUsage != null) runCatching {
            raw.appendText("{\"t\":${e.at.epochSecond},\"id\":\"${e.requestId.orEmpty()}\",\"usage\":$rawUsage}\n")
        }
    }

    /** Raw usage JSON keyed by request id. */
    fun rawById(): Map<String, String> = if (!raw.exists()) emptyMap() else raw.readLines().mapNotNull { line ->
        val id = Regex("\"id\":\"([^\"]*)\"").find(line)?.groupValues?.get(1)?.ifBlank { null } ?: return@mapNotNull null
        id to line.substringAfter("\"usage\":").removeSuffix("}")
    }.toMap()

    fun clear() { file.delete(); raw.delete() }
}

/** Accent colours offered in Settings > Theme. */
val ACCENTS = linkedMapOf(
    "blue" to 0xFF4176E6, "violet" to 0xFF7C5CFF, "green" to 0xFF22A55E,
    "orange" to 0xFFF28C52, "pink" to 0xFFE0559A, "teal" to 0xFF14A3A3,
)
