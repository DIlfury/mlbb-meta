package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Держит одну виртуальную копию экрана на всю сессию (на Android 14+ её можно создать
 * только один раз на одно разрешение) и всегда хранит последний кадр.
 * Кадр делаем альбомным, потому что MLBB играется в альбомной ориентации.
 */
class ScreenCapturer(ctx: Context, private val projection: MediaProjection, onStopped: () -> Unit) {
    private val thread = HandlerThread("screen-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private var latest: Image? = null

    val width: Int
    val height: Int
    private val reader: ImageReader
    private val display: VirtualDisplay

    init {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        width = maxOf(metrics.widthPixels, metrics.heightPixels)
        height = minOf(metrics.widthPixels, metrics.heightPixels)

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (e: IllegalStateException) { null }
            if (img != null) synchronized(lock) { latest?.close(); latest = img }
        }, handler)

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { onStopped() }
        }, handler)

        display = projection.createVirtualDisplay(
            "mlbb-draft-helper", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
        )
    }

    /** Последний кадр экрана или null, если кадров ещё не было. */
    fun capture(): Bitmap? = synchronized(lock) {
        val img = latest ?: return null
        val plane = img.planes[0]
        val buffer = plane.buffer.apply { rewind() }
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * img.width
        val full = Bitmap.createBitmap(img.width + rowPadding / pixelStride, img.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(buffer)
        if (full.width == img.width) full else Bitmap.createBitmap(full, 0, 0, img.width, img.height)
    }

    fun release() {
        try { display.release() } catch (_: Exception) {}
        synchronized(lock) { latest?.close(); latest = null }
        try { reader.close() } catch (_: Exception) {}
        try { projection.stop() } catch (_: Exception) {}
        thread.quitSafely()
    }
}
