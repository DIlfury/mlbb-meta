package com.mlbbhelper.draft

import java.util.Locale

/**
 * Советы по драфту только из таблицы данных, без интернета.
 * Главное — контрпики; совместимость с вашей командой идёт вторым приоритетом.
 */
object DraftAdvisor {

    data class Pick(
        val slug: String,
        val score: Double,
        val beats: List<Pair<String, Double>>,      // кого из врагов контрит
        val synergy: List<Pair<String, Double>>,    // с кем из союзников хорошо
        val badWith: List<Pair<String, Double>>,    // с кем из союзников плохо
        val fillsRole: String?,
        val risk: List<Pair<String, Double>>,       // кто из ещё не взятых героев его контрит
    )

    val ROLE_RU = mapOf(
        "tank" to "танк", "fighter" to "боец", "assassin" to "убийца",
        "mage" to "маг", "marksman" to "стрелок", "support" to "поддержка"
    )
    private val CORE_ROLES = listOf("tank", "marksman", "mage", "fighter", "assassin")

    private fun List<Edge>.of(slug: String) = firstOrNull { it.slug == slug }?.edge ?: 0.0

    /** На сколько п.п. герой [c] сильнее героя [e]. */
    fun beats(meta: Meta, c: String, e: String): Double =
        maxOf(meta.heroes[e]?.counters?.of(c) ?: 0.0, meta.heroes[c]?.strongAgainst?.of(e) ?: 0.0)

    /** Насколько хорошо [a] и [b] играют вместе (п.п.). */
    fun synergy(meta: Meta, a: String, b: String): Double =
        maxOf(meta.heroes[a]?.partners?.of(b) ?: 0.0, meta.heroes[b]?.partners?.of(a) ?: 0.0)

    /** Насколько плохо [a] и [b] играют вместе (п.п., положительное число). */
    fun antiSynergy(meta: Meta, a: String, b: String): Double =
        maxOf(meta.heroes[a]?.badPartners?.of(b) ?: 0.0, meta.heroes[b]?.badPartners?.of(a) ?: 0.0)

    private fun missingRoles(meta: Meta, allies: List<String>): List<String> {
        if (allies.isEmpty()) return emptyList()
        val have = allies.flatMap { meta.heroes[it]?.roles ?: emptyList() }.toMutableSet()
        if ("support" in have) have.add("tank") // поддержка закрывает роль роумера
        return CORE_ROLES.filter { it !in have }
    }

    fun picks(meta: Meta, allies: List<String>, enemies: List<String>, bans: List<String>, n: Int = 3): List<Pick> {
        val taken = (allies + enemies + bans).toSet()
        val missing = missingRoles(meta, allies)
        // Сколько врагов ещё будут выбирать: чем больше, тем важнее, чтобы героя было трудно законтрить
        val remaining = (5 - enemies.size).coerceIn(0, 5)
        return meta.heroes.values.asSequence()
            .filter { it.slug !in taken }
            .map { h ->
                val win = enemies.map { it to beats(meta, h.slug, it) }.filter { it.second > 0 }
                val lose = enemies.sumOf { beats(meta, it, h.slug) }
                val syn = allies.map { it to synergy(meta, h.slug, it) }.filter { it.second > 0 }
                val bad = allies.map { it to antiSynergy(meta, h.slug, it) }.filter { it.second > 0 }
                val role = h.roles.firstOrNull { it in missing }
                // Кто из ещё доступных героев контрит кандидата (враги могут его взять позже)
                val risk = if (remaining == 0) emptyList() else
                    h.counters.filter { it.slug !in taken && it.edge >= 1.5 }
                        .sortedByDescending { it.edge }.take(3).map { it.slug to it.edge }
                val riskScore = if (risk.isEmpty()) 0.0 else risk.sumOf { it.second } / 3.0 * remaining / 5.0
                // контрпик — главный вес, совместимость — вдвое меньше, риск быть законтренным — при раннем пике
                val score = win.sumOf { it.second } - lose +
                        0.5 * (syn.sumOf { it.second } - bad.sumOf { it.second }) +
                        0.3 * (h.winRate - 50.0) + (if (role != null) 1.5 else 0.0) - 0.8 * riskScore
                Pick(h.slug, score, win.sortedByDescending { it.second },
                    syn.sortedByDescending { it.second }, bad.sortedByDescending { it.second }, role, risk)
            }
            .sortedByDescending { it.score }
            .take(n)
            .toList()
    }

    /** Лучшие напарники для уже выбранных союзников (без учёта врагов). */
    private fun synergyPicks(meta: Meta, allies: List<String>, taken: Set<String>, exclude: Set<String>, n: Int = 3) =
        meta.heroes.values.asSequence()
            .filter { it.slug !in taken && it.slug !in exclude }
            .map { h ->
                val syn = allies.map { it to synergy(meta, h.slug, it) }.filter { it.second > 0 }
                val bad = allies.sumOf { antiSynergy(meta, h.slug, it) }
                Triple(h.slug, syn.sumOf { it.second } - bad, syn.sortedByDescending { it.second })
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(n).toList()

    fun bans(meta: Meta, allies: List<String>, enemies: List<String>, bans: List<String>, n: Int = 3): List<String> {
        val taken = (allies + enemies + bans).toSet()
        return meta.heroes.values
            .filter { it.slug !in taken }
            .sortedByDescending { h ->
                0.1 * h.banRate + (h.winRate - 50.0) +
                        allies.sumOf { beats(meta, h.slug, it) } +          // опасен для наших
                        0.5 * enemies.sumOf { synergy(meta, h.slug, it) }  // хорошо дополнит врагов
            }
            .take(n).map { it.slug }
    }

    private fun f(d: Double) = String.format(Locale.US, "%.1f", d)

    fun text(meta: Meta, allies: List<String>, enemies: List<String>, bans: List<String>): String {
        val sb = StringBuilder()
        fun names(l: List<String>) = if (l.isEmpty()) "—" else l.joinToString(", ") { meta.name(it) }

        sb.append("🔴 Враги (${enemies.size}/5): ").append(names(enemies)).append('\n')
        sb.append("🔵 Свои: ").append(names(allies)).append('\n')
        if (bans.isNotEmpty()) sb.append("⛔ Баны: ").append(names(bans)).append('\n')
        sb.append('\n')

        // 1. Контрпик
        val p = picks(meta, allies, enemies, bans)
        if (p.isNotEmpty()) {
            sb.append(when {
                enemies.isEmpty() -> "✅ Враги ещё не выбрали — надёжные пики:\n"
                enemies.size < 5 -> "✅ Контрпик — бери (с учётом, что ещё выберут ${5 - enemies.size}):\n"
                else -> "✅ Контрпик — бери:\n"
            })
            p.forEach { pick ->
                sb.append("• ").append(meta.name(pick.slug))
                val parts = ArrayList<String>()
                if (pick.beats.isNotEmpty())
                    parts.add("контрит " + pick.beats.take(2).joinToString(", ") { "${meta.name(it.first)} +${f(it.second)}" })
                if (pick.synergy.isNotEmpty())
                    parts.add("с ${meta.name(pick.synergy[0].first)} +${f(pick.synergy[0].second)}")
                if (pick.badWith.isNotEmpty())
                    parts.add("⚠ плохо с ${meta.name(pick.badWith[0].first)}")
                pick.fillsRole?.let { parts.add("нужен ${ROLE_RU[it] ?: it}") }
                if (pick.risk.isNotEmpty() && pick.risk[0].second >= 3.0)
                    parts.add("⚠ берегись: " + pick.risk.take(2).joinToString(", ") { meta.name(it.first) })
                if (parts.isNotEmpty()) sb.append(" — ").append(parts.joinToString("; "))
                sb.append('\n')
            }
        }

        // 2. Совместимость с командой
        if (allies.isNotEmpty()) {
            val taken = (allies + enemies + bans).toSet()
            val syn = synergyPicks(meta, allies, taken, p.map { it.slug }.toSet())
            if (syn.isNotEmpty()) {
                sb.append("\n🤝 Лучше всего с вашей командой:\n")
                syn.forEach { (slug, _, with) ->
                    sb.append("• ").append(meta.name(slug)).append(" — с ")
                        .append(with.take(2).joinToString(", ") { "${meta.name(it.first)} +${f(it.second)}" }).append('\n')
                }
            }
        }

        val miss = missingRoles(meta, allies)
        if (miss.isNotEmpty()) sb.append("\n🧩 Не хватает: ").append(miss.joinToString(", ") { ROLE_RU[it] ?: it }).append('\n')
        sb.append("🚫 Бань: ").append(names(bans(meta, allies, enemies, bans))).append('\n')
        sb.append("\nДанные: ").append(meta.source.ifBlank { "meta.json" }).append(", ").append(meta.generatedAt.take(10))
        return sb.toString()
    }
}
