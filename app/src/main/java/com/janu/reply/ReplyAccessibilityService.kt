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
        private const val MAX_NODES = 600
        private const val MAX_DEPTH = 40
        private val TEXT_IDS = listOf("tweet_text", "content_text", "tweettext")
    }

    private val main = Handler(Looper.getMainLooper())
    private var overlay: OverlayController? = null
    private var composerOpen = false

    /** The post the open reply box belongs to; used to notice when you move to another post. */
    private var sessionPost: PostRead? = null
    private var hideScheduledAt = 0L

    private var lastPostCheck = 0L
    private val evaluateRunnable = Runnable { evaluate() }
    private val hideRunnable = Runnable {
        composerOpen = false
        sessionPost = null
        overlay?.hide()
        // The reply box is gone: forget the old post and its reply, and ignore any request still running.
        overlay?.newSession()
        TweetContext.invalidate()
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
            // A new screen (another post, back, etc.) may be showing: check for a post change right away.
            lastPostCheck = 0L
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
            lastPostCheck = 0L
            ov.newSession()
        } else {
            // Change detection only (the text used for generating is always read fresh on tap).
            // Throttled to once a second so scrolling and typing stay cheap.
            val now = System.currentTimeMillis()
            if (now - lastPostCheck > 1000) {
                lastPostCheck = now
                val post = readPostInfo()
                if (post != null) {
                    val before = sessionPost
                    if (before != null && !before.sameAs(post)) {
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

    /**
     * Root of X's current window, even when our own overlay or a keyboard is the active window.
     * Only the active/focused X window is used, so a screen X keeps in the background is ignored.
     */
    fun findXRoot(): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (active?.packageName?.toString() == X_PACKAGE) return active
        try {
            var fallback: AccessibilityNodeInfo? = null
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = w.root ?: continue
                if (r.packageName?.toString() != X_PACKAGE) continue
                if (w.isActive || w.isFocused) return r
                if (fallback == null) fallback = r
            }
            return fallback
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
        val text: String,
        val desc: String,
        val id: String,
        val image: Boolean,
        val order: Int,
        val rect: Rect
    )

    /**
     * Walks the X window once, in drawing order (depth first), capped at [MAX_NODES] nodes, and
     * copies out only what is needed. Hidden nodes and nodes outside the window are skipped, so a
     * screen that X keeps behind the current one cannot leak in. Returns the reply box top too.
     */
    private fun snapshot(root: AccessibilityNodeInfo, window: Rect, editTops: MutableList<Int>): List<Snap> {
        val out = ArrayList<Snap>(128)
        val stack = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        var n = 0
        while (stack.isNotEmpty() && n < MAX_NODES) {
            val (node, depth) = stack.removeAt(stack.size - 1)
            n++
            if (!node.isVisibleToUser) continue // hidden: skip the node and everything under it
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty || !Rect.intersects(r, window)) continue
            if (node.isEditable) {
                editTops.add(r.top)
            } else {
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                val cls = node.className?.toString().orEmpty()
                val image = cls.endsWith("ImageView") || cls.endsWith("ImageButton")
                val text = if (image) "" else node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty()) {
                    out.add(Snap(text, desc, id, image, n, r))
                }
            }
            if (depth < MAX_DEPTH) {
                // Push children in reverse so they are visited in order (later = drawn on top).
                for (i in node.childCount - 1 downTo 0) {
                    node.getChild(i)?.let { stack.add(it to depth + 1) }
                }
            }
        }
        return out
    }

    private fun isTextId(id: String) = TEXT_IDS.any { id.contains(it) }

    /**
     * If two candidate texts overlap on screen, the one drawn later is on top. This drops a
     * previous screen that X keeps underneath the current one.
     */
    private fun topLayer(c: Snap, all: List<Snap>): Snap {
        var best = c
        for (o in all) {
            if (o.order > best.order && Rect.intersects(o.rect, best.rect)) best = o
        }
        return best
    }

    /**
     * Reads the post being replied to, fresh from the screen, from the current window only.
     * Strategies, stopping at the first one that gives good text:
     *  1. the post text view (id like tweet text / content text)
     *  2. the topmost plain text that looks like a post (never image descriptions)
     *  3. the post's summary description with author, time and metrics removed
     *  4. image alt text, only for media-only posts
     * Only visible nodes inside the window are used, and the layer drawn on top wins.
     * Nothing is remembered between calls. Returns null when nothing usable is found.
     */
    private fun extractPost(root: AccessibilityNodeInfo): PostRead? {
        val window = Rect()
        root.getBoundsInScreen(window)
        val editTops = ArrayList<Int>()
        val snaps = snapshot(root, window, editTops)
        // The lowest editable is the reply box (docked at the bottom, or under the post).
        val editTop = editTops.maxOrNull() ?: Int.MAX_VALUE
        val handleSnaps = snaps.filter { !it.image && it.text.startsWith("@") && PostText.isHandleLine(it.text) }

        fun make(s: Snap, text: String): PostRead {
            // Author handle: the closest handle line above (or level with) the post text.
            val h = handleSnaps
                .filter { it.rect.top <= s.rect.top && s.rect.top - it.rect.bottom < 400 }
                .maxByOrNull { it.rect.bottom }
            return PostRead(text, PostText.handleOf(h?.text.orEmpty()))
        }

        // 1. text view id
        val byIds = snaps.filter {
            !it.image && isTextId(it.id) && it.rect.top < editTop && PostText.isUsablePost(it.text.ifEmpty { it.desc })
        }
        if (byIds.isNotEmpty()) {
            val first = topLayer(byIds.minByOrNull { it.rect.top }!!, byIds)
            return make(first, first.text.ifEmpty { first.desc })
        }

        // 2. plain text
        val plain = snaps.filter {
            !it.image && PostText.isUsablePost(it.text) && !PostText.isHandleLine(it.text)
        }
        val above = plain.filter { it.rect.top < editTop }
        val pool = if (above.isNotEmpty()) above else plain
        val sorted = pool.sortedWith(compareBy<Snap> { it.rect.top }.thenByDescending { it.text.length })
        val first0 = sorted.firstOrNull()
        if (first0 != null) {
            val first = topLayer(first0, pool)
            val rest = sorted.filter { it !== first }
            val next = rest.firstOrNull()
            // Skip a leading display name: a short line with no sentence marks right above a longer line.
            val looksLikeName = first.text.length <= 30 && first.text.trim().split(Regex("\\s+")).size <= 3 &&
                !first.text.any { it in ".!?,:;" } &&
                next != null && next.rect.top - first.rect.bottom < 200 && next.text.length > first.text.length
            val pick = if (looksLikeName && next != null) topLayer(next, pool) else first
            return make(pick, pick.text)
        }

        // 3. summary description of the post
        val summaries = snaps.filter { !it.image && it.desc.length >= 10 && it.rect.top < editTop }
            .sortedBy { it.rect.top }
        for (s0 in summaries) {
            val s = topLayer(s0, summaries)
            val stripped = PostText.stripSummary(s.desc)
            if (PostText.isUsablePost(stripped) && stripped.length >= 3) return make(s, stripped)
        }

        // 4. media-only post: use a real image description
        val alts = snaps.filter { it.image && PostText.isUsableAlt(it.desc) && it.rect.top < editTop }
        val alt = alts.minByOrNull { it.rect.top }
        if (alt != null) return make(alt, alt.desc)
        return null
    }

    /**
     * The post on screen right now, read fresh on every call (nothing is cached), from X's
     * current window only.
     */
    fun readPostInfo(): PostRead? {
        val root = findXRoot() ?: return null
        return try {
            extractPost(root)
        } catch (_: Exception) {
            null
        }
    }

    fun readPost(): String? = readPostInfo()?.text

    /**
     * A Reply tap means a new target post. We do not keep the tapped post's text (it could be
     * stale); we only forget the old post and its reply. The text is read fresh when you Generate.
     */
    private fun captureFromClick(e: AccessibilityEvent) {
        val src = e.source ?: return
        val label = (src.contentDescription?.toString().orEmpty() + " " + src.text?.toString().orEmpty() + " " +
            e.contentDescription?.toString().orEmpty() + " " + e.text.joinToString(" ")).lowercase()
        val id = src.viewIdResourceName?.lowercase().orEmpty()
        if (!(label.contains("reply") || id.contains("reply"))) return
        TweetContext.invalidate()
        main.post {
            composerOpen = false
            sessionPost = null
            overlay?.newSession()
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
