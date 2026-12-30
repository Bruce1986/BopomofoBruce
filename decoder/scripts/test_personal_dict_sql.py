#!/usr/bin/env python3
"""在主機的 SQLite 上跑個人字典的 SQL：CI 沒有手機，RoomPersonalDictionaryTest 不會在那裡執行。

SQL 從 RoomPersonalDictionary.kt 抽出來，建表語句用 Room 產生的 schema，不另抄一份。
沒有涵蓋 Room 的開檔，也不是 Android 9 內建的 SQLite 版本。

用法：python3 decoder/scripts/test_personal_dict_sql.py
"""
import json
import pathlib
import re
import sqlite3
import unittest

DECODER = pathlib.Path(__file__).resolve().parents[1]
PACKAGE = "com/bopomofobruce/decoder/personal"
SOURCE = DECODER / "src/main/kotlin" / PACKAGE / "RoomPersonalDictionary.kt"
SCHEMAS = DECODER / "schemas" / f"{PACKAGE.replace('/', '.')}.PersonalDictDatabase"


def queries():
    pattern = r'@Query\(\s*(?:"""(.*?)"""|"([^"\n]*)")\s*\)\s*fun (\w+)\('
    found = re.findall(pattern, SOURCE.read_text(encoding="utf-8"), re.S)
    return {name: long or short for long, short, name in found}


def create_table():
    versions = [p for p in SCHEMAS.glob("*.json") if p.stem.isdigit()]
    newest = max(versions, key=lambda p: int(p.stem))
    entities = json.loads(newest.read_text(encoding="utf-8"))["database"]["entities"]
    entity, = (e for e in entities if e["tableName"] == "personal_dict")
    return entity["createSql"].replace("${TABLE_NAME}", entity["tableName"])


class PersonalDictSqlTest(unittest.TestCase):
    def setUp(self):
        self.sql = queries()
        self.assertEqual({"find", "record", "delete"}, set(self.sql))
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.execute(create_table())

    def record(self, zhuyin, word, now=1000):
        self.db.execute(self.sql["record"], {"zhuyin": zhuyin, "word": word, "now": now})

    def rows(self, zhuyin):
        return self.db.execute(self.sql["find"], {"zhuyin": zhuyin}).fetchall()

    def words(self, zhuyin):
        return [row["word"] for row in self.rows(zhuyin)]

    def counts(self, zhuyin):
        return {row["word"]: row["freq"] for row in self.rows(zhuyin)}

    def test_latest_choice_beats_a_more_frequent_one(self):
        for _ in range(3):
            self.record("ㄊㄚ", "她")
        self.record("ㄊㄚ", "他")
        self.assertEqual(["他", "她"], self.words("ㄊㄚ"))
        self.assertEqual({"她": 3, "他": 1}, self.counts("ㄊㄚ"))

    def test_latest_choice_comes_first_when_the_clock_goes_back(self):
        self.record("ㄊㄚ", "她")
        self.record("ㄊㄚ", "他")
        self.record("ㄊㄚ", "她", now=5)
        self.assertEqual(["她", "他"], self.words("ㄊㄚ"))

    def test_the_clock_is_stored_when_it_moves_forward(self):
        self.record("ㄊㄚ", "她")
        self.record("ㄊㄚ", "她", now=5000)
        self.assertEqual([5000], [row["last_used_at"] for row in self.rows("ㄊㄚ")])

    def test_the_same_word_under_two_readings_is_kept_apart(self):
        self.record("ㄔㄨㄥˊ", "重")
        for _ in range(3):
            self.record("ㄓㄨㄥˋ", "重")
        self.record("ㄔㄨㄥˊ", "重")
        self.assertEqual({"重": 2}, self.counts("ㄔㄨㄥˊ"))
        self.assertEqual({"重": 3}, self.counts("ㄓㄨㄥˋ"))

    def test_delete_removes_one_word_of_one_reading(self):
        for zhuyin, word in [("ㄊㄚ", "她"), ("ㄊㄚ", "他"), ("ㄋㄧˇ", "他")]:
            self.record(zhuyin, word)
        self.db.execute(self.sql["delete"], {"zhuyin": "ㄊㄚ", "word": "他"})
        self.assertEqual(["她"], self.words("ㄊㄚ"))
        self.assertEqual(["他"], self.words("ㄋㄧˇ"))


if __name__ == "__main__":
    unittest.main()
