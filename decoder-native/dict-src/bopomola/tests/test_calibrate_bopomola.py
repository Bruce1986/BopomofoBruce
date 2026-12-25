"""校準工具的判斷邏輯與對照組。不需要引擎：用假的 bench，看對照組壞掉時會不會停。"""

import contextlib
import io
import pathlib
import sys
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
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


class FakeBench:
    """基準組全對；`run` 照字典把整句換成假詞，除非 `is_loaded` 是 False。"""

    def __init__(self, texts, is_loaded=True):
        self.sentences = [Sentence(text, " ".join("ㄅㄆㄇ"[i] * len(text)))
                          for i, text in enumerate(texts)]
        self.words = [Sentence("臺中車站", "ㄊㄞˊ ㄓㄨㄥ ㄔㄜ ㄓㄢˋ")]
        self.baseline_regression = [Conversion(s.text, (len(s.text),)) for s in self.sentences]
        self.baseline_words = [Conversion("台中車站", (2, 4))]
        self.tsi_frequencies = {("台中", "ㄊㄞˊ ㄓㄨㄥ"): 9000, ("車站", "ㄔㄜ ㄓㄢˋ"): 5}
        self.is_loaded = is_loaded

    def run(self, frequencies):
        fakes = {" ".join(reading): word for word, reading in frequencies} if self.is_loaded else {}
        def convert(sentences, baseline):
            return tuple(Conversion(fakes[s.reading], (len(s.text),)) if s.reading in fakes else old
                         for s, old in zip(sentences, baseline))
        return Outputs(convert(self.sentences, self.baseline_regression),
                       convert(self.words, self.baseline_words), "sha", 1000)

    def broken(self, result):
        return evaluation.regressions(self.sentences, self.baseline_regression, result.regression)

    def classify(self, experiment=None):
        return evaluation.classify_collisions(self.words, self.baseline_words,
                                              self.tsi_frequencies, experiment)


class ControlTest(unittest.TestCase):
    TEXTS = ("我在家", "台北人", "週一見")

    def setUp(self):
        silence = contextlib.redirect_stdout(io.StringIO())
        silence.__enter__()
        self.addCleanup(silence.__exit__, None, None, None)

    def test_poison_must_turn_gate_one_red(self):
        calibrate.check_poison(FakeBench(self.TEXTS))
        with self.assertRaisesRegex(EvaluationError, "變紅"):
            calibrate.check_poison(FakeBench(self.TEXTS, is_loaded=False))

    def test_poison_catches_a_normalized_comparison(self):
        def normalized(sentences, baseline, experiment):
            key = evaluation.comparison_key
            return [(s, new.text) for s, old, new in zip(sentences, baseline, experiment)
                    if key(old.text) == key(s.text) and key(new.text) != key(s.text)]
        with mock.patch.object(evaluation, "regressions", normalized), \
                self.assertRaisesRegex(EvaluationError, "台／臺"):
            calibrate.check_poison(FakeBench(self.TEXTS))

    def test_poison_needs_a_sentence_of_every_kind(self):
        for index in range(3):
            texts = self.TEXTS[:index] + self.TEXTS[index + 1:]
            with self.subTest(index), self.assertRaisesRegex(EvaluationError, "找得到"):
                calibrate.check_poison(FakeBench(texts))

    def test_an_unrelated_dictionary_must_not_change_anything(self):
        bench = FakeBench(self.TEXTS)
        calibrate.check_unrelated_dictionary(bench)
        same = bench.run({})
        for field in ("regression", "words"):
            changed = FakeBench(self.TEXTS)
            wrong = same._replace(**{field: (Conversion("壞", (1,)), *getattr(same, field)[1:])})
            changed.run = lambda _, wrong=wrong: wrong
            with self.subTest(field), self.assertRaisesRegex(EvaluationError, "正向對照"):
                calibrate.check_unrelated_dictionary(changed)

    def test_gate_two_must_list_variant_changes(self):
        bench = FakeBench(self.TEXTS)
        start = outputs(words=["臺中車站"])
        calibrate.check_gate_two(bench, start)
        with self.assertRaises(EvaluationError):  # 沒有詞可以驗證
            calibrate.check_gate_two(bench, outputs(words=["台中車站"]))
        with mock.patch.object(evaluation, "comparison_key", lambda text: text), \
                self.assertRaisesRegex(EvaluationError, "沒有進門檻 2"):
            calibrate.check_gate_two(bench, start)


if __name__ == "__main__":
    unittest.main()
