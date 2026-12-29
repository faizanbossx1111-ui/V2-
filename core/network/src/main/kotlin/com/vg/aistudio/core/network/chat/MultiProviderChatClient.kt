package com.vg.aistudio.core.network.chat

import com.vg.aistudio.core.network.discovery.AiModelDiscoveryService
import com.vg.aistudio.core.network.model.AiProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

data class ChatTurn(
    val role: String, // "user" or "assistant"
    val content: String
)

sealed interface LiveChatResult {
    data class Success(
        val text: String,
        val provider: AiProviderType,
        val resolvedModelId: String,
        val latencyMs: Long,
        val httpCode: Int,
        val fallbackFromModelId: String? = null
    ) : LiveChatResult

    data class Failure(
        val provider: AiProviderType,
        val resolvedModelId: String,
        val httpCode: Int?,
        val message: String,
        val truncatedBody: String? = null,
        val latencyMs: Long = 0L,
        val retryAfterHeader: String? = null
    ) : LiveChatResult
}

/**
 * Real multi-provider HTTP chat client with:
 * - Dynamic /models discovery (10-min TTL cache + 20s 429/5xx cooldown)
 * - Fast coroutine-linked OkHttp cancellation on new prompt / screen exit
 * - At most 1 bounded jittered failover on HTTP 404/429/500/502/503/504
 * - Zero hardcoded legacy 2.0/2.5 model defaults, zero mock/canned replies
 */
@Singleton
class MultiProviderChatClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val discoveryService: AiModelDiscoveryService
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val retryableCodes = setOf(404, 429, 500, 502, 503, 504)

    private val aliasIds = setOf(
        "auto", "helium", "everyday", "neon", "carbon", "deeper",
        "gemini-3.1-flash-live", "gemini-3.8-live", "gemini-3.1-flash"
    )

    suspend fun resolveEffectiveModelId(
        provider: AiProviderType,
        requestedModelId: String,
        apiKey: String,
        customBaseUrl: String? = null,
        excludeIds: Set<String> = emptySet(),
        forceRefresh: Boolean = false
    ): String {
        val raw = requestedModelId.trim().ifBlank { "auto" }
        val normalized = raw.removePrefix("models/")
        val isAlias = normalized.lowercase() in aliasIds

        if (!isAlias && normalized.lowercase() !in excludeIds.map { it.lowercase() }) {
            return normalized
        }

        // Query live cached (or freshly discovered) models from the provider API
        if (provider != AiProviderType.LOCAL && (apiKey.isNotBlank() || provider == AiProviderType.CUSTOM)) {
            val liveModels = discoveryService.getCachedOrDiscover(
                provider = provider,
                apiKey = apiKey,
                customBaseUrl = customBaseUrl,
                forceRefresh = forceRefresh
            )
            val picked = discoveryService.pickBestChatModel(
                provider = provider,
                discovered = liveModels,
                preferenceHint = normalized,
                excludeIds = excludeIds
            )
            if (!picked.isNullOrBlank()) {
                return picked.removePrefix("models/")
            }
        }

        return defaultModelFor(provider, excludeIds)
    }

    private fun defaultModelFor(provider: AiProviderType, excludeIds: Set<String> = emptySet()): String {
        val lowerExclude = excludeIds.map { it.lowercase() }.toSet()
        val candidates = when (provider) {
            AiProviderType.GEMINI -> listOf("gemini-3.1-flash", "gemini-3.1-flash-live", "gemini-1.5-flash", "gemini-1.5-pro")
            AiProviderType.ANTHROPIC -> listOf("claude-sonnet-4-20250514", "claude-3-5-sonnet-20241022", "claude-3-5-haiku-20241022")
            AiProviderType.OPENAI -> listOf("gpt-4.1-mini", "gpt-4.1", "gpt-4o-mini")
            AiProviderType.DEEPSEEK -> listOf("deepseek-chat", "deepseek-reasoner")
            AiProviderType.OPENROUTER -> listOf("openrouter/auto")
            AiProviderType.GROQ -> listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
            AiProviderType.MISTRAL -> listOf("mistral-small-latest", "mistral-large-latest")
            AiProviderType.XAI -> listOf("grok-3-mini", "grok-3")
            AiProviderType.CUSTOM -> listOf("default")
            AiProviderType.LOCAL -> listOf("local")
        }
        return candidates.firstOrNull { it.lowercase() !in lowerExclude } ?: candidates.first()
    }

    suspend fun sendChat(
        provider: AiProviderType,
        apiKey: String,
        requestedModelId: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        customBaseUrl: String? = null,
        excludeModels: Set<String> = emptySet()
    ): LiveChatResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()

        if (provider == AiProviderType.LOCAL) {
            return@withContext LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = requestedModelId,
                httpCode = null,
                message = "Local on-device inference runtime is not loaded. Flash & activate a model in Local Flasher, or switch to a cloud provider."
            )
        }

        if (cleanKey.isEmpty() && provider != AiProviderType.CUSTOM) {
            return@withContext LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = requestedModelId,
                httpCode = null,
                message = "No API key configured for ${provider.displayName}. Open Settings → AI API Keys, paste your key, and tap Save & Apply."
            )
        }

        val primaryModel = resolveEffectiveModelId(
            provider = provider,
            requestedModelId = requestedModelId,
            apiKey = cleanKey,
            customBaseUrl = customBaseUrl,
            excludeIds = excludeModels
        )

        val firstAttempt = executeSingleTurn(
            provider = provider,
            apiKey = cleanKey,
            resolvedModel = primaryModel,
            systemPrompt = systemPrompt,
            turns = turns,
            customBaseUrl = customBaseUrl
        )

        // Bounded one-time failover with jittered backoff on 404 / 429 / 500 / 502 / 503 / 504.
        // Never loops and never sleeps long on large Retry-After headers.
        if (firstAttempt is LiveChatResult.Failure && firstAttempt.httpCode in retryableCodes) {
            val retryAfterSecs = firstAttempt.retryAfterHeader?.toLongOrNull()
            // If provider explicitly told us to wait > 15s on 429, fail fast instead of burning quota or hanging
            if (firstAttempt.httpCode == 429 && retryAfterSecs != null && retryAfterSecs > 15L) {
                return@withContext firstAttempt
            }

            val failedSet = excludeModels + primaryModel
            val fallbackModel = resolveEffectiveModelId(
                provider = provider,
                requestedModelId = "auto",
                apiKey = cleanKey,
                customBaseUrl = customBaseUrl,
                excludeIds = failedSet,
                forceRefresh = firstAttempt.httpCode == 404
            )
            if (!fallbackModel.equals(primaryModel, ignoreCase = true)) {
                val jitterMs = Random.nextLong(300L, 650L)
                delay(jitterMs)
                val retryResult = executeSingleTurn(
                    provider = provider,
                    apiKey = cleanKey,
                    resolvedModel = fallbackModel,
                    systemPrompt = systemPrompt,
                    turns = turns,
                    customBaseUrl = customBaseUrl
                )
                return@withContext when (retryResult) {
                    is LiveChatResult.Success -> retryResult.copy(fallbackFromModelId = primaryModel)
                    is LiveChatResult.Failure -> retryResult
                }
            }
        }

        firstAttempt
    }

    private suspend fun executeSingleTurn(
        provider: AiProviderType,
        apiKey: String,
        resolvedModel: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        customBaseUrl: String?
    ): LiveChatResult {
        val startedAt = System.currentTimeMillis()
        val baseUrl = normalizeBaseUrl(customBaseUrl, provider.defaultBaseUrl)

        val request = try {
            when (provider) {
                AiProviderType.GEMINI -> buildGeminiRequest(baseUrl, resolvedModel, apiKey, systemPrompt, turns)
                AiProviderType.ANTHROPIC -> buildAnthropicRequest(baseUrl, resolvedModel, apiKey, systemPrompt, turns)
                else -> buildOpenAiCompatRequest(baseUrl, resolvedModel, apiKey, systemPrompt, turns)
            }
        } catch (ex: Exception) {
            return LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = resolvedModel,
                httpCode = null,
                message = sanitize("Invalid request configuration: ${ex.message}", apiKey),
                latencyMs = System.currentTimeMillis() - startedAt
            )
        }

        return try {
            awaitResponse(request).use { resp ->
                val latency = System.currentTimeMillis() - startedAt
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val retryAfter = resp.header("Retry-After")?.trim()?.takeIf { it.isNotEmpty() }
                    val retryNote = retryAfter?.let { " (Retry-After: ${it}s)" }.orEmpty()
                    val snippet = sanitize(rawBody.replace(Regex("\\s+"), " ").take(260), apiKey)
                    val friendly = when (resp.code) {
                        401, 403 -> "HTTP ${resp.code}: Invalid API key or unauthorized for ${provider.displayName}."
                        404 -> "HTTP 404: Model '$resolvedModel' is unavailable on ${provider.displayName}."
                        429 -> "HTTP 429: Rate limit / quota exceeded on ${provider.displayName}$retryNote."
                        in 500..599 -> "HTTP ${resp.code}: ${provider.displayName} server error$retryNote."
                        else -> "HTTP ${resp.code}: Request rejected by ${provider.displayName}."
                    }
                    return LiveChatResult.Failure(
                        provider = provider,
                        resolvedModelId = resolvedModel,
                        httpCode = resp.code,
                        message = friendly,
                        truncatedBody = snippet.ifBlank { null },
                        latencyMs = latency,
                        retryAfterHeader = retryAfter
                    )
                }

                val parsedText = extractReplyText(provider, rawBody)
                if (parsedText.isNullOrBlank()) {
                    return LiveChatResult.Failure(
                        provider = provider,
                        resolvedModelId = resolvedModel,
                        httpCode = resp.code,
                        message = "Empty response returned by ${provider.displayName} ($resolvedModel).",
                        truncatedBody = sanitize(rawBody.take(220), apiKey).ifBlank { null },
                        latencyMs = latency
                    )
                }

                LiveChatResult.Success(
                    text = parsedText.trim(),
                    provider = provider,
                    resolvedModelId = resolvedModel,
                    latencyMs = latency,
                    httpCode = resp.code
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Throwable) {
            val latency = System.currentTimeMillis() - startedAt
            val msg = when (ex) {
                is SocketTimeoutException -> "Timeout waiting for ${provider.displayName} ($resolvedModel)."
                is UnknownHostException -> "Offline / DNS error reaching ${provider.displayName}."
                is ConnectException -> "Connection refused by ${provider.displayName} endpoint."
                is SSLException -> "TLS/SSL handshake failed for ${provider.displayName}."
                else -> ex.message ?: "Network error contacting ${provider.displayName}."
            }
            LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = resolvedModel,
                httpCode = null,
                message = sanitize(msg, apiKey),
                latencyMs = latency
            )
        }
    }

    private suspend fun awaitResponse(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }

    private fun buildGeminiRequest(
        baseUrl: String,
        modelId: String,
        apiKey: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Request {
        val contents = JSONArray()
        turns.forEach { turn ->
            val role = if (turn.role == "assistant") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", turn.content)))
            )
        }
        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
            }
            put("contents", contents)
        }
        val url = "${baseUrl}v1beta/models/$modelId:generateContent?key=$apiKey"
        return Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
    }

    private fun buildAnthropicRequest(
        baseUrl: String,
        modelId: String,
        apiKey: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Request {
        val messages = JSONArray()
        turns.forEach { turn ->
            messages.put(
                JSONObject()
                    .put("role", if (turn.role == "assistant") "assistant" else "user")
                    .put("content", turn.content)
            )
        }
        val payload = JSONObject()
            .put("model", modelId)
            .put("max_tokens", 1024)
            .apply {
                if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            }
            .put("messages", messages)

        return Request.Builder()
            .url("${baseUrl}v1/messages")
            .addHeader("x-api-key", apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
    }

    private fun buildOpenAiCompatRequest(
        baseUrl: String,
        modelId: String,
        apiKey: String,
        systemPrompt: String,
        turns: List<ChatTurn>
    ): Request {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        turns.forEach { turn ->
            messages.put(
                JSONObject()
                    .put("role", if (turn.role == "assistant") "assistant" else "user")
                    .put("content", turn.content)
            )
        }
        val payload = JSONObject()
            .put("model", modelId)
            .put("messages", messages)

        val builder = Request.Builder()
            .url("${baseUrl}v1/chat/completions")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (apiKey.isNotBlank()) {
            builder.addHeader("Authorization", "Bearer $apiKey")
        }
        return builder.build()
    }

    private fun extractReplyText(provider: AiProviderType, rawJson: String): String? = runCatching {
        val root = JSONObject(rawJson)
        when (provider) {
            AiProviderType.GEMINI -> {
                root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
            }
            AiProviderType.ANTHROPIC -> {
                root.optJSONArray("content")
                    ?.optJSONObject(0)
                    ?.optString("text")
            }
            else -> {
                root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
            }
        }
    }.getOrNull()

    private fun normalizeBaseUrl(rawUrl: String?, fallback: String): String {
        val candidate = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: fallback
        val http = when {
            candidate.startsWith("wss://", ignoreCase = true) -> "https://" + candidate.substring(6)
            candidate.startsWith("ws://", ignoreCase = true) -> "http://" + candidate.substring(5)
            candidate.startsWith("http://", ignoreCase = true) || candidate.startsWith("https://", ignoreCase = true) -> candidate
            else -> "https://$candidate"
        }
        return if (http.endsWith("/")) http else "$http/"
    }

    private fun sanitize(message: String, rawKey: String): String {
        var clean = message.replace(Regex("key=[^&\\s]+"), "key=***")
        if (rawKey.isNotBlank()) clean = clean.replace(rawKey, "***")
        return clean
    }
}
