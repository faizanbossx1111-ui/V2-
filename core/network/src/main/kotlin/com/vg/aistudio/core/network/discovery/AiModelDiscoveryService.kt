package com.vg.aistudio.core.network.discovery

import com.vg.aistudio.core.network.model.AiModelInfo
import com.vg.aistudio.core.network.model.AiProviderType
import com.vg.aistudio.core.network.model.ModelSpeedTier
import com.vg.aistudio.core.network.model.ModelVerificationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

data class DiscoveryResult(
    val provider: AiProviderType,
    val models: List<AiModelInfo>,
    val latencyMs: Long,
    val httpCode: Int? = null,
    val error: String? = null
)

data class PingResult(
    val provider: AiProviderType,
    val reachable: Boolean,
    val latencyMs: Long,
    val httpCode: Int? = null,
    val diagnostic: String
)

/**
 * Dynamically discovers and verifies available models from any AI provider API.
 * Supports Gemini, Anthropic, OpenAI, Groq, DeepSeek, OpenRouter, Mistral, xAI,
 * and custom REST/WebSocket gateway endpoints with actionable error diagnostics.
 * Never logs or exposes raw API keys.
 */
@Singleton
class AiModelDiscoveryService @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private data class CachedList(val models: List<AiModelInfo>, val timestampMs: Long)
    private data class CooldownEntry(val untilMs: Long, val error: String, val httpCode: Int?)
    private val discoveryCache = java.util.concurrent.ConcurrentHashMap<AiProviderType, CachedList>()
    private val errorCooldown = java.util.concurrent.ConcurrentHashMap<AiProviderType, CooldownEntry>()
    private val cacheTtlMs = 10L * 60L * 1000L
    private val rateLimitCooldownMs = 20L * 1000L

    fun getCachedModels(provider: AiProviderType): List<AiModelInfo> {
        val entry = discoveryCache[provider] ?: return emptyList()
        return if (System.currentTimeMillis() - entry.timestampMs <= cacheTtlMs) entry.models else emptyList()
    }

    /**
     * Picks the healthiest live chat-capable model from a discovered list.
     * Filters out embedding/imagen/tts/aqa/audio-only models and optionally excludes failed IDs (e.g. after a 404).
     */
    fun pickBestChatModel(
        provider: AiProviderType,
        discovered: List<AiModelInfo>,
        preferenceHint: String = "auto",
        excludeIds: Set<String> = emptySet()
    ): String? {
        val lowerExclude = excludeIds.map { it.lowercase().removePrefix("models/") }.toSet()
        val candidates = discovered
            .filter { it.id.lowercase().removePrefix("models/") !in lowerExclude }
            .filter { model ->
                val l = model.id.lowercase()
                provider != AiProviderType.GEMINI || (
                    "gemini" in l &&
                        "embedding" !in l &&
                        "aqa" !in l &&
                        "imagen" !in l &&
                        "veo" !in l &&
                        "tts" !in l &&
                        "vision-only" !in l &&
                        "deprecated" !in l
                    )
            }
        if (candidates.isEmpty()) return null

        val pref = preferenceHint.lowercase()
        val wantPro = "pro" in pref || "neon" in pref || "carbon" in pref || "3.8" in pref
        val wantLive = "live" in pref
        val wantFast = "flash" in pref || "helium" in pref || "auto" in pref || "everyday" in pref

        return candidates.maxByOrNull { model ->
            val l = model.id.lowercase()
            var score = 0
            if (wantLive && "live" in l) score += 60
            if (wantPro && ("pro" in l || "reasoning" in model.capabilities)) score += 50
            if (wantFast && "flash" in l) score += 50
            if ("lite" in l) score -= 5
            if ("preview" in l || "exp" in l) score -= 10
            // Prefer newer major/minor versions deterministically
            val verMatch = Regex("gemini-(\\d+)\\.(\\d+)").find(l)
            if (verMatch != null) {
                score += verMatch.groupValues[1].toInt() * 15 + verMatch.groupValues[2].toInt() * 2
            }
            score
        }?.id
    }

    suspend fun getCachedOrDiscover(
        provider: AiProviderType,
        apiKey: String,
        customBaseUrl: String? = null,
        forceRefresh: Boolean = false
    ): List<AiModelInfo> {
        if (!forceRefresh) {
            val cached = getCachedModels(provider)
            if (cached.isNotEmpty()) return cached
        }
        val res = discoverModels(provider, apiKey, customBaseUrl)
        return res.models
    }

    /**
     * Validates API key format locally before making a network call.
     * Returns an actionable error message, or null when valid.
     */
    fun validateKeyFormat(provider: AiProviderType, apiKey: String): String? {
        val trimmed = apiKey.trim()
        if (provider == AiProviderType.LOCAL || provider == AiProviderType.CUSTOM) {
            return null
        }
        if (trimmed.isEmpty()) return "API key is required for ${provider.displayName}."
        if (trimmed.any { it.isWhitespace() }) return "API key contains whitespace — remove extra spaces/newlines."
        if (trimmed.length < 10) return "API key looks too short for ${provider.displayName}."
        return null
    }

    /**
     * Normalizes base URLs (handles missing trailing slashes and ws:// / wss:// gateway schemes for REST probes).
     */
    fun normalizeRestBaseUrl(rawUrl: String?, fallback: String): String {
        val candidate = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: fallback
        val httpNormalized = when {
            candidate.startsWith("wss://", ignoreCase = true) -> "https://" + candidate.substring(6)
            candidate.startsWith("ws://", ignoreCase = true) -> "http://" + candidate.substring(5)
            candidate.startsWith("http://", ignoreCase = true) || candidate.startsWith("https://", ignoreCase = true) -> candidate
            else -> "https://$candidate"
        }
        return if (httpNormalized.endsWith("/")) httpNormalized else "$httpNormalized/"
    }

    suspend fun pingEndpoint(
        provider: AiProviderType,
        apiKey: String,
        customBaseUrl: String? = null
    ): PingResult {
        val res = discoverModels(provider, apiKey, customBaseUrl)
        return if (res.error == null) {
            PingResult(
                provider = provider,
                reachable = true,
                latencyMs = res.latencyMs,
                httpCode = res.httpCode,
                diagnostic = "Healthy • ${res.models.size} models • ${res.latencyMs}ms"
            )
        } else {
            PingResult(
                provider = provider,
                reachable = false,
                latencyMs = res.latencyMs,
                httpCode = res.httpCode,
                diagnostic = res.error
            )
        }
    }

    suspend fun discoverModels(
        provider: AiProviderType,
        apiKey: String,
        customBaseUrl: String? = null
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        validateKeyFormat(provider, trimmedKey)?.let { validationError ->
            return@withContext DiscoveryResult(
                provider = provider,
                models = emptyList(),
                latencyMs = 0L,
                error = validationError
            )
        }

        val baseUrl = normalizeRestBaseUrl(customBaseUrl, provider.defaultBaseUrl)
        val path = provider.modelsPath.trimStart('/')
        val fullUrl = if (provider.authHeaderType == "query_key") {
            "$baseUrl$path?key=$trimmedKey"
        } else {
            "$baseUrl$path"
        }

        val requestBuilder = try {
            Request.Builder().url(fullUrl).get()
        } catch (_: IllegalArgumentException) {
            return@withContext DiscoveryResult(
                provider = provider,
                models = emptyList(),
                latencyMs = 0L,
                error = "Invalid endpoint URL format. Check Base URL for ${provider.displayName}."
            )
        }

        when (provider.authHeaderType) {
            "bearer" -> if (trimmedKey.isNotBlank()) requestBuilder.addHeader("Authorization", "Bearer $trimmedKey")
            "x_api_key" -> {
                if (trimmedKey.isNotBlank()) requestBuilder.addHeader("x-api-key", trimmedKey)
                requestBuilder.addHeader("anthropic-version", "2023-06-01")
            }
        }

        // Respect short cooldown after HTTP 429/5xx to avoid quota burn on rapid screen opens
        val activeCooldown = errorCooldown[provider]
        if (activeCooldown != null && System.currentTimeMillis() < activeCooldown.untilMs) {
            val secsLeft = ((activeCooldown.untilMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(1L)
            return@withContext DiscoveryResult(
                provider = provider,
                models = emptyList(),
                latencyMs = 0L,
                httpCode = activeCooldown.httpCode,
                error = "${activeCooldown.error} (cooldown ${secsLeft}s)"
            )
        }

        val startedAt = System.currentTimeMillis()
        runCatching {
            okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                val latency = System.currentTimeMillis() - startedAt
                if (!response.isSuccessful) {
                    val retryAfter = response.header("Retry-After")?.trim()?.takeIf { it.isNotEmpty() }
                    val errMsg = describeHttpError(provider, response.code, retryAfter)
                    if (response.code == 429 || response.code in 500..599) {
                        val headerSeconds = retryAfter?.toLongOrNull()?.coerceIn(5L, 120L)
                        val cooldownMs = if (headerSeconds != null) headerSeconds * 1000L else rateLimitCooldownMs
                        errorCooldown[provider] = CooldownEntry(
                            untilMs = System.currentTimeMillis() + cooldownMs,
                            error = errMsg,
                            httpCode = response.code
                        )
                    }
                    return@withContext DiscoveryResult(
                        provider = provider,
                        models = emptyList(),
                        latencyMs = latency,
                        httpCode = response.code,
                        error = errMsg
                    )
                }

                errorCooldown.remove(provider)
                val body = response.body?.string().orEmpty()
                val parsed = runCatching { parseProviderModels(provider, body, latency) }
                    .getOrElse { emptyList() }
                if (parsed.isNotEmpty()) {
                    discoveryCache[provider] = CachedList(parsed, System.currentTimeMillis())
                }
                DiscoveryResult(
                    provider = provider,
                    models = parsed,
                    latencyMs = latency,
                    httpCode = response.code
                )
            }
        }.getOrElse { ex ->
            DiscoveryResult(
                provider = provider,
                models = emptyList(),
                latencyMs = System.currentTimeMillis() - startedAt,
                error = sanitizeErrorMessage(describeException(provider, ex), trimmedKey)
            )
        }
    }

    private fun describeHttpError(provider: AiProviderType, code: Int, retryAfter: String? = null): String {
        val retryNote = retryAfter?.let { " (Retry-After: ${it}s)" }.orEmpty()
        return when (code) {
            400 -> "HTTP 400: Bad request — verify endpoint path or model parameters."
            401 -> "HTTP 401: Unauthorized — API key is invalid or revoked for ${provider.displayName}."
            403 -> "HTTP 403: Forbidden — check API key permissions, region, or billing quota."
            404 -> "HTTP 404: Endpoint not found — verify Base URL for ${provider.displayName}."
            429 -> "HTTP 429: Rate limit / quota exceeded$retryNote — switch model or wait before retrying."
            in 500..599 -> "HTTP $code: ${provider.displayName} server error$retryNote — retry shortly."
            else -> "HTTP $code: Connection rejected by ${provider.displayName}."
        }
    }

    private fun describeException(provider: AiProviderType, ex: Throwable): String = when (ex) {
        is SocketTimeoutException -> "Timeout: ${provider.displayName} did not respond in time. Check network or Base URL."
        is UnknownHostException -> "Offline / DNS error: Cannot reach ${provider.displayName} host."
        is ConnectException -> "Connection refused: Ensure local/custom gateway is running."
        is SSLException -> "TLS/SSL error: Certificate validation failed for ${provider.displayName}."
        else -> ex.message ?: "Network error while contacting ${provider.displayName}."
    }

    private fun sanitizeErrorMessage(message: String, rawKey: String): String {
        var clean = message.replace(Regex("key=[^&\\s]+"), "key=***")
        if (rawKey.isNotBlank()) {
            clean = clean.replace(rawKey, "***")
        }
        return clean
    }

    private fun parseProviderModels(
        provider: AiProviderType,
        rawJson: String,
        latencyMs: Long
    ): List<AiModelInfo> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val array = when (provider) {
            AiProviderType.GEMINI -> root["models"]?.jsonArray
            else -> root["data"]?.jsonArray
        } ?: return emptyList()

        return array.mapNotNull { element ->
            val obj = element.jsonObject
            val rawId = when (provider) {
                AiProviderType.GEMINI -> obj["name"]?.jsonPrimitive?.content?.removePrefix("models/")
                else -> obj["id"]?.jsonPrimitive?.content
            } ?: return@mapNotNull null

            val display = obj["displayName"]?.jsonPrimitive?.content
                ?: obj["name"]?.jsonPrimitive?.content
                ?: rawId

            val lower = rawId.lowercase()
            val speedTier = when {
                "flash" in lower || "mini" in lower || "nano" in lower || "haiku" in lower || "instant" in lower || "8b" in lower ->
                    ModelSpeedTier.ULTRA_FAST
                "turbo" in lower || "small" in lower || "sonnet" in lower || "chat" in lower ->
                    ModelSpeedTier.FAST
                "opus" in lower || "o1" in lower || "o3" in lower || "reasoner" in lower || "large" in lower ->
                    ModelSpeedTier.HEAVY
                else -> ModelSpeedTier.BALANCED
            }

            val caps = buildList {
                if ("vision" in lower || "4o" in lower || "gemini" in lower || "pixtral" in lower || "claude-3" in lower || "claude-4" in lower) add("vision")
                if ("coder" in lower || "codestral" in lower || "sonnet" in lower || "gpt-4" in lower || "gemini" in lower) add("coding")
                if ("r1" in lower || "reason" in lower || lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") || "qwq" in lower) add("reasoning")
                if (speedTier == ModelSpeedTier.ULTRA_FAST) add("fast")
            }

            AiModelInfo(
                id = rawId,
                displayName = display,
                provider = provider,
                capabilities = caps.ifEmpty { listOf("text") },
                speedTier = speedTier,
                verificationStatus = ModelVerificationStatus.VERIFIED,
                latencyMs = latencyMs,
                isDiscoveredFromApi = true
            )
        }
    }
}
