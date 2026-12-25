"""校準工具的判斷邏輯與對照組。不需要引擎：用假的 bench，看對照組壞掉時會不會停。"""

import contextlib
import io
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

    def run(self, frequencies, name="extra"):
        self.dictionaries[f"{name}.dat"] = {" ".join(reading): word for word, reading in frequencies
                                            if word not in self.ignored}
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
        for field in ("regression", "words"):
            bench = FakeBench()
            run = bench.run

            def broken_run(frequencies, name, run=run, field=field):
                outputs = run(frequencies, name)
                return outputs._replace(
                    **{field: (Conversion("壞", (1,)), *getattr(outputs, field)[1:])})
            bench.run = broken_run
            with self.subTest(field), self.assert_fails("逐句相同"):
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
                              ("臺中站", "三條路徑"), ("臺北電台", "三條路徑"), ("臺中車站", "三條路徑")):
            with self.subTest(word):
                if word == "臺中車站":  # 剩下的「有一段不常用」由週／周的例子代表
                    self.gate_two(ordered=[word])
                else:
                    with self.assert_fails(message):
                        self.gate_two(ordered=[word])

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

    def write_removed(self, outputs_of, kept):
        """`outputs_of` 是 {讀音: (基準輸出, [由先到後會勝出的補充詞])}。"""
        bench = calibrate.Bench.__new__(calibrate.Bench)
        bench.inputs = build.Inputs(None, dict.fromkeys(kept), {}, {})
        bench.store_list, bench.tsi_frequencies = set(), {}
        bench.convert = lambda _, words: [Conversion(outputs_of[w.reading][0], ()) for w in words]
        bench.frequencies = lambda calibration, _: self.assertIs(build.CALIBRATION, calibration)

        def run(_):
            texts = []
            for word in bench.words:
                old, winners = outputs_of[word.reading]
                alive = [w for w in winners if (w, tuple(word.reading.split())) in bench.inputs.kept
                         or w == "拼出來的"]
                texts.append(alive[0] if alive else old)
            return outputs(words=texts)
        bench.run = run
        with tempfile.TemporaryDirectory() as directory, \
                contextlib.redirect_stdout(io.StringIO()):
            path = pathlib.Path(directory, "removed.tsv")
            calibrate.write_removed(bench, path)
            return build.read_lines(path)

    def test_words_that_change_a_correct_result_are_removed(self):
        kept = [("台南紡織", ("ㄅ",)), ("臺南紡織", ("ㄅ",)), ("臺中車站", ("ㄆ",)), ("八方雲集", ("ㄇ",)),
                ("台大", ("ㄈ",)), ("臺大", ("ㄈ",)), ("抬大", ("ㄈ",))]
        self.assertEqual(["臺南紡織\tㄅ", "臺中車站\tㄆ", "抬大\tㄈ", "臺大\tㄈ"], self.write_removed({
            "ㄅ": ("台南紡織", ["臺南紡織", "台南紡織"]),  # 只移出蓋過基準的那個寫法
            "ㄆ": ("台中車站", ["臺中車站"]),
            "ㄇ": ("八方云集", ["八方雲集"]),  # 基準本來就打不對，不移出
            "ㄈ": ("台大", ["臺大", "抬大", "台大"]),  # 移出一個，換下一個勝出
        }, kept))

    def test_a_change_no_single_word_explains_stops(self):
        with self.assertRaisesRegex(EvaluationError, "拼出來的"):
            self.write_removed({"ㄅ": ("台大", ["拼出來的"])}, [("臺大", ("ㄅ",))])

    def run_gates(self, *, sha="same", correct=1, broken=(), changed=(), size=1_000_000):
        with tempfile.TemporaryDirectory() as directory, \
                contextlib.redirect_stdout(io.StringIO()) as printed:
            here, work = pathlib.Path(directory, "here"), pathlib.Path(directory, "work")
            here.mkdir()
            work.mkdir()
            (here / "bopomola.dat").write_bytes(b"x" * size)
            sha256 = calibrate.fetch_sources.sha256_of(here / "bopomola.dat")
            (here / "manifest.json").write_text(
                f'{{"dat_sha256": "{sha256 if sha == "same" else sha}"}}', encoding="utf-8")
            (here / "removed.tsv").write_text("乙\tㄧˇ\n", encoding="utf-8")
            stores = {Sentence("甲", "ㄐㄧㄚˇ"), Sentence("乙", "ㄧˇ"), Sentence("丙", "ㄅㄧㄥˇ")}

            def convert(name, sentences):
                if name == "final.dat":
                    self.assertTrue((work / name).is_file())
                good = {"甲", "乙"} if correct == 2 else {"甲"} if correct else set()
                return [Conversion(s.text if s.text in good and name else "錯", ()) for s in sentences]
            bench = SimpleNamespace(
                work=work, sentences=[], words=[], store_list=stores, convert=convert,
                inputs=SimpleNamespace(kept={("甲", ("ㄐㄧㄚˇ",)): []}),
                check_context=lambda *_: 0, broken=lambda _: list(broken),
                classify=lambda _: evaluation.Collisions([], list(changed), [], []))
            with mock.patch.multiple(build, HERE=here, REMOVED=here / "removed.tsv"), \
                    mock.patch.object(calibrate, "report_details"):
                return calibrate.run_gates(bench, set()), printed.getvalue()

    def test_every_gate_can_fail(self):
        is_passed, text = self.run_gates()
        self.assertTrue(is_passed)
        # 移出的店名（乙）仍算在分母，收詞範圍外的（丙）不算。
        self.assertIn("店名 1/2（基準組 0）", text)
        for name, options in {"門檻 0：": {"sha": "other"}, "門檻 0": {"correct": 0},
                              "門檻 1": {"broken": ["x"]}, "門檻 2": {"changed": ["x"]},
                              "門檻 3": {"size": 1_000_001}}.items():
            with self.subTest(name):
                is_passed, text = self.run_gates(**options)
                self.assertFalse(is_passed)
                self.assertEqual(1, text.count("不通過"))
                self.assertIn(f"不通過  {name}", text)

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

    def test_only_stores_are_counted(self):
        bench = SimpleNamespace(is_store=[True, True, False],
                                words=[Sentence(text, "") for text in "甲乙丙"])
        conversions = [Conversion(text, ()) for text in "甲壞丙"]
        self.assertEqual((1, 2), calibrate.Bench.stores(bench, conversions))


if __name__ == "__main__":
    unittest.main()
