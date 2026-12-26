package com.mlbbhelper.draft

/**
 * Советы по предметам во время матча — под вашу роль.
 * Атакующим ролям (маг, стрелок, убийца, боец) — в первую очередь предметы на УРОН против пика врага:
 * против танков, лечения, хрупких или юрких героев. Защита — не больше одного предмета и только
 * если вы отметили опасного врага. Танкам и поддержке — защитные предметы.
 * Правила лежат в meta.json и обновляются вместе с данными.
 */
object ItemAdvisor {

    private val BUILD_RU = mapOf(
        "magic" to "маг", "marksman" to "стрелок", "assassin" to "убийца",
        "fighter" to "боец", "tank" to "танк/поддержка"
    )

    /** Набор предметов для вашего героя: magic / marksman / assassin / fighter / tank. */
    fun buildType(h: Hero?): String {
        if (h == null) return "magic"
        val main = h.roles.firstOrNull() ?: ""
        return when {
            main == "tank" || main == "support" -> "tank"
            main == "mage" || h.damage == "magic" -> "magic"
            main == "marksman" -> "marksman"
            main == "assassin" -> "assassin"
            else -> "fighter"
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
        if (("marksman" in h.roles || "mage" in h.roles) && "tank" !in h.roles && "fighter" !in h.roles) t.add("squishy")
        if ("assassin" in h.roles || "chase" in s) t.add("mobile")
        return t
    }

    data class Line(val title: String, val items: List<String>, val reason: String, val kind: String)

    private fun itemsFor(rule: ItemRule, build: String): List<String> {
        val direct = rule.items[build].orEmpty()
        if (direct.isNotEmpty()) return direct
        // старый формат meta.json: physical/magic/tank
        return when (build) {
            "marksman", "assassin", "fighter" -> rule.items["physical"].orEmpty()
            else -> emptyList()
        }
    }

    fun advise(meta: Meta, me: String?, enemies: List<String>, threat: String?): List<Line> {
        val build = buildType(me?.let { meta.heroes[it] })
        val carry = build != "tank"
        val enemyTags = enemies.mapNotNull { meta.heroes[it] }.associate { it.slug to tags(it) }
        val threatTags = threat?.let { meta.heroes[it] }?.let { tags(it) } ?: emptySet()

        val used = HashSet<String>()
        fun line(rule: ItemRule, reason: String): Line? {
            val items = itemsFor(rule, build).filter { it !in used }
            if (items.isEmpty()) return null
            used.addAll(items)
            return Line(rule.title, items, reason, rule.kind)
        }
        fun teamMatches(rule: ItemRule) = enemyTags.filter { rule.tag in it.value }.keys.toList()

        val attack = ArrayList<Line>()
        val boots = ArrayList<Line>()
        val defense = ArrayList<Line>()

        // 1. Урон против пика врага — самые частые угрозы первыми
        meta.itemRules.filter { it.kind == "attack" }
            .map { it to teamMatches(it) }
            .filter { (r, who) -> who.size >= r.min }
            .sortedByDescending { it.second.size }
            .forEach { (r, who) -> line(r, who.take(3).joinToString(", ") { meta.name(it) })?.let { attack.add(it) } }

        // 2. Ботинки — одни
        meta.itemRules.filter { it.kind == "boots" }
            .map { it to teamMatches(it) }
            .filter { (r, who) -> who.size >= r.min }
            .sortedByDescending { it.second.size }
            .firstOrNull()?.let { (r, who) -> line(r, who.take(3).joinToString(", ") { meta.name(it) })?.let { boots.add(it) } }

        // 3. Защита
        val defRules = meta.itemRules.filter { it.kind == "defense" && it.tag != "any" }
        if (threat != null) {
            for (r in defRules) if (r.tag in threatTags) line(r, meta.name(threat))?.let { defense.add(it) }
            // у опасного врага нет «взрыва» или стрелка — берём защиту по типу его урона
            if (defense.isEmpty()) {
                val fallback = if ("magic" in threatTags && "physical" !in threatTags) "magic_burst" else "phys_burst"
                defRules.firstOrNull { it.tag == fallback }?.let { r -> line(r, meta.name(threat))?.let { defense.add(it) } }
            }
        }
        if (!carry) {
            defRules.map { it to teamMatches(it) }
                .filter { (r, who) -> who.size >= r.min }
                .sortedByDescending { it.second.size }
                .forEach { (r, who) -> line(r, who.take(3).joinToString(", ") { meta.name(it) })?.let { defense.add(it) } }
            meta.itemRules.firstOrNull { it.tag == "any" }?.let { r -> line(r, "")?.let { defense.add(it) } }
        }
        val def = if (carry) defense.take(1) else defense.take(4)
        return attack.take(4) + boots + def
    }

    private val LANE_RU = mapOf("mid" to "мид", "gold" to "золото", "exp" to "опыт", "jungle" to "лес", "roam" to "роум")

    fun text(meta: Meta, me: String?, enemies: List<String>, threat: String?): String {
        if (meta.itemRules.isEmpty()) return "В meta.json нет правил по предметам — обновите данные."
        val build = buildType(me?.let { meta.heroes[it] })
        val hero = me?.let { meta.heroes[it] }
        val core = hero?.build.orEmpty()
        val sb = StringBuilder()
        sb.append("🛡 Предметы").append(me?.let { " для ${meta.name(it)}" } ?: "")
            .append(" (").append(BUILD_RU[build]).append(")\n")
        if (me == null) sb.append("Отметьте ниже, за кого играете — советы зависят от роли.\n")
        threat?.let { sb.append("🎯 Опасный враг: ").append(meta.name(it)).append('\n') }
        sb.append('\n')
        if (core.isNotEmpty()) {
            sb.append("📦 Главные предметы сборки")
            val info = listOfNotNull(
                LANE_RU[hero!!.buildLane]?.let { "линия: $it" },
                hero.buildWinRate.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.0f%% побед", it) }
            )
            if (info.isNotEmpty()) sb.append(" (").append(info.joinToString(", ")).append(')')
            sb.append(":\n").append(core.distinct().joinToString(" → ") { meta.item(it) }).append("\n\n")
        }
        val lines = advise(meta, me, enemies, threat)
        fun section(kind: String, header: String) {
            val l = lines.filter { it.kind == kind }
            if (l.isEmpty()) return
            sb.append(header).append('\n')
            l.forEach {
                val names = it.items.joinToString(" / ") { n -> meta.item(n) + if (n in core) " ✓" else "" }
                sb.append("• ").append(names).append(" — ").append(it.title)
                if (it.reason.isNotBlank()) sb.append(" (").append(it.reason).append(')')
                sb.append('\n')
            }
        }
        section("attack", when {
            build == "tank" -> "⚔ Против пика врага:"
            core.isNotEmpty() -> "⚔ Под этот пик врага (замените что-то из сборки):"
            else -> "⚔ Урон против пика врага:"
        })
        section("boots", "👟 Ботинки:")
        section("defense", if (build == "tank") "🛡 Защита:" else "🛡 Если вас постоянно убивают:")
        if (lines.none { it.kind == "attack" } && build != "tank")
            sb.append("Особых условий нет — собирайте основную сборку на урон.\n")
        if (lines.any { core.isNotEmpty() && it.items.any { n -> n in core } })
            sb.append("✓ — уже есть среди главных предметов\n")
        if (build != "tank" && threat == null)
            sb.append("\nОтметьте опасного врага — подскажу один защитный предмет против него.\n")
        return sb.toString()
    }
}
