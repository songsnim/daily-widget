package dev.daily.widget

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.daily.widget.Ui.dp
import dev.daily.widget.Ui.round
import dev.daily.widget.Ui.text
import dev.daily.widget.Ui.topRound
import kotlinx.coroutines.runBlocking
import java.time.LocalDate

// A day's "### Journal" section in one text box; written through Store when the sheet closes or the day changes.
class JournalSheetActivity : Activity() {
    companion object { const val DATE = "date" }

    private lateinit var date: LocalDate
    private lateinit var field: EditText
    private lateinit var label: TextView
    private var saved = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Store.state.value == null) runBlocking { Store.refresh(this@JournalSheetActivity) }
        date = intent.getStringExtra(DATE)?.let(LocalDate::parse) ?: LocalDate.now()

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = topRound(Ui.SHEET, 24)
            isClickable = true
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = maxOf(insets.getInsets(WindowInsets.Type.systemBars()).bottom,
                    insets.getInsets(WindowInsets.Type.ime()).bottom)
                v.setPadding(dp(24), dp(28), dp(24), dp(16) + bottom)
                insets
            }
        }
        label = text("", 14f, Ui.SUB).apply { setPadding(0, dp(6), 0, 0) }
        // Same header as the goal sheet: title and day on the left, ‹ › to the day before / after.
        sheet.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Journal", 20f, bold = true))
                addView(label)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            listOf("‹" to -1L, "›" to 1L).forEach { (arrow, delta) ->
                addView(text(arrow, 26f, Ui.SUB, bold = true).apply {
                    gravity = Gravity.CENTER
                    setOnClickListener { save(); date = date.plusDays(delta); load() }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(16) })
        field = EditText(this).apply {
            hint = "오늘 있었던 일, 생각"
            setHintTextColor(Ui.SUB)
            setTextColor(Ui.TEXT)
            textSize = 16f
            gravity = Gravity.TOP
            minLines = 6
            maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = round(Ui.SURFACE, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        sheet.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(FrameLayout(this).apply {
            setOnClickListener { finish() }
            addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        })
        load()
        field.requestFocus()
        field.post { getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }
    }

    // Reads the optimistic copy, so a day just left shows its edit even while the write is still running.
    private fun load() {
        val file = Vault.daily(date)
        saved = Journal.get(Store.state.value?.note(file) ?: Vault.read(file))
        label.text = Store.dayLabel(date)
        label.setTextColor(if (date == LocalDate.now()) Ui.BLUE else Ui.SUB)
        field.setText(saved)
        field.setSelection(field.text.length)
    }

    private fun save() {
        val body = field.text.toString().trim()
        if (body == saved) return
        saved = body
        Store.commit(this, Vault.daily(date), "Daily", "Journal", null) { Journal.set(it, body) }
    }

    override fun onPause() {
        save()
        super.onPause()
    }
}
