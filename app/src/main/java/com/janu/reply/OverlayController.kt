package com.janu.reply

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The floating bar shown over X's reply composer:
 *   [::] [Tone v] [Generate / Regenerate] [Insert] [v] [x]
 * Expanded it also shows the detected post, a Keywords box (like the extension) and the reply.
 * Uses TYPE_ACCESSIBILITY_OVERLAY, so no "draw over other apps" permission is needed.
 */
class OverlayController(private val service: ReplyAccessibilityService) {

    private val ctx: Context = service
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val settings = AppSettings(service)

    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var toneBtn: TextView
    private lateinit var genBtn: TextView
    private lateinit var insertBtn: TextView
    private lateinit var moreBtn: TextView
    private lateinit var toneScroll: HorizontalScrollView
    private lateinit var toneRow: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var tweetView: TextView
    private lateinit var keywordEdit: EditText
    private lateinit var replyView: TextView
    private lateinit var statusView: TextView

    private var shown = false
    private var dismissed = false
    private var busy = false
    private var expanded = false
    private var lastReply: String? = null

    /** The post [lastReply] was written for. */
    private var lastReplyTweet: PostRead? = null

    /** The post of the request that is running right now (null when none). */
    private var inflightPost: PostRead? = null

    /** Bumped whenever a new request starts or the post changes; answers for older ids are ignored. */
    private var requestId = 0
    private var tone: String = settings.lastTone

    private fun dp(v: Int) = Ui.dp(ctx, v)

    /** Starts fresh for a (possibly different) post: forgets the old reply and ignores any running request. */
    fun newSession() {
        dismissed = false
        lastReply = null
        lastReplyTweet = null
        inflightPost = null
        requestId++
        busy = false
        tone = settings.lastTone
        if (root != null) {
            genBtn.alpha = 1f
            genBtn.text = "Generate"
            toneBtn.text = "$tone ▾"
            replyView.text = ""
            replyView.visibility = View.GONE
            keywordEdit.setText(settings.lastKeyword)
            setStatus("")
            if (expanded) tweetView.text = previewTweet()
        }
    }

    fun show() {
        if (dismissed || shown) return
        if (root == null) build()
        try {
            wm.addView(root, params)
            shown = true
        } catch (_: Exception) {
            shown = false
        }
    }

    fun hide() {
        if (!shown) return
        try {
            wm.removeView(root)
        } catch (_: Exception) {
        }
        shown = false
        setFocusable(false)
    }

    // ---------------------------------------------------------------- UI

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        val metrics = ctx.resources.displayMetrics
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (settings.barX >= 0) settings.barX else dp(8)
            y = if (settings.barY >= 0) settings.barY else (metrics.heightPixels * 0.30).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }

        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.BG, 22, ctx, 0x661DA1F2)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            elevation = dp(6).toFloat()
        }

        // --- top bar
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val handle = TextView(ctx).apply {
            text = "⋮⋮"
            setTextColor(Ui.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(6), dp(4), dp(8), dp(4))
        }
        toneBtn = Ui.pill(ctx, "$tone ▾", false)
        genBtn = Ui.pill(ctx, "Generate", true)
        insertBtn = Ui.pill(ctx, "Insert", false)
        moreBtn = Ui.pill(ctx, "▾", false)
        val closeBtn = Ui.pill(ctx, "✕", false)
        val gap = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(5) }
        bar.addView(handle)
        bar.addView(toneBtn)
        bar.addView(genBtn, LinearLayout.LayoutParams(gap))
        bar.addView(insertBtn, LinearLayout.LayoutParams(gap))
        bar.addView(moreBtn, LinearLayout.LayoutParams(gap))
        bar.addView(closeBtn, LinearLayout.LayoutParams(gap))
        r.addView(bar)

        // --- tone chips (hidden until the tone button is tapped)
        toneRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        Prompts.TONES.forEach { t ->
            val chip = Ui.pill(ctx, t, false)
            chip.setOnClickListener {
                tone = t
                settings.lastTone = t
                toneBtn.text = "$t ▾"
                toneScroll.visibility = View.GONE
            }
            toneRow.addView(chip, LinearLayout.LayoutParams(gap))
        }
        toneScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(toneRow)
        }
        r.addView(toneScroll, LinearLayout.LayoutParams(dp(320), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        // --- status line (always available)
        statusView = TextView(ctx).apply {
            setTextColor(Ui.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxWidth = dp(320)
            setPadding(dp(6), dp(4), dp(6), 0)
            visibility = View.GONE
        }
        r.addView(statusView)

        // --- expandable panel
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        tweetView = TextView(ctx).apply {
            setTextColor(Ui.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 3
            maxWidth = dp(320)
        }
        keywordEdit = EditText(ctx).apply {
            hint = "Keywords..."
            setHintTextColor(0x991DA1F2.toInt())
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = Ui.rounded(Ui.CHIP_BG, 18, ctx, 0x4D1DA1F2)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setText(settings.lastKeyword)
        }
        replyView = TextView(ctx).apply {
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxWidth = dp(320)
            setPadding(dp(6), dp(6), dp(6), dp(2))
            visibility = View.GONE
        }
        panel.addView(tweetView)
        panel.addView(keywordEdit, LinearLayout.LayoutParams(dp(320), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        panel.addView(replyView)
        r.addView(panel)

        // --- behaviour
        toneBtn.setOnClickListener {
            toneScroll.visibility = if (toneScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        genBtn.setOnClickListener { generate() }
        insertBtn.setOnClickListener {
            val reply = lastReply
            // Only reuse the old reply if it still belongs to the post on screen.
            val current = service.readPostInfo()
            val stillSame = reply != null && current != null && current.sameAs(lastReplyTweet)
            if (reply == null || !stillSame) generate() else insert(reply)
        }
        moreBtn.setOnClickListener { toggleExpanded() }
        closeBtn.setOnClickListener {
            dismissed = true
            hide()
        }
        keywordEdit.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) setFocusable(true)
            false
        }
        keywordEdit.setOnEditorActionListener { _, _, _ ->
            settings.lastKeyword = keywordEdit.text.toString().trim()
            setFocusable(false)
            true
        }
        r.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) setFocusable(false)
            false
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        handle.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; startX = params.x; startY = params.y
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX + (ev.rawX - downX)).toInt().coerceAtLeast(0)
                    params.y = (startY + (ev.rawY - downY)).toInt().coerceAtLeast(0)
                    if (shown) try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
                }
                MotionEvent.ACTION_UP -> {
                    settings.barX = params.x
                    settings.barY = params.y
                }
            }
            true
        }
        root = r
    }

    private fun toggleExpanded() {
        expanded = !expanded
        panel.visibility = if (expanded) View.VISIBLE else View.GONE
        moreBtn.text = if (expanded) "▴" else "▾"
        if (expanded) tweetView.text = previewTweet()
        else setFocusable(false)
    }

    /** Debug aid: shows the post as it is on screen right now (read fresh). */
    private fun previewTweet(): String {
        val t = service.readPostInfo()
        return if (t == null) "Post: (not found yet)" else "Post" + handleTag(t) + ": " + t.text
    }

    private fun handleTag(p: PostRead) = if (p.handle.isEmpty()) "" else " (" + p.handle + ")"

    private fun setFocusable(focusable: Boolean) {
        if (root == null) return
        val f = params.flags
        val newFlags = if (focusable) f and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else f or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (newFlags == f) return
        params.flags = newFlags
        if (shown) try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
    }

    private fun setStatus(msg: String) {
        if (root == null) return
        statusView.text = msg
        statusView.visibility = if (msg.isBlank()) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- actions

    private fun generate() {
        val s = AppSettings(ctx)
        if (s.apiKey.isBlank()) {
            setStatus("Please set your API key in the Janu Reply app first.")
            return
        }
        // Always read the post fresh, right now. Nothing from an earlier screen is reused.
        val post = service.readPostInfo()
        if (post == null || !PostText.isUsablePost(post.text)) {
            // Never ask the AI (and never insert anything) when we could not read the post.
            setStatus(PostText.UNREADABLE_MSG)
            if (expanded) tweetView.text = "Post: (not found yet)"
            return
        }
        // A request for this same post is already running: wait for it. A request for another
        // post is simply replaced by this one.
        if (busy && post.sameAs(inflightPost)) return
        val tweet = post.text
        val keyword = keywordEdit.text.toString().trim()
        s.lastTone = tone
        s.lastKeyword = keyword
        setFocusable(false)
        // Debug aid: always show exactly the text that is sent to the AI.
        tweetView.text = "Post sent" + handleTag(post) + ": " + tweet
        val prompt = Prompts.build(tweet, tone, s.toneOfVoice, keyword)
        val myId = ++requestId
        busy = true
        inflightPost = post
        genBtn.text = "Thinking..."
        genBtn.alpha = 0.6f
        setStatus("")
        Thread {
            try {
                val reply = AiClient.generate(prompt, s)
                main.post {
                    // The user moved to another post (or closed the box) while we waited: drop this answer.
                    if (myId != requestId) return@post
                    val now = service.readPostInfo()
                    if (now == null || !now.sameAs(post)) {
                        setStatus("Post changed, tap Generate again.")
                        return@post
                    }
                    if (PostText.looksLikeRefusal(reply)) {
                        // The AI said something like "post missing, please provide the tweet". Do not insert it.
                        setStatus(PostText.BAD_ANSWER_MSG)
                        return@post
                    }
                    lastReply = reply
                    lastReplyTweet = post
                    TweetContext.rememberReply(reply, tweet)
                    replyView.text = reply
                    replyView.visibility = View.VISIBLE
                    if (s.autoInsert) insert(reply) else setStatus("Ready. Tap Insert.")
                }
            } catch (e: Exception) {
                main.post { if (myId == requestId) setStatus(AiClient.friendlyError(e)) }
            } finally {
                main.post {
                    if (myId == requestId) {
                        busy = false
                        inflightPost = null
                        genBtn.alpha = 1f
                        genBtn.text = if (lastReply != null) "Regenerate" else "Generate"
                    }
                }
            }
        }.start()
    }

    private fun insert(reply: String) {
        val ok = try {
            service.insertReply(reply)
        } catch (_: Exception) {
            false
        }
        setStatus(
            if (ok) "Inserted. Tap Reply on X, or Regenerate."
            else "Couldn't type into X's reply box. The reply is shown here; switch to Janu Reply Keyboard to insert it."
        )
        if (!ok && !expanded) toggleExpanded()
    }
}
