package com.janu.reply

/**
 * Pure text rules for "is this really the post?" and "is this answer really a reply?".
 * No Android classes here, so it can be tested on a normal computer.
 */
/** A post read from the screen: its text plus the author handle (if visible). Used as a fingerprint. */
class PostRead(val text: String, val handle: String) {
    /** True when both reads are the same post (same text, and same author when both are known). */
    fun sameAs(o: PostRead?): Boolean {
        if (o == null) return false
        if (handle.isNotEmpty() && o.handle.isNotEmpty() && handle != o.handle) return false
        val a = PostText.norm(text)
        val b = PostText.norm(o.text)
        if (a == b) return true
        val n = minOf(a.length, b.length)
        return n >= 20 && (a.startsWith(b) || b.startsWith(a))
    }
}

object PostText {

    private val WS = Regex("\\s+")
    private val HANDLE_LINE = Regex("^@\\w{1,30}(\\s*[·.\\-]\\s*\\S+)?$")

    fun norm(s: String): String = s.lowercase().replace(WS, " ").trim()

    /** A line that is only an author handle, optionally followed by a time ("@name · 2h"). */
    fun isHandleLine(s: String): Boolean = HANDLE_LINE.matches(s.trim())

    /** "@SaifulXOS · 2h" -> "@saifulxos"; "" when there is no handle. */
    fun handleOf(s: String): String = Regex("@\\w{1,30}").find(s)?.value?.lowercase().orEmpty()


    const val UNREADABLE_MSG = "Couldn't read the post. Scroll so the post is visible and tap Regenerate."
    const val BAD_ANSWER_MSG = "The AI didn't write a real reply for this post. Tap Regenerate."

    private val UI_LABELS = setOf(
        "reply", "post", "cancel", "drafts", "close", "navigate up", "more options", "back",
        "everyone can reply", "post your reply", "add another post", "add photos or video",
        "gif", "poll", "location", "schedule", "show more", "translate post", "show translation",
        "what's happening?", "what is happening?!", "photos", "camera", "grok", "audio space",
        "add post", "save", "delete", "verified", "verified account", "follow", "following",
        "relevant", "latest", "likes", "views", "reposts", "quotes", "bookmarks", "home", "search",
        "notifications", "messages", "for you", "following", "replies", "media", "articles"
    )

    private val HANDLE = Regex("^@\\w{1,30}$")
    private val TIME = Regex("^\\d{1,2}\\s?[smhdw]$")
    private val COUNT = Regex("^[\\d.,]+\\s?[KkMmBb]?$")
    private val STATS = Regex(
        "(?i)^[\\d.,]+\\s?[KkMmBb]?\\s+(views?|likes?|reposts?|retweets?|quotes?|bookmarks?|repl(y|ies))\\b.*"
    )
    private val STAMP = Regex("(?i)^\\d{1,2}:\\d{2}\\s?[ap]?m?\\s*·.*")
    private val DATE = Regex("(?i)^(·\\s*)?\\d{1,2}\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w*(\\s+\\d{4})?$")
    private val GENERIC_MEDIA = Regex(
        "(?i)^(image|photo|picture|video|gif|media|avatar|profile (photo|picture)|embedded (image|photo|video)|" +
            "image \\d+( of \\d+)?|photo \\d+( of \\d+)?|video \\d+( of \\d+)?|play video|video player|mute|unmute)s?$"
    )
    private val LETTERS = Regex("[\\p{L}\\p{N}]")

    /** Labels, names-only bits, handles, counters and times are never the post text. */
    fun isUiLabel(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return true
        val l = t.lowercase()
        if (l in UI_LABELS) return true
        if (l.startsWith("replying to") || l.startsWith("everyone can") || l.startsWith("only people")) return true
        if (HANDLE.matches(t) || TIME.matches(t) || COUNT.matches(t) || STATS.matches(t) || STAMP.matches(t) ||
            DATE.matches(t)
        ) return true
        return false
    }

    /** Generic media words such as "Image" or "Photo" (not a real alt text). */
    fun isGenericMedia(s: String): Boolean = GENERIC_MEDIA.matches(s.trim())

    /**
     * True when [s] can be used as the post we reply to. Rejects empty or tiny text, text with no
     * letters or digits, handles, counters, times, UI labels and generic media words.
     */
    fun isUsablePost(s: String?): Boolean {
        val t = s?.trim().orEmpty()
        if (t.length < 2) return false
        if (!LETTERS.containsMatchIn(t)) return false
        if (isUiLabel(t) || isGenericMedia(t)) return false
        return true
    }

    /** Media alt text is only used when it is a real description, not just "Image". */
    fun isUsableAlt(s: String?): Boolean {
        val t = s?.trim().orEmpty()
        return t.length >= 8 && isUsablePost(t) && t.contains(' ')
    }

    private val HANDLE_IN = Regex("@\\w{1,30}")
    private val METRICS_TAIL = Regex(
        "(?i)[.,]?\\s*\\d[\\d.,]*\\s*[KkMm]?\\s*(repl(y|ies)|reposts?|retweets?|likes?|views?|quotes?|bookmarks?)\\b.*$"
    )
    private val TIME_TAIL = Regex("(?i)[.,]?\\s*\\d+\\s*(seconds?|minutes?|hours?|days?|weeks?|[smhdw])\\s*(ago)?\\s*[.,]?\\s*$")
    private val VERIFIED = Regex("(?i)\\bverified( account)?\\b[.,]?")

    /**
     * X sometimes puts a whole post summary in one content description, for example
     * "SAIFUL, @SaifulXOS, 3 hours ago, OMG I just checked ..., 12 replies, 30 likes".
     * This removes the author, handle, time and metrics and keeps the post text.
     * Returns "" when nothing usable is left.
     */
    fun stripSummary(desc: String?): String {
        var t = desc?.trim().orEmpty()
        if (t.isEmpty()) return ""
        val h = HANDLE_IN.find(t)
        if (h != null && h.range.first < 80) {
            // Everything up to and including the handle is author info.
            t = t.substring(h.range.last + 1)
        }
        t = t.replace(VERIFIED, " ")
        t = t.trim().trimStart(',', '.', '·', ':', '-', ' ')
        // Drop a leading relative time such as "3 hours ago" or "2h".
        t = t.replace(Regex("(?i)^\\d+\\s*(seconds?|minutes?|hours?|days?|weeks?|s|m|h|d|w)\\b(\\s+ago)?[.,·]?\\s*"), "")
        t = t.replace(METRICS_TAIL, "")
        t = t.replace(TIME_TAIL, "")
        t = t.replace(Regex("(?i)[.,]?\\s*\\d+\\s+(images?|photos?|videos?)\\s*[.,]?\\s*$"), "")
        return t.trim().trim(',', '.', '·', ' ')
    }

    private val REFUSAL = listOf(
        Regex("(?i)\\b(post|tweet)\\b.{0,20}\\b(missing|not (provided|found|included|given|visible))"),
        Regex("(?i)\\b(provide|share|paste|send|include|give)\\b.{0,25}\\b(tweet|post)\\b"),
        Regex("(?i)\\bno (tweet|post)( text)? (was |is )?(provided|given|found|included)"),
        Regex("(?i)\\b(tweet|post) (you want|you'd like|to (reply|respond))"),
        Regex("(?i)^(i'?m sorry|sorry|i apologi[sz]e)\\b"),
        Regex("(?i)\\bi (can'?t|cannot|can not|am unable to|won'?t be able to) (reply|respond|help|assist|generate|provide|see|read)"),
        Regex("(?i)\\bas an ai\\b"),
        Regex("(?i)\\bplease (provide|share|paste) (the|a|your) (text|content|message)")
    )

    /** True when the AI answered with a refusal or a "please provide the tweet" message. */
    fun looksLikeRefusal(reply: String?): Boolean {
        val t = reply?.trim().orEmpty()
        if (t.isEmpty()) return true
        return REFUSAL.any { it.containsMatchIn(t) }
    }
}
