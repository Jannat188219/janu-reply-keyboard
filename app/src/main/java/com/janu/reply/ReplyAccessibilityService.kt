package com.janu.reply

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Watches the official X app (com.twitter.android). When the reply composer is open it shows
 * the floating Generate / Regenerate / Insert bar, reads the post being replied to and writes
 * the generated reply straight into X's reply box.
 */
class ReplyAccessibilityService : AccessibilityService() {

    companion object {
        const val X_PACKAGE = "com.twitter.android"

        @Volatile
        var instance: ReplyAccessibilityService? = null
            private set

        /** Reply button labels from the extension (English + translations). */
        private val REPLY_WORDS = setOf(
            "Reply", "Responder", "Répondre", "Antworten", "Rispondi", "返信", "답글", "回复", "回覆",
            "Ответить", "Svara", "Vastaa", "Odpowiedz", "Yanıtla", "Balas", "Responda", "উত্তর দিন"
        )

        /** Composer / UI labels that are never the post text. */
        private val UI_LABELS = setOf(
            "reply", "post", "cancel", "drafts", "close", "navigate up", "more options", "back",
            "everyone can reply", "post your reply", "add another post", "add photos or video",
            "gif", "poll", "location", "schedule", "show more", "translate post", "show translation",
            "what's happening?", "what is happening?!", "photos", "camera", "grok", "audio space",
            "add post", "save", "delete", "verified", "verified account", "follow", "following"
        )
        private val HANDLE = Regex("^@\\w{1,30}$")
        private val TIME = Regex("^\\d{1,2}[smhd]$")
        private val COUNT = Regex("^[\\d.,]+[KkMm]?$")
        private val STATS = Regex(
            "(?i)^[\\d.,]+[KkMm]?\\s+(views?|likes?|reposts?|retweets?|quotes?|bookmarks?|repl(y|ies))\\b.*"
        )
        private val STAMP = Regex("^\\d{1,2}:\\d{2}.*·.*")
        private val SESSION_CHANGE_GUARD_MS = 600L
        private const val MAX_NODES = 450
        private const val MAX_DEPTH = 40
        private val TEXT_IDS = listOf("tweet_text", "content_text", "tweettext")
    }

    private val main = Handler(Looper.getMainLooper())
    private var overlay: OverlayController? = null
    private var composerOpen = false

    /** The post the open reply box belongs to; used to notice when you move to another post. */
    private var sessionPost: String? = null
    private var hideScheduledAt = 0L

    /** Extracted post text, kept until the post may have changed, so Regenerate does not scan again. */
    private var cachedPost: String? = null
    private var lastPostCheck = 0L
    private val evaluateRunnable = Runnable { evaluate() }
    private val hideRunnable = Runnable {
        composerOpen = false
        sessionPost = null
        cachedPost = null
        overlay?.hide()
        // The reply box is gone: forget the old post and its reply, and ignore any request still running.
        overlay?.newSession()
        TweetContext.invalidate(before = hideScheduledAt)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = OverlayController(this)
    }

    override fun onDestroy() {
        overlay?.hide()
        overlay = null
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString()
        if (pkg == packageName) return
        if (pkg == X_PACKAGE && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // A new screen (another post, back, etc.) may be showing: read the post again next time.
            cachedPost = null
        }
        if (pkg == X_PACKAGE && e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            try {
                captureFromClick(e)
            } catch (_: Exception) {
            }
        }
        // Debounce: many events arrive per second while scrolling or typing. Only schedule soon
        // after the last check, and never scan the post text here.
        // Coalesce bursts of events into one check; post text is never scanned here.
        main.removeCallbacks(evaluateRunnable)
        main.postDelayed(evaluateRunnable, 250)
    }

    /** Called again whenever settings change in the app. */
    fun refresh() {
        main.post { evaluate() }
    }

    private fun evaluate() {
        val ov = overlay ?: return
        if (!AppSettings(this).floatingBar) {
            main.removeCallbacks(hideRunnable)
            composerOpen = false
            sessionPost = null
            ov.hide()
            return
        }
        val edit = try {
            findXRoot()?.let { findReplyEditable(it) }
        } catch (_: Exception) {
            null
        }
        if (edit == null) {
            if (composerOpen) {
                main.removeCallbacks(hideRunnable)
                hideScheduledAt = System.currentTimeMillis()
                main.postDelayed(hideRunnable, SESSION_CHANGE_GUARD_MS)
            } else {
                ov.hide()
            }
            return
        }
        main.removeCallbacks(hideRunnable)
        if (!composerOpen) {
            composerOpen = true
            sessionPost = null
            cachedPost = null
            lastPostCheck = 0L
            ov.newSession()
        } else {
            // Cheap post-change check: at most once every 1.5 s, and only when the cached text
            // was thrown away (screen change, Reply tap). Typing and scrolling do not trigger it.
            val now = System.currentTimeMillis()
            if (cachedPost == null && now - lastPostCheck > 1500) {
                lastPostCheck = now
                val post = readPost()
                if (post != null) {
                    val before = sessionPost
                    if (before != null && !TweetContext.same(before, post)) {
                        // Another post is on screen now: forget the old reply and drop old requests.
                        TweetContext.invalidate()
                        ov.newSession()
                    }
                    sessionPost = post
                }
            }
        }
        ov.show()
    }

    // ---------------------------------------------------------------- node helpers

    private inline fun walk(root: AccessibilityNodeInfo, limit: Int, visit: (AccessibilityNodeInfo) -> Unit) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var n = 0
        while (queue.isNotEmpty() && n < limit) {
            val node = queue.removeFirst()
            n++
            visit(node)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
    }

    /** Root of the X window, even when our own overlay or a keyboard is the active window. */
    fun findXRoot(): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (active?.packageName?.toString() == X_PACKAGE) return active
        try {
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = w.root ?: continue
                if (r.packageName?.toString() == X_PACKAGE) return r
            }
        } catch (_: Exception) {
        }
        return null
    }

    /** The reply EditText, only when this really is a reply composer (not search, DMs or a new post). */
    fun findReplyEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val edits = ArrayList<AccessibilityNodeInfo>()
        var hasReplyButton = false
        var hasReplyingTo = false
        walk(root, 700) { n ->
            if (n.isEditable) {
                edits.add(n)
            } else {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    if (t in REPLY_WORDS) hasReplyButton = true
                    if (t.lowercase().startsWith("replying to")) hasReplyingTo = true
                }
            }
        }
        val candidates = edits.filter { e ->
            val hint = e.hintText?.toString()?.lowercase().orEmpty()
            val id = e.viewIdResourceName?.lowercase().orEmpty()
            !(hint.contains("search") || id.contains("search") || id.contains("query") ||
                hint.contains("message") || id.contains("dm_") || id.contains("conversation"))
        }
        if (candidates.isEmpty()) return null
        val replyHint = candidates.firstOrNull { it.hintText?.toString()?.lowercase()?.contains("repl") == true }
        if (replyHint != null) return replyHint
        if (!hasReplyButton && !hasReplyingTo) return null
        return candidates.firstOrNull { (it.viewIdResourceName ?: "").contains("tweet_text") }
            ?: candidates.firstOrNull { it.isFocused }
            ?: candidates.first()
    }

    // ---------------------------------------------------------------- post extraction

    private class Snap(
        val node: AccessibilityNodeInfo,
        val text: String,
        val desc: String,
        val id: String,
        val image: Boolean,
        val top: Int,
        val bottom: Int,
        val depth: Int
    )

    /**
     * Walks the X window once (breadth first, capped at [MAX_NODES] nodes and [MAX_DEPTH] levels)
     * and copies out only the small bits of text we need.
     */
    private fun snapshot(root: AccessibilityNodeInfo): List<Snap> {
        val out = ArrayList<Snap>(128)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var n = 0
        val r = Rect()
        editTops.clear()
        while (queue.isNotEmpty() && n < MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            n++
            if (node.isEditable) {
                node.getBoundsInScreen(r)
                editTops.add(r.top)
            } else {
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                val cls = node.className?.toString().orEmpty()
                val image = cls.endsWith("ImageView") || cls.endsWith("ImageButton")
                val text = if (image) "" else node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty()) {
                    node.getBoundsInScreen(r)
                    out.add(Snap(node, text, desc, id, image, r.top, r.bottom, depth))
                }
            }
            if (depth < MAX_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to depth + 1) }
                }
            }
        }
        return out
    }

    private val editTops = ArrayList<Int>()

    private fun isTextId(id: String) = TEXT_IDS.any { id.contains(it) }

    /**
     * Reads the post being replied to from one snapshot of the window. Strategies, in order,
     * stopping at the first one that gives good text:
     *  1. the post text view (id like tweet text / content text), topmost on screen = the focused post
     *  2. the topmost plain text that looks like a post (never image descriptions)
     *  3. the post's own summary description, with author, time and metrics removed
     *  4. the post captured when a Reply button was tapped (short-lived)
     *  5. media alt text, only for posts that have no text at all
     * Returns "" when nothing usable is found.
     */
    private fun extractPost(root: AccessibilityNodeInfo): String {
        val snaps = snapshot(root)
        // Lowest editable on screen is the reply box (it is docked at the bottom or under the post).
        val editTop = editTops.maxOrNull() ?: Int.MAX_VALUE

        // 1. text view id
        val byId = snaps
            .filter { !it.image && isTextId(it.id) && PostText.isUsablePost(it.text.ifEmpty { it.desc }) }
            .minByOrNull { it.top }
        if (byId != null) return byId.text.ifEmpty { byId.desc }

        // 2. plain text. The focused post is the topmost one on a detail page and sits above the
        // reply box in the composer.
        val plain = snaps.filter {
            !it.image && it.text.length >= 2 && !PostText.isUiLabel(it.text) &&
                !PostText.isGenericMedia(it.text) && PostText.isUsablePost(it.text)
        }
        val above = plain.filter { it.top < editTop }
        val pool = if (above.isNotEmpty()) above else plain
        val sorted = pool.sortedWith(compareBy<Snap> { it.top }.thenByDescending { it.text.length })
        val first = sorted.firstOrNull()
        if (first != null) {
            val next = sorted.getOrNull(1)
            // Skip a leading display name: a short line with no spaces right above a longer line.
            val looksLikeName = first.text.length <= 30 && first.text.trim().split(Regex("\\s+")).size <= 3 &&
                !first.text.any { it in ".!?,:;" } &&
                next != null && next.top - first.bottom < 200 && next.text.length > first.text.length
            val pick = if (looksLikeName && next != null) next else first
            if (pick.text.length >= 3 || sorted.size == 1) return pick.text
        }

        // 3. summary description of the post
        val summaries = snaps.filter { !it.image && it.desc.length >= 10 }.sortedBy { it.top }
        for (s in summaries) {
            val stripped = PostText.stripSummary(s.desc)
            if (PostText.isUsablePost(stripped) && stripped.length >= 3) return stripped
        }

        // 4. post captured from the Reply tap
        TweetContext.recent()?.let { if (PostText.isUsablePost(it)) return it }

        // 5. media-only post: use a real image description
        snaps.filter { it.image && PostText.isUsableAlt(it.desc) }
            .minByOrNull { it.top }
            ?.let { return it.desc }
        return ""
    }

    /** The post on screen, from the cache when it is still valid, otherwise one fresh scan. */
    private fun postNow(): String {
        cachedPost?.let { return it }
        val root = findXRoot() ?: return ""
        val t = try {
            extractPost(root)
        } catch (_: Exception) {
            ""
        }
        if (t.isNotBlank()) cachedPost = t
        return t
    }

    /** Live post text for change detection and checks. Null when nothing usable was read. */
    fun readPost(): String? = postNow().ifBlank { null }

    /** The post to reply to. Read fresh unless the cached text is still valid. */
    fun currentTweet(): String = postNow()

    /** Longest usable plain text inside a small subtree (the row of a tapped Reply button). */
    private fun longestText(root: AccessibilityNodeInfo): String? {
        var best: String? = null
        walk(root, 200) { n ->
            if (n.isEditable) return@walk
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && PostText.isUsablePost(t) && !PostText.isGenericMedia(t) &&
                t.length > (best?.length ?: 0)
            ) best = t
        }
        return best
    }

    private fun captureFromClick(e: AccessibilityEvent) {
        val src = e.source ?: return
        val label = (src.contentDescription?.toString().orEmpty() + " " + src.text?.toString().orEmpty() + " " +
            e.contentDescription?.toString().orEmpty() + " " + e.text.joinToString(" ")).lowercase()
        val id = src.viewIdResourceName?.lowercase().orEmpty()
        if (!(label.contains("reply") || id.contains("reply"))) return
        var node: AccessibilityNodeInfo? = src.parent
        var depth = 0
        while (node != null && depth < 8) {
            val best = longestText(node)
            if (best != null && best.length >= 20) {
                // A new Reply tap means a new target post: drop the old post and its reply.
                TweetContext.invalidate()
                TweetContext.set(best)
                cachedPost = null
                main.post {
                    composerOpen = false
                    sessionPost = null
                    overlay?.newSession()
                }
                return
            }
            node = node.parent
            depth++
        }
    }

    /** Puts the reply into X's reply box: ACTION_SET_TEXT first, clipboard paste as a fallback. */
    fun insertReply(text: String): Boolean {
        val root = findXRoot() ?: return false
        val edit = findReplyEditable(root) ?: return false
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Janu Reply", text))
            val current = edit.text?.length ?: 0
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, current)
            }
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            ok = edit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        val end = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
        }
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, end)
        return ok
    }
}
