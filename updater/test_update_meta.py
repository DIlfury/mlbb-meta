"""Проверка update_meta.py на настоящих ответах arena.rone.dev (записаны в fixtures.py), без сети."""
import copy
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import update_meta  # noqa: E402
from fixtures import FX, EQUIPMENT_NAMES  # noqa: E402

# Дополняем список героев до 100+, чтобы пройти проверку «слишком мало героев»,
# и добавляем героев, на которых ссылаются записанные ответы.
EXTRA_IDS = {124: "Chip", 87: "Baxia", 20: "Lolita", 104: "Gloo", 31: "Moskov", 69: "Hanzo",
             78: "Khufra", 101: "Yve", 8: "Franco", 35: "Kimmy"}


def make_list():
    lst = copy.deepcopy(FX["list"])
    used = {r["data"]["hero_id"] for r in lst["data"]["records"]}
    for hid, name in EXTRA_IDS.items():
        lst["data"]["records"].append({"data": {"hero_id": hid, "hero": {"data": {"name": name}}, "relation": {}}})
        used.add(hid)
    n = 1000
    while len(lst["data"]["records"]) < 110:
        lst["data"]["records"].append({"data": {"hero_id": n, "hero": {"data": {"name": f"Filler {n}"}}}})
        n += 1
    return lst


RU = {"Wishing Lantern": "Фонарь желаний", "Glowing Wand": "Пылающий жезл", "Ice Queen Wand": "Жезл снежной королевы"}


def opener_factory():
    lst = make_list()
    eq = {"code": 0, "data": {"records": [{"data": {"equipid": 5000 + i, "equipname": n}}
                                          for i, n in enumerate(EQUIPMENT_NAMES)]}}
    eq_ru = {"code": 0, "data": {"records": [{"data": {"equipid": 5000 + i, "equipname": RU[n]}}
                                             for i, n in enumerate(EQUIPMENT_NAMES) if n in RU]}}
    iqw = 5000 + EQUIPMENT_NAMES.index("Ice Queen Wand")
    gw = 5000 + EQUIPMENT_NAMES.index("Glowing Wand")
    wl = 5000 + EQUIPMENT_NAMES.index("Wishing Lantern")
    builds = {"code": 0, "data": {"records": [{"data": {"heroid": 4, "build": [
        {"equipid": [iqw, gw, 999999], "build_pick_rate": 0.01, "build_win_rate": 0.5},
        {"equipid": [wl, iqw, gw, wl], "build_pick_rate": 0.05, "build_win_rate": 0.55}]}}]}}
    empty = {"code": 0, "data": {"records": []}}

    def opener(url):
        path = url.split("arena.rone.dev")[1].split("?")[0]
        if path == "/api/heroes":
            return 200, lst
        if path == "/api/heroes/rank":
            return 200, FX["rank"]
        if path == "/api/academy/equipment":
            return 200, (eq_ru if "lang=ru" in url else eq)
        if path.startswith("/api/academy/heroes/") and path.endswith("/builds"):
            return 200, builds if path.split("/")[4] == "4" else empty
        parts = path.split("/")  # ['', 'api', 'heroes', id, kind?]
        hid = parts[3]
        if len(parts) == 4:
            return 200, FX["detail"].get(hid, empty)
        if parts[4] == "counters":
            return 200, FX["counters"].get(hid, empty)
        if parts[4] == "compatibility":
            return 200, FX["compat"].get(hid, empty)
        return 404, None
    return opener


class T(unittest.TestCase):
    def setUp(self):
        api = update_meta.Api(opener=opener_factory(), sleep=lambda s: None)
        self.cache = {}
        self.meta = update_meta.build_meta(api, self.cache)
        self.h = {h["slug"]: h for h in self.meta["heroes"]}

    def test_counters_direction(self):
        fanny = self.h["fanny"]
        # Baxia (+4.3) и Granger (+3.6) контрят Фанни
        self.assertEqual(fanny["counters"][0], {"slug": "baxia", "edge": 4.32})
        self.assertIn({"slug": "granger", "edge": 3.57}, fanny["counters"])
        # Фанни обыгрывает Москова
        self.assertIn({"slug": "moskov", "edge": 2.99}, fanny["strongAgainst"])
        # Симметрия: у Грейнджера Фанни в списке «кого контрит»
        self.assertIn({"slug": "fanny", "edge": 3.57}, self.h["granger"]["strongAgainst"])

    def test_partners(self):
        fanny = self.h["fanny"]
        self.assertEqual(fanny["partners"][0], {"slug": "chip", "edge": 4.44})
        self.assertEqual(fanny["badPartners"][0], {"slug": "hanzo", "edge": 15.12})

    def test_official_relation_fallback(self):
        # В описании Фанни: слаба против Khufra (78) — добавлен с весом 1.0
        self.assertIn({"slug": "khufra", "edge": 1.0}, self.h["fanny"]["counters"])

    def test_roles_damage_rates(self):
        self.assertEqual(self.h["alice"]["roles"], ["tank", "mage"])
        self.assertEqual(self.h["alice"]["damage"], "magic")
        self.assertIn("Regen", self.h["alice"]["specialities"])
        self.assertEqual(self.h["granger"]["damage"], "physical")
        self.assertAlmostEqual(self.h["fanny"]["winRate"], 41.76)
        self.assertIn("17", self.cache)

    def test_item_rules(self):
        ids = [r["id"] for r in self.meta["itemRules"]]
        self.assertIn("antiheal", ids)
        anti = next(r for r in self.meta["itemRules"] if r["id"] == "antiheal")
        self.assertEqual(anti["items"]["tank"], ["Dominance Ice"])

    def test_removed_item_dropped(self):
        rules = update_meta.item_rules(["Sea Halberd"])
        anti = next(r for r in rules if r["id"] == "antiheal")
        self.assertEqual(anti["items"]["marksman"], ["Sea Halberd"])
        self.assertEqual(anti["items"]["magic"], [])

    def test_mage_gets_damage_items(self):
        r = {x["id"]: x for x in self.meta["itemRules"]}
        self.assertEqual(r["vs_tanks"]["items"]["magic"], ["Wishing Lantern"])
        self.assertEqual(r["antiheal"]["items"]["magic"], ["Glowing Wand"])
        self.assertEqual(r["vs_tanks"]["kind"], "attack")

    def test_too_few(self):
        api = update_meta.Api(opener=lambda u: (200, {"data": {"records": []}}), sleep=lambda s: None)
        with self.assertRaises(RuntimeError):
            update_meta.build_meta(api, {})

    def test_build_and_russian_names(self):
        alice = self.h["alice"]  # линия Exp Lane → exp
        self.assertEqual(alice["build"], ["Wishing Lantern", "Ice Queen Wand", "Glowing Wand", "Wishing Lantern"])
        self.assertEqual(alice["buildLane"], "exp")
        self.assertEqual(alice["buildWinRate"], 55.0)
        self.assertEqual(self.meta["itemNamesRu"]["Ice Queen Wand"], "Жезл снежной королевы")
        self.assertNotIn("build", self.h["fanny"])

    def test_ru_fallback(self):
        self.assertEqual(update_meta.ru_name("Sea Halberd", "Sea Halberd"), "Трезубец")
        self.assertEqual(update_meta.ru_name("Magic Boots - Favor"), "Магические ботинки — Favor")
        self.assertIsNone(update_meta.ru_name("War Axe", "War Axe"))
        self.assertEqual(update_meta.ru_name("X", "Икс"), "Икс")

    def test_unwrap(self):
        u = "https://wsrv.nl/?url=https%3A%2F%2Fakmweb.youngjoygame.com%2Fweb%2Fa%2F100_x.png"
        self.assertEqual(update_meta.unwrap(u), "https://akmweb.youngjoygame.com/web/a/100_x.png")
        self.assertEqual(update_meta.unwrap("https://x.com/a.png"), "https://x.com/a.png")

    def test_damage_type(self):
        self.assertEqual(update_meta.damage_type(["Tank", "Mage"], ["Regen", "Mixed Damage"]), "mixed")
        self.assertEqual(update_meta.damage_type(["Assassin"], ["Burst", "Magic Damage"]), "magic")
        self.assertEqual(update_meta.slugify("Yi Sun-shin"), "yi-sun-shin")


if __name__ == "__main__":
    unittest.main()
