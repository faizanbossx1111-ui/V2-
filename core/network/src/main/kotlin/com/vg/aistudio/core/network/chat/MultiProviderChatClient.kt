package com.vg.aistudio.core.network.chat

import com.vg.aistudio.core.network.model.AiProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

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
        val httpCode: Int
    ) : LiveChatResult

    data class Failure(
        val provider: AiProviderType,
        val resolvedModelId: String,
        val httpCode: Int?,
        val message: String,
        val truncatedBody: String? = null,
        val latencyMs: Long = 0L
    ) : LiveChatResult
}

/**
 * Real multi-provider HTTP chat client for Gemini, Anthropic Claude, OpenAI,
 * DeepSeek, OpenRouter, Groq, Mistral, xAI, and Custom OpenAI-compatible gateways.
 * NEVER fabricates mock/canned replies when a request fails.
 * NEVER logs or exposes raw API keys.
 */
@Singleton
class MultiProviderChatClient @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /**
     * Resolves friendly profile aliases (auto, helium, neon, carbon, gemini-3.1-flash-live, etc.)
     * to concrete API model IDs while leaving custom/manual model IDs untouched.
     */
    fun resolveEffectiveModelId(provider: AiProviderType, requestedModelId: String): String {
        val raw = requestedModelId.trim().ifBlank { "auto" }
        if (provider != AiProviderType.GEMINI) {
            return if (raw == "auto") defaultModelFor(provider) else raw
        }
        return when (raw.lowercase()) {
            "auto", "helium", "everyday" -> "gemini-2.5-flash"
            "neon", "carbon", "deeper" -> "gemini-2.5-pro"
            "gemini-3.1-flash-live" -> "gemini-2.5-flash"
            "gemini-3.8-live" -> "gemini-2.5-pro"
            "gemini-3.1-flash" -> "gemini-2.5-flash"
            else -> raw.removePrefix("models/")
        }
    }

    private fun defaultModelFor(provider: AiProviderType): String = when (provider) {
        AiProviderType.GEMINI -> "gemini-2.5-flash"
        AiProviderType.ANTHROPIC -> "claude-sonnet-4-20250514"
        AiProviderType.OPENAI -> "gpt-4.1-mini"
        AiProviderType.DEEPSEEK -> "deepseek-chat"
        AiProviderType.OPENROUTER -> "openrouter/auto"
        AiProviderType.GROQ -> "llama-3.3-70b-versatile"
        AiProviderType.MISTRAL -> "mistral-small-latest"
        AiProviderType.XAI -> "grok-3-mini"
        AiProviderType.CUSTOM -> "default"
        AiProviderType.LOCAL -> "local"
    }

    suspend fun sendChat(
        provider: AiProviderType,
        apiKey: String,
        requestedModelId: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        customBaseUrl: String? = null
    ): LiveChatResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val resolvedModel = resolveEffectiveModelId(provider, requestedModelId)

        if (provider == AiProviderType.LOCAL) {
            return@withContext LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = resolvedModel,
                httpCode = null,
                message = "Local on-device inference runtime is not loaded. Flash & activate a model in Local Flasher, or switch to a cloud provider."
            )
        }

        if (cleanKey.isEmpty() && provider != AiProviderType.CUSTOM) {
            return@withContext LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = resolvedModel,
                httpCode = null,
                message = "No API key configured for ${provider.displayName}. Open Settings → AI API Keys, paste your key, and tap Save & Apply."
            )
        }

        val startedAt = System.currentTimeMillis()
        val baseUrl = normalizeBaseUrl(customBaseUrl, provider.defaultBaseUrl)

        val request = try {
            when (provider) {
                AiProviderType.GEMINI -> buildGeminiRequest(baseUrl, resolvedModel, cleanKey, systemPrompt, turns)
                AiProviderType.ANTHROPIC -> buildAnthropicRequest(baseUrl, resolvedModel, cleanKey, systemPrompt, turns)
                else -> buildOpenAiCompatRequest(baseUrl, resolvedModel, cleanKey, systemPrompt, turns)
            }
        } catch (ex: Exception) {
            return@withContext LiveChatResult.Failure(
                provider = provider,
                resolvedModelId = resolvedModel,
                httpCode = null,
                message = sanitize("Invalid request configuration: ${ex.message}", cleanKey),
                latencyMs = System.currentTimeMillis() - startedAt
            )
        }

        try {
            okHttpClient.newCall(request).execute().use { resp ->
                val latency = System.currentTimeMillis() - startedAt
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val snippet = sanitize(rawBody.replace(Regex("\\s+"), " ").take(260), cleanKey)
                    val friendly = when (resp.code) {
                        401, 403 -> "HTTP ${resp.code}: Invalid API key or unauthorized for ${provider.displayName}."
                        404 -> "HTTP 404: Model '$resolvedModel' or endpoint not found on ${provider.displayName}."
                        429 -> "HTTP 429: Rate limit / quota exceeded on ${provider.displayName}."
                        in 500..599 -> "HTTP ${resp.code}: ${provider.displayName} server error."
                        else -> "HTTP ${resp.code}: Request rejected by ${provider.displayName}."
                    }
                    return@withContext LiveChatResult.Failure(
                        provider = provider,
                        resolvedModelId = resolvedModel,
                        httpCode = resp.code,
                        message = friendly,
                        truncatedBody = snippet.ifBlank { null },
                        latencyMs = latency
                    )
                }

                val parsedText = extractReplyText(provider, rawBody)
                if (parsedText.isNullOrBlank()) {
                    return@withContext LiveChatResult.Failure(
                        provider = provider,
                        resolvedModelId = resolvedModel,
                        httpCode = resp.code,
                        message = "Empty response returned by ${provider.displayName} ($resolvedModel).",
                        truncatedBody = sanitize(rawBody.take(220), cleanKey).ifBlank { null },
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
                message = sanitize(msg, cleanKey),
                latencyMs = latency
            )
        }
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
