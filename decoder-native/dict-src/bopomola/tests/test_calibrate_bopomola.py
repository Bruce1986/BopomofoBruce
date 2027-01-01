"""校準工具的判斷邏輯與對照組。不需要引擎：用假的 bench，看對照組壞掉時會不會停。"""

import contextlib
import hashlib
import io
import itertools
import json
import pathlib
import shutil
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import build_bopomola_dict as build  # noqa: E402
import calibrate_bopomola as calibrate  # noqa: E402
import eval_bopomola as evaluation  # noqa: E402
from calibrate_bopomola import Outputs, Point  # noqa: E402
from eval_bopomola import Conversion, EvaluationError, Sentence  # noqa: E402


def outputs(texts=(), words=(), size=1000):
    return Outputs(tuple(Conversion(t, (len(t),)) for t in texts),
                   tuple(Conversion(t, (len(t),)) for t in words), "sha", size)


def point(cap=321, gamma=1, broken=0, stores=(90, 174), changed=3, size=1000):
    return Point("names", cap, gamma, outputs(size=size), broken, stores, changed)


class ChooseTest(unittest.TestCase):
    def test_gates(self):
        self.assertTrue(calibrate.passes(point(stores=(87, 174), size=1_000_000)))
        self.assertFalse(calibrate.passes(point(stores=(86, 174))))
        self.assertFalse(calibrate.passes(point(broken=1)))
        self.assertFalse(calibrate.passes(point(size=1_000_001)))

    def test_the_least_affected_point_wins(self):
        best = point(7617, 2, changed=2)
        self.assertEqual((best, True), calibrate.choose([point(100), best, point(321)]))

    def test_a_tie_is_only_a_default(self):
        best = point(100, 1)
        points = [point(321, 1), point(100, 0.5), point(100, 2), best, point(100, 1, changed=4)]
        self.assertEqual((best, False), calibrate.choose(points))

    def test_a_single_point_was_not_measured(self):
        self.assertEqual((point(), False), calibrate.choose([point()]))

    def test_failing_points_are_never_chosen(self):
        self.assertEqual(point(321), calibrate.choose([point(100, broken=1), point(321)])[0])
        self.assertIsNone(calibrate.choose([point(broken=1)]))


class HelperTest(unittest.TestCase):
    def test_poison_changes_one_character(self):
        self.assertEqual("臺北台中", calibrate.poison(Sentence("台北台中", ""), [("週", "周"), ("台", "臺")]))
        self.assertIsNone(calibrate.poison(Sentence("高雄", ""), [("台", "臺")]))

    def test_variant_change(self):
        change = calibrate.variant_change
        self.assertEqual(("台→臺", "周→週"), (change("台北台中", "臺北臺中"), change("周一", "週一")))
        for old, new in (("台北", "台北"), ("台北", "臺南"), ("台北", "臺北站"), ("里", "裡")):
            self.assertIsNone(change(old, new))

    def test_unused_readings(self):
        first, second = calibrate.unused_readings(["ㄅㄚ"], 2)
        self.assertNotEqual(first, second)
        self.assertEqual([second], calibrate.unused_readings([f"ㄅㄚ {first}"], 1))
        with self.assertRaises(EvaluationError):
            calibrate.unused_readings([], 1000)

    def test_the_same_dictionary_from_different_frequencies(self):
        calibrate.check_hashes([("a", "1"), ("b", "2"), ("a", "1")])
        with self.assertRaises(EvaluationError):
            calibrate.check_hashes([("a", "1"), ("b", "1")])


class FakeBench(calibrate.Bench):
    """不碰引擎與檔案：基準組全對，`run` 照字典把整個讀音換成假詞。

    `ignored` 是「假裝沒載入」的詞。
    """

    def __init__(self, texts=("我在家", "台北人", "週一見"), ignored=()):
        self.sentences = [Sentence(text, " ".join("ㄅㄆㄇ"[i] * len(text)))
                          for i, text in enumerate(texts)]
        # 四個方向、三條路徑、兩個字形都收的各至少一個。
        cases = [("臺中車站", "台中車站"), ("台北橋站", "臺北橋站"), ("周邊電源", "週邊電源"),
                 ("週經文", "周經文"), ("臺中站", "台中站"), ("臺北電台", "台北電台"),
                 ("台南紡織", "台南紡織"), ("臺南紡織", "台南紡織")]
        self.words = [Sentence(word, " ".join(f"ㄉ{'ㄧ' * i}" for _ in word))
                      for i, (word, _) in enumerate(cases, 1)]
        self.words[-1] = self.words[-1]._replace(reading=self.words[-2].reading)
        self.keys = [calibrate.key_of(word) for word in self.words]
        self.all_words = self.words
        self.baseline_regression = [Conversion(s.text, (len(s.text),)) for s in self.sentences]
        self.baseline_words = [Conversion(old, (len(old),)) for _, old in cases]
        split, common = self.words[4], self.words[5]
        self.tsi_frequencies = {(self.baseline_words[5].text, common.reading): 7617}
        first, *rest = split.reading.split()
        best = {(first,): 7617, tuple(rest): 7617}
        self.inputs = SimpleNamespace(tsi=SimpleNamespace(best_by_reading=best))
        self.ignored = ignored
        self.dictionaries = {}

    def convert(self, dictionary, sentences):
        fakes = self.dictionaries[dictionary]
        baseline = dict(zip([*self.sentences, *self.words],
                            [*self.baseline_regression, *self.baseline_words]))
        return [Conversion(fakes[s.reading], (len(s.text),)) if s.reading in fakes
                else baseline.get(s, Conversion("", ())) for s in sentences]

    def make(self, frequencies, name="extra"):
        self.dictionaries[f"{name}.dat"] = {" ".join(reading): word for word, reading in frequencies
                                            if word not in self.ignored}
        return pathlib.Path(f"{name}.dat")

    def run(self, frequencies, name="extra"):
        self.make(frequencies, name)
        return Outputs(tuple(self.convert(f"{name}.dat", self.sentences)),
                       tuple(self.convert(f"{name}.dat", self.words)), "sha", 1000)


class ControlTest(unittest.TestCase):
    def setUp(self):
        silence = contextlib.redirect_stdout(io.StringIO())
        silence.__enter__()
        self.addCleanup(silence.__exit__, None, None, None)

    def assert_fails(self, message):
        return self.assertRaisesRegex(EvaluationError, message)

    def test_every_poison_must_turn_gate_one_red(self):
        calibrate.check_poison(FakeBench())
        for word in ("窩在家", "臺北人", "周一見"):
            texts = ("我在家", "台北人", "週一見")
            fake = calibrate.poison(Sentence(next(t for t in texts if t[1:] == word[1:]), ""),
                                    [("在", "再"), ("台", "臺"), ("週", "周")])
            with self.subTest(fake), self.assert_fails("變紅"):
                calibrate.check_poison(FakeBench(ignored=[fake]))
        with self.assert_fails("變紅"):  # 同一類兩個假詞，只載入一個
            calibrate.check_poison(FakeBench(("我在家", "台北人", "台中週"), ignored=["臺中週"]))
        calibrate.check_poison(FakeBench(("我在家", "台北人", "台中週")))

    def test_poison_catches_a_normalized_comparison(self):
        def normalized(sentences, baseline, experiment):
            key = evaluation.comparison_key
            return [(s, new.text) for s, old, new in zip(sentences, baseline, experiment)
                    if key(old.text) == key(s.text) and key(new.text) != key(s.text)]
        with mock.patch.object(evaluation, "regressions", normalized), self.assert_fails("台／臺"):
            calibrate.check_poison(FakeBench())

    def test_poison_needs_a_sentence_of_every_kind(self):
        texts = ("我在家", "台北人", "週一見")
        for index in range(3):
            with self.subTest(index), self.assert_fails("找得到"):
                calibrate.check_poison(FakeBench(texts[:index] + texts[index + 1:]))

    def test_an_unrelated_dictionary_must_not_change_anything(self):
        calibrate.check_unrelated_dictionary(FakeBench())
        with self.assert_fails("打得出來"):
            calibrate.check_unrelated_dictionary(FakeBench(ignored=["甲乙丙"]))
        for batch in range(2):  # 回歸集、補充詞
            bench = FakeBench()
            convert_all = bench.convert_all

            def broken(*arguments, convert_all=convert_all, batch=batch):
                results = convert_all(*arguments)
                results[batch] = (Conversion("壞", (1,)), *results[batch][1:])
                return results
            bench.convert_all = broken
            with self.subTest(batch), self.assert_fails("逐句相同"):
                calibrate.check_unrelated_dictionary(bench)

    def test_an_unrelated_dictionary_missing_from_any_run_is_noticed(self):
        bench, runs = FakeBench(), []
        convert = bench.convert

        def lost_once(dictionary, sentences):
            runs.append(dictionary)
            if len(runs) == 1:
                bench.dictionaries["none"] = {}
                return convert("none", sentences)
            return convert(dictionary, sentences)
        bench.convert = lost_once
        with self.assert_fails("打得出來"):
            calibrate.check_unrelated_dictionary(bench)

    def gate_two(self, bench=None, interfering=frozenset(), ordered=(), unordered=()):
        """`ordered`／`unordered` 是要從字典拿掉的詞。"""
        bench = bench or FakeBench()
        words = {calibrate.key_of(word): 1 for word in bench.words}
        start = bench.run({k: 1 for k in words if k[0] not in {"臺南紡織", *ordered}})
        calibrate.check_gate_two(
            bench, start, bench.run({k: 1 for k in words if k[0] not in unordered}), interfering)

    def test_gate_two_must_list_variant_changes(self):
        self.gate_two()
        with self.assert_fails("沒有進門檻 2"):
            self.gate_two(interfering={calibrate.key_of(FakeBench().words[0])})
        for pair in (("臺", "台"), ("周", "週")):
            with self.subTest(pair), self.assert_fails("沒有進門檻 2"), mock.patch.object(
                    evaluation, "comparison_key", lambda text, pair=pair: text.replace(*pair)):
                self.gate_two()

    def test_gate_two_needs_every_direction_and_route(self):
        for word, message in (("台北橋站", "臺→台"), ("周邊電源", "週→周"), ("週經文", "周→週"),
                              ("臺北電台", "都有例子"), ("臺中車站", ""), ("臺中站", "")):
            with self.subTest(word):
                # 車站：剩下的「有一段不常用」由週／周的例子代表。臺中站：真實資料沒有「3 音節可拆」的例子，不要求。
                if not message:
                    self.gate_two(ordered=[word])
                else:
                    with self.assert_fails(message):
                        self.gate_two(ordered=[word])

    def test_words_with_both_forms_are_no_example_of_a_single_form(self):
        bench = FakeBench()
        word = next(word for word in bench.words if word.text == "週經文")
        bench.keys.append(("周經文", tuple(word.reading.split())))
        with self.assert_fails("周→週"):
            self.gate_two(bench)

    def test_the_highest_frequencies_change_nothing_but_the_cap(self):
        used = []
        bench = SimpleNamespace(
            words=[], baseline_words=[], broken=lambda _: [], check_context=lambda *_: 0,
            frequencies=lambda calibration, *_, **__: used.append(calibration),
            run=lambda *_: outputs(), stores=lambda _: (1, 1), classify=lambda _: evaluation.Collisions([], [], [], []))
        with mock.patch.multiple(calibrate, check_poison=mock.DEFAULT, check_gate_two=mock.DEFAULT,
                                 check_unrelated_dictionary=mock.DEFAULT,
                                 report_coverage=mock.DEFAULT):
            calibrate.run_controls(bench, frozenset())
        gammas = [{pack: gamma for pack, (_, gamma) in calibration.items()} for calibration in used]
        self.assertEqual([gammas[0]] * len(gammas), gammas)
        raised = [{pack for pack in calibration if calibration[pack] != calibrate.START[pack]}
                  for calibration in used]
        self.assertEqual([set(), set(), set(calibrate.START), set(),
                          *({pack} for pack in calibrate.START)], raised)

    def test_a_control_whose_dictionary_did_not_load_stops(self):
        # 起始、不排序、全部拉到上限、起始但不設下限，再加各詞包。
        for lost in range(4 + len(calibrate.START)):
            runs = itertools.count()
            bench = SimpleNamespace(
                words=[], baseline_words=[], broken=lambda _: [], check_context=lambda *_: 0,
                frequencies=lambda *_, **__: None, stores=lambda words: (len(words), 1),
                run=lambda *_, runs=runs, lost=lost: outputs(words=() if next(runs) == lost else "店"),
                classify=lambda _: evaluation.Collisions([], [], [], []))
            with mock.patch.multiple(calibrate, check_poison=mock.DEFAULT, check_gate_two=mock.DEFAULT,
                                     check_unrelated_dictionary=mock.DEFAULT,
                                     report_coverage=mock.DEFAULT), \
                    self.subTest(lost), self.assert_fails("沒有載入"):
                calibrate.run_controls(bench, frozenset())

    def test_gate_two_checks_words_with_both_forms_before_ordering(self):
        with self.assert_fails("排序前"):
            self.gate_two(unordered=["臺南紡織"])
        bench = FakeBench()
        classify = bench.classify
        bench.classify = lambda words: classify(words)._replace(
            changed=[w for w in classify(words).changed if w.text != "台南紡織"])
        with self.assert_fails("排序前"):
            self.gate_two(bench)

    def test_only_three_syllable_words_have_the_split_route(self):
        bench = FakeBench()
        bench.inputs.tsi.best_by_reading = {("ㄅ",): 7617, ("ㄆ", "ㄇ"): 7617, ("ㄆ", "ㄇ", "ㄈ"): 7617}
        for reading, route in (("ㄅ ㄆ ㄇ", "3 音節可拆"), ("ㄅ ㄆ ㄇ ㄈ", "有一段不常用")):
            word = Sentence("一二三四"[:len(reading.split())], reading)
            self.assertEqual(route, bench.route(word, Conversion(word.text, (len(word.text),))))
        # 兩個條件都符合時，分流先看的是每段常不常用。
        bench.tsi_frequencies = {("一二三", "ㄅ ㄆ ㄇ"): 7617}
        self.assertEqual("每段都常用", bench.route(Sentence("一二三", "ㄅ ㄆ ㄇ"),
                                              Conversion("一二三", (3,))))

    def test_everything_scored_together_comes_from_one_engine_run(self):
        bench, runs = FakeBench(), []
        convert = bench.convert
        bench.dictionaries = {"extra.dat": {}}

        def counted(dictionary, sentences):
            runs.append(dictionary)
            return convert(dictionary, sentences)
        bench.convert = counted
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory, "extra.dat")
            path.write_bytes(b"dat")
            bench.make = lambda *_: path
            result = calibrate.Bench.run(bench, {})
        self.assertEqual(["extra.dat"], runs)
        self.assertEqual((bench.baseline_regression, bench.baseline_words),
                         (list(result.regression), list(result.words)))

    def test_the_context_checks_run_on_sentences_and_words(self):
        class Engine:
            def __init__(self, broken):
                self.broken = broken

            def convert(self, readings, mode="shared"):
                if self.broken == (mode, readings[0] in regression):
                    return ["壞"] * len(readings)
                return list(readings)
        bench = FakeBench()
        regression = {s.reading for s in bench.sentences}
        results = Outputs([s.reading for s in bench.sentences], [s.reading for s in bench.words],
                          None, 0)
        bench.engine = lambda _: Engine(None)
        self.assertEqual(11, bench.check_context(None, results))
        for mode in ("shared", "fresh"):
            for is_regression in (True, False):
                bench.engine = lambda _, broken=(mode, is_regression): Engine(broken)
                with self.subTest(mode=mode, is_regression=is_regression), self.assert_fails("對照"):
                    bench.check_context(None, results)
        # 門檻 2 跑的是含已移出的詞的那一批，也要驗。
        gone = Sentence("已移出", "ㄍ ㄍ ㄍ")
        bench.all_words = [gone, *bench.words]
        results = results._replace(all_words=[s.reading for s in bench.all_words])
        bench.engine = lambda _: Engine(None)
        self.assertEqual(20, bench.check_context(None, results))

        class OnlyGoneIsWrong(Engine):
            def convert(self, readings, mode="shared"):
                return ["壞" if reading == gone.reading else reading for reading in readings]
        bench.engine = lambda _: OnlyGoneIsWrong(None)
        with self.assert_fails("對照"):
            bench.check_context(None, results)


class FlowTest(unittest.TestCase):
    def test_the_written_list_is_the_interfering_class(self):
        kept = {("甲", ("ㄐㄧㄚˇ",)): [], ("乙", ("ㄧˇ",)): []}
        bench = SimpleNamespace(
            inputs=SimpleNamespace(kept=kept),
            classify=lambda: evaluation.Collisions([], [], [Sentence("乙", "ㄧˇ")],
                                                   [Sentence("甲", "ㄐㄧㄚˇ")]))
        with tempfile.TemporaryDirectory() as directory, \
                contextlib.redirect_stdout(io.StringIO()):
            path = pathlib.Path(directory, "interfering.tsv")
            calibrate.write_interfering(bench, path)
            self.assertEqual({("乙", ("ㄧˇ",))}, build.read_list(path, kept))

    def write_removed(self, baseline, outputs_of, kept, is_loaded=True, is_steady=True):
        """`baseline` 是 {讀音: 基準輸出}；`outputs_of(讀音, 還在字典裡的詞)` 是實驗組輸出。

        輸出寫成用空白分段的字串。
        """
        def conversion(segments):
            ends = itertools.accumulate(map(len, segments.split()))
            return Conversion(segments.replace(" ", ""), tuple(ends))
        bench = calibrate.Bench.__new__(calibrate.Bench)
        store = Sentence("丁店", "ㄉ ㄉ")
        kept, baseline = [*kept, calibrate.key_of(store)], {**baseline, store.reading: "錯 錯"}
        bench.inputs = build.Inputs(None, dict.fromkeys(kept), {}, {})
        bench.store_list = {store}
        # 「甲」「乙」是常用字：由它們拼出來的詞進干擾名單。
        bench.tsi_frequencies = {("甲", "ㄐ"): 7617, ("乙", "ㄑ"): 7617}

        def text_of(word, dictionary):
            if not dictionary or not is_loaded:
                return baseline[word.reading]
            if word == store:
                return store.text
            return outputs_of(word.reading, {text for text, _ in bench.inputs.kept})
        bench.convert = lambda dictionary, words: [conversion(text_of(w, dictionary)) for w in words]
        interfering = []

        def frequencies(calibration, names):
            self.assertIs(build.CALIBRATION, calibration)
            interfering.append(names)
        bench.frequencies = frequencies
        bench.run = lambda _, name: Outputs(
            (), bench.convert(f"{name}.dat", bench.words), "", 0,
            bench.convert(f"{name}.dat", bench.all_words))
        bench.use(bench.inputs.kept)
        bench.all_words, bench.all_baseline = bench.words, bench.baseline_words
        checked = []

        def check_context(name, result):
            self.assertEqual("extra.dat", name)
            self.assertEqual(len(bench.all_words), len(result.all_words))
            checked.append(name)
            if not is_steady:
                raise EvaluationError("句序對照")
        bench.check_context = check_context
        with tempfile.TemporaryDirectory() as directory, \
                contextlib.redirect_stdout(io.StringIO()):
            path = pathlib.Path(directory, "removed.tsv")
            if not (is_loaded and is_steady):
                path.write_text("原本的名單", encoding="utf-8")
                with self.assertRaisesRegex(EvaluationError, "沒有載入|句序對照"):
                    calibrate.write_removed(bench, path)
                self.assertEqual("原本的名單", path.read_text(encoding="utf-8"))
                return None
            calibrate.write_removed(bench, path)
            self.assertEqual(len(interfering), len(checked))  # 每一輪都驗
            # 檔頭是移出前的範圍。
            return build.read_list(path, dict.fromkeys(kept)), interfering

    def test_words_that_change_a_correct_result_are_removed(self):
        # 依序會勝出的寫法；移出一個，換下一個。
        winners = {"ㄅ ㄅ": ["臺南", "台南"], "ㄆ ㄆ": ["臺中"], "ㄇ ㄇ": ["八方"],
                   "ㄈ ㄈ": ["臺大", "抬大", "台大"], "ㄐ ㄑ": ["假以"]}
        baseline = {"ㄅ ㄅ": "台南", "ㄆ ㄆ": "台中", "ㄇ ㄇ": "八 芳", "ㄈ ㄈ": "台大", "ㄐ ㄑ": "甲 乙"}
        kept = [(word, tuple(reading.split())) for reading, words in winners.items() for word in words]
        removed, interfering = self.write_removed(
            baseline, lambda reading, alive: next(
                (w for w in winners[reading] if w in alive), baseline[reading]), kept)
        # 八方：基準本來就打不對，不移出。
        self.assertEqual({"臺南", "臺中", "臺大", "抬大"}, {word for word, _ in removed})
        self.assertEqual({("假以", ("ㄐ", "ㄑ"))}, interfering[0])

    def test_a_removed_word_keeps_being_checked(self):
        # 2026-12-25 真的發生過：移出整詞之後，「臺慶科」又把同一個讀音切壞。
        whole, part = "ㄒ ㄅ ㄊ ㄑ ㄎ ㄐ", "ㄊ ㄑ ㄎ"
        kept = [("西北臺慶科技", tuple(whole.split())), ("臺慶科", tuple(part.split()))]

        def outputs_of(reading, alive):
            if reading == part:
                return "臺慶科" if "臺慶科" in alive else "台 慶 顆"
            if "西北臺慶科技" in alive:
                return "西北臺慶科技"
            return "西北 臺慶科 計" if "臺慶科" in alive else "西北 台 慶 科技"
        removed, _ = self.write_removed({whole: "西北 台 慶 科技", part: "台 慶 顆"}, outputs_of, kept)
        self.assertEqual(set(kept), removed)

    def test_the_list_survives_a_dictionary_that_did_not_load(self):
        self.write_removed({"ㄅ ㄅ": "台南"}, None, [("臺南", ("ㄅ", "ㄅ"))], is_loaded=False)

    def test_the_list_survives_left_overs_between_sentences(self):
        self.write_removed({"ㄅ ㄅ": "台南"}, lambda *_: "臺南", [("臺南", ("ㄅ", "ㄅ"))],
                           is_steady=False)

    def test_a_change_no_supplement_word_explains_stops(self):
        with self.assertRaisesRegex(EvaluationError, "拼出來"):
            self.write_removed({"ㄅ ㄅ ㄅ": "臺大人"}, lambda *_: "拼出來", [("臺大人", ("ㄅ",) * 3)])

    def test_blame_ignores_segments_that_did_not_change(self):
        kept = {("台南", ("ㄅ", "ㄅ")): [], ("臺中", ("ㄆ", "ㄆ")): []}
        self.assertEqual({("臺中", ("ㄆ", "ㄆ"))}, calibrate.blame(
            Conversion("台南台中", (4,)), Conversion("台南臺中", (2, 4)), "ㄅ ㄅ ㄆ ㄆ", kept))
        # 第二段要和基準的第二段比，不是和開頭比。
        self.assertEqual({("台南", ("ㄅ", "ㄅ"))}, calibrate.blame(
            Conversion("台南臺南", (4,)), Conversion("台南台南", (2, 4)), "ㄆ ㄆ ㄅ ㄅ", kept))

    def run_gates(self, *, sha="same", correct=1, is_broken=False, final="台大", size=1_000_000,
                  is_steady=True, is_rebuilt=False, stale=None, is_loaded=lambda run: True):
        copy = shutil.copyfile
        runs = []

        def digest(text):
            return hashlib.sha256(text.encode()).hexdigest()

        def copy_after_rebuild(source, target):
            if is_rebuilt:
                source.write_bytes(b"y" * 1_000_001)
            return copy(source, target)
        with tempfile.TemporaryDirectory() as directory, \
                contextlib.redirect_stdout(io.StringIO()) as printed:
            here, work = pathlib.Path(directory, "here"), pathlib.Path(directory, "work")
            here.mkdir()
            work.mkdir()
            (here / "bopomola.dat").write_bytes(b"x" * size)
            sha256 = calibrate.fetch_sources.sha256_of(here / "bopomola.dat")
            (here / "manifest.json").write_text(
                json.dumps({"dat_sha256": sha256 if sha == "same" else sha,
                            "interfering_sha256": digest("名單"), "removed_sha256": digest("名單")}),
                encoding="utf-8")
            lists = {name.upper(): here / f"{name}.tsv" for name in ("interfering", "removed")}
            for name, path in lists.items():
                path.write_text("名單", encoding="utf-8")
            bench = calibrate.Bench.__new__(calibrate.Bench)
            first, removed, school = (Sentence("甲", "ㄐㄧㄚˇ"), Sentence("乙", "ㄧˇ"),
                                      Sentence("臺大", "ㄊㄞˊ ㄉㄚˋ"))
            sentence = Sentence("我在", "ㄨㄛˇ ㄗㄞˋ")
            bench.work, bench.sentences = work, [sentence]
            # 比的是解析時的那一份；檔案之後就算被重建成一致的，也不算數。
            bench.list_sha256 = {path: digest("舊的" if name == stale else "名單")
                                 for name, path in lists.items()}
            bench.baseline_regression = [Conversion("我在", (2,))]
            bench.inputs = build.Inputs(None, {("我再", ("ㄨㄛˇ", "ㄗㄞˋ")): []}, {}, {})
            bench.words, bench.all_words = [first], [first, removed, school]
            bench.all_baseline = [Conversion("錯", (1,)), Conversion("錯", (1,)), Conversion("台大", (2,))]
            bench.tsi_frequencies = {}
            bench.store_list = {first, removed, Sentence("丙", "ㄅㄧㄥˇ")}

            def convert(name, sentences):
                if name is None:
                    return [Conversion("錯", (1,)) for _ in sentences]
                self.assertEqual("final.dat", name)
                self.assertTrue((work / name).is_file())
                runs.append(name)
                if not is_loaded(len(runs)):
                    return [{first: Conversion("錯", (1,)), removed: Conversion("錯", (1,)),
                             school: Conversion("台大", (2,)), sentence: Conversion("我在", (2,))}[s]
                            for s in sentences]
                texts = {first: "甲" if correct else "錯", removed: "錯", school: final,
                         sentence: "我再" if is_broken else "我在"}
                return [Conversion(texts[s], (len(texts[s]),)) for s in sentences]
            bench.convert = convert

            def check_context(name, _):
                self.assertEqual("final.dat", name)
                if not is_steady:
                    raise EvaluationError("對照")
                return 0
            bench.check_context = check_context
            with mock.patch.multiple(build, HERE=here, **lists), \
                    mock.patch.object(calibrate.shutil, "copyfile", copy_after_rebuild), \
                    mock.patch.object(calibrate, "report_details"):
                return calibrate.run_gates(bench, set()), printed.getvalue()

    def test_every_gate_can_fail(self):
        is_passed, text = self.run_gates()
        self.assertTrue(is_passed)
        # 移出的店名（乙）仍算在分母，收詞範圍外的（丙）不算。
        self.assertIn("店名 1/2（基準組 0）", text)
        self.assertNotIn("變錯：", text)
        self.assertIn("變錯：我在 → 我再（補充詞：我再）", self.run_gates(is_broken=True)[1])
        for name, options in {"門檻 0：": {"sha": "other"}, "門檻 0": {"correct": 0},
                              "門檻 1": {"is_broken": True}, "門檻 2": {"final": "臺大"},
                              "門檻 3": {"size": 1_000_001}}.items():
            with self.subTest(name):
                is_passed, text = self.run_gates(**options)
                self.assertFalse(is_passed)
                self.assertEqual(1, text.count("不通過"))
                self.assertIn(f"不通過  {name}", text)
        # 雜湊與大小都要是實際評測的那一份，不是複製前的原檔。
        is_passed, text = self.run_gates(is_rebuilt=True)
        self.assertFalse(is_passed)
        self.assertIn("不通過  門檻 0：", text)
        self.assertIn("不通過  門檻 3：1000001 bytes", text)
        with self.assertRaises(EvaluationError):
            self.run_gates(is_steady=False)

    def test_a_dictionary_that_is_missing_from_any_run_cannot_pass(self):
        # 有一次沒載入時，門檻 2 看到的輸出等於基準，會以為什麼都沒改掉。
        for lost in range(1, 6):
            with self.subTest(lost):
                is_passed, _ = self.run_gates(final="臺大", is_loaded=lambda run, lost=lost: run != lost)
                self.assertFalse(is_passed)

    def test_lists_changed_since_the_build_stop_the_gates(self):
        for name in ("INTERFERING", "REMOVED"):
            with self.subTest(name), self.assertRaisesRegex(EvaluationError, "先重建"):
                self.run_gates(stale=name)

    def test_the_details(self):
        words = [Sentence("甲乙", "ㄐ ㄧ"), Sentence("臺南", "ㄊ ㄋ"), Sentence("丙丁", "ㄅ ㄉ"),
                 Sentence("戊己庚", "ㄨ ㄐ ㄍ"), Sentence("甲乙", "ㄐ ㄧˇ"),
                 Sentence("辛壬", "ㄒ ㄖ"), Sentence("辛壬", "ㄒ ㄖˊ")]

        def conversions(*texts):
            return [Conversion(text, (len(text),)) for text in texts]
        bench = SimpleNamespace(
            sentences=[Sentence("酷澎", "ㄎ ㄆ")], baseline_regression=conversions("酷朋"),
            words=words, baseline_words=conversions(
                "假以", "台南", "並釘", "戊己庚", "假以", "辛壬", "心人"),
            classify=lambda _: evaluation.Collisions([words[3]], [], [words[2]], words[:2]),
            inputs=SimpleNamespace(tsi=SimpleNamespace(
                best_by_reading={("ㄊ", "ㄋ"): 1, ("ㄨ", "ㄐ", "ㄍ"): 1})))
        experiment = Outputs(conversions("酷澎"), conversions(
            "甲乙", "臺南", "並釘", "戊己庚", "甲乙", "辛壬", "辛壬"), "", 0)
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            calibrate.report_details(bench, experiment, {calibrate.key_of(words[2])})
        # 臺南：只差台／臺，基準就算打得出，不算增量，但算翻動。
        # 辛壬：基準用另一個讀音就打得出，不是新的詞。
        self.assertEqual([
            "基準答錯而輸出改變：酷澎：酷朋 → 酷澎", "分流：same 1、changed 0、interfering 1、accepted 2",
            "覆蓋增量：3 個（詞、讀音），基準用哪個讀音都打不出的詞 1 個（共 7 個）", "與內建詞同讀音的詞翻動：1/2", "干擾常用詞串翻動：0/1",
            "2 音節翻動：4/6", "3 音節翻動：0/1"],
            [line.strip() for line in printed.getvalue().splitlines()])

    def test_the_command_line(self):
        """每個動作用對的收詞範圍；門檻沒過要回 1。"""
        def call(action, is_passed=True):
            made = []

            def bench(options, work, is_full):
                made.append(is_full)
                return SimpleNamespace(inputs=SimpleNamespace(kept={}), list_sha256={},
                                       classify=lambda: evaluation.Collisions([], [], [], []))
            names = ("write_removed", "write_interfering", "run_controls", "run_grid", "run_gates")
            with mock.patch.multiple(calibrate, Bench=bench, **{n: mock.DEFAULT for n in names}) \
                    as mocks, mock.patch.object(build, "read_list", return_value=set()):
                mocks["run_gates"].return_value = is_passed
                status = calibrate.main([action, "--libchewing", "x", "--engine", "x",
                                         "--data-dir", "x"])
            return status, made, [name for name in names if mocks[name].called]
        self.assertEqual((0, [True], ["write_removed"]), call("removed"))
        self.assertEqual((0, [False], ["write_interfering"]), call("interfering"))
        self.assertEqual((0, [True], ["run_controls"]), call("controls"))
        self.assertEqual((0, [False], ["run_grid"]), call("grid"))
        self.assertEqual((0, [False], ["run_gates"]), call("gates"))
        self.assertEqual((1, [False], ["run_gates"]), call("gates", is_passed=False))

    def test_a_new_scope_replaces_everything_derived_from_it(self):
        bench = calibrate.Bench.__new__(calibrate.Bench)
        first, second = ("甲", ("ㄧ",)), ("乙", ("ㄅ",))
        bench.inputs = build.Inputs(None, {first: [], second: []}, {}, {})
        bench.store_list = {Sentence("甲", "ㄧ")}
        bench.convert = lambda name, words: [w.text for w in words]
        bench.use(bench.inputs.kept)
        self.assertEqual([False, True], bench.is_store)
        bench.use({first: []})
        self.assertEqual(({first: []}, [first], [Sentence("甲", "ㄧ")], [True], ["甲"]),
                         (bench.inputs.kept, bench.keys, bench.words, bench.is_store,
                          bench.baseline_words))

    def test_a_list_with_a_missing_row_is_refused(self):
        words = [Sentence("甲", "ㄐㄧㄚˇ"), Sentence("乙", "ㄧˇ")]
        bench = SimpleNamespace(classify=lambda: evaluation.Collisions([], [], words, []))
        keys = set(map(calibrate.key_of, words))
        calibrate.check_interfering(bench, keys)
        with self.assertRaisesRegex(EvaluationError, "差 1 個"):
            calibrate.check_interfering(bench, set(list(keys)[:1]))

    def test_the_chosen_grid_points_get_the_context_checks(self):
        checked = []
        bench = SimpleNamespace(
            inputs=SimpleNamespace(scores={pack: {-3.0, -4.0} for pack in calibrate.START}),
            frequencies=lambda calibration, _: str(calibration), all_baseline=[],
            run=lambda values, name: outputs()._replace(sha256=values, size=int(name[4:])),
            broken=lambda _: [], changed=lambda _: [], all_stores=lambda _: (1, 1),
            check_context=lambda name, result: checked.append((name, result.size)) or 0)
        with mock.patch.object(calibrate, "report_pack", lambda pack, points: points[0]), \
                contextlib.redirect_stdout(io.StringIO()):
            calibrate.run_grid(bench, frozenset())
        self.assertEqual(len(calibrate.START), len(checked))
        for name, size in checked:  # 驗的是產生那份輸出的字典
            self.assertEqual(f"grid{size}.dat", name)

    def test_the_grid_tries_every_valid_point_of_one_pack_at_a_time(self):
        scores = {pack: {-3.0, -4.0} for pack in calibrate.START} | {"slang": {-3.0, -9.0, -9.2}}
        tried, reported = [], {}

        def frequencies(calibration, interfering):
            self.assertEqual({"名單"}, interfering)
            tried.append(calibration)
            return {("甲", ("ㄐㄧㄚˇ",)): len(tried)}
        bench = SimpleNamespace(
            inputs=SimpleNamespace(scores=scores), frequencies=frequencies, all_baseline=[],
            run=lambda values, name: outputs()._replace(sha256=str(values)),
            broken=lambda _: [], changed=lambda _: [], all_stores=lambda _: (1, 1))
        with mock.patch.object(calibrate, "report_pack", reported.__setitem__), \
                contextlib.redirect_stdout(io.StringIO()):
            calibrate.run_grid(bench, {"名單"})
        for pack in calibrate.START:
            expected = [(cap, gamma) for cap in calibrate.CAPS for gamma in calibrate.GAMMAS
                        if pack != "slang" or (cap, gamma) == (7617, 0.5)]
            self.assertEqual(expected, [(p.cap, p.gamma) for p in reported[pack]])
        for calibration in tried:
            different = [p for p in calibration if calibration[p] != calibrate.START[p]]
            self.assertLessEqual(len(different), 1)
        self.assertEqual(sum(map(len, reported.values())), len(tried))

    def test_the_grid_stops_when_a_parameter_has_no_effect(self):
        for ignored in (0, 1):  # CAP、gamma
            bench = SimpleNamespace(
                inputs=SimpleNamespace(scores={pack: {-3.0, -4.0} for pack in calibrate.START}),
                frequencies=lambda calibration, _, ignored=ignored: {
                    pack: values[1 - ignored] for pack, values in calibration.items()},
                run=lambda values, _: outputs()._replace(sha256=str(values)))
            with self.subTest(ignored), self.assertRaisesRegex(EvaluationError, "參數不同"):
                calibrate.run_grid(bench, frozenset())

    def test_only_stores_are_counted(self):
        bench = SimpleNamespace(is_store=[True, True, False],
                                words=[Sentence(text, "") for text in "甲乙丙"])
        conversions = [Conversion(text, ()) for text in "甲壞丙"]
        self.assertEqual((1, 2), calibrate.Bench.stores(bench, conversions))

    def test_removed_stores_stay_in_the_full_count(self):
        words = [Sentence(text, "") for text in "甲乙丙"]
        bench = SimpleNamespace(store_list={words[0], words[1]}, all_words=words, words=words[:1])
        conversions = [Conversion(text, ()) for text in "甲壞丙"]
        self.assertEqual((1, 2), calibrate.Bench.all_stores(bench, conversions))


if __name__ == "__main__":
    unittest.main()
