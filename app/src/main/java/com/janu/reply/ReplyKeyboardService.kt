package com.janu.reply

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.inputmethodservice.InputMethodService
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Fallback mode: a minimal keyboard with the same Generate / Regenerate / Insert bar.
 * It types the reply through the normal keyboard connection, so it works even if X ever
 * blocks accessibility text insertion. Use the keyboard button to go back to your usual keyboard.
 */
class ReplyKeyboardService : InputMethodService() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: AppSettings
    private lateinit var toneBtn: TextView
    private lateinit var genBtn: TextView
    private lateinit var toneScroll: HorizontalScrollView
    private lateinit var statusView: TextView
    private var tone = Prompts.TONES[0]
    private var busy = false
    private var lastReply: String? = null
    private var lastReplyTweet: String? = null

    /** Bumped when the text field changes or a new request starts; older answers are ignored. */
    private var requestId = 0

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
    }

    override fun onCreateInputView(): View {
        tone = settings.lastTone
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0E11.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(10))
        }
        val gap = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toneBtn = Ui.pill(this, "$tone ▾", false)
        genBtn = Ui.pill(this, "Generate", true)
        val insertBtn = Ui.pill(this, "Insert", false)
        val delBtn = Ui.pill(this, "⌫", false)
        val clearBtn = Ui.pill(this, "Clear", false)
        val switchBtn = Ui.pill(this, "⌨", false)
        row.addView(toneBtn, LinearLayout.LayoutParams(gap))
        row.addView(genBtn, LinearLayout.LayoutParams(gap))
        row.addView(insertBtn, LinearLayout.LayoutParams(gap))
        row.addView(delBtn, LinearLayout.LayoutParams(gap))
        row.addView(clearBtn, LinearLayout.LayoutParams(gap))
        row.addView(switchBtn, LinearLayout.LayoutParams(gap))
        val rowScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        root.addView(rowScroll)

        val toneRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Prompts.TONES.forEach { t ->
            val chip = Ui.pill(this, t, false)
            chip.setOnClickListener {
                tone = t
                settings.lastTone = t
                toneBtn.text = "$t ▾"
                toneScroll.visibility = View.GONE
            }
            toneRow.addView(chip, LinearLayout.LayoutParams(gap))
        }
        toneScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(toneRow)
        }
        root.addView(toneScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        statusView = TextView(this).apply {
            setTextColor(Ui.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(4), dp(10), dp(4), dp(4))
            maxLines = 4
            text = "Open a reply on X, pick a tone, tap Generate."
        }
        root.addView(statusView)

        toneBtn.setOnClickListener {
            toneScroll.visibility = if (toneScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        genBtn.setOnClickListener { generate() }
        insertBtn.setOnClickListener {
            // Only reuse an old reply if it was written for the post that is on screen now.
            val tweet = findTweet()
            val r = if (TweetContext.same(lastReplyTweet, tweet)) lastReply else TweetContext.replyFor(tweet)
            if (r == null) generate() else insert(r)
        }
        delBtn.setOnClickListener { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }
        clearBtn.setOnClickListener { clearField() }
        switchBtn.setOnClickListener { switchBack() }
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!restarting) {
            lastReply = null
            lastReplyTweet = null
            requestId++
            busy = false
            if (::genBtn.isInitialized) {
                genBtn.alpha = 1f
                genBtn.text = "Generate"
            }
        }
    }

    private fun switchBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (!switchToPreviousInputMethod()) {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
        } else {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
    }

    private fun findTweet(): String {
        val fromScreen = try {
            ReplyAccessibilityService.instance?.currentTweet().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (fromScreen.isNotBlank()) return fromScreen
        TweetContext.recent()?.let { return it }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
    }

    private fun generate() {
        if (busy) return
        if (settings.apiKey.isBlank()) {
            statusView.text = "Please set your API key in the Janu Reply app first."
            return
        }
        val tweet = findTweet()
        if (!PostText.isUsablePost(tweet)) {
            statusView.text = PostText.UNREADABLE_MSG
            return
        }
        val prompt = Prompts.build(tweet, tone, settings.toneOfVoice, settings.lastKeyword)
        val myId = ++requestId
        busy = true
        genBtn.text = "Thinking..."
        genBtn.alpha = 0.6f
        Thread {
            try {
                val reply = AiClient.generate(prompt, settings)
                main.post {
                    // Ignore the answer if the field or the post changed while we waited.
                    if (myId != requestId) return@post
                    val now = try {
                        ReplyAccessibilityService.instance?.readPost()
                    } catch (_: Exception) {
                        null
                    }
                    if (now != null && !TweetContext.same(now, tweet)) {
                        statusView.text = "The post changed. Tap Generate again for this post."
                        return@post
                    }
                    if (PostText.looksLikeRefusal(reply)) {
                        statusView.text = PostText.BAD_ANSWER_MSG
                        return@post
                    }
                    lastReply = reply
                    lastReplyTweet = tweet
                    TweetContext.rememberReply(reply, tweet)
                    insert(reply)
                }
            } catch (e: Exception) {
                main.post { if (myId == requestId) statusView.text = AiClient.friendlyError(e) }
            } finally {
                main.post {
                    if (myId == requestId) {
                        busy = false
                        genBtn.alpha = 1f
                        genBtn.text = if (lastReply != null) "Regenerate" else "Generate"
                    }
                }
            }
        }.start()
    }

    private fun clearField() {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.performContextMenuAction(android.R.id.selectAll)
        ic.commitText("", 1)
        ic.endBatchEdit()
    }

    private fun insert(reply: String) {
        val ic = currentInputConnection
        if (ic == null) {
            statusView.text = reply
            return
        }
        ic.beginBatchEdit()
        ic.performContextMenuAction(android.R.id.selectAll)
        ic.commitText(reply, 1)
        ic.endBatchEdit()
        statusView.text = "Inserted: " + reply
    }
}
