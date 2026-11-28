package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * "Sign in with GitHub" for a phone app, using GitHub's OAuth device flow:
 * the app shows a short code, the user enters it at github.com/login/device and
 * approves, and the app receives a token. Needs only the OAuth app's public client ID.
 */
class GitHubAuth(
    private val clientId: String,
    private val webBase: String = "https://github.com",
    private val apiBase: String = "https://api.github.com",
) {
    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val intervalSec: Int, val expiresInSec: Int)

    sealed interface Poll {
        /** [refreshToken] and [expiresInSec] come only with expiring tokens (GitHub Apps). */
        data class Token(val accessToken: String, val refreshToken: String? = null, val expiresInSec: Int? = null) : Poll
        data object Pending : Poll
        /** GitHub asks to poll less often; wait this many seconds more. */
        data class SlowDown(val addSeconds: Int) : Poll
        data class Failed(val reason: String) : Poll
    }

    /** Step 1: get a code to show the user. Scopes: repositories and workflows. */
    fun start(scope: String = "repo workflow"): DeviceCode {
        val json = post("$webBase/login/device/code", mapOf("client_id" to clientId, "scope" to scope))
        json.err()?.let { throw IllegalStateException(it) }
        return DeviceCode(
            deviceCode = json.str("device_code")!!,
            userCode = json.str("user_code")!!,
            verificationUri = json.str("verification_uri") ?: "$webBase/login/device",
            intervalSec = json["interval"]?.jsonPrimitive?.intOrNull ?: 5,
            expiresInSec = json["expires_in"]?.jsonPrimitive?.intOrNull ?: 900,
        )
    }

    /** Step 2: ask once whether the user has approved. Call every [DeviceCode.intervalSec] seconds. */
    fun poll(code: DeviceCode): Poll {
        val json = post(
            "$webBase/login/oauth/access_token",
            mapOf("client_id" to clientId, "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"),
        )
        json.str("access_token")?.let { return Poll.Token(it, json.str("refresh_token"), json["expires_in"]?.jsonPrimitive?.intOrNull) }
        return when (json.str("error")) {
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown(json["interval"]?.jsonPrimitive?.intOrNull?.minus(code.intervalSec)?.coerceAtLeast(5) ?: 5)
            "expired_token" -> Poll.Failed("The code expired. Start again.")
            "access_denied" -> Poll.Failed("Sign-in was cancelled on GitHub.")
            "device_flow_disabled" -> Poll.Failed("Device sign-in isn't enabled for this GitHub app.")
            else -> Poll.Failed(json.err() ?: "Unexpected answer from GitHub.")
        }
    }

    /**
     * Swaps a refresh token for a new access token (GitHub App tokens last 8 hours). Returns the
     * new token, or null if GitHub refuses (then the user signs in again).
     */
    fun refresh(refreshToken: String): Poll.Token? = runCatching {
        val json = post("$webBase/login/oauth/access_token", mapOf("client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refreshToken))
        json.str("access_token")?.let { Poll.Token(it, json.str("refresh_token"), json["expires_in"]?.jsonPrimitive?.intOrNull) }
    }.getOrNull()

    /** The signed-in account's login name, or null if the token doesn't work. */
    fun login(token: String): String? {
        val conn = (URL("$apiBase/user").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "OpenCrow")
        }
        return try {
            if (conn.responseCode != 200) null
            else AgentJson.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonObject.str("login")
        } finally {
            conn.disconnect()
        }
    }

    private fun post(url: String, form: Map<String, String>): JsonObject {
        val body = form.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }.toByteArray()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("User-Agent", "OpenCrow")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return runCatching { AgentJson.parseToJsonElement(text).jsonObject }
                .getOrElse { throw IllegalStateException("GitHub answered HTTP ${conn.responseCode}") }
        } finally {
            conn.disconnect()
        }
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.err() = str("error_description") ?: str("error")
}
