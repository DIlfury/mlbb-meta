package com.mlbbhelper.draft

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Обучение: показывает каждый слот с последнего снимка и что в нём распознано.
 * Нажмите «Указать», выберите героя (или «Пусто») — картинка сохранится как эталон,
 * и в следующий раз этот герой будет узнан автоматически.
 */
class TeachActivity : Activity() {
    companion object { const val EXTRA_PROFILE = "profile" }

    private lateinit var matcher: HeroMatcher
    private var meta: Meta? = null

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Обучение распознаванию"
        matcher = HeroMatcher(this)
        meta = MetaRepository.load(this)
        val bmp = Recognition.loadLast(this)
        val profile = intent.getStringExtra(EXTRA_PROFILE) ?: SlotLayout.DRAFT
        val slots = SlotLayout.load(this, profile)
        if (bmp == null || slots.isEmpty()) {
            Toast.makeText(this, "Нет снимка или калибровки", Toast.LENGTH_LONG).show(); finish(); return
        }
        if (meta == null) {
            Toast.makeText(this, "Сначала загрузите данные (meta.json) — нужен список героев", Toast.LENGTH_LONG).show()
            finish(); return
        }

        val snap = Recognition.analyze(bmp, slots, matcher)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), dp(8f), dp(12f), dp(8f)) }
        val counters = HashMap<SlotType, Int>()
        val rows = snap.results.map { r ->
            val n = (counters[r.slot.type] ?: 0) + 1; counters[r.slot.type] = n
            r to "${r.slot.type.label} $n"
        }.sortedBy { if (it.first.label == null) 0 else 1 } // нераспознанные сверху

        for ((r, title) in rows) list.addView(row(r, title))

        val done = Button(this).apply {
            text = "Готово — пересчитать советы"
            setOnClickListener {
                startService(Intent(this@TeachActivity, OverlayService::class.java)
                    .setAction(OverlayService.ACTION_RECOMPUTE).putExtra(EXTRA_PROFILE, profile))
                finish()
            }
        }
        list.addView(done)
        setContentView(ScrollView(this).apply { addView(list) })
    }

    private fun describe(label: String?, score: Float): String = when (label) {
        null -> "❓ не распознан"
        HeroMatcher.EMPTY -> "пусто"
        else -> "${meta?.name(label) ?: label}  (${String.format(Locale.US, "%.0f", score * 100)}%)"
    }

    private fun row(r: SlotResult, title: String): LinearLayout {
        val img = ImageView(this).apply { setImageBitmap(r.crop) }
        val tv = TextView(this).apply {
            text = "$title: ${describe(r.label, r.score)}"
            textSize = 15f
            setTextColor(if (r.label == null) Color.rgb(255, 120, 80) else Color.LTGRAY)
            setPadding(dp(12f), 0, dp(8f), 0)
        }
        val btn = Button(this).apply {
            text = "Указать"
            setOnClickListener {
                chooseHero { slug ->
                    matcher.addTemplate(slug, r.crop)
                    tv.text = "$title: ✅ ${if (slug == HeroMatcher.EMPTY) "пусто" else meta?.name(slug)}"
                    tv.setTextColor(Color.rgb(120, 220, 120))
                }
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4f), 0, dp(4f))
            addView(img, LinearLayout.LayoutParams(dp(56f), dp(56f)))
            addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(btn)
        }
    }

    private fun chooseHero(onPick: (String) -> Unit) {
        val m = meta ?: return
        val emptyLabel = "— Пусто (нет героя) —"
        val byName = LinkedHashMap<String, String>()
        byName[emptyLabel] = HeroMatcher.EMPTY
        m.heroes.values.sortedBy { it.name }.forEach { byName[it.name] = it.slug }

        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList(byName.keys))
        val search = EditText(this).apply { hint = "Поиск героя (на английском)"; setSingleLine(true) }
        val lv = ListView(this).apply { this.adapter = adapter }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), 0)
            addView(search)
            addView(lv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(260f)))
        }
        val dialog = AlertDialog.Builder(this).setTitle("Какой это герой?").setView(box)
            .setNegativeButton("Отмена", null).create()
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { adapter.filter.filter(s) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        lv.setOnItemClickListener { _, _, pos, _ ->
            val name = adapter.getItem(pos) ?: return@setOnItemClickListener
            byName[name]?.let(onPick)
            dialog.dismiss()
        }
        dialog.show()
    }
}
