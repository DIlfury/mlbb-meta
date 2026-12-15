package com.mlbbhelper.draft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream

data class SlotResult(val slot: Slot, val crop: Bitmap, val label: String?, val score: Float)

class DraftSnapshot(val results: List<SlotResult>) {
    private fun heroes(t: SlotType) = results
        .filter { it.slot.type == t && it.label != null && it.label != HeroMatcher.EMPTY }
        .map { it.label!! }
        .distinct()

    val allies get() = heroes(SlotType.ALLY)
    val enemies get() = heroes(SlotType.ENEMY)
    val bans get() = heroes(SlotType.BAN)
    val unknown get() = results.count { it.label == null }
}

object Recognition {
    fun lastFile(ctx: Context) = File(ctx.filesDir, "last_capture.png")

    fun saveLast(ctx: Context, bmp: Bitmap) {
        FileOutputStream(lastFile(ctx)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadLast(ctx: Context): Bitmap? =
        lastFile(ctx).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    fun analyze(bmp: Bitmap, slots: List<Slot>, matcher: HeroMatcher, board: Boolean = false): DraftSnapshot =
        DraftSnapshot(slots.map { s ->
            val crop = s.crop(bmp)
            val m = matcher.match(crop, board)
            SlotResult(s, crop, m.label, m.score)
        })
}
