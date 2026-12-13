package com.janu.reply

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Setup + settings screen. Mirrors the extension popup (provider, model, key, smart switching, style). */
class MainActivity : Activity() {

    private lateinit var settings: AppSettings
    private lateinit var a11yStatus: TextView
    private lateinit var imeStatus: TextView
    private lateinit var providerSpinner: Spinner
    private lateinit var modelSpinner: Spinner
    private lateinit var keyLabel: TextView
    private lateinit var keyEdit: EditText
    private lateinit var helpBtn: Button
    private lateinit var smartSwitch: Switch
    private lateinit var styleEdit: EditText
    private lateinit var toneSpinner: Spinner
    private lateinit var autoInsertSwitch: Switch
    private lateinit var floatingSwitch: Switch
    private lateinit var testTweet: EditText
    private lateinit var testResult: TextView
    private var currentProvider = "gemini"

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        currentProvider = settings.provider
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(40))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(col)
        })

        // header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(44), dp(44)))
        header.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setPadding(dp(12), 0, 0, 0)
        })
        col.addView(header)
        col.addView(note("AI replies inside the X app: open a reply, tap Generate, then tap Reply."))

        // setup
        col.addView(section("1. Setup"))
        a11yStatus = note("")
        col.addView(a11yStatus)
        col.addView(button("Open Accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(note("Android 13+: if Janu Reply is greyed out there, open App info below, tap ⋮ (top right) → \"Allow restricted settings\", then try again."))
        col.addView(button("Open App info (allow restricted settings)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })
        imeStatus = note("")
        col.addView(imeStatus)
        col.addView(button("Enable Janu Reply Keyboard (optional fallback)") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        col.addView(note("The floating bar uses an accessibility overlay, so no \"draw over other apps\" permission is needed."))

        // provider + key (same as the extension popup)
        col.addView(section("2. AI provider"))
        providerSpinner = spinner(Providers.ALL.map { it.name })
        col.addView(providerSpinner)
        modelSpinner = spinner(emptyList())
        col.addView(modelSpinner)
        keyLabel = label("")
        col.addView(keyLabel)
        keyEdit = edit("Enter your API key...", false).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        col.addView(keyEdit)
        helpBtn = button("") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Providers.get(currentProvider).helpUrl)))
        }
        col.addView(helpBtn)
        smartSwitch = switch("Smart Model Switching", settings.smartSwitching)
        col.addView(smartSwitch)
        col.addView(note("If a model fails (quota, limit, unavailable) the next suitable model is tried automatically."))

        // style
        col.addView(section("3. About You & Reply Style"))
        styleEdit = edit("Example: I'm a witty tech enthusiast who loves clean code and dad jokes...", true)
        styleEdit.setText(settings.toneOfVoice)
        col.addView(styleEdit)
        col.addView(note("Pro tip: the more specific you are about your personality and interests, the better your replies match your voice."))
        col.addView(label("Default tone"))
        toneSpinner = spinner(Prompts.TONES)
        toneSpinner.setSelection(Prompts.TONES.indexOf(settings.lastTone).coerceAtLeast(0))
        col.addView(toneSpinner)
        floatingSwitch = switch("Show floating bar in X reply box", settings.floatingBar)
        col.addView(floatingSwitch)
        autoInsertSwitch = switch("Put reply straight into the reply box", settings.autoInsert)
        col.addView(autoInsertSwitch)

        col.addView(button("Save Settings", primary = true) { save() })

        // test
        col.addView(section("4. Test"))
        testTweet = edit("Paste any post text here to test your key...", true)
        col.addView(testTweet)
        col.addView(button("Test Generate") { test() })
        testResult = note("")
        col.addView(testResult)

        providerSpinner.setSelection(Providers.ALL.indexOfFirst { it.id == currentProvider }.coerceAtLeast(0))
        applyProvider(currentProvider, settings.aiModel)
        providerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val p = Providers.ALL[position].id
                if (p != currentProvider) {
                    currentProvider = p
                    applyProvider(p, "auto")
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    override fun onResume() {
        super.onResume()
        val a11y = isAccessibilityOn()
        a11yStatus.text = if (a11y) "✅ Accessibility: ON (floating bar ready)" else "⚠️ Accessibility: OFF. Turn on \"Janu Reply\" in Accessibility settings."
        a11yStatus.setTextColor(if (a11y) 0xFF4CD964.toInt() else 0xFFFFB020.toInt())
        val ime = isKeyboardOn()
        imeStatus.text = if (ime) "✅ Keyboard fallback: enabled" else "Keyboard fallback: not enabled (optional)"
    }

    private fun applyProvider(id: String, model: String) {
        val info = Providers.get(id)
        keyLabel.text = info.keyLabel
        keyEdit.hint = "Enter your " + info.keyLabel + "..."
        keyEdit.setText(settings.keyFor(id))
        helpBtn.text = "📺 " + info.helpText
        modelSpinner.adapter = makeAdapter(info.models.map { it.label })
        val idx = info.models.indexOfFirst { it.value == model }
        modelSpinner.setSelection(if (idx >= 0) idx else 0)
    }

    private fun save(): Boolean {
        val info = Providers.get(currentProvider)
        val key = keyEdit.text.toString().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "Please enter your " + info.keyLabel + ".", Toast.LENGTH_LONG).show()
            return false
        }
        settings.provider = currentProvider
        settings.setKeyFor(currentProvider, key)
        settings.aiModel = info.models.getOrNull(modelSpinner.selectedItemPosition)?.value ?: "auto"
        settings.smartSwitching = smartSwitch.isChecked
        settings.toneOfVoice = styleEdit.text.toString().trim()
        settings.lastTone = Prompts.TONES[toneSpinner.selectedItemPosition.coerceIn(0, Prompts.TONES.size - 1)]
        settings.autoInsert = autoInsertSwitch.isChecked
        settings.floatingBar = floatingSwitch.isChecked
        ReplyAccessibilityService.instance?.refresh()
        Toast.makeText(this, "Settings saved! Janu Reply is ready to roll.", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun test() {
        if (!save()) return
        val tweet = testTweet.text.toString().trim()
        if (tweet.isEmpty()) {
            testResult.text = "Paste a post first."
            return
        }
        val prompt = Prompts.build(tweet, settings.lastTone, settings.toneOfVoice, settings.lastKeyword)
        testResult.text = "Thinking..."
        Thread {
            val out = try {
                "✅ " + AiClient.generate(prompt, settings)
            } catch (e: Exception) {
                "❌ " + AiClient.friendlyError(e)
            }
            runOnUiThread { testResult.text = out }
        }.start()
    }

    private fun isAccessibilityOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, ReplyAccessibilityService::class.java)
        return enabled.split(':').any {
            it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true)
        }
    }

    private fun isKeyboardOn(): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == packageName }
    }

    // ---------------------------------------------------------------- tiny view factory

    private fun lp(top: Int = 8) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun section(t: String) = TextView(this).apply {
        text = t
        setTextColor(0xFFFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        layoutParams = lp(26)
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextColor(0xFFFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        layoutParams = lp(12)
    }

    private fun note(t: String) = TextView(this).apply {
        text = t
        setTextColor(Ui.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        layoutParams = lp(6)
    }

    private fun button(t: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setTextColor(if (primary) 0xFFFFFFFF.toInt() else Ui.ACCENT)
        background = if (primary) Ui.rounded(Ui.ACCENT, 22, context) else Ui.rounded(0xFF15191E.toInt(), 22, context, 0x4D1DA1F2)
        layoutParams = lp(10)
        setOnClickListener {
            try {
                onClick()
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Could not open that screen", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun edit(h: String, multi: Boolean) = EditText(this).apply {
        hint = h
        setHintTextColor(0xFF666C73.toInt())
        setTextColor(0xFFFFFFFF.toInt())
        background = Ui.rounded(0xFF1A1A1A.toInt(), 10, context, 0xFF333333.toInt())
        setPadding(dp(14), dp(12), dp(14), dp(12))
        if (multi) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        layoutParams = lp(8)
    }

    private fun makeAdapter(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)

    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = makeAdapter(items)
        background = Ui.rounded(0xFF1A1A1A.toInt(), 10, context, 0xFF333333.toInt())
        setPadding(dp(8), dp(8), dp(8), dp(8))
        layoutParams = lp(8)
    }

    private fun switch(t: String, checked: Boolean) = Switch(this).apply {
        text = t
        setTextColor(0xFFFFFFFF.toInt())
        isChecked = checked
        layoutParams = lp(12)
    }
}
