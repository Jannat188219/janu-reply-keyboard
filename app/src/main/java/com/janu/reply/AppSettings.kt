package com.janu.reply

import android.content.Context

/** Same settings the extension keeps in chrome.storage.sync, stored privately on the device. */
class AppSettings(context: Context) {

    private val p = context.applicationContext.getSharedPreferences("janu_reply", Context.MODE_PRIVATE)

    var provider: String
        get() = p.getString("apiProvider", "gemini") ?: "gemini"
        set(v) = p.edit().putString("apiProvider", v).apply()

    /** One key per provider, so switching providers never sends the wrong key. */
    fun keyFor(providerId: String): String = p.getString("apiKey_$providerId", "") ?: ""

    fun setKeyFor(providerId: String, key: String) = p.edit().putString("apiKey_$providerId", key).apply()

    val apiKey: String get() = keyFor(provider)

    var aiModel: String
        get() = p.getString("aiModel", "auto") ?: "auto"
        set(v) = p.edit().putString("aiModel", v).apply()

    /** Extension default: on. */
    var smartSwitching: Boolean
        get() = p.getBoolean("smartSwitching", true)
        set(v) = p.edit().putBoolean("smartSwitching", v).apply()

    /** "About You & Reply Style" text. */
    var toneOfVoice: String
        get() = p.getString("toneOfVoice", "") ?: ""
        set(v) = p.edit().putString("toneOfVoice", v).apply()

    /** Last tone picked; the extension defaults to the first tone ("Positive"). */
    var lastTone: String
        get() = p.getString("lastTone", Prompts.TONES[0]) ?: Prompts.TONES[0]
        set(v) = p.edit().putString("lastTone", v).apply()

    var lastKeyword: String
        get() = p.getString("lastKeyword", "") ?: ""
        set(v) = p.edit().putString("lastKeyword", v).apply()

    var autoInsert: Boolean
        get() = p.getBoolean("autoInsert", true)
        set(v) = p.edit().putBoolean("autoInsert", v).apply()

    var floatingBar: Boolean
        get() = p.getBoolean("floatingBar", true)
        set(v) = p.edit().putBoolean("floatingBar", v).apply()

    var barX: Int
        get() = p.getInt("barX", -1)
        set(v) = p.edit().putInt("barX", v).apply()

    var barY: Int
        get() = p.getInt("barY", -1)
        set(v) = p.edit().putInt("barY", v).apply()
}

/**
 * Short-lived helper state for "which post am I replying to".
 * Everything here is thrown away when the reply box closes or when you move to another post,
 * so an old post (or its old reply) can never leak into a new one.
 */
object TweetContext {
    @Volatile private var text: String? = null
    @Volatile private var time: Long = 0

    /** Last generated reply, shared between the floating bar and the keyboard. */
    @Volatile var lastReply: String? = null
        private set

    /** The post that [lastReply] was written for. */
    @Volatile var lastReplyTweet: String? = null
        private set

    /** Post seen next to a tapped Reply button. Only a fallback; it is valid for a short time. */
    fun set(value: String) {
        text = value
        time = System.currentTimeMillis()
    }

    fun recent(maxAgeMs: Long = 2 * 60 * 1000L): String? {
        val t = text ?: return null
        return if (System.currentTimeMillis() - time <= maxAgeMs) t else null
    }

    /** Forget the tapped post, but only if it was captured before [before] (so a newer tap survives). */
    fun invalidate(before: Long = Long.MAX_VALUE) {
        if (time <= before) {
            text = null
            time = 0
        }
        lastReply = null
        lastReplyTweet = null
    }

    fun rememberReply(reply: String, tweet: String) {
        lastReply = reply
        lastReplyTweet = tweet
    }

    /** The last reply, but only if it was written for this same post. */
    fun replyFor(tweet: String): String? {
        val r = lastReply ?: return null
        val t = lastReplyTweet ?: return null
        return if (same(t, tweet)) r else null
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("\\s+"), " ").trim()

    /** True when both texts are the same post (ignores case and spacing). */
    fun same(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val x = norm(a)
        val y = norm(b)
        return x == y
    }
}
