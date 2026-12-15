package com.mlbbhelper.draft

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Калибровка: на снимке драфта пользователь по очереди нажимает на центр каждого слота:
 * 5 своих героев → 5 вражеских → баны (сколько видно). Размер квадрата — ползунком.
 */
class CalibrationActivity : Activity() {

    companion object { const val EXTRA_PROFILE = "profile" }

    private val slots = ArrayList<Slot>()
    private var size = 0.12f
    private var profile = SlotLayout.DRAFT
    private val isBoard get() = profile == SlotLayout.SCOREBOARD
    private lateinit var view: CalibView
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bmp = Recognition.loadLast(this)
        if (bmp == null) {
            Toast.makeText(this, "Нет снимка экрана. Долго нажмите 🎯 на экране драфта.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        profile = intent.getStringExtra(EXTRA_PROFILE) ?: SlotLayout.DRAFT
        if (isBoard) size = 0.08f
        slots.addAll(SlotLayout.load(this, profile))
        slots.lastOrNull()?.let { size = it.size }

        view = CalibView(this, bmp)
        hint = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f
            setBackgroundColor(Color.argb(180, 0, 0, 0)); setPadding(16, 8, 16, 8)
        }
        val undo = Button(this).apply { text = "Отменить"; setOnClickListener { if (slots.isNotEmpty()) slots.removeAt(slots.size - 1); refresh() } }
        val clear = Button(this).apply { text = "Заново"; setOnClickListener { slots.clear(); refresh() } }
        val done = Button(this).apply { text = "Готово"; setOnClickListener { save() } }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(hint, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(undo); addView(clear); addView(done)
        }
        val seek = SeekBar(this).apply {
            max = 22
            progress = ((size * 100).toInt() - 3).coerceIn(0, 22)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    size = (p + 3) / 100f
                    // размер применяется к последнему отмеченному слоту и ко всем следующим
                    if (fromUser && slots.isNotEmpty()) {
                        val l = slots.removeAt(slots.size - 1); slots.add(l.copy(size = size))
                    }
                    refresh()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            setBackgroundColor(Color.argb(150, 0, 0, 0))
        }
        val root = FrameLayout(this)
        root.addView(view)
        root.addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(seek, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        refresh()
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
            SlotType.ALLY -> "Нажмите на центр портрета СВОЕГО героя №$n из 5 $where (ползунок внизу — размер)"
            SlotType.ENEMY -> "Нажмите на центр портрета ВРАЖЕСКОГО героя №$n из 5 $where"
            SlotType.BAN -> "Отметьте иконки банов (уменьшите размер ползунком) или нажмите «Готово»"
            null -> "Все 10 героев отмечены — нажмите «Готово»"
        }
        view.invalidate()
    }

    private fun save() {
        if (slots.none { it.type == SlotType.ENEMY }) {
            Toast.makeText(this, "Отметьте хотя бы вражеские слоты", Toast.LENGTH_SHORT).show(); return
        }
        SlotLayout.save(this, slots, profile)
        val next = if (isBoard) "Теперь в матче: 🎯 → «🛡 Предметы» → «📷 Таблица»." else "Теперь нажмите 🎯 на драфте."
        Toast.makeText(this, "Сохранено: ${slots.size} слотов. $next", Toast.LENGTH_LONG).show()
        finish()
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    inner class CalibView(ctx: Context, private val bmp: Bitmap) : View(ctx) {
        private val dst = RectF()
        private val colors = mapOf(
            SlotType.ALLY to Color.rgb(60, 160, 255),
            SlotType.ENEMY to Color.rgb(255, 70, 70),
            SlotType.BAN to Color.rgb(200, 200, 200)
        )
        private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f }
        private val label = Paint().apply { textSize = 28f; isFakeBoldText = true }

        override fun onDraw(c: Canvas) {
            c.drawColor(Color.BLACK)
            val s = minOf(width / bmp.width.toFloat(), height / bmp.height.toFloat())
            val w = bmp.width * s; val h = bmp.height * s
            dst.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            c.drawBitmap(bmp, null, dst, null)
            val counters = HashMap<SlotType, Int>()
            for (slot in slots) {
                val r = slot.rect(bmp.width, bmp.height)
                val col = colors.getValue(slot.type)
                stroke.color = col; label.color = col
                val n = (counters[slot.type] ?: 0) + 1; counters[slot.type] = n
                val l = dst.left + r.left * s; val t = dst.top + r.top * s
                c.drawRect(l, t, dst.left + r.right * s, dst.top + r.bottom * s, stroke)
                c.drawText(if (slot.type == SlotType.BAN) "B$n" else "$n", l + 4, t + 28, label)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_UP && dst.contains(e.x, e.y)) {
                val cx = (e.x - dst.left) / dst.width()
                val cy = (e.y - dst.top) / dst.height()
                val t = nextType()
                if (t != null && slots.size < 20) slots.add(Slot(t, cx, cy, size))
                refresh()
            }
            return true
        }
    }
}
