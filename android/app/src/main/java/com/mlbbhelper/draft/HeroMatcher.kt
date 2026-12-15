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
        private val SLOT_VARIANTS = listOf(
            Triple(0.10f, 0f, 0f), Triple(0f, 0f, 0f), Triple(0.18f, 0f, 0f),
            Triple(0.08f, 0.05f, 0f), Triple(0.08f, 0f, 0.05f), Triple(0.08f, -0.04f, 0f),
            Triple(0.08f, 0.05f, 0.05f), Triple(0.08f, 0f, -0.04f), Triple(0.04f, 0f, 0f),
        )
    }

    private class Tpl(val label: String, val px: FloatArray, val kind: String)

    private val dir = File(ctx.filesDir, "templates").apply { mkdirs() }
    private val learned = ArrayList<Tpl>()
    private val base = ArrayList<Tpl>()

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

        // 2. Официальные иконки: нужен уверенный отрыв от второго по похожести героя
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
    private fun pixels(src: Bitmap, inset: Float, dx: Float, dy: Float): FloatArray {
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
    private fun mask(px: FloatArray, board: Boolean): BooleanArray {
        val m = BooleanArray(P) { true }
        if (!board) return m
        for (y in 0 until N) for (x in 0 until N) {
            val k = y * N + x
            if (x < N * 0.4f && y < N * 0.33f) m[k] = false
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
