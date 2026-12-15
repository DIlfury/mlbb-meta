package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject

enum class SlotType(val label: String) { ALLY("Союзник"), ENEMY("Враг"), BAN("Бан") }

/** Положение слота в долях экрана: центр (cx, cy) и сторона квадрата как доля высоты экрана. */
data class Slot(val type: SlotType, val cx: Float, val cy: Float, val size: Float) {
    fun rect(w: Int, h: Int): Rect {
        val side = (size * h).toInt().coerceAtLeast(8)
        val left = (cx * w - side / 2f).toInt().coerceIn(0, (w - side).coerceAtLeast(0))
        val top = (cy * h - side / 2f).toInt().coerceIn(0, (h - side).coerceAtLeast(0))
        return Rect(left, top, (left + side).coerceAtMost(w), (top + side).coerceAtMost(h))
    }

    fun crop(bmp: Bitmap): Bitmap {
        val r = rect(bmp.width, bmp.height)
        return Bitmap.createBitmap(bmp, r.left, r.top, r.width(), r.height())
    }
}

/** Профили калибровки: экран драфта и таблица матча. */
object SlotLayout {
    private const val PREFS = "layout"
    const val DRAFT = "draft"
    const val SCOREBOARD = "scoreboard"

    private fun key(profile: String) = if (profile == DRAFT) "slots" else "slots_$profile"

    fun load(ctx: Context, profile: String = DRAFT): List<Slot> {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(profile), null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            List(a.length()) {
                val o = a.getJSONObject(it)
                Slot(
                    SlotType.valueOf(o.getString("t")),
                    o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.getDouble("s").toFloat()
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    fun save(ctx: Context, slots: List<Slot>, profile: String = DRAFT) {
        val a = JSONArray()
        slots.forEach {
            a.put(JSONObject().put("t", it.type.name).put("x", it.cx.toDouble())
                .put("y", it.cy.toDouble()).put("s", it.size.toDouble()))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key(profile), a.toString()).apply()
    }
}
