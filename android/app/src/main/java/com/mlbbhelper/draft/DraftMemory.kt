package com.mlbbhelper.draft

import android.content.Context

/** Последний распознанный драфт + выбор «мой герой» и «опасный враг» для советов по предметам. */
object DraftMemory {
    private const val PREFS = "draft"

    data class State(
        val allies: List<String>, val enemies: List<String>, val bans: List<String>,
        val me: String?, val threat: String?, val time: Long,
    )

    private fun list(s: String?) = s?.split(',')?.filter { it.isNotBlank() } ?: emptyList()

    fun load(ctx: Context): State {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            list(p.getString("allies", "")), list(p.getString("enemies", "")), list(p.getString("bans", "")),
            p.getString("me", null)?.ifBlank { null }, p.getString("threat", null)?.ifBlank { null },
            p.getLong("time", 0L)
        )
    }

    fun saveDraft(ctx: Context, allies: List<String>, enemies: List<String>, bans: List<String>) {
        val old = load(ctx)
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("allies", allies.joinToString(","))
            .putString("enemies", enemies.joinToString(","))
            .putString("bans", bans.joinToString(","))
            .putLong("time", System.currentTimeMillis())
        // если «мой герой» больше не среди союзников, а опасный — не среди врагов, сбрасываем
        if (old.me != null && old.me !in allies) e.putString("me", "")
        if (old.threat != null && old.threat !in enemies) e.putString("threat", "")
        e.apply()
    }

    fun setMe(ctx: Context, slug: String?) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("me", slug ?: "").apply()

    fun setThreat(ctx: Context, slug: String?) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("threat", slug ?: "").apply()
}
