package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * Распознавание иконок героев без интернета и без внешних библиотек.
 * Каждая иконка сводится к маленькой картинке 24×24 (центральные 80%, без рамки),
 * а затем сравнивается со всеми эталонами нормированной корреляцией (1.0 — полное совпадение).
 * Эталоны пользователь создаёт сам в режиме обучения, поэтому они совпадают с его экраном.
 */
class HeroMatcher(private val ctx: Context) {
    companion object {
        const val EMPTY = "_empty"
        private const val N = 24
        const val THRESHOLD = 0.80f
    }

    private class Template(val label: String, val f: FloatArray)

    private val dir = File(ctx.filesDir, "templates").apply { mkdirs() }
    private val templates = ArrayList<Template>()

    init {
        dir.listFiles()?.forEach { file ->
            val label = file.name.substringBefore("__")
            BitmapFactory.decodeFile(file.absolutePath)?.let { templates.add(Template(label, feature(it))) }
        }
    }

    val templateCount get() = templates.size
    fun knownHeroes(): Set<String> = templates.map { it.label }.filter { it != EMPTY }.toSet()

    data class Match(val label: String?, val score: Float)

    fun match(icon: Bitmap): Match {
        val f = feature(icon)
        if (f.all { it == 0f }) return Match(EMPTY, 1f) // однотонный квадрат — пустой слот
        var best: Template? = null
        var bestScore = -2f
        for (t in templates) {
            val s = ncc(f, t.f)
            if (s > bestScore) { bestScore = s; best = t }
        }
        return if (best != null && bestScore >= THRESHOLD) Match(best.label, bestScore) else Match(null, bestScore)
    }

    fun addTemplate(label: String, icon: Bitmap) {
        val safe = label.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir, "${safe}__${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        templates.add(Template(safe, feature(icon)))
    }

    fun clearAll() {
        dir.listFiles()?.forEach { it.delete() }
        templates.clear()
    }

    private fun feature(src: Bitmap): FloatArray {
        val inset = (src.width * 0.1f).toInt()
        val insetY = (src.height * 0.1f).toInt()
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
