//----- Lia's code: the card screens (round 3): home, one question per screen, AI check, summary -----
// Layout follows the team's redesign reference (Home / question / "Here's what I understood" / summary),
// in June's v1.3 colours and fonts. It only DRAWS screens: what each screen holds comes from Python
// (screen_ui.py: ScreenState.screen_for, summary_cards, recent_visits), where it is tested on all test cases.
// Every button sends exactly what a CHW would type ("2", "y", "female", ...), so the visit code is unchanged.
// The classic screen (scrolling log) is still there: menu > "Classic screen", and for Run test cases.
package com.example.intakeapp

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import org.json.JSONArray
import org.json.JSONObject

class CardUi(private val activity: Activity, private val actions: Actions) {

    // What the card screens ask MainActivity to do (MainActivity already has all of these).
    interface Actions {
        fun send(text: String)          // the CHW's answer, exactly as if typed
        fun back()                      // Back: undo the last answer
        fun newVisit()
        fun runTestCases()
        fun loadModel()
        fun shareVisits()
        fun recentVisits(): String      // JSON from app_bridge.recent_visits
        fun summaryFor(path: String): String   // JSON from app_bridge.summary_for
        fun setClassic(classic: Boolean)
        fun home()                      // back to the home screen
    }

    private val prefs = activity.getSharedPreferences("intake_ui", Context.MODE_PRIVATE)
    var enabled: Boolean = !prefs.getBoolean("classic", false)
        private set

    private val root: LinearLayout = activity.findViewById(R.id.main)
    private val topBar: LinearLayout = activity.findViewById(R.id.topBar)
    private val appTitle: TextView = activity.findViewById(R.id.appTitle)
    private val classicViews: List<View> = listOf(
        activity.findViewById(R.id.logScroll), activity.findViewById(R.id.prompt),
        activity.findViewById(R.id.homeButtons), activity.findViewById(R.id.choiceScroll),
        activity.findViewById(R.id.input), activity.findViewById<View>(R.id.sendButton).parent as View)

    private val backArrow = Button(activity)
    private val progressBox = LinearLayout(activity)
    private val scroll = ScrollView(activity)
    private val content = LinearLayout(activity)
    private val bottomBar = LinearLayout(activity)
    private val skipButton = Button(activity)
    private val primaryButton = Button(activity)
    private val typed = EditText(activity)

    private var spec: JSONObject? = null
    private val picked = mutableListOf<String>()
    private var lastTyped = ""            // the patient's words just sent, shown again on "Here's what I understood"
    private var pendingSummary: String? = null
    private var mode = "home"             // "home", "visit", "summary", "log"

    private val regular = ResourcesCompat.getFont(activity, R.font.ibm_plex_sans)
    private val medium = ResourcesCompat.getFont(activity, R.font.ibm_plex_sans_medium)
    private val semibold = ResourcesCompat.getFont(activity, R.font.ibm_plex_sans_semibold)

    init {
        backArrow.text = "←"
        backArrow.textSize = 24f
        backArrow.setTextColor(color(R.color.text))
        backArrow.background = null
        backArrow.setOnClickListener { actions.back() }
        backArrow.visibility = View.GONE
        topBar.addView(backArrow, 0, LinearLayout.LayoutParams(dp(48), dp(48)))

        progressBox.orientation = LinearLayout.HORIZONTAL
        progressBox.setPadding(dp(16), dp(4), dp(16), dp(10))
        root.addView(progressBox, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(16), dp(8), dp(16), dp(24))
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.isFillViewport = true
        root.addView(scroll, 2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bottomBar.orientation = LinearLayout.HORIZONTAL
        bottomBar.setPadding(dp(12), dp(8), dp(12), dp(12))
        bottomBar.setBackgroundColor(Color.WHITE)
        styleButton(skipButton, filled = false)
        skipButton.text = "Skip"
        styleButton(primaryButton, filled = true)
        bottomBar.addView(skipButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottomBar.addView(primaryButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        root.addView(bottomBar, 3, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        typed.background = activity.getDrawable(R.drawable.answer_box)
        typed.setPadding(dp(14), dp(12), dp(14), dp(12))
        typed.textSize = 16f
        typed.typeface = regular
        typed.setTextColor(color(R.color.text))
        typed.setHintTextColor(color(R.color.text_secondary))
        typed.gravity = Gravity.TOP or Gravity.START
        typed.imeOptions = EditorInfo.IME_ACTION_DONE
        typed.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) primaryTapped()
            true
        }
        setVisible(enabled)
    }

    // ---------- switching between the card screens and the classic log ----------

    fun setClassic(classic: Boolean) {
        prefs.edit().putBoolean("classic", classic).apply()
        enabled = !classic
        setVisible(enabled)
    }

    // Card views shown and classic views hidden (or the other way round).
    private fun setVisible(cards: Boolean) {
        for (view in classicViews) {
            if (cards) view.visibility = View.GONE
        }
        if (!cards) {
            classicViews[0].visibility = View.VISIBLE                  // log
            classicViews[1].visibility = View.VISIBLE                  // prompt
            classicViews[4].visibility = View.VISIBLE                  // answer box
            classicViews[5].visibility = View.VISIBLE                  // Send / Back / Skip
        }
        scroll.visibility = if (cards) View.VISIBLE else View.GONE
        if (!cards) {
            progressBox.visibility = View.GONE
            bottomBar.visibility = View.GONE
            backArrow.visibility = View.GONE
        }
    }

    // Run test cases is a running log, so it uses the classic screen until it finishes.
    fun visitStarted(pythonFunction: String) {
        if (!enabled) return
        if (pythonFunction == "run_test_cases") {
            mode = "log"
            setVisible(false)
            return
        }
        mode = "visit"
        pendingSummary = null
        lastTyped = ""
        busy("Starting the visit...")
    }

    // ---------- home ----------

    fun showHome(message: String, modelReady: Boolean, modelText: String) {
        if (!enabled) return
        mode = "home"
        setVisible(true)
        classicViews[2].visibility = View.GONE        // the classic home buttons
        appTitle.text = activity.applicationInfo.loadLabel(activity.packageManager)
        backArrow.visibility = View.GONE
        progressBox.visibility = View.GONE
        bottomBar.visibility = View.GONE
        content.removeAllViews()

        val status = LinearLayout(activity)
        status.orientation = LinearLayout.HORIZONTAL
        status.addView(pill(if (modelReady) "●  On-device AI ready" else "●  Keyword matching (no AI)",
            if (modelReady) "#E7F6EC" else "#FFF4E0", if (modelReady) "#1B7A3A" else "#8A5A00"))
        status.addView(text("   Works offline", 14f, color(R.color.text_secondary)))
        status.gravity = Gravity.CENTER_VERTICAL
        content.addView(status)
        if (message.isNotEmpty()) content.addView(note(message, warning = false))

        val start = card()
        start.addView(text("Start a patient visit", 22f, color(R.color.text), semibold))
        start.addView(space(6))
        start.addView(text("Ask questions one at a time. Tap answers or type what the patient says.", 15f,
            color(R.color.text_secondary)))
        start.addView(space(14))
        val newVisit = Button(activity)
        styleButton(newVisit, filled = true)
        newVisit.text = "+  New visit"
        newVisit.setOnClickListener { actions.newVisit() }
        start.addView(newVisit, matchWidth())
        content.addView(start)

        val visits = try { JSONArray(actions.recentVisits()) } catch (error: Throwable) { JSONArray() }
        content.addView(sectionLabel("Recent visits"))
        if (visits.length() == 0) {
            content.addView(text("No visits yet.", 15f, color(R.color.text_secondary)))
        } else {
            val list = card(padding = 0)
            for (i in 0 until minOf(visits.length(), 5)) {
                val visit = visits.getJSONObject(i)
                val flags = visit.optInt("flags", 0)
                val row = listRow(visit.optString("complaint"), visit.optString("time") +
                    if (flags > 0) "  ·  ⚠ $flags red flag" + (if (flags > 1) "s" else "") else "",
                    if (flags > 0) "⚠" else "✓", flags > 0)
                val path = visit.optString("path")
                row.setOnClickListener { showSummary(actions.summaryFor(path), fromHome = true) }
                list.addView(row)
            }
            content.addView(list)
        }

        content.addView(sectionLabel("For testing"))
        val tools = card(padding = 0)
        tools.addView(toolRow("Run test cases", "The phone plays TC01-TC05 by itself") { actions.runTestCases() })
        tools.addView(toolRow("Load model", modelText) { actions.loadModel() })
        tools.addView(toolRow("Share visit files", "All saved visits as one .zip") { actions.shareVisits() })
        tools.addView(toolRow("Classic screen", "The scrolling layout of version 1.3") { actions.setClassic(true) })
        content.addView(tools)
        scroll.post { scroll.scrollTo(0, 0) }
    }

    // A message while something runs (starting, going back, copying the model).
    fun busy(message: String) {
        if (!enabled || mode == "log") return
        setVisible(true)
        bottomBar.visibility = View.GONE
        content.removeAllViews()
        content.addView(space(40))
        content.addView(text(message, 17f, color(R.color.text_secondary), medium, Gravity.CENTER))
    }

    // ---------- one question per screen ----------

    fun render(json: String) {
        val s = JSONObject(json)
        spec = s
        picked.clear()
        mode = "visit"
        setVisible(true)
        hideKeyboard()
        content.removeAllViews()
        val screen = s.optString("screen")
        val complaint = s.optString("complaint")
        appTitle.text = if (complaint.isNotEmpty()) complaint else "New visit"
        backArrow.visibility = View.VISIBLE
        drawProgress(s.optInt("stage"), s.optDouble("progress", 0.0))

        // Red flags stay at the top of every screen once raised
        val flags = s.optJSONArray("flags") ?: JSONArray()
        for (i in 0 until flags.length()) content.addView(banner("⚠  " + flags.getString(i), red = true))
        val possible = s.optJSONArray("possible") ?: JSONArray()
        for (i in 0 until possible.length()) {
            content.addView(banner("Please check: " + possible.getString(i), red = false))
        }
        if (flags.length() + possible.length() > 0) content.addView(space(6))

        if (s.optString("header").isNotEmpty() && screen != "confirm") {
            content.addView(sectionLabel(s.optString("header")))
        }
        content.addView(text(s.optString("title"), 24f, color(R.color.text), semibold))
        val help = s.optString("help")
        if (help.isNotEmpty() || s.optBoolean("explain")) {
            val row = LinearLayout(activity)
            row.gravity = Gravity.CENTER_VERTICAL
            row.addView(text(help, 15f, color(R.color.text_secondary)), LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (s.optBoolean("explain")) {
                val explain = text("ⓘ Explain", 15f, color(R.color.blue), medium)
                explain.setPadding(dp(12), dp(8), 0, dp(8))
                explain.setOnClickListener { answer("?") }
                row.addView(explain)
            }
            content.addView(space(4))
            content.addView(row)
        }
        // After "Explain": the simple explanation of the question (and of each option), in a light blue box
        val explained = s.optJSONArray("explained") ?: JSONArray()
        if (explained.length() > 0) {
            val box = card(padding = 12, background = "#EEF3FF", stroke = "#C7D5FB")
            box.addView(text("ⓘ  SIMPLE EXPLANATION", 12f, color(R.color.blue), semibold))
            for (i in 0 until explained.length()) {
                box.addView(space(4))
                box.addView(text(explained.getString(i).removePrefix("- ").removePrefix("Question: "), 14f,
                    color(R.color.text)))
            }
            box.addView(space(4))
            box.addView(text("Draft explanations, not checked by a clinician yet.", 12f, color(R.color.text_secondary)))
            content.addView(box)
        }
        val notes = s.optJSONArray("notes") ?: JSONArray()
        for (i in 0 until notes.length()) {
            val line = notes.getString(i)
            content.addView(note(line, warning = line.startsWith("Not sure") || line.startsWith("This question")))
        }
        content.addView(space(12))

        when (screen) {
            "options" -> drawOptions(s)
            "confirm" -> drawConfirm(s)
            "danger" -> drawDanger(s)
            "choice" -> drawChoice(s)
            else -> drawText(s)
        }
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun drawOptions(s: JSONObject) {
        val buttons = s.getJSONArray("buttons")
        val multi = s.optBoolean("multi")
        if (isAbdomenGrid(buttons)) {
            drawAbdomenGrid(buttons, multi)
        } else {
            for (i in 0 until buttons.length()) {
                val pair = buttons.getJSONArray(i)
                content.addView(optionButton(pair.getString(0), pair.getString(1), multi), matchWidth())
            }
        }
        content.addView(space(14))
        content.addView(text("Or type the patient's words", 15f, color(R.color.text), medium))
        content.addView(space(6))
        typed.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        typed.setSingleLine(false)
        typed.setHorizontallyScrolling(false)
        typed.minLines = 2
        typed.maxLines = 5
        typed.hint = "e.g. it hurts near my belly button"
        addTyped()
        showBottom(skip = true, primary = "Next")
        updatePrimary()
    }

    // "Which part of the abdomen": a 3 x 3 grid placed like the patient's body (as in June's v1.3 grid).
    private fun isAbdomenGrid(buttons: JSONArray): Boolean {
        val starts = listOf("Upper", "Upper", "Upper", "Middle", "Middle", "Middle", "Lower", "Lower", "Lower")
        return buttons.length() >= 9 && starts.indices.all { buttons.getJSONArray(it).getString(1).startsWith(starts[it]) }
    }

    private fun drawAbdomenGrid(buttons: JSONArray, multi: Boolean) {
        val names = listOf("Upper right", "Upper middle", "Upper left", "Middle right", "Middle", "Middle left",
            "Lower right", "Lower middle", "Lower left")
        val box = card(padding = 10)
        val sides = LinearLayout(activity)
        sides.addView(text("PATIENT'S RIGHT", 12f, color(R.color.text_secondary), medium),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sides.addView(text("PATIENT'S LEFT", 12f, color(R.color.text_secondary), medium, Gravity.END),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(sides)
        var row = LinearLayout(activity)
        for (i in 0 until 9) {
            if (i % 3 == 0) {
                row = LinearLayout(activity)
                row.isBaselineAligned = false
                box.addView(row)
            }
            val pair = buttons.getJSONArray(i)
            val term = pair.getString(1).substringAfter(" - ", "")
            val button = optionButton(pair.getString(0), names[i] + if (term.isEmpty()) "" else "\n$term", multi)
            button.gravity = Gravity.CENTER
            button.textSize = 14f
            button.minHeight = dp(72)
            row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).also {
                it.setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        content.addView(box)
        for (i in 9 until buttons.length()) {          // e.g. "All over"
            val pair = buttons.getJSONArray(i)
            content.addView(optionButton(pair.getString(0), pair.getString(1), multi), matchWidth())
        }
    }

    private fun optionButton(send: String, label: String, multi: Boolean): Button {
        val button = Button(activity)
        button.isAllCaps = false
        button.text = label
        button.textSize = 16f
        button.typeface = medium
        button.setTextColor(color(R.color.text))
        button.background = activity.getDrawable(R.drawable.option_button)
        button.backgroundTintList = null
        button.stateListAnimator = null
        button.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        button.minHeight = dp(52)
        button.setPadding(dp(16), dp(12), dp(16), dp(12))
        button.layoutParams = matchWidth()
        button.setOnClickListener {
            if (multi) {
                // Several answers: a tap ticks / un-ticks; "Next · N selected" sends them all ("2,6")
                if (picked.contains(send)) {
                    picked.remove(send)
                    button.isSelected = false
                    button.text = label
                } else {
                    picked.add(send)
                    button.isSelected = true
                    button.text = "✓  $label"
                }
                updatePrimary()
            } else {
                answer(send)                             // one answer: a tap sends it straight away
            }
        }
        return button
    }

    private fun drawConfirm(s: JSONObject) {
        val said = s.optString("said").ifEmpty { if (lastTyped.isNotEmpty() && !lastTyped.all { it.isDigit() || it == ',' }) lastTyped else "" }
        val header = s.optString("header")
        if (said.isNotEmpty() && header == "Here's what I understood") {
            content.addView(text("PATIENT SAID", 12f, color(R.color.text_secondary), medium, Gravity.END))
            content.addView(space(4))
            val bubble = text(said, 16f, Color.WHITE)
            bubble.background = rounded("#1F2937", null, 16)
            bubble.setPadding(dp(16), dp(12), dp(16), dp(12))
            content.addView(bubble)
            content.addView(space(12))
        }
        val box = card()
        box.addView(text(header, 18f, color(R.color.text), semibold))
        val chips = s.optJSONArray("chips") ?: JSONArray()
        if (chips.length() > 0) {
            box.addView(space(4))
            box.addView(text(if (header == "The patient said NO to") "Check these are things the patient does NOT have."
                else "Check this is what the patient said.", 14f, color(R.color.text_secondary)))
            box.addView(space(8))
            for (i in 0 until chips.length()) {
                box.addView(pill(chips.getString(i), "#EEF3FF", "#1D4ED8", big = true))
            }
        }
        if (s.optString("help").isNotEmpty() && chips.length() == 0) {
            box.addView(space(4))
            box.addView(text(s.optString("help"), 15f, color(R.color.text_secondary)))
        }
        box.addView(space(8))
        box.addView(text("🔒  Processed on this phone. Nothing leaves the device.", 13f, color(R.color.text_secondary)))
        content.addView(box)
        val buttons = s.getJSONArray("buttons")
        showTwoButtons(buttons.getJSONArray(0), buttons.getJSONArray(1))
    }

    private fun drawDanger(s: JSONObject) {
        val buttons = s.getJSONArray("buttons")
        for (i in 0 until buttons.length()) {
            val pair = buttons.getJSONArray(i)
            val button = Button(activity)
            styleButton(button, filled = false)
            button.text = pair.getString(1)
            button.minHeight = dp(60)
            if (pair.getString(0) == "y") {
                button.background = activity.getDrawable(R.drawable.red_flag_button)
                button.backgroundTintList = null
            }
            button.setOnClickListener { answer(pair.getString(0)) }
            content.addView(button, matchWidth())
        }
        bottomBar.visibility = View.GONE
    }

    private fun drawChoice(s: JSONObject) {
        val buttons = s.getJSONArray("buttons")
        for (i in 0 until buttons.length()) {
            val pair = buttons.getJSONArray(i)
            val button = optionButton(pair.getString(0), pair.getString(1), multi = false)
            button.minHeight = dp(60)
            content.addView(button, matchWidth())
        }
        showBottom(skip = true, primary = null)
    }

    private fun drawText(s: JSONObject) {
        val field = s.optString("field")
        if (field.isNotEmpty() && field != "number") {
            content.addView(text(field, 15f, color(R.color.text), medium))
            content.addView(space(6))
        }
        if (field == "number") {
            typed.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            typed.setSingleLine(true)
            typed.hint = "Years"
        } else {
            typed.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            typed.setSingleLine(false)
            typed.setHorizontallyScrolling(false)
            typed.minLines = 3
            typed.maxLines = 8
            typed.hint = "Type here"
        }
        addTyped()
        showBottom(skip = true, primary = "Next")
        typed.post {
            typed.requestFocus()
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(typed, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun addTyped() {
        (typed.parent as? ViewGroup)?.removeView(typed)
        typed.setText("")
        typed.addTextChangedListenerOnce()
        content.addView(typed, matchWidth())
    }

    private var watching = false
    private fun EditText.addTextChangedListenerOnce() {
        if (watching) return
        watching = true
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { updatePrimary() }
        })
    }

    // ---------- bottom buttons ----------

    private fun showBottom(skip: Boolean, primary: String?) {
        bottomBar.visibility = View.VISIBLE
        primaryButton.alpha = 1f
        skipButton.visibility = if (skip) View.VISIBLE else View.GONE
        skipButton.text = "Skip"
        skipButton.setOnClickListener { answer("") }
        primaryButton.visibility = if (primary != null) View.VISIBLE else View.GONE
        primaryButton.text = primary ?: ""
        primaryButton.setOnClickListener { primaryTapped() }
    }

    private fun showTwoButtons(left: JSONArray, right: JSONArray) {
        bottomBar.visibility = View.VISIBLE
        primaryButton.alpha = 1f
        skipButton.visibility = View.VISIBLE
        skipButton.text = left.getString(1)
        skipButton.setOnClickListener { answer(left.getString(0)) }
        primaryButton.visibility = View.VISIBLE
        primaryButton.text = "✓  " + right.getString(1)
        primaryButton.setOnClickListener { answer(right.getString(0)) }
    }

    private fun updatePrimary() {
        val s = spec ?: return
        if (s.optString("screen") != "options") return
        primaryButton.text = when {
            typed.text.toString().isNotBlank() -> "Next"
            picked.isNotEmpty() -> "Next · ${picked.size} selected"
            else -> "Next"
        }
        primaryButton.alpha = if (typed.text.toString().isNotBlank() || picked.isNotEmpty()) 1f else 0.5f
    }

    // Next: the typed words if there are any, otherwise the ticked options in list order.
    private fun primaryTapped() {
        val s = spec ?: return
        val words = typed.text.toString().trim()
        when {
            words.isNotEmpty() -> answer(words)
            s.optString("screen") == "options" && picked.isNotEmpty() ->
                answer(picked.sortedBy { it.toIntOrNull() ?: 0 }.joinToString(","))
            s.optString("screen") == "text" -> answer("")     // an empty story = skip, as before
        }
    }

    private fun answer(text: String) {
        if (text.isNotEmpty() && text != "?") lastTyped = text
        hideKeyboard()
        actions.send(text)
    }

    private fun hideKeyboard() {
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(root.windowToken, 0)
    }

    // ---------- progress: Patient · History · Past history · Family ----------

    private fun drawProgress(stage: Int, fraction: Double) {
        progressBox.visibility = View.VISIBLE
        progressBox.removeAllViews()
        val labels = listOf("Patient", "History", "Past history", "Family")
        for ((index, label) in labels.withIndex()) {
            val column = LinearLayout(activity)
            column.orientation = LinearLayout.VERTICAL
            val track = LinearLayout(activity)
            track.background = rounded("#E3E5E8", null, 4)
            val filled = when {
                index < stage -> 1.0
                index == stage -> fraction.coerceIn(0.08, 1.0)
                else -> 0.0
            }
            val bar = View(activity)
            bar.background = rounded("#1D4ED8", null, 4)
            track.addView(bar, LinearLayout.LayoutParams(0, dp(5), filled.toFloat()))
            track.addView(View(activity), LinearLayout.LayoutParams(0, dp(5), (1.0 - filled).toFloat()))
            column.addView(track, matchWidth())
            column.addView(text(label, 12f, color(if (index == stage) R.color.text else R.color.text_secondary),
                if (index == stage) medium else regular))
            progressBox.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also {
                it.setMargins(dp(3), 0, dp(3), 0)
            })
        }
    }

    // ---------- summary ----------

    fun summaryReady(json: String) {
        pendingSummary = json
    }

    // True while a visit is on the card screens (not the classic screen, not Run test cases).
    val showingVisit: Boolean get() = enabled && mode == "visit"

    // After the visit: the summary cards (or home, if there are none).
    fun visitFinished(): Boolean {
        if (!enabled || mode == "log") return false
        val summary = pendingSummary ?: return false
        showSummary(summary, fromHome = false)
        return true
    }

    fun showSummary(json: String, fromHome: Boolean) {
        val s = try { JSONObject(json) } catch (error: Throwable) { return }
        mode = "summary"
        setVisible(true)
        classicViews[2].visibility = View.GONE
        backArrow.visibility = View.GONE
        progressBox.visibility = View.GONE
        appTitle.text = "Visit summary"
        content.removeAllViews()
        content.addView(text("Visit saved on this phone · " + s.optString("time"), 14f, color(R.color.text_secondary)))
        content.addView(space(8))

        val flags = s.optJSONArray("flags") ?: JSONArray()
        if (flags.length() > 0) {
            val box = card(background = "#FDECEC", stroke = "#C81E1E")
            box.addView(text("⚠  RED FLAGS", 13f, color(R.color.red_flag), semibold))
            for (i in 0 until flags.length()) {
                val flag = flags.getJSONObject(i)
                box.addView(space(4))
                box.addView(text(flag.optString("level") + ": " + flag.optString("text"), 16f,
                    color(R.color.red_flag), medium))
            }
            content.addView(box)
        }
        val possible = s.optJSONArray("possible") ?: JSONArray()
        if (possible.length() > 0) {
            val box = card(background = "#FFF4E0", stroke = "#E5A100")
            box.addView(text("PLEASE CHECK (came up next to 'no' or 'not')", 13f, Color.parseColor("#8A5A00"), semibold))
            for (i in 0 until possible.length()) {
                val flag = possible.getJSONObject(i)
                box.addView(text(flag.optString("level") + ": " + flag.optString("text"), 15f, Color.parseColor("#8A5A00")))
            }
            content.addView(box)
        }

        val chief = card()
        chief.addView(sectionLabel("Chief complaint", inCard = true))
        chief.addView(text(s.optString("complaint"), 22f, color(R.color.text), semibold))
        chief.addView(text(s.optString("patient"), 15f, color(R.color.text_secondary)))
        content.addView(chief)

        if (s.optString("story").isNotEmpty()) {
            val story = card()
            story.addView(text("Patient's own words", 16f, color(R.color.text), semibold))
            story.addView(space(4))
            story.addView(text("“" + s.optString("story") + "”", 15f, color(R.color.text)))
            content.addView(story)
        }

        val sections = s.optJSONArray("sections") ?: JSONArray()
        for (i in 0 until sections.length()) {
            val section = sections.getJSONObject(i)
            val box = card()
            box.addView(text(section.optString("name"), 16f, color(R.color.text), semibold))
            val rows = section.getJSONArray("rows")
            for (j in 0 until rows.length()) {
                val row = rows.getJSONObject(j)
                box.addView(space(8))
                box.addView(text(row.optString("q"), 13f, color(R.color.text_secondary)))
                box.addView(text(row.optString("a"), 15f, color(R.color.text), medium))
                if (row.optString("said").isNotEmpty()) {
                    box.addView(text("Patient said: “" + row.optString("said") + "”", 13f, color(R.color.text_secondary)))
                }
            }
            content.addView(box)
        }

        chipCard("Denies", s.optJSONArray("denies"), "#F3F4F6", "#0B0B0C")
        chipCard("Patient unsure", s.optJSONArray("unsure"), "#FFF4E0", "#8A5A00")
        chipCard("Asked, no answer", s.optJSONArray("no_answer"), "#F3F4F6", "#5B5F66")

        val exam = s.optJSONArray("exam") ?: JSONArray()
        if (exam.length() > 0) {
            val box = card()
            box.addView(text("Physical exam to perform", 16f, color(R.color.text), semibold))
            for (i in 0 until exam.length()) {
                val group = exam.getJSONObject(i)
                box.addView(space(6))
                box.addView(text(group.optString("group").uppercase(), 12f, color(R.color.text_secondary), medium))
                val items = group.getJSONArray("items")
                for (j in 0 until items.length()) {
                    val check = CheckBox(activity)
                    check.text = items.getString(j)
                    check.textSize = 15f
                    check.typeface = regular
                    box.addView(check)
                }
            }
            content.addView(box)
        }
        content.addView(text(s.optString("ai") + (if (s.has("minutes") && !s.isNull("minutes"))
            "  ·  visit ${s.optDouble("minutes")} min" else ""), 13f, color(R.color.text_secondary)))

        // The full text summary (as before), for checking or copying
        val full = text(s.optString("text"), 13f, color(R.color.text))
        full.visibility = View.GONE
        full.setTextIsSelectable(true)
        val toggle = text("Show the full text summary", 15f, color(R.color.blue), medium)
        toggle.setPadding(0, dp(12), 0, dp(12))
        toggle.setOnClickListener {
            full.visibility = if (full.visibility == View.GONE) View.VISIBLE else View.GONE
            toggle.text = if (full.visibility == View.GONE) "Show the full text summary" else "Hide the full text summary"
        }
        content.addView(toggle)
        content.addView(full)

        bottomBar.visibility = View.VISIBLE
        skipButton.visibility = View.VISIBLE
        skipButton.text = "Home"
        skipButton.setOnClickListener { actions.home() }
        primaryButton.visibility = View.VISIBLE
        primaryButton.alpha = 1f
        primaryButton.text = "+  New visit"
        primaryButton.setOnClickListener { actions.newVisit() }
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun chipCard(title: String, items: JSONArray?, background: String, foreground: String) {
        if (items == null || items.length() == 0) return
        val box = card()
        box.addView(text("$title · ${items.length()}", 16f, color(R.color.text), semibold))
        box.addView(space(6))
        for (i in 0 until items.length()) box.addView(pill(items.getString(i), background, foreground))
        content.addView(box)
    }

    // ---------- small building blocks ----------

    private fun color(id: Int) = activity.getColor(id)

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun matchWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, dp(4), 0, dp(4)) }

    private fun space(height: Int): View {
        val view = View(activity)
        view.layoutParams = LinearLayout.LayoutParams(1, dp(height))
        return view
    }

    private fun text(value: String, size: Float, textColor: Int, face: Typeface? = regular,
                     gravity: Int = Gravity.START): TextView {
        val view = TextView(activity)
        view.text = value
        view.textSize = size
        view.setTextColor(textColor)
        view.typeface = face
        view.gravity = gravity
        view.setLineSpacing(dp(2).toFloat(), 1f)
        return view
    }

    private fun rounded(fill: String, stroke: String?, radius: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(Color.parseColor(fill))
        if (stroke != null) shape.setStroke(dp(1), Color.parseColor(stroke))
        shape.cornerRadius = dp(radius).toFloat()
        return shape
    }

    private fun card(padding: Int = 16, background: String = "#FFFFFF", stroke: String = "#E3E5E8"): LinearLayout {
        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        box.background = rounded(background, stroke, 14)
        box.setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        box.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, dp(6), 0, dp(6)) }
        return box
    }

    private fun sectionLabel(value: String, inCard: Boolean = false): TextView {
        val view = text(value.uppercase(), 12f, color(R.color.text_secondary), medium)
        view.letterSpacing = 0.06f
        if (!inCard) view.setPadding(0, dp(16), 0, dp(6))
        return view
    }

    private fun pill(value: String, background: String, foreground: String, big: Boolean = false): TextView {
        val view = text(value, if (big) 16f else 14f, Color.parseColor(foreground), medium)
        view.background = rounded(background, null, 20)
        view.setPadding(dp(12), dp(if (big) 8 else 5), dp(12), dp(if (big) 8 else 5))
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, dp(3), dp(6), dp(3)) }
        return view
    }

    private fun banner(value: String, red: Boolean): TextView {
        val view = text(value, 15f, if (red) color(R.color.red_flag) else Color.parseColor("#8A5A00"), semibold)
        view.background = rounded(if (red) "#FDECEC" else "#FFF4E0", if (red) "#C81E1E" else "#E5A100", 10)
        view.setPadding(dp(12), dp(10), dp(12), dp(10))
        view.layoutParams = matchWidth()
        return view
    }

    private fun note(value: String, warning: Boolean): TextView {
        val view = text(value, 14f, if (warning) Color.parseColor("#8A5A00") else color(R.color.text_secondary))
        view.background = rounded(if (warning) "#FFF4E0" else "#F3F4F6", null, 10)
        view.setPadding(dp(12), dp(8), dp(12), dp(8))
        view.layoutParams = matchWidth()
        return view
    }

    private fun listRow(title: String, subtitle: String, icon: String, alert: Boolean): LinearLayout {
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(14), dp(12), dp(14), dp(12))
        val badge = text(icon, 16f, if (alert) color(R.color.red_flag) else Color.parseColor("#1B7A3A"), semibold, Gravity.CENTER)
        badge.background = rounded(if (alert) "#FDECEC" else "#E7F6EC", null, 10)
        row.addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
        val texts = LinearLayout(activity)
        texts.orientation = LinearLayout.VERTICAL
        texts.setPadding(dp(12), 0, 0, 0)
        texts.addView(text(title, 16f, color(R.color.text), medium))
        texts.addView(text(subtitle, 13f, color(R.color.text_secondary)))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text("›", 22f, color(R.color.text_secondary)))
        return row
    }

    private fun toolRow(title: String, subtitle: String, action: () -> Unit): LinearLayout {
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(dp(16), dp(12), dp(16), dp(12))
        row.addView(text(title, 16f, color(R.color.text), medium))
        if (subtitle.isNotEmpty()) row.addView(text(subtitle, 13f, color(R.color.text_secondary)))
        row.setOnClickListener { action() }
        return row
    }

    private fun styleButton(button: Button, filled: Boolean) {
        button.isAllCaps = false
        button.textSize = 16f
        button.typeface = medium
        button.minHeight = dp(52)
        button.stateListAnimator = null
        button.backgroundTintList = null
        button.background = if (filled) rounded("#1D4ED8", null, 10) else rounded("#FFFFFF", "#C4C8CE", 10)
        button.setTextColor(if (filled) Color.WHITE else color(R.color.text))
        button.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(dp(4), dp(4), dp(4), dp(4)) }
    }
}
//----- end of Lia's code -----
