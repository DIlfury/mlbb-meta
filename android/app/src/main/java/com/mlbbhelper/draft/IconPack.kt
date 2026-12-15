package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Официальные иконки героев (стандартный облик) — скачиваются один раз и хранятся в телефоне.
 * По ним приложение узнаёт героев без обучения. Героев в скинах нужно один раз указать через «Обучить».
 */
object IconPack {
    const val KINDS_DIR = "icons"
    private const val SIZE = 72

    fun dir(ctx: Context) = File(ctx.filesDir, KINDS_DIR).apply { mkdirs() }

    fun file(ctx: Context, slug: String, kind: String) = File(dir(ctx), "${slug}__${kind}.png")

    fun count(ctx: Context) = dir(ctx).listFiles()?.size ?: 0

    /** Блокирующий вызов — не в главном потоке. Качает только недостающие. Возвращает текст статуса или null. */
    fun download(ctx: Context, meta: Meta): String? {
        var ok = 0; var fail = 0
        for (h in meta.heroes.values) for ((kind, url) in h.icons) {
            val f = file(ctx, h.slug, kind)
            if (f.exists()) continue
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000; conn.readTimeout = 15000
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("decode")
                val scale = SIZE.toFloat() / maxOf(bmp.width, bmp.height)
                val small = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true)
                FileOutputStream(f).use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
                ok++
            } catch (e: Exception) {
                fail++
            }
        }
        if (ok == 0 && fail == 0) return null
        return "Иконки героев: загружено $ok" + if (fail > 0) ", не удалось $fail (повторю при следующем запуске)" else ""
    }
}
