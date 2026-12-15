package com.mlbbhelper.draft

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/*
 * Экраны, которые открываются ПОВЕРХ игры (окна поверх других приложений),
 * чтобы не переключаться из Mobile Legends в другое приложение.
 */

private fun Context.dp(v: Float) =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

private fun Context.card(): GradientDrawable = GradientDrawable().apply {
    cornerRadius = dp(14f).toFloat()
    setColor(Color.argb(240, 14, 16, 28))
    setStroke(dp(1f), Color.argb(160, 255, 196, 0))
}

private fun Context.label(t: String, size: Float = 13f, color: Int = Color.WHITE) = TextView(this).apply {
    text = t; textSize = size; setTextColor(color)
}

/** Компактная кнопка: без больших системных отступов, чтобы всё помещалось на экране. */
fun Context.smallButton(t: String, onClick: () -> Unit) = Button(this).apply {
    text = t; textSize = 12f
    isAllCaps = false
    minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
    setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
    setOnClickListener { onClick() }
}

private fun weighted() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

/** Размер всего экрана в альбомной ориентации — так же, как кадр записи экрана. */
private fun realLandscapeSize(ctx: Context): Pair<Int, Int> {
    val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val m = DisplayMetrics()
    @Suppress("DEPRECATION")
    wm.defaultDisplay.getRealMetrics(m)
    return maxOf(m.widthPixels, m.heightPixels) to minOf(m.widthPixels, m.heightPixels)
}

// =====================================================================
// Калибровка: прозрачный слой поверх живого экрана игры
// =====================================================================

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CalibrationScreen(
    private val ctx: Context,
    private val profile: String,
    private val onClose: (saved: Boolean) -> Unit,
) {
    private val isBoard = profile == SlotLayout.SCOREBOARD
    private val slots = ArrayList(SlotLayout.load(ctx, profile))
    private var size = slots.lastOrNull()?.size ?: if (isBoard) 0.08f else 0.12f
    private lateinit var hint: TextView
    private lateinit var bar: LinearLayout
    private var barOnTop = false

    private val colors = mapOf(
        SlotType.ALLY to Color.rgb(60, 160, 255),
        SlotType.ENEMY to Color.rgb(255, 70, 70),
        SlotType.BAN to Color.rgb(220, 220, 220)
    )

    private val canvas = object : View(ctx) {
        private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 5f }
        private val fill = Paint().apply { style = Paint.Style.FILL }
        private val text = Paint().apply { textSize = 30f; isFakeBoldText = true }
        private val loc = IntArray(2)

        override fun onDraw(c: Canvas) {
            c.drawColor(Color.argb(40, 0, 0, 0))
            getLocationOnScreen(loc)
            val (w, h) = realLandscapeSize(ctx)
            val counters = HashMap<SlotType, Int>()
            for (s in slots) {
                val r = s.rect(w, h)
                val col = colors.getValue(s.type)
                val n = (counters[s.type] ?: 0) + 1; counters[s.type] = n
                val l = (r.left - loc[0]).toFloat(); val t = (r.top - loc[1]).toFloat()
                val rr = (r.right - loc[0]).toFloat(); val bb = (r.bottom - loc[1]).toFloat()
                fill.color = Color.argb(50, Color.red(col), Color.green(col), Color.blue(col))
                stroke.color = col; text.color = col
                c.drawRect(l, t, rr, bb, fill)
                c.drawRect(l, t, rr, bb, stroke)
                c.drawText(if (s.type == SlotType.BAN) "B$n" else "$n", l + 6, t + 32, text)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_UP) {
                getLocationOnScreen(loc)
                val (w, h) = realLandscapeSize(ctx)
                val t = nextType()
                if (t != null && slots.size < 20) {
                    slots.add(Slot(t, (e.x + loc[0]) / w, (e.y + loc[1]) / h, size))
                    refresh()
                }
            }
            return true
        }
    }

    val view: View = FrameLayout(ctx).apply {
        addView(canvas, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.TOP))
        hint = ctx.label("", 13f)
        val seek = SeekBar(ctx).apply {
            max = 22
            progress = ((size * 100).toInt() - 3).coerceIn(0, 22)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    size = (p + 3) / 100f
                    if (fromUser && slots.isNotEmpty()) { val l = slots.removeAt(slots.size - 1); slots.add(l.copy(size = size)) }
                    refresh()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val row1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ctx.smallButton("↶ Отменить") { if (slots.isNotEmpty()) slots.removeAt(slots.size - 1); refresh() }, weighted())
            addView(ctx.smallButton("Заново") { slots.clear(); refresh() }, weighted())
            addView(ctx.smallButton("⇅ Панель") { moveBar() }, weighted())
        }
        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ctx.smallButton("✕ Выйти") { onClose(false) }, weighted())
            addView(ctx.smallButton("✓ Готово") { save() }.apply { setTextColor(Color.rgb(120, 220, 120)) }, weighted())
        }
        bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(10f), ctx.dp(6f), ctx.dp(10f), ctx.dp(4f))
            background = ctx.card()
            addView(hint)
            addView(ctx.label("Размер квадрата:", 11f, Color.LTGRAY))
            addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(row1)
            addView(row2)
        }
        addView(bar, FrameLayout.LayoutParams(ctx.dp(330f), FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        // Крестик в углу — выйти можно всегда, даже если панель где-то мешает
        addView(ctx.smallButton("✕") { onClose(false) }.apply {
            textSize = 16f
            background = ctx.card()
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { topMargin = ctx.dp(8f); rightMargin = ctx.dp(8f) })
        refresh()
    }

    private fun moveBar() {
        barOnTop = !barOnTop
        bar.layoutParams = FrameLayout.LayoutParams(ctx.dp(330f), FrameLayout.LayoutParams.WRAP_CONTENT,
            (if (barOnTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL)
    }

    private fun nextType(): SlotType? {
        val a = slots.count { it.type == SlotType.ALLY }
        val e = slots.count { it.type == SlotType.ENEMY }
        return when { a < 5 -> SlotType.ALLY; e < 5 -> SlotType.ENEMY; isBoard -> null; else -> SlotType.BAN }
    }

    private fun refresh() {
        val t = nextType()
        val n = if (t == null) 0 else slots.count { it.type == t } + 1
        val where = if (isBoard) "в таблице матча" else "на драфте"
        hint.text = when (t) {
            SlotType.ALLY -> "Нажмите на портрет СВОЕГО героя №$n из 5 $where"
            SlotType.ENEMY -> "Нажмите на портрет ВРАЖЕСКОГО героя №$n из 5 $where"
            SlotType.BAN -> "Баны — по желанию (уменьшите квадрат). Или «✓ Готово»"
            null -> "Все 10 героев отмечены — «✓ Готово»"
        }
        canvas.invalidate()
    }

    private fun save() {
        if (slots.none { it.type == SlotType.ENEMY }) {
            Toast.makeText(ctx, "Отметьте хотя бы вражеские слоты", Toast.LENGTH_SHORT).show(); return
        }
        SlotLayout.save(ctx, slots, profile)
        Toast.makeText(ctx, "Сохранено: ${slots.size} слотов", Toast.LENGTH_SHORT).show()
        onClose(true)
    }
}

// =====================================================================
// Выбор героя из списка (поиск) — общий для обучения и ручного выбора
// =====================================================================

private class HeroPicker(
    private val ctx: Context,
    private val meta: Meta,
    private val withEmpty: Boolean,
    private val isSelected: (String) -> Boolean,
    private val onPick: (String) -> Unit,
) {
    private val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val search = EditText(ctx).apply {
        hint = "Поиск героя (на английском)"; setSingleLine(true)
        setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { fill() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(search)
        addView(ScrollView(ctx).apply { addView(grid) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    init { fill() }

    fun clearSearch() { search.setText("") }

    fun fill() {
        grid.removeAllViews()
        val q = search.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
        val items = ArrayList<Pair<String, String>>()
        if (withEmpty && q.isEmpty()) items.add(HeroMatcher.EMPTY to "— Пусто —")
        meta.heroes.values.sortedBy { it.name }
            .filter { q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q) }
            .forEach { items.add(it.slug to it.name) }
        var row: LinearLayout? = null
        items.forEachIndexed { i, (slug, name) ->
            if (i % 4 == 0) { row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }; grid.addView(row) }
            val sel = isSelected(slug)
            row?.addView(ctx.smallButton((if (sel) "✓ " else "") + name) { onPick(slug) }.apply {
                textSize = 11f
                if (sel) setTextColor(Color.rgb(255, 196, 0))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val rem = items.size % 4
        if (rem != 0) repeat(4 - rem) {
            row?.addView(TextView(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }
}

// =====================================================================
// Обучение распознаванию — окно поверх игры
// =====================================================================

class TeachScreen(
    private val ctx: Context,
    private val profile: String,
    private val onClose: (changed: Boolean) -> Unit,
) {
    private val matcher = HeroMatcher(ctx)
    private val meta = MetaRepository.load(ctx)
    private var changed = false
    private var current: SlotResult? = null
    private var currentLabel: TextView? = null

    private val slotList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val listScroll = ScrollView(ctx).apply { addView(slotList) }
    private val pickerBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private val title = ctx.label("Обучение: выберите героя из подсказок или «Другой…»", 13f, Color.rgb(255, 196, 0))
    private var picker: HeroPicker? = null

    val view: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(12f), ctx.dp(8f), ctx.dp(12f), ctx.dp(8f))
        background = ctx.card()
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ctx.smallButton("Готово") { onClose(changed) })
        }
        addView(header)
        val body = FrameLayout(ctx).apply {
            addView(listScroll)
            addView(pickerBox)
        }
        addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        build()
    }

    private fun describe(label: String?, score: Float): String = when (label) {
        null -> "❓ не распознан"
        HeroMatcher.EMPTY -> "пусто"
        else -> "${meta?.name(label) ?: label} (${String.format(Locale.US, "%.0f", score * 100)}%)"
    }

    private fun build() {
        val bmp = Recognition.loadLast(ctx)
        val slots = SlotLayout.load(ctx, profile)
        val m = meta
        if (bmp == null || slots.isEmpty() || m == null) {
            slotList.addView(ctx.label(if (m == null) "Сначала загрузите данные (meta.json) в приложении." else "Нет снимка или калибровки."))
            return
        }
        picker = HeroPicker(ctx, m, withEmpty = true, isSelected = { false }) { slug -> picked(slug) }
        pickerBox.addView(ctx.smallButton("← Назад к слотам") { showList() })
        pickerBox.addView(picker!!.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val board = profile == SlotLayout.SCOREBOARD
        val snap = Recognition.analyze(bmp, slots, matcher, board)
        val unknownRows = ArrayList<Pair<SlotResult, TextView>>()
        if (snap.unknown > 0) slotList.addView(ctx.smallButton("Все нераспознанные — пусто") {
            unknownRows.toList().forEach { (r, tv) -> current = r; currentLabel = tv; picked(HeroMatcher.EMPTY) }
            unknownRows.clear()
        })
        val counters = HashMap<SlotType, Int>()
        snap.results.map { r ->
            val n = (counters[r.slot.type] ?: 0) + 1; counters[r.slot.type] = n
            r to "${r.slot.type.label} $n"
        }.sortedBy { if (it.first.label == null) 0 else 1 }.forEach { (r, name) ->
            val tv = ctx.label("$name: ${describe(r.label, r.score)}", 14f,
                if (r.label == null) Color.rgb(255, 120, 80) else Color.LTGRAY).apply { setPadding(ctx.dp(10f), 0, ctx.dp(6f), 0) }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ctx.dp(3f), 0, 0)
                addView(ImageView(ctx).apply { setImageBitmap(r.crop) }, LinearLayout.LayoutParams(ctx.dp(48f), ctx.dp(48f)))
                addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ctx.smallButton("Пусто") { current = r; currentLabel = tv; picked(HeroMatcher.EMPTY); unknownRows.removeAll { it.first === r } })
                addView(ctx.smallButton("Другой…") { current = r; currentLabel = tv; showPicker("$name — какой это герой?") })
            }
            if (r.label == null) unknownRows.add(r to tv)
            slotList.addView(row)
            // Подсказки: самые похожие герои — выбор в одно касание
            val hints = matcher.suggest(r.crop, board).filter { it != r.label }
            if (hints.isNotEmpty()) {
                val hintRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(ctx.dp(56f), 0, 0, ctx.dp(4f))
                    addView(ctx.label("Это: ", 12f, Color.GRAY))
                    hints.forEach { slug ->
                        addView(ctx.smallButton(m.name(slug)) {
                            current = r; currentLabel = tv; picked(slug); unknownRows.removeAll { it.first === r }
                        }.apply { textSize = 11f })
                    }
                }
                slotList.addView(HorizontalScrollView(ctx).apply { addView(hintRow) })
            }
        }
    }

    private fun showPicker(t: String) {
        title.text = t
        picker?.clearSearch()
        listScroll.visibility = View.GONE
        pickerBox.visibility = View.VISIBLE
    }

    private fun showList() {
        title.text = "Обучение: выберите героя из подсказок или «Другой…»"
        pickerBox.visibility = View.GONE
        listScroll.visibility = View.VISIBLE
    }

    private fun picked(slug: String) {
        val r = current ?: return
        matcher.addTemplate(slug, r.crop)
        changed = true
        currentLabel?.apply {
            text = text.toString().substringBefore(":") + ": ✅ " + (if (slug == HeroMatcher.EMPTY) "пусто" else meta?.name(slug))
            setTextColor(Color.rgb(120, 220, 120))
        }
        showList()
    }
}

// =====================================================================
// Ручной выбор врагов и своего героя — окно поверх игры
// =====================================================================

class ManualPickScreen(
    private val ctx: Context,
    private val meta: Meta,
    private val onClose: (saved: Boolean) -> Unit,
) {
    private val st = DraftMemory.load(ctx)
    private val enemies = ArrayList(st.enemies.take(5))
    private val allies = ArrayList(st.allies.take(5))
    private var me: String? = st.me
    private var target = "enemy"   // enemy / ally / me
    private val pickingMe get() = target == "me"
    private val status = ctx.label("", 13f)
    private lateinit var modeEnemy: Button
    private lateinit var modeAlly: Button
    private lateinit var modeMe: Button
    private val picker = HeroPicker(ctx, meta, withEmpty = false,
        isSelected = { when (target) { "me" -> it == me; "ally" -> it in allies; else -> it in enemies } }) { toggle(it) }

    val view: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(12f), ctx.dp(8f), ctx.dp(12f), ctx.dp(8f))
        background = ctx.card()
        modeEnemy = ctx.smallButton("🔴 Враги") { target = "enemy"; refresh() }
        modeAlly = ctx.smallButton("🔵 Союзники") { target = "ally"; refresh() }
        modeMe = ctx.smallButton("🙂 Мой герой") { target = "me"; refresh() }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(modeEnemy); addView(modeAlly); addView(modeMe)
            addView(ctx.smallButton("Очистить") { enemies.clear(); allies.clear(); me = null; refresh() })
            addView(ctx.smallButton("Отмена") { onClose(false) })
            addView(ctx.smallButton("Готово") { save() })
        }
        addView(HorizontalScrollView(ctx).apply { addView(top) })
        addView(status)
        addView(picker.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        refresh()
    }

    private fun refresh() {
        fun names(l: List<String>) = if (l.isEmpty()) "—" else l.joinToString(", ") { meta.name(it) }
        status.text = "Враги (${enemies.size}/5): ${names(enemies)}\nСоюзники (${allies.size}/5): ${names(allies)}\n" +
                "Мой герой: ${me?.let { meta.name(it) } ?: "—"}   •   выбираете " +
                when (target) { "me" -> "СВОЕГО героя"; "ally" -> "СОЮЗНИКОВ"; else -> "ВРАГОВ" }
        modeEnemy.alpha = if (target == "enemy") 1f else 0.5f
        modeAlly.alpha = if (target == "ally") 1f else 0.5f
        modeMe.alpha = if (target == "me") 1f else 0.5f
        picker.fill()
    }

    private fun toggle(slug: String) {
        when (target) {
            "me" -> {
                me = if (me == slug) null else slug
                enemies.remove(slug)
                me?.let { if (it !in allies && allies.size < 5) allies.add(it) }
            }
            "ally" -> {
                if (slug in allies) { allies.remove(slug); if (me == slug) me = null }
                else if (allies.size < 5) { allies.add(slug); enemies.remove(slug) }
                else Toast.makeText(ctx, "Уже выбрано 5 союзников", Toast.LENGTH_SHORT).show()
            }
            else -> {
                if (slug in enemies) enemies.remove(slug)
                else if (enemies.size < 5) { enemies.add(slug); allies.remove(slug); if (me == slug) me = null }
                else Toast.makeText(ctx, "Уже выбрано 5 врагов", Toast.LENGTH_SHORT).show()
            }
        }
        refresh()
    }

    private fun save() {
        if (enemies.isEmpty() && allies.isEmpty()) { Toast.makeText(ctx, "Выберите хотя бы одного героя", Toast.LENGTH_SHORT).show(); return }
        DraftMemory.saveDraft(ctx, allies.toList(), enemies.toList(), st.bans)
        DraftMemory.setMe(ctx, me)
        onClose(true)
    }
}
