package com.mlbbhelper.draft

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Ручной выбор героев матча — для режимов без драфта (Классика, Бравл и т. п.)
 * или если таблица не распознаётся. Выбираете до 5 врагов и своего героя.
 */
class ManualPickActivity : Activity() {

    private lateinit var meta: Meta
    private val enemies = ArrayList<String>()
    private var me: String? = null
    private var pickingMe = false

    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private lateinit var modeEnemy: Button
    private lateinit var modeMe: Button

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        meta = MetaRepository.load(this) ?: run {
            Toast.makeText(this, "Сначала загрузите данные (meta.json)", Toast.LENGTH_LONG).show(); finish(); return
        }
        val st = DraftMemory.load(this)
        enemies.addAll(st.enemies.take(5))
        me = st.me

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }
        status = TextView(this).apply { textSize = 14f; setPadding(0, 0, 0, dp(4f)) }
        modeEnemy = Button(this).apply { text = "🔴 Враги"; setOnClickListener { pickingMe = false; refresh() } }
        modeMe = Button(this).apply { text = "🙂 Мой герой"; setOnClickListener { pickingMe = true; refresh() } }
        val clear = Button(this).apply { text = "Очистить"; setOnClickListener { enemies.clear(); me = null; refresh() } }
        val done = Button(this).apply { text = "Готово"; setOnClickListener { save() } }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(modeEnemy); addView(modeMe); addView(clear); addView(done)
        }
        search = EditText(this).apply {
            hint = "Поиск героя (на английском)"; setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { fillList() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(HorizontalScrollView(this).apply { addView(top) })
        root.addView(status)
        root.addView(search)
        root.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        val e = if (enemies.isEmpty()) "—" else enemies.joinToString(", ") { meta.name(it) }
        status.text = "Враги (${enemies.size}/5): $e\nМой герой: ${me?.let { meta.name(it) } ?: "—"}\n" +
                if (pickingMe) "Сейчас выбираете: СВОЕГО героя" else "Сейчас выбираете: ВРАГОВ"
        modeEnemy.alpha = if (pickingMe) 0.5f else 1f
        modeMe.alpha = if (pickingMe) 1f else 0.5f
        fillList()
    }

    private fun fillList() {
        list.removeAllViews()
        val q = search.text?.toString()?.trim()?.lowercase() ?: ""
        val heroes = meta.heroes.values.sortedBy { it.name }.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        var row: LinearLayout? = null
        heroes.forEachIndexed { i, h ->
            if (i % 4 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                list.addView(row)
            }
            val selected = if (pickingMe) h.slug == me else h.slug in enemies
            row?.addView(Button(this).apply {
                text = (if (selected) "✓ " else "") + h.name
                textSize = 12f
                if (selected) setTextColor(if (pickingMe) Color.rgb(90, 200, 255) else Color.rgb(255, 110, 90))
                setOnClickListener { toggle(h.slug) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        // выравниваем последний ряд
        val rem = heroes.size % 4
        if (rem != 0) repeat(4 - rem) {
            row?.addView(TextView(this), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun toggle(slug: String) {
        if (pickingMe) {
            me = if (me == slug) null else slug
            enemies.remove(slug)
        } else {
            if (slug in enemies) enemies.remove(slug)
            else if (enemies.size < 5) { enemies.add(slug); if (me == slug) me = null }
            else Toast.makeText(this, "Уже выбрано 5 врагов", Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private fun save() {
        if (enemies.isEmpty()) {
            Toast.makeText(this, "Выберите хотя бы одного врага", Toast.LENGTH_SHORT).show(); return
        }
        DraftMemory.saveDraft(this, listOfNotNull(me), enemies.toList(), emptyList())
        DraftMemory.setMe(this, me)
        startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW_ITEMS))
        finish()
    }
}
