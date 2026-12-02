package dev.daily.widget

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import dev.daily.widget.Ui.button
import dev.daily.widget.Ui.dp
import dev.daily.widget.Ui.round
import dev.daily.widget.Ui.text
import dev.daily.widget.Ui.topRound
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Quick capture into Zettelkasten/Fleeting. The draft lives in prefs until 저장 writes it as a new note
// ("yyMMdd 제목.md" from the Fleeting Note template), so closing the sheet never loses it.
class FleetingSheetActivity : Activity() {
    companion object {
        fun draft(ctx: Context) = ctx.getSharedPreferences("fleeting", Context.MODE_PRIVATE)

        // "yyMMdd title.md", or "yyMMdd HHmmss.md" untitled (the vault's own pattern); " 2", " 3"… when taken.
        fun file(title: String, now: LocalDateTime): File {
            val dir = File(Vault.root, "Zettelkasten/Fleeting")
            val clean = title.replace(Regex("""[\\/:*?"<>|#^\[\]]"""), " ").replace(Regex("""\s+"""), " ").trim()
            val base = now.format(DateTimeFormatter.ofPattern("yyMMdd")) + " " +
                clean.ifEmpty { now.format(DateTimeFormatter.ofPattern("HHmmss")) }
            return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$base.md" else "$base $it.md") }.first { !it.exists() }
        }
    }

    private lateinit var title: EditText
    private lateinit var body: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        sheet.addView(text("Fleeting note", 20f, bold = true))
        sheet.addView(text("Zettelkasten/Fleeting에 새 노트로 저장", 14f, Ui.SUB).apply { setPadding(0, dp(6), 0, dp(16)) })
        fun field() = EditText(this).apply {
            setHintTextColor(Ui.SUB)
            setTextColor(Ui.TEXT)
            textSize = 16f
            background = round(Ui.SURFACE, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        title = field().apply {
            hint = "제목 (비우면 시각)"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
        }
        body = field().apply {
            hint = "떠오른 생각"
            gravity = Gravity.TOP
            minLines = 6
            maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        draft(this).let { title.setText(it.getString("title", "")); body.setText(it.getString("body", "")) }
        sheet.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        sheet.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        sheet.addView(button("저장", Ui.BLUE) { save() })

        setContentView(FrameLayout(this).apply {
            setOnClickListener { finish() }
            addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        })
        body.requestFocus()
        body.setSelection(body.text.length)
        body.post { getSystemService(InputMethodManager::class.java).showSoftInput(body, 0) }
    }

    private fun save() {
        val text = body.text.toString().trim()
        if (text.isEmpty()) return Toast.makeText(this, "내용을 적어 주세요", Toast.LENGTH_SHORT).show()
        // The draft is cleared below, so refuse up front when the write can't land.
        if (!Environment.isExternalStorageManager() || !Vault.root.exists())
            return Toast.makeText(this, "저장 실패: vault에 접근할 수 없어요", Toast.LENGTH_SHORT).show()
        Store.commit(this, file(title.text.toString(), LocalDateTime.now()), "Fleeting Note", "Fleeting note", "Fleeting note 저장했어요") {
            Idea.set(it, text)
        }
        title.setText("")
        body.setText("")
        finish() // onPause clears the stored draft
    }

    override fun onPause() {
        draft(this).edit().putString("title", title.text.toString()).putString("body", body.text.toString()).apply()
        super.onPause()
    }
}
