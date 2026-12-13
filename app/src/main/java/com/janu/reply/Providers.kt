package com.janu.reply

data class AiModel(val value: String, val label: String)

data class ProviderInfo(
    val id: String,
    val name: String,
    val keyLabel: String,
    val helpText: String,
    val helpUrl: String,
    val models: List<AiModel>
)

/** Provider list, models and "Auto" fallback chains copied from the extension (popup.js + contentScript). */
object Providers {

    val ALL = listOf(
        ProviderInfo(
            "gemini", "Gemini", "Google Gemini API Key",
            "How to create a free Gemini API key", "https://aistudio.google.com/app/apikey",
            listOf(
                AiModel("auto", "Auto (Suitable)"),
                AiModel("models/gemini-flash-lite-latest", "Flash-Lite (Smart)"),
                AiModel("models/gemini-flash-latest", "Flash (Smart)"),
                AiModel("models/gemma-3-27b-it", "Gemma 3 (Dumb)")
            )
        ),
        ProviderInfo(
            "groq", "Groq", "Groq API Key",
            "How to create a free Groq API key", "https://console.groq.com/keys",
            listOf(
                AiModel("auto", "Auto (Suitable)"),
                AiModel("llama-3.3-70b-versatile", "Llama 3.3 70B Versatile"),
                AiModel("llama-3.1-8b-instant", "Llama 3.1 8B Instant"),
                AiModel("openai/gpt-oss-120b", "GPT OSS 120B"),
                AiModel("openai/gpt-oss-20b", "GPT OSS 20B"),
                AiModel("openai/gpt-oss-safeguard-20b", "GPT OSS Safeguard 20B"),
                AiModel("meta-llama/llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick 17B"),
                AiModel("meta-llama/llama-4-scout-17b-16e-instruct", "Llama 4 Scout 17B"),
                AiModel("moonshotai/kimi-k2-instruct", "Kimi K2 Instruct"),
                AiModel("moonshotai/kimi-k2-instruct-0905", "Kimi K2 Instruct 0905"),
                AiModel("qwen/qwen3-32b", "Qwen3 32B"),
                AiModel("qwen/qwen3.6-27b", "Qwen3.6 27B"),
                AiModel("qwen/qwen3.8-27b", "Qwen3.8 27B"),
                AiModel("minimaxai/minimax-m2.7", "MiniMax M2.7"),
                AiModel("groq/compound", "Groq Compound"),
                AiModel("groq/compound-mini", "Groq Compound Mini"),
                AiModel("gemma2-9b-it", "Gemma 2 9B")
            )
        ),
        ProviderInfo(
            "openrouter", "OpenRouter", "OpenRouter API Key",
            "How to create a free OpenRouter API key", "https://openrouter.ai/keys",
            listOf(
                AiModel("auto", "Auto (Suitable)"),
                AiModel("openai/gpt-4o-mini", "GPT-4o Mini"),
                AiModel("openai/gpt-4o", "GPT-4o"),
                AiModel("meta-llama/llama-3.3-70b-instruct:free", "Llama 3.3 70B Free"),
                AiModel("google/gemini-2.0-flash-exp:free", "Gemini Flash Free"),
                AiModel("qwen/qwen-2.5-7b-instruct:free", "Qwen 2.5 7B Free"),
                AiModel("anthropic/claude-3.5-sonnet", "Claude 3.5 Sonnet")
            )
        )
    )

    /** MODEL_CHAINS: first working model wins when the model is "auto" (or smart switching is on). */
    private val CHAINS = mapOf(
        "gemini" to listOf(
            "models/gemini-flash-lite-latest",
            "models/gemini-flash-latest",
            "models/gemma-3-27b-it"
        ),
        "groq" to listOf(
            "llama-3.1-8b-instant",
            "llama-3.3-70b-versatile",
            "openai/gpt-oss-20b",
            "openai/gpt-oss-120b",
            "meta-llama/llama-4-scout-17b-16e-instruct",
            "qwen/qwen3-32b",
            "gemma2-9b-it"
        ),
        "openrouter" to listOf(
            "meta-llama/llama-3.3-70b-instruct:free",
            "google/gemini-2.0-flash-exp:free",
            "qwen/qwen-2.5-7b-instruct:free",
            "openai/gpt-4o-mini",
            "openai/gpt-4o"
        )
    )

    fun get(id: String?): ProviderInfo = ALL.firstOrNull { it.id == id } ?: ALL[0]

    fun chain(id: String?): List<String> = CHAINS[id] ?: CHAINS.getValue("gemini")
}
