package com.mlbbhelper.draft

/**
 * Советы по предметам во время матча.
 * Берёт врагов из последнего драфта, определяет их сильные стороны (лечение, магия, взрыв,
 * стрелки, контроль, танки) и подбирает предметы под вашу сборку по правилам из meta.json.
 * Героя, которого вы отметили «опасным» (смотрите таблицу матча), учитываем в первую очередь.
 */
object ItemAdvisor {

    /** Тип сборки вашего героя: physical / magic / tank. */
    fun buildType(h: Hero?): String {
        if (h == null) return "physical"
        val main = h.roles.firstOrNull() ?: ""
        return when {
            main == "tank" || main == "support" -> "tank"
            main == "mage" || h.damage == "magic" -> "magic"
            else -> "physical"
        }
    }

    fun tags(h: Hero): Set<String> {
        val s = h.specialities.map { it.lowercase() }.toSet()
        val t = HashSet<String>()
        t.add("any")
        val magic = h.damage == "magic" || h.damage == "mixed"
        val physical = h.damage == "physical" || h.damage == "mixed"
        if ("regen" in s) t.add("heal")
        if (magic) t.add("magic")
        if (physical) t.add("physical")
        if (magic && "burst" in s) t.add("magic_burst")
        if (physical && ("burst" in s || "assassin" in h.roles) && "marksman" !in h.roles) t.add("phys_burst")
        if ("marksman" in h.roles) t.add("basic_attack")
        if ("crowd control" in s || "control" in s || "initiator" in s) t.add("cc")
        if ("tank" in h.roles) t.add("tank")
        return t
    }

    data class Line(val title: String, val items: List<String>, val reason: String)

    fun advise(meta: Meta, me: String?, enemies: List<String>, threat: String?): List<Line> {
        val build = buildType(me?.let { meta.heroes[it] })
        val enemyHeroes = enemies.mapNotNull { meta.heroes[it] }
        val enemyTags = enemyHeroes.associate { it.slug to tags(it) }
        val threatTags = threat?.let { meta.heroes[it] }?.let { tags(it) } ?: emptySet()

        val result = ArrayList<Line>()
        val used = HashSet<String>()
        fun add(rule: ItemRule, reason: String) {
            val items = (rule.items[build] ?: emptyList()).filter { it !in used }
            if (items.isEmpty()) return
            used.addAll(items)
            result.add(Line(rule.title, items, reason))
        }

        // 1. Против опасного героя
        if (threat != null) {
            for (rule in meta.itemRules) if (rule.tag != "any" && rule.tag in threatTags) add(rule, meta.name(threat))
        }
        // 2. Против всей команды врагов — самые частые угрозы первыми
        meta.itemRules
            .map { rule -> rule to enemyTags.filter { rule.tag in it.value }.keys.toList() }
            .filter { (rule, who) -> rule.tag != "any" && who.size >= rule.min }
            .sortedByDescending { it.second.size }
            .forEach { (rule, who) -> add(rule, who.take(3).joinToString(", ") { meta.name(it) }) }
        // 3. Общий совет на позднюю игру
        meta.itemRules.firstOrNull { it.tag == "any" }?.let { add(it, "") }
        return result.take(5)
    }

    fun text(meta: Meta, me: String?, enemies: List<String>, threat: String?): String {
        if (meta.itemRules.isEmpty()) return "В meta.json нет правил по предметам — обновите данные."
        val sb = StringBuilder()
        val build = buildType(me?.let { meta.heroes[it] })
        val buildRu = mapOf("physical" to "физ. урон", "magic" to "магия", "tank" to "танк/поддержка")[build]
        sb.append("🛡 Предметы").append(me?.let { " для ${meta.name(it)}" } ?: "").append(" ($buildRu)\n")
        threat?.let { sb.append("🎯 Опасный враг: ").append(meta.name(it)).append('\n') }
        sb.append('\n')
        val lines = advise(meta, me, enemies, threat)
        if (lines.isEmpty()) sb.append("Особых угроз нет — собирайте основную сборку.\n")
        lines.forEach { l ->
            sb.append("• ").append(l.items.joinToString(" / ")).append(" — ").append(l.title)
            if (l.reason.isNotBlank()) sb.append(" (").append(l.reason).append(')')
            sb.append('\n')
        }
        return sb.toString()
    }
}
