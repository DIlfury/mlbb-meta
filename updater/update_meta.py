#!/usr/bin/env python3
"""
Собирает meta.json для приложения MLBB Draft Helper.

Источник данных — открытое API Rone Arena (https://arena.rone.dev), неофициальный
проект сообщества на основе публичных данных Moonton. Условия API разрешают вызывать
публичные эндпоинты; просят не перегружать сервис и указывать источник.
Поэтому: пауза между запросами, данные героев кэшируются в hero_info.json,
запуск — дважды в неделю.

Что попадает в meta.json для каждого героя:
  counters      — кто контрит героя (edge — на сколько п.п. растёт винрейт контрпика)
  strongAgainst — кого этот герой контрит
  partners      — с кем герой хорошо сочетается в одной команде
  badPartners   — с кем сочетается плохо
  roles, specialities, damage — для советов по предметам
  build         — самая популярная сборка героя на его основной линии (по данным игры)
и общий список правил по предметам (itemRules) — только предметы, которые есть в игре сейчас.

Только стандартная библиотека Python 3.9+.
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone

BASE = os.environ.get("RONE_BASE", "https://arena.rone.dev")
RANK = os.environ.get("MLBB_RANK", "mythic")        # all, epic, legend, mythic, honor, glory
DAYS = os.environ.get("MLBB_DAYS", "7")             # 1, 3, 7, 15, 30
DELAY = float(os.environ.get("MLBB_DELAY", "1.0"))  # пауза между запросами, сек
TOP_N = 20
BUILD_RANK = os.environ.get("MLBB_BUILD_RANK", "mythic")
LANES = {"Mid Lane": "mid", "Gold Lane": "gold", "Exp Lane": "exp", "Jungling": "jungle", "Roaming": "roam"}
USER_AGENT = "MLBB-Draft-Helper/2.0 (personal draft assistant; twice-weekly snapshot; github actions)"
CACHE_FILE = "hero_info.json"
ATTRIBUTION = ("Data: Rone Arena (https://arena.rone.dev), unofficial community API. "
               "Game data (c) Moonton. Unofficial project, not affiliated with or endorsed by Moonton.")


# ---------------------------------------------------------------- сеть

class Api:
    def __init__(self, base=BASE, delay=DELAY, opener=None, sleep=time.sleep):
        self.base = base.rstrip("/")
        self.delay = delay
        self.sleep = sleep
        self.opener = opener or self._urlopen
        self.calls = 0

    @staticmethod
    def _urlopen(url):
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                return r.status, json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            try:
                body = json.loads(e.read().decode("utf-8"))
            except Exception:
                body = None
            return e.code, body

    def get(self, path, **params):
        q = urllib.parse.urlencode(params)
        for attempt in range(4):
            if self.calls:
                self.sleep(self.delay)
            self.calls += 1
            url = f"{self.base}{path}" + (f"?{q}" if q else "")
            try:
                status, body = self.opener(url)
            except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
                status, body = 0, None
                print(f"  сеть: {e}", file=sys.stderr)
            if status == 200 and isinstance(body, dict):
                return body
            if status == 503 and isinstance(body, dict):
                alt = body.get("alternative_endpoint") or (body.get("data") or {}).get("alternative_endpoint")
                if isinstance(alt, str) and alt.startswith("http"):
                    print(f"  сервис просит другой адрес: {alt}", file=sys.stderr)
                    self.base = re.sub(r"/api/?.*$", "", alt.rstrip("/")) or self.base
                    continue
            if status in (400, 404, 422):
                raise LookupError(f"{path}: HTTP {status}")
            wait = 10 * (attempt + 1)
            print(f"  {path}: HTTP {status}, повтор через {wait} c", file=sys.stderr)
            self.sleep(wait)
        raise RuntimeError(f"{path}: не удалось получить данные")


def records(body):
    return ((body or {}).get("data") or {}).get("records") or []


# ---------------------------------------------------------------- разбор

def slugify(name):
    s = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
    return s or "hero"


def unwrap(url):
    """Ссылки приходят через прокси wsrv.nl — достаём исходный адрес картинки Moonton."""
    if not isinstance(url, str) or not url:
        return ""
    q = urllib.parse.urlparse(url)
    if q.netloc.endswith("wsrv.nl"):
        inner = urllib.parse.parse_qs(q.query).get("url")
        if inner:
            return inner[0]
    return url


def clean(lst):
    return [x for x in (lst or []) if isinstance(x, str) and x.strip()]


def damage_type(roles, specs):
    r = {x.lower() for x in roles}
    s = {x.lower() for x in specs}
    if "mixed damage" in s:
        return "mixed"
    if "magic damage" in s or ("mage" in r and "marksman" not in r):
        return "magic"
    return "physical"


def pairs(sub, sign, id2slug):
    """sign=+1: берём положительные increase_win_rate, sign=-1: отрицательные (по модулю)."""
    out = []
    for x in sub or []:
        hid, inc = x.get("heroid"), x.get("increase_win_rate")
        if hid in id2slug and isinstance(inc, (int, float)) and inc * sign > 0:
            out.append({"slug": id2slug[hid], "edge": round(abs(inc) * 100, 2)})
    return out


def merge(dst, extra):
    have = {e["slug"] for e in dst}
    for e in extra:
        if e["slug"] not in have:
            dst.append(e)
            have.add(e["slug"])
    dst.sort(key=lambda e: -e["edge"])
    del dst[TOP_N:]


# Правила по предметам. Условие: тег у врагов (min — сколько врагов нужно; для героя,
# которого вы отметили опасным, достаточно одного). Предметы — для вашей роли:
#   magic — маги и герои с магическим уроном, marksman — стрелки, assassin — физ. убийцы,
#   fighter — бойцы, tank — танки и поддержка.
# kind: attack — предметы на урон против пика врага (главное для всех, кроме танков);
#       defense — защита, для атакующих ролей советуется не больше одной и только при угрозе;
#       boots — ботинки.
ITEM_RULES = [
    # ---------- урон против пика врага ----------
    {"id": "vs_tanks", "kind": "attack", "title": "Против танков и героев с большим HP", "tag": "tank", "min": 1,
     "items": {"magic": ["Wishing Lantern"], "marksman": ["Demon Hunter Sword"], "assassin": ["Malefic Roar"],
               "fighter": ["War Axe"], "tank": []}},
    {"id": "vs_armor", "kind": "attack", "title": "Много брони и защиты у врагов", "tag": "tank", "min": 2,
     "items": {"magic": ["Divine Glaive", "Genius Wand"], "marksman": ["Malefic Roar"], "assassin": ["Malefic Roar"],
               "fighter": ["Malefic Roar"], "tank": []}},
    {"id": "antiheal", "kind": "attack", "title": "Против лечения и вампиризма", "tag": "heal", "min": 1,
     "items": {"magic": ["Glowing Wand"], "marksman": ["Sea Halberd"], "assassin": ["Sea Halberd"],
               "fighter": ["Sea Halberd"], "tank": ["Dominance Ice"]}},
    {"id": "vs_squishy", "kind": "attack", "title": "Много хрупких целей (стрелки, маги)", "tag": "squishy", "min": 2,
     "items": {"magic": ["Holy Crystal", "Blood Wings"], "marksman": ["Blade of Despair"],
               "assassin": ["Blade of Despair", "Hunter Strike"], "fighter": ["Blade of Despair"], "tank": []}},
    {"id": "vs_mobile", "kind": "attack", "title": "Против юрких героев (убийцы, рывки)", "tag": "mobile", "min": 2,
     "items": {"magic": ["Ice Queen Wand"], "marksman": ["Corrosion Scythe"], "assassin": ["Hunter Strike"],
               "fighter": ["Thunder Belt"], "tank": []}},
    # ---------- ботинки ----------
    {"id": "boots_cc", "kind": "boots", "title": "Ботинки: много контроля", "tag": "cc", "min": 2,
     "items": {"magic": ["Tough Boots"], "marksman": ["Tough Boots"], "assassin": ["Tough Boots"],
               "fighter": ["Tough Boots"], "tank": ["Tough Boots"]}},
    {"id": "boots_phys", "kind": "boots", "title": "Ботинки: много физ. урона", "tag": "physical", "min": 4,
     "items": {"magic": ["Warrior Boots"], "marksman": ["Warrior Boots"], "assassin": ["Warrior Boots"],
               "fighter": ["Warrior Boots"], "tank": ["Warrior Boots"]}},
    # ---------- защита (для атакующих ролей — одна, если вас постоянно убивают) ----------
    {"id": "def_phys_burst", "kind": "defense", "title": "Если вас взрывает физ. убийца", "tag": "phys_burst", "min": 1,
     "items": {"magic": ["Winter Crown"], "marksman": ["Wind of Nature"], "assassin": ["Antique Cuirass"],
               "fighter": ["Queen's Wings"], "tank": ["Antique Cuirass"]}},
    {"id": "def_magic_burst", "kind": "defense", "title": "Если вас взрывает маг", "tag": "magic_burst", "min": 1,
     "items": {"magic": ["Winter Crown"], "marksman": ["Rose Gold Meteor"], "assassin": ["Athena's Shield"],
               "fighter": ["Athena's Shield"], "tank": ["Athena's Shield"]}},
    {"id": "def_marksman", "kind": "defense", "title": "Против сильного стрелка", "tag": "basic_attack", "min": 1,
     "items": {"magic": ["Winter Crown"], "marksman": ["Wind of Nature"], "assassin": ["Blade Armor"],
               "fighter": ["Blade Armor"], "tank": ["Blade Armor", "Chastise Pauldron"]}},
    {"id": "tank_magic", "kind": "defense", "title": "У врагов много магии", "tag": "magic", "min": 3,
     "items": {"tank": ["Radiant Armor"]}},
    {"id": "tank_cc", "kind": "defense", "title": "Много контроля", "tag": "cc", "min": 2,
     "items": {"tank": ["Brute Force Breastplate"], "fighter": ["Brute Force Breastplate"]}},
    {"id": "late", "kind": "defense", "title": "На позднюю игру", "tag": "any", "min": 1,
     "items": {"magic": ["Immortality"], "marksman": ["Immortality"], "assassin": ["Immortality"],
               "fighter": ["Immortality"], "tank": ["Immortality"]}},
]


# Русские названия предметов, как в игре. API для предметов русский не отдаёт, поэтому — свой
# словарь. Только названия, найденные в русских гайдах (dtf.ru, donatov.blog, esports.ru);
# остальные остаются на английском, чтобы не выдумывать.
RU_NAMES = {
    # магия
    "Enchanted Talisman": "Зачарованный талисман", "Feather of Heaven": "Райское перо",
    "Clock of Destiny": "Часы судьбы", "Divine Glaive": "Божественный меч", "Holy Crystal": "Священный кристалл",
    "Concentrated Energy": "Концентрированная энергия", "Ice Queen Wand": "Жезл снежной королевы",
    "Glowing Wand": "Пылающий жезл", "Starlium Scythe": "Старлиумовая коса", "Blood Wings": "Кровавые крылья",
    "Genius Wand": "Палочка гения", "Flask of the Oasis": "Фляга оазиса", "Wishing Lantern": "Фонарь желаний",
    # атака
    "Sea Halberd": "Трезубец", "Endless Battle": "Бесконечная битва", "Malefic Gun": "Губительный пулемёт",
    "Blade of Despair": "Клинок отчаяния", "Great Dragon Spear": "Копьё великого дракона",
    "Windtalker": "Говорящий с ветром", "Demon Hunter Sword": "Меч охотника на демонов",
    "Malefic Roar": "Злобный рык", "Corrosion Scythe": "Коса коррозии", "Golden Staff": "Золотой посох",
    # защита
    "Blade Armor": "Шипованная броня", "Antique Cuirass": "Древняя кираса",
    "Brute Force Breastplate": "Грубая кираса силы", "Athena's Shield": "Щит Афины",
    "Radiant Armor": "Сияющая броня", "Dominance Ice": "Господство льда", "Thunder Belt": "Штормовой пояс",
    "Oracle": "Оракул", "Guardian Helmet": "Защитный шлем", "Cursed Helmet": "Проклятый шлем",
    "Queen's Wings": "Крылья королевы", "Immortality": "Бессмертие", "Winter Crown": "Зимняя корона",
    "Rose Gold Meteor": "Золотой метеор", "Wind of Nature": "Ветер природы",
    # ботинки
    "Warrior Boots": "Сапоги воина", "Tough Boots": "Прочные сапоги", "Magic Boots": "Магические ботинки",
    "Arcane Boots": "Сапоги заклинателя", "Rapid Boots": "Сапоги-скороходы",
}


def ru_name(en, api_ru=None):
    """Русское название: из игры (если API отдал перевод), иначе из словаря; варианты ботинок «X - Favor» тоже."""
    if api_ru and api_ru != en:
        return api_ru
    if en in RU_NAMES:
        return RU_NAMES[en]
    base, sep, rest = en.partition(" - ")
    if sep and base in RU_NAMES:
        return f"{RU_NAMES[base]} — {rest}"
    return None


def item_rules(equipment_names):
    existing = set(equipment_names)
    rules = []
    for r in ITEM_RULES:
        items = {k: [i for i in v if i in existing] for k, v in r["items"].items()}
        dropped = sorted({i for v in r["items"].values() for i in v} - existing)
        if dropped:
            print(f"Предметы убраны из игры и пропущены: {', '.join(dropped)}", file=sys.stderr)
        if any(items.values()):
            rules.append({**r, "items": items})
    return rules


# ---------------------------------------------------------------- сборка

def build_meta(api, cache):
    # 1. Список героев (+ официальные связи «силён / слаб / помогает»)
    lst = records(api.get("/api/heroes", size=300, index=1))
    if len(lst) < 100:
        raise RuntimeError(f"Слишком мало героев ({len(lst)}), meta.json не трогаю")
    heroes, id2slug, relations, list_icons = {}, {}, {}, {}
    for r in lst:
        d = r.get("data") or {}
        hid = d.get("hero_id")
        hdata = (d.get("hero") or {}).get("data") or {}
        name = hdata.get("name")
        if not isinstance(hid, int) or not name:
            continue
        slug = slugify(name)
        id2slug[hid] = slug
        relations[hid] = d.get("relation") or {}
        list_icons[hid] = {"head": unwrap(hdata.get("head")), "half": unwrap(hdata.get("smallmap"))}
        heroes[hid] = {"slug": slug, "id": hid, "name": name, "roles": [], "lanes": [],
                       "specialities": [], "damage": "physical", "icons": {},
                       "winRate": 50.0, "banRate": 0.0, "pickRate": 0.0,
                       "counters": [], "strongAgainst": [], "partners": [], "badPartners": []}

    # 2. Роли и особенности — из кэша, новые герои дозапрашиваются
    for hid, h in heroes.items():
        info = cache.get(str(hid))
        if not info or "icons" not in info:
            try:
                rec = records(api.get(f"/api/heroes/{hid}"))
                hd = ((rec[0].get("data") or {}).get("hero") or {}).get("data") or {} if rec else {}
                info = {"roles": clean(hd.get("sortlabel")), "specialities": clean(hd.get("speciality")),
                        "lanes": clean(hd.get("roadsortlabel")),
                        "icons": {"square": unwrap(hd.get("squarehead")), "head": unwrap(hd.get("head")),
                                  "half": unwrap(hd.get("smallmap"))}}
                cache[str(hid)] = info
                print(f"  новый герой в кэше: {h['name']} {info}")
            except Exception as e:
                print(f"  {h['name']}: нет данных о ролях ({e})", file=sys.stderr)
                info = {"roles": [], "specialities": [], "lanes": []}
        h["roles"] = [x.lower() for x in info["roles"]]
        h["specialities"] = info["specialities"]
        h["lanes"] = info["lanes"]
        h["damage"] = damage_type(info["roles"], info["specialities"])
        icons = dict(list_icons.get(hid) or {})
        icons.update({k: v for k, v in (info.get("icons") or {}).items() if v})
        h["icons"] = {k: v for k, v in icons.items() if v}

    # 3. Винрейт, баны, пики
    for r in records(api.get("/api/heroes/rank", days=DAYS, rank=RANK, size=300, index=1)):
        d = r.get("data") or {}
        h = heroes.get(d.get("main_heroid"))
        if h:
            h["winRate"] = round((d.get("main_hero_win_rate") or 0.5) * 100, 2)
            h["banRate"] = round((d.get("main_hero_ban_rate") or 0) * 100, 2)
            h["pickRate"] = round((d.get("main_hero_appearance_rate") or 0) * 100, 3)

    # 4. Контрпики и совместимость
    failed = 0
    for i, (hid, h) in enumerate(sorted(heroes.items())):
        try:
            c = records(api.get(f"/api/heroes/{hid}/counters", days=DAYS, rank=RANK, size=TOP_N))
            if c:
                d = c[0].get("data") or {}
                # sub_hero: против этих героев главный проигрывает (они его контрят)
                h["counters"] = pairs(d.get("sub_hero"), +1, id2slug)
                # sub_hero_last: этих героев главный обыгрывает
                h["strongAgainst"] = pairs(d.get("sub_hero_last"), -1, id2slug)
            p = records(api.get(f"/api/heroes/{hid}/compatibility", days=DAYS, rank=RANK, size=TOP_N))
            if p:
                d = p[0].get("data") or {}
                h["partners"] = pairs(d.get("sub_hero"), +1, id2slug)
                h["badPartners"] = pairs(d.get("sub_hero_last"), -1, id2slug)
        except Exception as e:
            failed += 1
            print(f"  {h['name']}: {e}", file=sys.stderr)
        # Официальные связи из описания героя — запасной вариант (условный вес 1.0)
        rel = relations.get(hid, {})
        def ids(key):
            return [x for x in ((rel.get(key) or {}).get("target_hero_id") or []) if x in id2slug]
        merge(h["strongAgainst"], [{"slug": id2slug[x], "edge": 1.0} for x in ids("strong")])
        merge(h["counters"], [{"slug": id2slug[x], "edge": 1.0} for x in ids("weak")])
        merge(h["partners"], [{"slug": id2slug[x], "edge": 1.0} for x in ids("assist")])
        print(f"[{i + 1}/{len(heroes)}] {h['name']}: контрпиков {len(h['counters'])}, "
              f"партнёров {len(h['partners'])}")

    if failed > len(heroes) * 0.2:
        raise RuntimeError(f"Не получены данные для {failed} героев, meta.json не трогаю")

    # 5. Предметы, которые сейчас есть в игре, и их официальные русские названия
    id2en, id2ru = {}, {}
    try:
        for r in records(api.get("/api/academy/equipment", size=300)):
            d = r.get("data") or {}
            if isinstance(d.get("equipid"), int) and d.get("equipname"):
                id2en[d["equipid"]] = d["equipname"]
        for r in records(api.get("/api/academy/equipment", size=300, lang="ru")):
            d = r.get("data") or {}
            if isinstance(d.get("equipid"), int) and d.get("equipname"):
                id2ru[d["equipid"]] = d["equipname"]
    except Exception as e:
        print(f"Список предметов не получен ({e})", file=sys.stderr)
    names = list(id2en.values()) or [i for r in ITEM_RULES for v in r["items"].values() for i in v]
    item_names_ru = {}
    for i, en in id2en.items():
        ru = ru_name(en, id2ru.get(i))
        if ru:
            item_names_ru[en] = ru

    # 6. Основная сборка: самая популярная на основной линии героя
    if id2en:
        for hid, h in heroes.items():
            lane = next((LANES[x] for x in h["lanes"] if x in LANES), None)
            if not lane:
                continue
            try:
                best = None
                for rank in (BUILD_RANK, "all"):
                    for rec in records(api.get(f"/api/academy/heroes/{hid}/builds", lane=lane, rank=rank, size=5)):
                        for b in (rec.get("data") or {}).get("build") or []:
                            ids = [i for i in (b.get("equipid") or []) if i in id2en]
                            if len(ids) >= 3 and (best is None or (b.get("build_pick_rate") or 0) > best[1]):
                                best = (ids, b.get("build_pick_rate") or 0, b.get("build_win_rate"))
                    if best:
                        break
                if best:
                    h["build"] = [id2en[i] for i in best[0]]
                    h["buildLane"] = lane
                    if isinstance(best[2], (int, float)):
                        h["buildWinRate"] = round(best[2] * 100, 1)
            except Exception as e:
                print(f"  {h['name']}: сборка не получена ({e})", file=sys.stderr)

    return {
        "version": 2,
        "generatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source": "Rone Arena",
        "sourceUrl": "https://arena.rone.dev",
        "attribution": ATTRIBUTION,
        "rank": RANK,
        "days": DAYS,
        "heroes": sorted(heroes.values(), key=lambda h: h["slug"]),
        "itemRules": item_rules(names),
        "itemNamesRu": item_names_ru,
    }


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "meta.json"
    cache_path = os.path.join(os.path.dirname(os.path.abspath(out)), CACHE_FILE)
    cache = {}
    if os.path.exists(cache_path) and os.environ.get("FULL_REFRESH") != "1":
        with open(cache_path, encoding="utf-8") as f:
            cache = json.load(f)
    api = Api()
    meta = build_meta(api, cache)
    for path, data in ((out, meta), (cache_path, cache)):
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
        os.replace(tmp, path)
    print(f"Готово: {out}, героев {len(meta['heroes'])}, правил по предметам {len(meta['itemRules'])}, "
          f"запросов {api.calls}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
