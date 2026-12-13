package com.janu.reply

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class AiException(message: String) : Exception(message)

/**
 * Network calls and model fallback, mirroring the extension's fetchGemmaReply,
 * fetchOpenAICompatibleReply and fetchReplyWithFallback.
 * Must be called off the main thread.
 */
object AiClient {

    private val RETRY_WORDS = listOf(
        "quota", "resource", "exhausted", "limit", "not found", "unavailable",
        "decommission", "does not exist", "model", "429", "503"
    )

    fun generate(prompt: String, settings: AppSettings): String =
        generateWithFallback(prompt, settings.apiKey, settings.aiModel, settings.smartSwitching, settings.provider)

    fun generateWithFallback(
        prompt: String,
        apiKey: String,
        selectedModel: String,
        smartSwitching: Boolean,
        provider: String
    ): String {
        val autoMode = selectedModel.isBlank() || selectedModel == "auto"
        if (!autoMode && !smartSwitching) {
            return fetchByProvider(prompt, apiKey, selectedModel, provider)
        }
        val chain = Providers.chain(provider)
        val queue = if (autoMode) chain else listOf(selectedModel) + chain.filter { it != selectedModel }
        var lastError: Exception? = null
        for (model in queue) {
            try {
                return fetchByProvider(prompt, apiKey, model, provider)
            } catch (e: Exception) {
                lastError = e
                val msg = (e.message ?: "").lowercase()
                if (autoMode || RETRY_WORDS.any { msg.contains(it) }) continue
                throw e
            }
        }
        throw lastError ?: AiException("All models failed")
    }

    private fun fetchByProvider(prompt: String, apiKey: String, model: String, provider: String): String =
        if (provider == "groq" || provider == "openrouter") {
            fetchOpenAiCompatible(prompt, apiKey, model, provider)
        } else {
            fetchGemini(prompt, apiKey, model)
        }

    private fun fetchGemini(prompt: String, apiKey: String, model: String): String {
        val url = "https://generativelanguage.googleapis.com/v1beta/" + model +
            ":generateContent?key=" + URLEncoder.encode(apiKey, "UTF-8")
        val body = JSONObject().put(
            "contents",
            JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
        )
        val (code, text) = post(url, mapOf("Content-Type" to "application/json"), body.toString())
        val data = parse(text)
        if (code !in 200..299) {
            val m = data?.optJSONObject("error")?.optString("message").orEmpty()
            throw AiException(m.ifBlank { "API returned status $code" })
        }
        val block = data?.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
        if (block.isNotBlank()) throw AiException("Content blocked: $block")
        val raw = data?.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
            ?.optString("text").orEmpty().trim()
        if (raw.isEmpty()) throw AiException("No reply generated. The API response was empty.")
        return Prompts.clean(raw)
    }

    private fun fetchOpenAiCompatible(prompt: String, apiKey: String, model: String, provider: String): String {
        val url = when (provider) {
            "groq" -> "https://api.groq.com/openai/v1/chat/completions"
            "openrouter" -> "https://openrouter.ai/api/v1/chat/completions"
            else -> throw AiException("Unsupported provider: $provider")
        }
        val headers = mutableMapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer $apiKey"
        )
        if (provider == "openrouter") {
            headers["HTTP-Referer"] = "https://x.com"
            headers["X-Title"] = "Janu Reply"
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .put("temperature", 0.8)
        val (code, text) = post(url, headers, body.toString())
        val data = parse(text)
        if (code !in 200..299) {
            val m = data?.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { data?.optString("message").orEmpty() }
            throw AiException(m.ifBlank { "API returned status $code" })
        }
        val raw = data?.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty().trim()
        val reply = Prompts.clean(raw)
        if (reply.isEmpty()) throw AiException("No reply generated. The API response was empty.")
        return reply
    }

    private fun parse(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: Exception) {
        null
    }

    private fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 30000
            c.doOutput = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally {
            // Close the streams but keep the connection pooled so the next request can reuse it.
            try { c.inputStream?.close() } catch (_: Exception) {}
            try { c.errorStream?.close() } catch (_: Exception) {}
        }
    }

    /** Same user-facing error mapping as the extension. */
    fun friendlyError(e: Throwable): String {
        val m = e.message ?: ""
        return when {
            m.contains("API key") -> "API key issue. Please check your API key in Janu Reply settings."
            m.contains("blocked") -> "Content was blocked by safety filters. Try rephrasing."
            m.contains("quota") || m.contains("All models failed") ->
                "API quota exceeded on all models. Please try again later or check your API limits."
            m.isNotBlank() -> "Error: $m"
            else -> "An error occurred while generating the reply."
        }
    }
}
