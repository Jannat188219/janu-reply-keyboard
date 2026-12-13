package com.janu.reply

/**
 * Prompt logic copied 1:1 from the Reply Guy extension (v4.1.3, contentScript-min.js),
 * so replies come out the same way.
 */
object Prompts {

    /** Same tone list, same order, as the extension's toolbar dropdown. */
    val TONES = listOf(
        "Positive",
        "Sarcasm",
        "Love",
        "Helpful",
        "Question",
        "Very Short",
        "Positive & Question",
        "Praise",
        "Angry",
        "Thank You",
        "Negative / No",
        "Disagree"
    )

    /** buildPrompt(tweet, tone, style, keyword) from the extension. */
    fun build(tweet: String, tone: String, style: String?, keyword: String?): String {
        var prompt = tweet + "\n\nReply to the above tweet with a one-line response in a " + tone +
            " tone. Don't use quotes at the start or end of your reply."
        if (!style.isNullOrBlank()) {
            prompt += " Use this replying style: " + style
        }
        if (!keyword.isNullOrBlank()) {
            prompt += " Make sure to include: " + keyword
        }
        return prompt
    }

    private val QUOTES = Regex("^[\"']|[\"']$")
    private val THINK = Regex("(?s)<think>.*?</think>")

    /** stripQuotes() from the extension, plus removal of <think> blocks some reasoning models emit. */
    fun clean(reply: String?): String {
        val noThink = (reply ?: "").replace(THINK, "").trim()
        return noThink.replace(QUOTES, "")
    }
}
