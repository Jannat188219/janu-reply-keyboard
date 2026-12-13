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
    }

    private val main = Handler(Looper.getMainLooper())
    private var overlay: OverlayController? = null
    private var composerOpen = false

    /** The post the open reply box belongs to; used to notice when you move to another post. */
    private var sessionPost: String? = null
    private var hideScheduledAt = 0L
    private val evaluateRunnable = Runnable { evaluate() }
    private val hideRunnable = Runnable {
        composerOpen = false
        sessionPost = null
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
        if (pkg == X_PACKAGE && e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            try {
                captureFromClick(e)
            } catch (_: Exception) {
            }
        }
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
        val post = readPost()
        if (!composerOpen) {
            composerOpen = true
            sessionPost = post
            ov.newSession()
        } else if (post != null) {
            val before = sessionPost
            if (before == null) {
                sessionPost = post
            } else if (!TweetContext.same(before, post)) {
                // X reuses the same reply box when you open another post, so start fresh:
                // forget the old post's reply and drop any request still running for it.
                sessionPost = post
                TweetContext.invalidate()
                ov.newSession()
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

    private fun isUiLabel(s: String): Boolean {
        if (s.length < 4) return true
        val l = s.lowercase()
        if (l in UI_LABELS) return true
        if (l.startsWith("replying to") || l.startsWith("everyone can") || l.startsWith("only people")) return true
        if (HANDLE.matches(s) || TIME.matches(s) || COUNT.matches(s) || STATS.matches(s) || STAMP.matches(s)) return true
        return false
    }

    private fun nodeLabel(n: AccessibilityNodeInfo): Pair<String, Boolean>? {
        val t = n.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty() && !isUiLabel(t)) return t to true
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        if (d.isNotEmpty() && !isUiLabel(d)) return d to false
        return null
    }

    /** Longest real text inside a subtree; plain text nodes win over content descriptions. */
    private fun longestText(root: AccessibilityNodeInfo, limit: Int = 300): String? {
        var bestText: String? = null
        var bestDesc: String? = null
        walk(root, limit) { n ->
            if (n.isEditable) return@walk
            val (s, isText) = nodeLabel(n) ?: return@walk
            if (isText) {
                if (s.length > (bestText?.length ?: 0)) bestText = s
            } else {
                if (s.length > (bestDesc?.length ?: 0)) bestDesc = s
            }
        }
        val t = bestText
        return if (t != null && t.length >= 20) t else (bestDesc ?: t)
    }

    /**
     * Reads the post that sits above the open reply box, live from the screen. Returns null when
     * there is no reply box or no post text can be found. Never uses saved state.
     *
     * Like the extension's getReplyTargetTweet() it wants the post text only (no author, stats or
     * time). Plain text nodes are preferred over content descriptions, because a description often
     * holds the whole post summary ("name, handle, time, text, 3 replies ...").
     */
    fun readPost(): String? {
        val root = findXRoot() ?: return null
        val edit = findReplyEditable(root) ?: return null
        return postAbove(root, edit, aboveOnly = true)
    }

    private fun postAbove(root: AccessibilityNodeInfo, edit: AccessibilityNodeInfo, aboveOnly: Boolean): String? {
        val eb = Rect()
        edit.getBoundsInScreen(eb)
        var byId: String? = null
        var byIdBottom = Int.MIN_VALUE
        var bestText: String? = null
        var bestDesc: String? = null
        walk(root, 900) { n ->
            if (n.isEditable) return@walk
            val (s, isText) = nodeLabel(n) ?: return@walk
            val b = Rect()
            n.getBoundsInScreen(b)
            if (aboveOnly && b.top >= eb.top) return@walk
            val id = n.viewIdResourceName?.lowercase().orEmpty()
            if (isText && id.contains("content_text") && s.length >= 4 && b.bottom > byIdBottom) {
                byId = s
                byIdBottom = b.bottom
            }
            if (isText) {
                if (s.length > (bestText?.length ?: 0)) bestText = s
            } else {
                if (s.length > (bestDesc?.length ?: 0)) bestDesc = s
            }
        }
        val i = byId
        if (i != null) return i
        val t = bestText
        if (t != null && t.length >= 15) return t
        val d = bestDesc
        return if (d != null && d.length >= 15) d else (t ?: d)
    }

    /**
     * The post to reply to, read fresh every time it is asked for (never cached). Order: the post
     * above the reply box, then the post next to the Reply button you tapped (only if that tap was
     * recent), then the broadest visible text.
     */
    fun currentTweet(): String {
        val root = findXRoot()
        val edit = root?.let { findReplyEditable(it) }
        if (root != null && edit != null) {
            val above = postAbove(root, edit, aboveOnly = true)
            if (above != null && above.length >= 15) return above
            TweetContext.recent()?.let { return it }
            val any = postAbove(root, edit, aboveOnly = false)
            if (any != null && any.length >= 15) return any
            return above ?: any ?: ""
        }
        return TweetContext.recent() ?: ""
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
