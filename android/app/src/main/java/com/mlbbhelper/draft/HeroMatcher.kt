package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * Распознавание иконок героев без интернета и без внешних библиотек.
 * Картинка сводится к 24×24 и сравнивается нормированной корреляцией (1.0 — полное совпадение).
 *
 * Два источника эталонов:
 *  1. выученные — снятые с вашего экрана через «Обучить» (точные, порог 0.80; так узнаются и скины);
 *  2. официальные иконки героев (IconPack) — работают сразу, но только для стандартного облика.
 */
class HeroMatcher(private val ctx: Context) {
    companion object {
        const val EMPTY = "_empty"
        private const val N = 24
        const val THRESHOLD = 0.80f
        private const val BASE_THRESHOLD = 0.60f
        private const val BASE_MARGIN = 0.04f
        private val SLOT_INSETS = floatArrayOf(0.1f, 0.0f, 0.2f)
    }

    private class Template(val label: String, val f: FloatArray)

    private val dir = File(ctx.filesDir, "templates").apply { mkdirs() }
    private val templates = ArrayList<Template>()
    private val base = ArrayList<Template>()

    init {
        dir.listFiles()?.forEach { file ->
            val label = file.name.substringBefore("__")
            BitmapFactory.decodeFile(file.absolutePath)?.let { templates.add(Template(label, feature(it, 0.1f))) }
        }
        IconPack.dir(ctx).listFiles()?.forEach { file ->
            val slug = file.name.substringBefore("__")
            val kind = file.name.substringAfter("__").substringBefore(".")
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@forEach
            for (variant in iconVariants(bmp, kind)) base.add(Template(slug, variant))
        }
    }

    val templateCount get() = templates.size
    val iconCount get() = base.size
    fun knownHeroes(): Set<String> = templates.map { it.label }.filter { it != EMPTY }.toSet()

    data class Match(val label: String?, val score: Float)

    private fun slotFeatures(icon: Bitmap) = SLOT_INSETS.map { feature(icon, it) }

    private fun bestPerLabel(fs: List<FloatArray>, pool: List<Template>): HashMap<String, Float> {
        val best = HashMap<String, Float>()
        for (t in pool) {
            var m = -2f
            for (f in fs) { val s = ncc(f, t.f); if (s > m) m = s }
            if (m > (best[t.label] ?: -2f)) best[t.label] = m
        }
        return best
    }

    fun match(icon: Bitmap): Match {
        val f = feature(icon, 0.1f)
        if (f.all { it == 0f }) return Match(EMPTY, 1f) // однотонный квадрат — пустой слот

        // 1. Выученные эталоны
        var bestLearned: Template? = null
        var bestScore = -2f
        for (t in templates) {
            val s = ncc(f, t.f)
            if (s > bestScore) { bestScore = s; bestLearned = t }
        }
        if (bestLearned != null && bestScore >= THRESHOLD) return Match(bestLearned.label, bestScore)

        // 2. Официальные иконки: нужен уверенный отрыв от второго по похожести героя
        if (base.isNotEmpty()) {
            val ranked = bestPerLabel(slotFeatures(icon), base).entries.sortedByDescending { it.value }
            val first = ranked.getOrNull(0)
            val second = ranked.getOrNull(1)?.value ?: -1f
            if (first != null && first.value >= BASE_THRESHOLD && first.value - second >= BASE_MARGIN)
                return Match(first.key, first.value)
        }
        return Match(null, bestScore)
    }

    /** Самые похожие герои — подсказки для быстрого обучения. */
    fun suggest(icon: Bitmap, n: Int = 4): List<String> {
        val fs = slotFeatures(icon)
        val scores = bestPerLabel(fs, base)
        bestPerLabel(fs, templates).forEach { (k, v) -> if (v > (scores[k] ?: -2f)) scores[k] = v }
        return scores.entries.filter { it.key != EMPTY }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    fun addTemplate(label: String, icon: Bitmap) {
        val safe = label.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir, "${safe}__${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        templates.add(Template(safe, feature(icon, 0.1f)))
    }

    fun clearAll() {
        dir.listFiles()?.forEach { it.delete() }
        templates.clear()
    }

    /** Варианты кадрирования официальной иконки, чтобы совпасть с квадратом слота. */
    private fun iconVariants(bmp: Bitmap, kind: String): List<FloatArray> {
        val w = bmp.width; val h = bmp.height
        val side = minOf(w, h)
        val out = ArrayList<FloatArray>()
        // центральный квадрат
        val center = Bitmap.createBitmap(bmp, (w - side) / 2, (h - side) / 2, side, side)
        out.add(feature(center, 0.0f)); out.add(feature(center, 0.12f)); out.add(feature(center, 0.22f))
        if (kind == "half" && h > w) {
            // портрет: ещё и верхний квадрат (лицо)
            val top = Bitmap.createBitmap(bmp, 0, 0, side, side)
            out.add(feature(top, 0.0f)); out.add(feature(top, 0.15f))
        }
        return out
    }

    private fun feature(src: Bitmap, insetFrac: Float): FloatArray {
        val inset = (src.width * insetFrac).toInt()
        val insetY = (src.height * insetFrac).toInt()
        val inner = Bitmap.createBitmap(
            src, inset, insetY,
            (src.width - 2 * inset).coerceAtLeast(1), (src.height - 2 * insetY).coerceAtLeast(1)
        )
        val small = Bitmap.createScaledBitmap(inner, N, N, true)
        val px = IntArray(N * N)
        small.getPixels(px, 0, N, 0, 0, N, N)
        val f = FloatArray(N * N * 3)
        for (i in px.indices) {
            val p = px[i]
            f[i * 3] = ((p shr 16) and 0xFF).toFloat()
            f[i * 3 + 1] = ((p shr 8) and 0xFF).toFloat()
            f[i * 3 + 2] = (p and 0xFF).toFloat()
        }
        // нормировка: среднее 0, длина 1 — устойчиво к яркости и затемнению
        val mean = f.average().toFloat()
        var norm = 0f
        for (i in f.indices) { f[i] -= mean; norm += f[i] * f[i] }
        norm = sqrt(norm)
        if (norm / sqrt(f.size.toFloat()) < 4f) { f.fill(0f); return f } // почти однотонная картинка
        for (i in f.indices) f[i] /= norm
        return f
    }

    private fun ncc(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}
