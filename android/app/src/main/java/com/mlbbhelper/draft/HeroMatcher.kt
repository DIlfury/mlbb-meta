package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * Распознавание иконок героев без интернета и без внешних библиотек.
 * Картинка сводится к 24×24 (RGB) и сравнивается нормированной корреляцией (1.0 — полное совпадение).
 *
 * Эталоны:
 *  1. выученные — снятые с вашего экрана через «Обучить» (так узнаются и скины);
 *  2. официальные иконки героев (IconPack) — работают сразу для стандартного облика.
 *
 * В таблице матча игра рисует поверх портрета флаг страны (левый верхний угол), а у погибших героев
 * затемняет портрет и пишет красный таймер воскрешения. Флаг и красные цифры при сравнении
 * пропускаются (маска), затемнение корреляция выдерживает сама.
 */
class HeroMatcher(private val ctx: Context) {
    companion object {
        const val EMPTY = "_empty"
        private const val N = 24
        private const val P = N * N
        private const val LEARNED_THRESHOLD = 0.80f
        private const val BASE_THRESHOLD = 0.65f
        private const val BASE_MARGIN = 0.05f
        // варианты кадрирования слота: отступ и сдвиг (доли стороны)
        private const val H_SIZE = 32
        private const val HIST_THRESHOLD = 0.90f
        private const val HIST_MARGIN = 0.06f
        // таблица матча: портреты круглые, квадрат калибровки может быть чуть больше или меньше
        private val BOARD_VARIANTS = listOf(
            Triple(0f, 0f, 0f), Triple(0.08f, 0f, 0f), Triple(0.16f, 0f, 0f),
            Triple(0.08f, 0.05f, 0f), Triple(0.08f, -0.05f, 0f), Triple(0.08f, 0f, 0.05f),
            Triple(0.08f, 0f, -0.05f), Triple(0f, 0.05f, 0f), Triple(0f, -0.05f, 0f),
            Triple(0.16f, 0.05f, 0f), Triple(0.16f, -0.05f, 0f), Triple(0.16f, 0f, 0.05f),
        )
        private val SLOT_VARIANTS = listOf(
            Triple(0.10f, 0f, 0f), Triple(0f, 0f, 0f), Triple(0.18f, 0f, 0f),
            Triple(0.08f, 0.05f, 0f), Triple(0.08f, 0f, 0.05f), Triple(0.08f, -0.04f, 0f),
            Triple(0.08f, 0.05f, 0.05f), Triple(0.08f, 0f, -0.04f), Triple(0.04f, 0f, 0f),
        )
    }

    private class Tpl(val label: String, val px: FloatArray, val kind: String)
    private class HTpl(val label: String, val h: FloatArray)

    private val dir = File(ctx.filesDir, "templates").apply { mkdirs() }
    private val learned = ArrayList<Tpl>()
    private val base = ArrayList<Tpl>()
    private val baseBoard = ArrayList<Tpl>()   // для таблицы: только лица (square/head), 3 кадрирования
    private val baseHist = ArrayList<HTpl>()   // цветовые гистограммы лиц

    init {
        dir.listFiles()?.forEach { file ->
            val label = file.name.substringBefore("__")
            BitmapFactory.decodeFile(file.absolutePath)?.let { learned.add(Tpl(label, pixels(it, 0.10f, 0f, 0f), "learned")) }
        }
        IconPack.dir(ctx).listFiles()?.forEach { file ->
            val slug = file.name.substringBefore("__")
            val kind = file.name.substringAfter("__").substringBefore(".")
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@forEach
            for (px in iconVariants(bmp, kind)) base.add(Tpl(slug, px, kind))
            if (kind != "half") {
                for (inset in floatArrayOf(0f, 0.10f, 0.20f)) baseBoard.add(Tpl(slug, pixels(bmp, inset, 0f, 0f), kind))
                for (inset in floatArrayOf(0f, 0.08f, 0.16f, 0.24f))
                    baseHist.add(HTpl(slug, hist(pixels(bmp, inset, 0f, 0f, H_SIZE), slot = false)))
            }
        }
    }

    val templateCount get() = learned.size
    val iconCount get() = base.size
    fun knownHeroes(): Set<String> = learned.map { it.label }.filter { it != EMPTY }.toSet()

    data class Match(val label: String?, val score: Float)

    private class SlotView(val px: FloatArray, val mask: BooleanArray)

    private fun slotViews(icon: Bitmap, board: Boolean) = SLOT_VARIANTS.map { (inset, dx, dy) ->
        val px = pixels(icon, inset, dx, dy)
        SlotView(px, mask(px, board))
    }

    /** Лучшее совпадение для каждого героя. */
    private fun bestPerLabel(views: List<SlotView>, pool: List<Tpl>, board: Boolean): HashMap<String, Float> {
        val best = HashMap<String, Float>()
        for (t in pool) {
            // в таблице матча — только иконки-лица (square/head), портреты в полный рост не подходят
            if (board && t.kind == "half") continue
            var m = -2f
            for (v in views) { val s = ncc(v.px, t.px, v.mask); if (s > m) m = s }
            if (m > (best[t.label] ?: -2f)) best[t.label] = m
        }
        return best
    }

    fun match(icon: Bitmap, board: Boolean = false): Match {
        val center = pixels(icon, 0.10f, 0f, 0f)
        if (isBlank(center)) return Match(EMPTY, 1f) // однотонный квадрат — пустой слот

        // 1. Выученные эталоны (сняты с того же экрана — сравниваем без сдвигов)
        val cMask = mask(center, board)
        var bestLabel: String? = null
        var bestScore = -2f
        for (t in learned) {
            val s = ncc(center, t.px, cMask)
            if (s > bestScore) { bestScore = s; bestLabel = t.label }
        }
        if (bestLabel != null && bestScore >= LEARNED_THRESHOLD) return Match(bestLabel, bestScore)

        // 2. Официальные иконки
        if (board) return matchBoard(icon) ?: Match(null, bestScore)
        // драфт: нужен уверенный отрыв от второго по похожести героя
        if (base.isNotEmpty()) {
            val ranked = bestPerLabel(slotViews(icon, board), base, board).entries.sortedByDescending { it.value }
            val first = ranked.getOrNull(0)
            val second = ranked.getOrNull(1)?.value ?: -1f
            if (first != null && first.value >= BASE_THRESHOLD && first.value - second >= BASE_MARGIN)
                return Match(first.key, first.value)
        }
        return Match(null, bestScore)
    }

    /** Самые похожие герои — подсказки для быстрого обучения. */
    fun suggest(icon: Bitmap, board: Boolean = false, n: Int = 4): List<String> {
        if (board) {
            val (c, h) = boardScores(icon, light = true)
            return c.keys.union(h.keys).filter { it != EMPTY }
                .sortedByDescending { (c[it] ?: 0f) + (h[it] ?: 0f) }.take(n)
        }
        val views = slotViews(icon, board).take(3) // быстрее: подсказки не обязаны быть точными
        val scores = bestPerLabel(views, base, board)
        bestPerLabel(views.take(1), learned, board).forEach { (k, v) -> if (v > (scores[k] ?: -2f)) scores[k] = v }
        return scores.entries.filter { it.key != EMPTY }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    fun addTemplate(label: String, icon: Bitmap) {
        val safe = label.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir, "${safe}__${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        learned.add(Tpl(safe, pixels(icon, 0.10f, 0f, 0f), "learned"))
    }

    fun clearAll() {
        dir.listFiles()?.forEach { it.delete() }
        learned.clear()
    }

    // ------------------------------------------------------------ таблица матча

    /** Оценки по форме (корреляция) и по цвету (гистограмма) для каждого героя. */
    private fun boardScores(icon: Bitmap, light: Boolean = false): Pair<HashMap<String, Float>, HashMap<String, Float>> {
        val variants = if (light) BOARD_VARIANTS.take(4) else BOARD_VARIANTS
        val c = HashMap<String, Float>()
        for ((inset, dx, dy) in variants) {
            val px = pixels(icon, inset, dx, dy)
            val masks = listOf(mask(px, board = true, circle = false), mask(px, board = true, circle = true))
            for (t in baseBoard) for (m in masks) {
                val s = ncc(px, t.px, m)
                if (s > (c[t.label] ?: -2f)) c[t.label] = s
            }
        }
        val h = HashMap<String, Float>()
        for (inset in floatArrayOf(0f, 0.06f, 0.12f, 0.18f)) {
            val hs = hist(pixels(icon, inset, 0f, 0f, H_SIZE), slot = true)
            for (t in baseHist) {
                val s = bhattacharyya(hs, t.h)
                if (s > (h[t.label] ?: 0f)) h[t.label] = s
            }
        }
        return c to h
    }

    /**
     * Решение для таблицы матча: уверенное совпадение по форме,
     * или уверенное по цвету — но только если герой в пятёрке самых похожих по форме.
     */
    private fun matchBoard(icon: Bitmap): Match? {
        if (baseBoard.isEmpty()) return null
        val (c, h) = boardScores(icon)
        val rc = c.entries.sortedByDescending { it.value }
        val c1 = rc.getOrNull(0); val c2 = rc.getOrNull(1)?.value ?: -1f
        if (c1 != null && c1.value >= BASE_THRESHOLD && c1.value - c2 >= BASE_MARGIN) return Match(c1.key, c1.value)
        val rh = h.entries.sortedByDescending { it.value }
        val h1 = rh.getOrNull(0); val h2 = rh.getOrNull(1)?.value ?: 0f
        val top5 = rc.take(5).map { it.key }
        if (h1 != null && h1.value >= HIST_THRESHOLD && h1.value - h2 >= HIST_MARGIN && h1.key in top5)
            return Match(h1.key, h1.value)
        return null
    }

    /** Цветовая гистограмма (оттенок 12 × насыщенность 4 × яркость 4) внутри круга. */
    private fun hist(px: FloatArray, slot: Boolean): FloatArray {
        val HB = 12; val SB = 4; val VB = 4
        val out = FloatArray(HB * SB * VB)
        val size = sqrt((px.size / 3).toFloat()).toInt()
        var n = 0
        for (y in 0 until size) for (x in 0 until size) {
            val fx = (x + 0.5f) / size; val fy = (y + 0.5f) / size
            if ((fx - 0.5f) * (fx - 0.5f) + (fy - 0.5f) * (fy - 0.5f) > 0.42f * 0.42f) continue
            val k = (y * size + x) * 3
            val r = px[k] / 255f; val g = px[k + 1] / 255f; val b = px[k + 2] / 255f
            if (slot) {
                if (fy < 0.34f && (fx < 0.38f || fx > 0.62f)) continue          // флаги
                if (fy > 0.75f && (fx < 0.30f || fx > 0.70f)) continue          // цифра уровня
                if (r * 255 > 110f && r > g * 1.8f && r > b * 1.8f) continue    // красный таймер
            }
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
            var hue = 0f
            if (d > 0f) {
                hue = when (mx) { r -> ((g - b) / d) % 6f; g -> (b - r) / d + 2f; else -> (r - g) / d + 4f }
                hue = (hue * 60f + 360f) % 360f
            }
            val sat = if (mx > 0f) d / mx else 0f
            val hb = minOf(HB - 1, (hue / 360f * HB).toInt())
            val sb = minOf(SB - 1, (sat * SB).toInt())
            val vb = minOf(VB - 1, (mx * VB).toInt())
            out[(hb * SB + sb) * VB + vb] += 1f; n++
        }
        if (n > 0) for (i in out.indices) out[i] /= n
        return out
    }

    private fun bhattacharyya(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += sqrt(a[i] * b[i])
        return s
    }

    // ------------------------------------------------------------ обработка картинок

    /** Варианты кадрирования официальной иконки, чтобы совпасть с квадратом слота. */
    private fun iconVariants(bmp: Bitmap, kind: String): List<FloatArray> {
        val out = arrayListOf(pixels(bmp, 0f, 0f, 0f), pixels(bmp, 0.10f, 0f, 0f), pixels(bmp, 0.20f, 0f, 0f))
        if (kind == "half" && bmp.height > bmp.width) {
            // портрет: ещё и верхняя часть (лицо)
            val top = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.width)
            out.add(pixels(top, 0f, 0f, 0f)); out.add(pixels(top, 0.15f, 0f, 0f))
        }
        return out
    }

    /**
     * Квадрат по центру картинки с отступом [inset] и сдвигом [dx],[dy] → 24×24 RGB.
     * Уменьшаем усреднением по площади (как в браузере), а не выборкой точек:
     * при грубом уменьшении теряются детали, и похожие портреты перестают совпадать.
     */
    private fun pixels(src: Bitmap, inset: Float, dx: Float, dy: Float, size: Int = N): FloatArray {
        val N = size
        val P = size * size
        val side = minOf(src.width, src.height)
        val cut = (side * (1f - 2f * inset)).toInt().coerceAtLeast(N)
            .coerceAtMost(minOf(src.width, src.height))
        val left = ((src.width - cut) / 2f + side * dx).toInt().coerceIn(0, src.width - cut)
        val top = ((src.height - cut) / 2f + side * dy).toInt().coerceIn(0, src.height - cut)
        val px = IntArray(cut * cut)
        src.getPixels(px, 0, cut, left, top, cut, cut)
        val f = FloatArray(P * 3)
        for (oy in 0 until N) {
            val y0 = oy * cut / N; val y1 = maxOf(y0 + 1, (oy + 1) * cut / N)
            for (ox in 0 until N) {
                val x0 = ox * cut / N; val x1 = maxOf(x0 + 1, (ox + 1) * cut / N)
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                for (y in y0 until y1) {
                    val row = y * cut
                    for (x in x0 until x1) {
                        val p = px[row + x]
                        r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++
                    }
                }
                val k = (oy * N + ox) * 3
                f[k] = r.toFloat() / n; f[k + 1] = g.toFloat() / n; f[k + 2] = b.toFloat() / n
            }
        }
        return f
    }

    /** Какие точки сравнивать. В таблице матча убираем угол с флагом и красные цифры таймера. */
    private fun mask(px: FloatArray, board: Boolean, circle: Boolean = false): BooleanArray {
        val m = BooleanArray(P) { true }
        if (!board) return m
        for (y in 0 until N) for (x in 0 until N) {
            val k = y * N + x
            val fx = (x + 0.5f) / N; val fy = (y + 0.5f) / N
            // флаг страны: у союзников слева, у врагов справа
            if (fy < 0.34f && (fx < 0.38f || fx > 0.62f)) m[k] = false
            if (circle) {
                if ((fx - 0.5f) * (fx - 0.5f) + (fy - 0.5f) * (fy - 0.5f) > 0.47f * 0.47f) m[k] = false
                if (fy > 0.78f && (fx < 0.30f || fx > 0.70f)) m[k] = false  // цифра уровня
            }
            val r = px[k * 3]; val g = px[k * 3 + 1]; val b = px[k * 3 + 2]
            if (r > 110f && r > g * 1.8f && r > b * 1.8f) m[k] = false
        }
        // расширяем красное на 1 точку — захватываем тёмную обводку цифр
        val out = m.copyOf()
        for (y in 0 until N) for (x in 0 until N) if (!m[y * N + x]) {
            for (a in -1..1) for (b in -1..1) {
                val yy = y + a; val xx = x + b
                if (yy in 0 until N && xx in 0 until N) out[yy * N + xx] = false
            }
        }
        return out
    }

    private fun isBlank(px: FloatArray): Boolean {
        val mean = px.average()
        var v = 0.0
        for (p in px) v += (p - mean) * (p - mean)
        return sqrt(v / px.size) < 4.0
    }

    /** Нормированная корреляция по отмеченным маской точкам. */
    private fun ncc(a: FloatArray, b: FloatArray, m: BooleanArray): Float {
        var n = 0; var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0
        for (k in 0 until P) {
            if (!m[k]) continue
            val i = k * 3
            for (c in 0..2) {
                val x = a[i + c].toDouble(); val y = b[i + c].toDouble()
                sa += x; sb += y; saa += x * x; sbb += y * y; sab += x * y
            }
            n += 3
        }
        if (n < 30) return -1f
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        if (va <= 1e-6 || vb <= 1e-6) return -1f
        return ((sab - sa * sb / n) / sqrt(va * vb)).toFloat()
    }
}
