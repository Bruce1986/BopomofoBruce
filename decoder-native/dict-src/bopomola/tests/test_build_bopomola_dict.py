"""轉檔規則的測試（假輸入），以及進版控的產物彼此相符。不連網、不建字典。"""

import collections
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

DIRECTORY = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(DIRECTORY))
import build_bopomola_dict as build  # noqa: E402
import fetch_sources  # noqa: E402
from eval_bopomola import EvaluationError  # noqa: E402
from build_bopomola_dict import NAMES, OVERLAY, BuildError, Row  # noqa: E402

MEME = "data/packs/meme-add.tsv"
IT = "data/packs/it-add.tsv"
TSI = build.parse_tsi([
    "# dc:title,內建詞庫,",
    "是,182405,ㄕˋ",
    "我,160394,ㄨㄛˇ",
    "顯,10,ㄒㄧㄢˇ",
    "險勢,5,ㄒㄧㄢˇ ㄕˋ",
    "顯示,7617,ㄒㄧㄢˇ ㄕˋ # 註解",
    "險事,3,ㄒㄧㄢˇ ㄕˋ",
    "斜成,0,ㄒㄧㄝˊ ㄔㄥˊ",
    "少見,7616,ㄕㄠˇ ㄐㄧㄢˋ",
])


def row(word, reading, label="names", score=-4.0):
    return Row(word, tuple(reading.split()), score, label)


def select(rows, name=NAMES, offensive=()):
    kept, dropped = build.select({name: rows}, set(offensive), TSI)
    return [word for word, _ in kept], {rule: count for rule, count in dropped.items() if count}


class ParseTest(unittest.TestCase):
    def test_a_source_row(self):
        self.assertEqual([Row("台灣藝大", ("ㄊㄞˊ", "ㄨㄢ", "ㄧˋ", "ㄉㄚˋ"), -4.5, "names")],
                         build.parse_rows(["ㄊㄞˊ-ㄨㄢ-ㄧˋ-ㄉㄚˋ\t台灣藝大\t-4.5\tnames\n"], "f"))

    def test_a_row_with_missing_fields_stops_the_build(self):
        with self.assertRaises(BuildError):
            build.parse_rows(["ㄊㄞˊ\t台\t-4.5"], "f")

    def test_offensive_words(self):
        lines = ["word\tsources\tclass\tnote", "甲\tx\toffensive\t", "乙\toffensive\tmeme\t"]
        self.assertEqual({"甲"}, build.parse_offensive(lines))

    def test_tsi(self):
        self.assertEqual({"是", "我", "顯", "險勢", "顯示", "險事", "斜成", "少見"}, TSI.words)
        self.assertEqual(7617, TSI.best_by_reading["ㄒㄧㄢˇ", "ㄕˋ"])
        self.assertEqual({"ㄕˋ", "ㄨㄛˇ"}, TSI.common_syllables)


class SelectTest(unittest.TestCase):
    def test_only_the_allowed_labels(self):
        rows = [row("甲乙丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ", label)
                for label in ("slang", "萌典補詞", "wikt", "names")]
        kept, dropped = build.select({OVERLAY: rows}, set(), TSI)
        self.assertEqual([["slang"]], [[r.label for r in rows] for rows in kept.values()])
        self.assertEqual(1, dropped["標籤不收：萌典補詞"])
        # wikt 之外，names 也不收：標籤要對得上檔案。
        self.assertEqual(2, dropped["標籤不收：其他"])

    def test_readings_libchewing_cannot_parse(self):
        for bad in ("", "ˊ", "a", "ㄚㄅ", "ㄅㄅ", "ㄅㄚˊˇ", "ㄪㄚ", "ㄅㄚˉ"):
            with self.subTest(bad):
                rows = [Row("甲乙丙", ("ㄐㄧㄚˇ", bad, "ㄅㄧㄥˇ"), -4.0, "names")]
                self.assertEqual(([], {"讀音無法解析": 1}), select(rows))
        good = "ㄅ ㄧ ㄚ ㄦˊ ㄓ˙ ㄐㄩㄥˇ ㄩㄢ"
        self.assertEqual((["一二三四五六七"], {}), select([row("一二三四五六七", good)]))

    def test_one_syllable_per_character(self):
        self.assertEqual(([], {"音節數不等於字數": 1}), select([row("甲乙丙", "ㄐㄧㄚˇ ㄧˇ")]))

    def test_offensive_memes(self):
        rows = [row("甲乙丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ", "meme"), row("丁乙丙", "ㄉㄧㄥ ㄧˇ ㄅㄧㄥˇ", "meme")]
        self.assertEqual((["丁乙丙"], {"迷因標為 offensive": 1}), select(rows, MEME, ["甲乙丙"]))

    def test_words_libchewing_already_has_even_with_another_reading(self):
        self.assertEqual(([], {"tsi.csv 已有的詞": 1}), select([row("斜成", "ㄒㄧㄝˊ ㄕㄥˋ")]))

    def test_words_with_other_characters(self):
        for word in ("甲A丙", "甲・丙", "甲１丙", "甲あ丙"):
            with self.subTest(word):
                self.assertEqual(([], {"含非漢字": 1}), select([row(word, "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ")]))
        self.assertEqual((["〇𠮷丙"], {}), select([row("〇𠮷丙", "ㄌㄧㄥˊ ㄐㄧˊ ㄅㄧㄥˇ")]))

    def test_duplicates_keep_the_best_score_first(self):
        reading = "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ"
        kept, dropped = build.select({NAMES: [row("甲乙丙", reading, "names", -5.0)],
                                      IT: [row("甲乙丙", reading, "it", -4.0)]}, set(), TSI)
        self.assertEqual([["it", "names"]], [[r.label for r in rows] for rows in kept.values()])
        self.assertEqual(1, dropped["同詞同讀音重複"])

    def test_two_syllable_collisions(self):
        cases = {
            ("顯式", "ㄒㄧㄢˇ ㄕˋ"): False,  # 讀音等於常用詞「顯示」；「顯」不是常用單字
            ("視我", "ㄕˋ ㄨㄛˇ"): False,  # 兩個常用單字
            ("紹見", "ㄕㄠˇ ㄐㄧㄢˋ"): True,  # 「少見」差 1 才算常用
            ("顯我", "ㄒㄧㄢˇ ㄨㄛˇ"): True,  # 只有一個常用單字
            ("視我視", "ㄕˋ ㄨㄛˇ ㄕˋ"): True,  # 3 音節不套用
        }
        for (word, reading), is_kept in cases.items():
            with self.subTest(word):
                kept, dropped = select([row(word, reading)])
                self.assertEqual([word] if is_kept else [], kept)
                self.assertEqual({} if is_kept else {"碰撞過濾（2 音節）": 1}, dropped)

    def test_removed_words(self):
        kept = {("甲", ("ㄐㄧㄚˇ",)): ["x"], ("甲", ("ㄐㄧㄚˋ",)): ["y"]}
        self.assertEqual(({("甲", ("ㄐㄧㄚˋ",)): ["y"]}, {"其他": 3, "門檻 2 移出": 1}),
                         build.remove(kept, {"其他": 3, "門檻 2 移出": 0}, {("甲", ("ㄐㄧㄚˇ",))}))
        with self.assertRaises(BuildError):
            build.remove(kept, {}, {("甲", ("ㄐㄧㄚˇ",)), ("乙", ("ㄧˇ",))})

    def test_load_applies_the_removed_list(self):
        first, second = ("甲", ("ㄐㄧㄚˇ",)), ("乙", ("ㄧˇ",))
        kept = {first: [], second: []}
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory, "removed.tsv")
            path.write_text(f"{build.scope_line(kept)}\n甲\tㄐㄧㄚˇ\n", encoding="utf-8")
            with mock.patch.multiple(
                    build, read_source=lambda *_: [],
                    parse_tsi=mock.DEFAULT, parse_rows=mock.DEFAULT, parse_offensive=mock.DEFAULT,
                    pack_scores=mock.DEFAULT, select=lambda *_: (kept, {"門檻 2 移出": 0})), \
                    mock.patch.object(fetch_sources.Fetcher, "missing", return_value=[]):
                self.assertEqual(kept, build.load(pathlib.Path("x"), None).kept)
                self.assertEqual({second: []}, build.load(pathlib.Path("x"), path).kept)
        self.assertEqual((build.REMOVED,), build.load.__defaults__)

    def test_rules_that_drop_nothing_are_reported_too(self):
        _, dropped = build.select({NAMES: []}, set(), TSI)
        self.assertEqual({0}, set(dropped.values()))
        self.assertEqual(set(build.RULES), set(dropped))


class FrequencyTest(unittest.TestCase):
    def test_scale(self):
        self.assertEqual(321, build.scale(-3.0, -3.0, 321, 1))
        self.assertEqual(32, build.scale(-4.0, -3.0, 321, 1))
        self.assertEqual(102, build.scale(-4.0, -3.0, 321, 0.5))
        self.assertEqual(1, build.scale(-9.0, -3.0, 321, 1))

    def test_merged_levels_stop_the_build(self):
        scores = {"names": {-3.0, -4.0, -4.000001}}  # 差 10^-6 視為同一級
        self.assertEqual({"names": 2}, build.check_levels(scores, {"names": (321, 1)}))
        with self.assertRaises(BuildError):
            build.check_levels({"names": {-3.0, -8.0, -9.0}}, {"names": (321, 1)})

    def test_the_anchor_is_the_best_allowed_score_of_the_whole_pack(self):
        rows = {NAMES: [row("甲", "ㄐㄧㄚˇ", "names", -4.0), row("乙", "ㄧˇ", "store", -3.0),
                        row("丙", "ㄅㄧㄥˇ", "school-list", -1.0)]}
        self.assertEqual({"names": {-4.0, -3.0}}, build.pack_scores(rows))

    def test_builtin_words_with_the_same_reading_win(self):
        rows = [row("協程", "ㄒㄧㄝˊ ㄔㄥˊ"), row("紹見", "ㄕㄠˇ ㄐㄧㄢˋ"), row("甲乙", "ㄐㄧㄚˇ ㄧˇ")]
        kept, _ = build.select({NAMES: rows}, set(), TSI)
        result, counts = build.frequencies(kept, {"names": {-4.0}}, TSI, {"names": (9000, 1)})
        self.assertEqual({"協程": 1, "紹見": 7616, "甲乙": 9000},
                         {word: frequency for (word, _), frequency in result.items()})
        self.assertEqual((2, 2), (counts["與內建詞同讀音"], counts["壓低到內建詞的詞頻"]))
        _, counts = build.frequencies(kept, {"names": {-4.0}}, TSI, {"names": (7616, 1)})
        self.assertEqual((2, 1), (counts["與內建詞同讀音"], counts["壓低到內建詞的詞頻"]))

    def convert(self, rows, interfering=()):
        kept, _ = build.select({NAMES: rows}, set(), TSI)
        keys = {key for key in kept if key[0] in interfering}
        result, counts = build.frequencies(kept, {"names": {-4.0}}, TSI, {"names": (100, 1)}, keys)
        return ({word: frequency for (word, _), frequency in result.items()},
                {name: count for name, count in counts.items() if count})

    def test_equal_frequencies_follow_the_source_order(self):
        reading = "ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ"
        # 臺的 UTF-8 比台大，libchewing 同詞頻時會選臺；兩種輸入順序都要對。
        rows = [row("臺北車站", reading, score=-4.000001), row("台北車站", reading, score=-4.0),
                row("抬北車站", reading, score=-4.000002)]
        expected = {"台北車站": 100, "臺北車站": 99, "抬北車站": 98}
        for ordered in (rows, rows[::-1]):
            self.assertEqual((expected, {"同讀音排序，減 1": 2}), self.convert(ordered))

    def test_different_frequencies_or_readings_are_left_alone(self):
        rows = [row("甲乙丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ", score=-4.0), row("假以丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ", score=-5.0),
                row("甲乙丁", "ㄐㄧㄚˇ ㄧˇ ㄉㄧㄥ", score=-4.0)]
        self.assertEqual(({"甲乙丙": 100, "假以丙": 10, "甲乙丁": 100}, {}), self.convert(rows))

    def test_interfering_words_get_one(self):
        rows = [row("梅心聞", "ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ"), row("眉心聞", "ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ", score=-4.000001),
                row("甲乙丁", "ㄐㄧㄚˇ ㄧˇ ㄉㄧㄥ")]
        self.assertEqual(({"梅心聞": 1, "眉心聞": 1, "甲乙丁": 100},
                          {"干擾常用詞串，設為 1": 2, "同讀音，已是 1 減不下去": 1}),
                         self.convert(rows, ["梅心聞", "眉心聞"]))

    def test_a_stale_interfering_list_stops_the_build(self):
        first, second = ("甲乙", ("ㄐㄧㄚˇ", "ㄧˇ")), ("丙", ("ㄅㄧㄥˇ",))
        kept = {first: [], second: []}
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory, "interfering.tsv")
            path.write_text(f"{build.scope_line(kept)}\n甲乙\tㄐㄧㄚˇ ㄧˇ\n", encoding="utf-8")
            self.assertEqual({first}, build.read_list(path, dict(reversed(kept.items()))))
            hashes = {}
            build.read_list(path, kept, hashes)
            self.assertEqual({path: fetch_sources.sha256_of(path)}, hashes)
            # 多收、少收、換讀音都算變了，就算名單裡的詞還在。
            for changed in ({**kept, ("丁", ("ㄉㄧㄥ",)): []}, {first: []},
                            {first: [], ("丙", ("ㄅㄧㄥˋ",)): []}):
                with self.assertRaises(BuildError):
                    build.read_list(path, changed)

    def test_a_malformed_list_stops_the_build(self):
        self.assertEqual({("甲", ("ㄐㄧㄚˇ",))}, build.parse_keys(["甲\tㄐㄧㄚˇ"], "f"))
        for line in ("", "甲", "甲\tㄐㄧㄚˇ\tx"):
            with self.subTest(line), self.assertRaises(BuildError):
                build.parse_keys(["甲\tㄐㄧㄚˇ", line], "f")

    def test_a_higher_frequency_is_not_lowered_by_a_better_score(self):
        # 不同詞包的分數不能互比：只有詞頻相同才看分數。
        reading = "ㄑㄧㄠˊ ㄕˋ"
        rows = {OVERLAY: [row("喬事", reading, "slang", -6.0)], IT: [row("橋式", reading, "it", -4.0)]}
        kept, _ = build.select(rows, set(), TSI)
        for is_ordered in (True, False):
            result, _ = build.frequencies(kept, {"slang": {-6.0}, "it": {-4.0}}, TSI,
                                          {"slang": (200, 1), "it": (4, 1)}, is_ordered=is_ordered)
            self.assertEqual([200, 4], list(result.values()))

    def test_the_order_can_be_left_out(self):
        rows = [row("甲乙丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ"), row("假以丙", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ", score=-4.000001)]
        kept, _ = build.select({NAMES: rows}, set(), TSI)
        result, _ = build.frequencies(kept, {"names": {-4.0}}, TSI, {"names": (100, 1)},
                                      is_ordered=False)
        self.assertEqual([100, 100], list(result.values()))


class LibchewingTest(unittest.TestCase):
    def test_an_uninitialized_submodule_is_named(self):
        with tempfile.TemporaryDirectory() as empty:
            with self.assertRaisesRegex(BuildError, "submodule update --init"):
                build.check_libchewing(pathlib.Path(empty))


    def test_an_untracked_file_is_found_whatever_the_git_settings(self):
        with tempfile.TemporaryDirectory() as repository:
            for command in (["init", "-q"], ["config", "status.showUntrackedFiles", "no"]):
                subprocess.run(["git", *command], cwd=repository, check=True)
            build.check_clean(repository)
            pathlib.Path(repository, "build.rs").touch()
            with self.assertRaisesRegex(build.BuildError, "未提交"):
                build.check_clean(repository)

    def test_an_ignored_file_that_cargo_reads_is_found(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = pathlib.Path(directory)
            subprocess.run(["git", "init", "-q"], cwd=repository, check=True)
            (repository / ".git/info/exclude").write_text(".cargo\ntarget\n", encoding="utf-8")
            (repository / "target").mkdir()
            (repository / "target/output").touch()
            build.check_clean(repository)
            (repository / ".cargo").mkdir()
            (repository / ".cargo/config.toml").touch()
            with self.assertRaisesRegex(build.BuildError, "未提交"):
                build.check_clean(repository)

    def test_the_checkout_must_be_the_pinned_one(self):
        with tempfile.TemporaryDirectory() as directory:
            libchewing = pathlib.Path(directory)
            csv = libchewing / build.TSI_CSV
            csv.parent.mkdir(parents=True)
            csv.write_text("內容", encoding="utf-8")
            digest = fetch_sources.sha256_of(csv)

            def check(actual="釘的", tsi=digest, changes=""):
                answers = {"ls-tree": "釘的", "rev-parse": actual, "status": changes}
                with mock.patch.object(build, "output_of", lambda *c, **_: answers[c[1]]), \
                        mock.patch.object(build, "TSI_SHA256", tsi):
                    return build.check_libchewing(libchewing)

            self.assertEqual("釘的", check())
            for expected, wrong in (("submodule 釘的是", {"actual": "別的"}),
                                    ("SHA-256", {"tsi": "0" * 64}),
                                    ("未提交", {"changes": " M src/lib.rs"})):
                with self.subTest(expected), self.assertRaisesRegex(BuildError, expected):
                    check(**wrong)

    def test_the_tool_is_where_cargo_says(self):
        def message(name, executable):
            return json.dumps({"target": {"name": name}, "executable": executable})
        lines = [message("chewing", None), message("other", "/x/other"),
                 message("chewing-cli", "/x/triple/release/chewing-cli"),
                 '{"reason": "build-finished"}']

        def outputs(*cargo):
            return mock.patch.object(build, "output_of", side_effect=lambda program, *_, **__: (
                "rustc 1.0\nhost: a-b-c\nrelease: 1.0" if program == "rustc" else "\n".join(cargo)))
        with outputs(*lines) as output_of:
            self.assertEqual(pathlib.Path("/x/triple/release/chewing-cli"),
                             build.build_tool(pathlib.Path("x")))
            # manifest 另外問 PATH 上的 rustc 版本，cargo 要用同一個。
            self.assertEqual("rustc", output_of.call_args.kwargs["env"]["RUSTC"])
            # 使用者的預設 target 可能是 Android，建出來的工具在這台跑不動。
            command = output_of.call_args.args
            self.assertEqual("a-b-c", command[command.index("--target") + 1])
        with outputs(lines[0]), \
                self.assertRaisesRegex(build.BuildError, "chewing-cli"):
            build.build_tool(pathlib.Path("x"))

    def test_two_builds_must_be_identical(self):
        with tempfile.TemporaryDirectory() as work:
            dat_path = pathlib.Path(work, "bopomola.dat")
            for contents in ([b"a", b"a"], [b"a", b"b"]):
                remaining = iter(contents)

                def build_dat(tool, csv_path, path, remaining=remaining):
                    path.write_bytes(next(remaining))
                with self.subTest(contents), mock.patch.object(build, "build_dat", build_dat):
                    if contents[0] == contents[1]:
                        build.build_dat_twice("tool", "csv", dat_path)
                        self.assertEqual(b"a", dat_path.read_bytes())
                    else:
                        with self.assertRaisesRegex(build.BuildError, "兩次"):
                            build.build_dat_twice("tool", "csv", dat_path)


class BuildTest(unittest.TestCase):
    """build() 有沒有真的用上各個檢查；來源與工具都是假的。"""

    KEY = ("甲乙", ("ㄐㄧㄚˇ", "ㄧˇ"))

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = pathlib.Path(directory.name)
        self.output = self.root / "output"
        self.missing, self.contents = [], [b"dat", b"dat"]
        self.lists = [self.root / "interfering.tsv", self.root / "removed.tsv"]
        for path in self.lists:
            path.write_text("名單", encoding="utf-8")

    def fakes(self):
        levels = collections.defaultdict(int)
        return {"frequencies": lambda *_: ({self.KEY: 5}, {}), "check_levels": lambda *_: levels,
                "read_list": lambda *_: set(), "INTERFERING": self.lists[0],
                "REMOVED": self.lists[1], "remove": lambda kept, dropped, _: (kept, dropped)}

    def build(self):
        remaining = iter(self.contents)
        fetcher = mock.Mock(root=self.root, commit="source", missing=lambda: self.missing)
        with mock.patch.object(fetch_sources, "Fetcher", lambda _: fetcher), \
                mock.patch.multiple(
                    build, check_libchewing=lambda _: "commit", build_tool=lambda _: "tool",
                    output_of=lambda *_, **__: "", read_source=lambda *_: [], parse_tsi=lambda _: TSI,
                    parse_offensive=lambda _: set(), pack_scores=lambda _: {},
                    select=lambda *_: ({self.KEY: [row(self.KEY[0], "ㄐㄧㄚˇ ㄧˇ")]}, {}),
                    build_dat=lambda tool, csv, dat, **_: dat.write_bytes(next(remaining)),
                    **self.fakes()):
            return build.build(self.root, self.output)

    def test_writes_what_the_manifest_says(self):
        manifest, count = self.build()
        self.assertEqual(1, count)
        self.assertIn("甲乙,5,ㄐㄧㄚˇ ㄧˇ", (self.output / "bopomola.csv").read_text("utf-8"))
        for name in ("csv", "dat"):
            self.assertEqual(manifest[f"{name}_sha256"],
                             fetch_sources.sha256_of(self.output / f"bopomola.{name}"))

    def test_a_list_rewritten_during_the_build_is_noticed(self):
        for path in self.lists:
            self.contents = (path.write_text(text, encoding="utf-8") and b"dat"
                             for text in ("換過", "又換過"))
            with self.subTest(path.name), self.assertRaisesRegex(BuildError, f"{path.name} 被改過"):
                self.build()
            self.assertFalse(self.output.exists())

    def test_a_source_file_that_was_not_the_verified_one_is_refused(self):
        # 核對之後、解析之前被換掉。
        fetcher = mock.Mock(root=self.root, commit="source", missing=lambda: [])
        files = {name: b"" for name in (*build.ALLOWED_LABELS, build.MEME_CLASSES)}
        hashes = {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}
        tsi = "甲,1,ㄐㄧㄚˇ\n".encode()
        for name, data in files.items():
            path = self.root / "source" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        (self.root / build.TSI_CSV).parent.mkdir(parents=True)
        (self.root / build.TSI_CSV).write_bytes(tsi)
        with mock.patch.object(fetch_sources, "Fetcher", lambda _: fetcher), \
                mock.patch.dict(fetch_sources.SOURCES, hashes), \
                mock.patch.multiple(build, TSI_SHA256=hashlib.sha256(tsi).hexdigest(),
                                    check_libchewing=lambda _: "commit",
                                    parse_rows=lambda *_: [], parse_offensive=lambda _: set(),
                                    select=mock.Mock(side_effect=BuildError("讀完了"))):
            with self.assertRaisesRegex(BuildError, "讀完了"):
                build.build(self.root, self.output)
            for path in (self.root / build.TSI_CSV, *(self.root / "source" / name for name in files)):
                original = path.read_bytes()
                path.write_bytes("乙,1,ㄧˇ\n".encode())
                with self.subTest(path.name), self.assertRaisesRegex(EvaluationError, "SHA-256"):
                    build.build(self.root, self.output)
                path.write_bytes(original)

    def test_nothing_is_written_when_a_check_fails(self):
        for expected, missing, contents in (("來源檔", ["names"], [b"a", b"a"]),
                                            ("兩次", [], [b"a", b"b"])):
            self.missing, self.contents = missing, contents
            with self.subTest(expected), self.assertRaisesRegex(BuildError, expected):
                self.build()
            self.assertFalse(self.output.exists())


class CommittedFilesTest(unittest.TestCase):
    """擋「改了一個檔卻沒重產另外的」；三個檔一起改錯擋不住。"""

    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads((DIRECTORY / "manifest.json").read_text(encoding="utf-8"))
        cls.csv = (DIRECTORY / "bopomola.csv").read_text(encoding="utf-8").splitlines()
        cls.notice = (DIRECTORY / "NOTICE").read_text(encoding="utf-8")

    def test_checksums(self):
        for name in ("csv", "dat"):
            self.assertEqual(self.manifest[f"{name}_sha256"],
                             fetch_sources.sha256_of(DIRECTORY / f"bopomola.{name}"))

    def test_the_manifest_lists_exactly_the_csv(self):
        rows = [line.split(",") for line in self.csv if not line.startswith("#")]
        self.assertEqual([[word, reading] for word, _, reading in rows],
                         [entry[:2] for entry in self.manifest["entries"]])
        self.assertGreater(len(rows), 10_000)

    def test_it_was_built_from_the_pinned_sources(self):
        self.assertEqual(fetch_sources.COMMIT, self.manifest["bopomola_commit"])
        for name, checksum in self.manifest["sources"].items():
            self.assertEqual(fetch_sources.SOURCES[name], checksum)
        self.assertEqual(build.TSI_SHA256, self.manifest["tsi_csv_sha256"])

    def test_it_was_built_with_the_current_settings(self):
        packs = {pack: (values["cap"], values["gamma"])
                 for pack, values in self.manifest["calibration"]["packs"].items()}
        self.assertEqual(build.CALIBRATION, packs)
        self.assertEqual(build.CALIBRATION_VERSION, self.manifest["calibration"]["version"])
        header = build.csv_text({}).splitlines()
        self.assertEqual(header, self.csv[:len(header)])

    def test_interfering_words_are_as_rare_as_possible(self):
        self.assertEqual(self.manifest["interfering_sha256"],
                         fetch_sources.sha256_of(build.INTERFERING))
        rows = {(word, reading): int(frequency) for word, frequency, reading
                in (line.split(",") for line in self.csv if not line.startswith("#"))}
        kept = {(word, tuple(reading.split())) for word, reading in rows}
        words = [(word, " ".join(reading))
                 for word, reading in build.read_list(build.INTERFERING, kept)]
        self.assertGreater(len(words), 100)
        self.assertEqual({1}, {rows[word] for word in words})

    def test_removed_words_are_not_in_the_dictionary(self):
        self.assertEqual(self.manifest["removed_sha256"], fetch_sources.sha256_of(build.REMOVED))
        removed = build.parse_keys(build.split_lines(build.REMOVED.read_text(encoding="utf-8"))[1:], "removed.tsv")
        self.assertEqual(self.manifest["dropped"]["門檻 2 移出"], len(removed))
        entries = {(word, tuple(reading.split()))
                   for word, reading, *_ in self.manifest["entries"]}
        self.assertEqual(set(), removed & entries)
        # 兩者合起來就是移出前的範圍；檔頭對得上，代表名單沒有過期。
        scope = build.scope_line(dict.fromkeys(removed | entries))
        self.assertEqual(scope, build.split_lines(build.REMOVED.read_text(encoding="utf-8"))[0])
        self.assertIn(("臺中車站", ("ㄊㄞˊ", "ㄓㄨㄥ", "ㄔㄜ", "ㄓㄢˋ")), removed)

    def test_offensive_words_were_dropped(self):
        self.assertGreater(self.manifest["dropped"]["迷因標為 offensive"], 0)

    def test_no_derivatives_data_is_left_out(self):
        self.assertGreater(self.manifest["dropped"]["標籤不收：萌典補詞"], 0)
        labels = {label for entry in self.manifest["entries"] for label in entry[2:]}
        self.assertEqual(set(build.PACK_OF_LABEL), labels)

    def test_every_label_is_attributed(self):
        self.assertIn("# dc:license,CC-BY-SA-4.0", self.csv)
        self.assertIn("https://creativecommons.org/licenses/by-sa/4.0/", self.notice)
        sections = dict(re.findall(r"^## 標籤 (.+)\n((?:(?!^#).*\n)*)", self.notice, re.M))
        attribution = {
            "names、creator、store": ["name-suggestion-index", "Wikipedia 貢獻者", "政府資料開放授權條款第 1 版"],
            "slang": ["Wikipedia 與 Wiktionary 貢獻者", "PTT 鄉民百科", "迷因 Wiki 貢獻者"],
            "it": ["Wikipedia 貢獻者", "國家教育研究院"],
            "meme": ["迷因 Wiki 貢獻者", "PTT 鄉民百科貢獻者", "Wikipedia 貢獻者"],
            "beauty": ["CC0，無署名義務"],
        }
        self.assertEqual(attribution.keys(), sections.keys())
        for title, names in attribution.items():
            for name in names:
                self.assertIn(name, sections[title], title)
        labels = {label for entry in self.manifest["entries"] for label in entry[2:]}
        self.assertLessEqual(labels, set("、".join(sections).split("、")))
        # BSD-3-Clause 要求附上全文。
        self.assertIn("Copyright 2026, name-suggestion-index contributors", self.notice)
        self.assertIn("ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.", self.notice)


if __name__ == "__main__":
    unittest.main()
