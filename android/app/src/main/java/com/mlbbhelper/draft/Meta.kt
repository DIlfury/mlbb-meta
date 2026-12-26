package com.mlbbhelper.draft

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Edge(val slug: String, val edge: Double)

data class Hero(
    val slug: String,
    val name: String,
    val roles: List<String>,          // tank, fighter, assassin, mage, marksman, support
    val specialities: List<String>,   // Regen, Burst, Crowd Control, Magic Damage …
    val damage: String,               // physical / magic / mixed
    val winRate: Double,
    val banRate: Double,
    val counters: List<Edge>,       // кто контрит этого героя
    val strongAgainst: List<Edge>,  // против кого этот герой хорош
    val partners: List<Edge>,       // с кем хорошо сочетается
    val badPartners: List<Edge>,    // с кем плохо сочетается
    val icons: Map<String, String> = emptyMap(), // официальные иконки: square, head, half
    val build: List<String> = emptyList(),       // популярная сборка (английские названия)
    val buildLane: String = "",
    val buildWinRate: Double = 0.0,
)

/** Правило по предметам: если у врагов есть тег [tag] (не меньше [min] героев) — советуем [items] для своей сборки. */
data class ItemRule(
    val id: String, val title: String, val tag: String, val min: Int,
    val items: Map<String, List<String>>,
    val kind: String = "attack",   // attack — урон, defense — защита, boots — ботинки
)

class Meta(
    val heroes: Map<String, Hero>,
    val generatedAt: String,
    val source: String,
    val itemRules: List<ItemRule> = emptyList(),
    val itemNamesRu: Map<String, String> = emptyMap(),
) {
    fun name(slug: String): String = heroes[slug]?.name ?: slug
    /** Официальное русское название предмета (как в игре), если есть. */
    fun item(en: String): String = itemNamesRu[en] ?: en

    companion object {
        fun parse(text: String): Meta {
            val root = JSONObject(text)
            val arr = root.getJSONArray("heroes")
            val map = LinkedHashMap<String, Hero>()
            for (i in 0 until arr.length()) {
                val h = arr.getJSONObject(i)
                val slug = h.getString("slug")
                map[slug] = Hero(
                    slug = slug,
                    name = h.optString("name", slug),
                    roles = strings(h, "roles").map { it.lowercase() },
                    specialities = strings(h, "specialities"),
                    damage = h.optString("damage", "physical"),
                    winRate = h.optDouble("winRate", 50.0).let { if (it.isNaN()) 50.0 else it },
                    banRate = h.optDouble("banRate", 0.0).let { if (it.isNaN()) 0.0 else it },
                    counters = edges(h, "counters"),
                    strongAgainst = edges(h, "strongAgainst"),
                    partners = edges(h, "partners"),
                    badPartners = edges(h, "badPartners"),
                    icons = h.optJSONObject("icons")?.let { o ->
                        listOf("square", "head", "half").mapNotNull { k ->
                            o.optString(k, "").takeIf { it.startsWith("https://") }?.let { k to it }
                        }.toMap()
                    } ?: emptyMap(),
                    build = strings(h, "build"),
                    buildLane = h.optString("buildLane", ""),
                    buildWinRate = h.optDouble("buildWinRate", 0.0).let { if (it.isNaN()) 0.0 else it },
                )
            }
            val rules = ArrayList<ItemRule>()
            root.optJSONArray("itemRules")?.let { a ->
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    val itemsObj = r.optJSONObject("items")
                    val items = HashMap<String, List<String>>()
                    for (k in listOf("magic", "marksman", "assassin", "fighter", "tank", "physical"))
                        items[k] = itemsObj?.let { strings(it, k) } ?: emptyList()
                    rules.add(ItemRule(r.optString("id", ""), r.optString("title", ""), r.optString("tag", ""),
                        r.optInt("min", 1), items, r.optString("kind", "defense")))
                }
            }
            val ru = HashMap<String, String>()
            root.optJSONObject("itemNamesRu")?.let { o ->
                val it = o.keys()
                while (it.hasNext()) { val k = it.next(); o.optString(k, "").takeIf { v -> v.isNotBlank() }?.let { v -> ru[k] = v } }
            }
            return Meta(map, root.optString("generatedAt", "?"), root.optString("source", ""), rules, ru)
        }

        private fun strings(o: JSONObject, key: String): List<String> {
            val a = o.optJSONArray(key) ?: return emptyList()
            return List(a.length()) { a.optString(it, "") }.filter { it.isNotBlank() }
        }

        private fun edges(h: JSONObject, key: String): List<Edge> {
            val a = h.optJSONArray(key) ?: return emptyList()
            return List(a.length()) {
                val o = a.getJSONObject(it)
                Edge(o.getString("slug"), o.optDouble("edge", 0.0))
            }
        }
    }
}

/** Загружает meta.json по ссылке и хранит копию, чтобы всё работало без интернета. */
object MetaRepository {
    private const val PREFS = "settings"
    const val KEY_URL = "meta_url"
    const val DEFAULT_URL = "https://raw.githubusercontent.com/DIlfury/mlbb-meta/main/meta.json"
    @Volatile private var cached: Meta? = null

    private fun file(ctx: Context) = File(ctx.filesDir, "meta.json")

    fun url(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL)?.ifBlank { DEFAULT_URL } ?: DEFAULT_URL

    fun setUrl(ctx: Context, url: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, url.trim()).apply()

    fun load(ctx: Context): Meta? {
        cached?.let { return it }
        val f = file(ctx)
        if (!f.exists()) return null
        return try { Meta.parse(f.readText()).also { cached = it } } catch (e: Exception) { null }
    }

    /** Блокирующий вызов — запускать не в главном потоке. Возвращает текст статуса. */
    fun update(ctx: Context): String {
        val u = url(ctx)
        if (u.isBlank()) return "Ссылка на meta.json не указана"
        return try {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Cache-Control", "no-cache")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val meta = Meta.parse(text)            // проверяем, что файл корректный
            if (meta.heroes.isEmpty()) return "Файл пустой — оставлена старая версия"
            file(ctx).writeText(text)
            cached = meta
            "Обновлено: ${meta.heroes.size} героев (${meta.generatedAt})"
        } catch (e: Exception) {
            "Не удалось обновить (${e.javaClass.simpleName}). Используется сохранённая версия."
        }
    }
}
