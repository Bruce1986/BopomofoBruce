"""校準工具的判斷邏輯與對照組。不需要引擎：用假的 bench，看對照組壞掉時會不會停。"""

import contextlib
import io
import itertools
import pathlib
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
            self.assertEqual({("乙", ("ㄧˇ",))}, build.read_interfering(path, kept))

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
            frequencies=lambda calibration, _: str(calibration), baseline_words=[],
            run=lambda values, name: outputs()._replace(sha256=values, size=int(name[4:])),
            broken=lambda _: [], changed=lambda _: [], stores=lambda _: (1, 1),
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
            inputs=SimpleNamespace(scores=scores), frequencies=frequencies, baseline_words=[],
            run=lambda values, name: outputs()._replace(sha256=str(values)),
            broken=lambda _: [], changed=lambda _: [], stores=lambda _: (1, 1))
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


if __name__ == "__main__":
    unittest.main()
