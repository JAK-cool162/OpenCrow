package dev.opencrow.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.opencrow.cost.PriceTable
import dev.opencrow.cost.Usage
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API key encrypted with a hardware-backed Android Keystore key. Never stored in plain text. */
class KeyVault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    fun get(): String? {
        val blob = prefs.getString(KEY, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
            String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    fun set(value: String?) {
        if (value.isNullOrBlank()) { prefs.edit().remove(KEY).apply(); return }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val blob = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        prefs.edit().putString(KEY, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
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

    private companion object {
        const val KEY = "deepseek_api_key"
        const val ALIAS = "opencrow_api_key"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}

data class AppSettings(
    val model: String = "deepseek-chat",
    val baseUrl: String = "https://api.deepseek.com",
    /** USD per 1M tokens. 0 means "not set": costs then show as tokens only. */
    val priceHit: Double = 0.0,
    val priceMiss: Double = 0.0,
    val priceOut: Double = 0.0,
    val limitUsd: Double = 1.0,
    val autoApproveShell: Boolean = false,
    val autoApproveWrites: Boolean = true,
) {
    val pricesSet: Boolean get() = priceMiss > 0 || priceOut > 0
    val prices: PriceTable get() = PriceTable(priceHit, priceMiss, priceOut)
}

class SettingsStore(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        model = p.getString("model", null) ?: AppSettings().model,
        baseUrl = p.getString("baseUrl", null) ?: AppSettings().baseUrl,
        priceHit = p.getFloat("priceHit", 0f).toDouble(),
        priceMiss = p.getFloat("priceMiss", 0f).toDouble(),
        priceOut = p.getFloat("priceOut", 0f).toDouble(),
        limitUsd = p.getFloat("limitUsd", 1f).toDouble(),
        autoApproveShell = p.getBoolean("autoApproveShell", false),
        autoApproveWrites = p.getBoolean("autoApproveWrites", true),
    )

    fun save(s: AppSettings) = p.edit()
        .putString("model", s.model).putString("baseUrl", s.baseUrl)
        .putFloat("priceHit", s.priceHit.toFloat()).putFloat("priceMiss", s.priceMiss.toFloat())
        .putFloat("priceOut", s.priceOut.toFloat()).putFloat("limitUsd", s.limitUsd.toFloat())
        .putBoolean("autoApproveShell", s.autoApproveShell).putBoolean("autoApproveWrites", s.autoApproveWrites)
        .apply()
}

/** Every request's token usage, one CSV line each: `sessionId,hit,miss,output`. */
class UsageLog(private val file: File) {
    fun load(): List<Pair<String, Usage>> = if (!file.exists()) emptyList() else file.readLines().mapNotNull { line ->
        val p = line.split(',')
        if (p.size != 4) null else runCatching { p[0] to Usage(p[1].toLong(), p[2].toLong(), p[3].toLong()) }.getOrNull()
    }

    fun append(sessionId: String, u: Usage) =
        file.appendText("$sessionId,${u.cacheHitTokens},${u.cacheMissTokens},${u.outputTokens}\n")

    fun clear() { file.delete() }
}
