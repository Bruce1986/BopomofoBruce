"""評測工具的測試。

不需要 libchewing 的部分一律會跑。設了 EVAL_ENGINE（build_eval_engine.sh 印出的
路徑）與 DATA_DIR（word.dat、tsi.dat 所在目錄）才會跑 EngineTest。
"""

import os
import pathlib
import sys
import tempfile
import unittest

MODULE = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(MODULE))
import eval_bopomola as ev  # noqa: E402
from eval_bopomola import Conversion, EvaluationError, Sentence  # noqa: E402


class ParseTest(unittest.TestCase):
    def test_reads_the_sentence_and_the_reading(self):
        lines = ["前文|你好|ㄋㄧˇ ㄏㄠˇ\n", "|工人|ㄍㄨㄥ  ㄖㄣˊ\n"]
        self.assertEqual(
            [Sentence("你好", "ㄋㄧˇ ㄏㄠˇ"), Sentence("工人", "ㄍㄨㄥ ㄖㄣˊ")],
            ev.parse_sentences(lines, "f"))

    def test_rejects_malformed_lines(self):
        for line in ("你好|ㄋㄧˇ ㄏㄠˇ", "|你好|ㄋㄧˇ", "", "|你好|ㄋㄧˇ ㄏㄠˇ|x"):
            with self.subTest(line=line), self.assertRaises(EvaluationError):
                ev.parse_sentences([line], "f")

    def test_duplicates_are_dropped_but_conflicts_are_not_resolved(self):
        a, b = Sentence("你好", "ㄋㄧˇ ㄏㄠˇ"), Sentence("您好", "ㄋㄧㄣˊ ㄏㄠˇ")
        self.assertEqual([a, b], ev.unique_by_text([a, b, a]))
        with self.assertRaises(EvaluationError):
            ev.unique_by_text([a, Sentence("你好", "ㄋㄧˇ ㄏㄠˋ")])

    def test_a_file_with_another_hash_is_refused(self):
        with tempfile.NamedTemporaryFile() as file, self.assertRaises(EvaluationError):
            ev.check_sha256(file.name, ev.TSI_CSV_SHA256)

    def test_dictionary_hashes_match_the_download_script(self):
        script = (MODULE.parents[1] / "scripts/fetch_chewing_data.sh").read_text(encoding="utf-8")
        for name, variable in (("word.dat", "WORD"), ("tsi.dat", "TSI")):
            self.assertIn(f'EXPECTED_{variable}_DAT_SHA256="{ev.DATA_SHA256[name]}"', script)


class ComparisonKeyTest(unittest.TestCase):
    def test_tai_and_zhou_variants_are_equal(self):
        for a, b in (("臺中車站", "台中車站"), ("台中車站", "臺中車站"), ("周邊電源", "週邊電源"),
                     ("週經文", "周經文"), ("臺北周刊", "台北週刊"), ("臺北廣播電臺", "台北廣播電台"),
                     ("台北廣播電台", "臺北廣播電臺"), ("周一周二", "週一週二")):
            with self.subTest(a=a, b=b):
                self.assertEqual(ev.comparison_key(a), ev.comparison_key(b))

    def test_nothing_else_is(self):
        for a, b in (("台北", "台南"), ("衛", "衞"), ("著", "着"), ("裡", "裏"), ("啓", "啟")):
            with self.subTest(a=a, b=b):
                self.assertNotEqual(ev.comparison_key(a), ev.comparison_key(b))


class RegressionTest(unittest.TestCase):
    def test_gate_one_compares_the_raw_text(self):
        for right, wrong in (("台北", "臺北"), ("週一", "周一")):
            sentence = Sentence(right, "x y")
            good, bad = Conversion(right, (2,)), Conversion(wrong, (2,))
            self.assertEqual([(sentence, wrong)], ev.regressions([sentence], [good], [bad]))
            self.assertEqual([], ev.regressions([sentence], [bad], [bad]))
            self.assertEqual([], ev.regressions([sentence], [good], [good]))
            self.assertEqual([sentence], ev.improvements([sentence], [bad], [good]))
            self.assertEqual([], ev.improvements([sentence], [good], [bad]))
            self.assertEqual([], ev.improvements([sentence], [good], [good]))


class CollisionTest(unittest.TestCase):
    COMMON = 7617  # 刻意寫死，才守得住 COMMON_FREQUENCY
    FREQUENCIES = {
        ("沒", "ㄇㄟˊ"): COMMON, ("新聞", "ㄒㄧㄣ ㄨㄣˊ"): COMMON,
        ("台北", "ㄊㄞˊ ㄅㄟˇ"): COMMON, ("車站", "ㄔㄜ ㄓㄢˋ"): COMMON,
        ("少見", "ㄕㄠˇ ㄐㄧㄢˋ"): COMMON - 1, ("天天", "ㄊㄧㄢ ㄊㄧㄢ"): COMMON,
        ("甲", "ㄐㄧㄚˇ"): COMMON, ("乙丙", "ㄧˇ ㄅㄧㄥˇ"): COMMON,
        ("甲乙", "ㄐㄧㄚˇ ㄧˇ"): 5, ("丙", "ㄅㄧㄥˇ"): 5,
    }

    def classify(self, word, baseline, experiment=None, others=()):
        words = [word, *others]
        old = [baseline] + [Conversion("？", (1,))] * len(others)
        new = None if experiment is None else [Conversion(experiment, ())] * len(words)
        result = ev.classify_collisions(words, old, self.FREQUENCIES, new)
        return next(name for name in result._fields if word in getattr(result, name))

    def test_common_segments_mean_interference(self):
        word = Sentence("梅心聞", "ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ")
        self.assertEqual("interfering", self.classify(word, Conversion("沒新聞", (1, 3))))

    def test_one_rare_segment_is_accepted(self):
        word = Sentence("天添少件", "ㄊㄧㄢ ㄊㄧㄢ ㄕㄠˇ ㄐㄧㄢˋ")
        self.assertEqual("accepted", self.classify(word, Conversion("天天少見", (2, 4))))

    def test_three_syllables_that_split_into_common_readings_interfere(self):
        word = Sentence("賈以炳", "ㄐㄧㄚˇ ㄧˇ ㄅㄧㄥˇ")
        self.assertEqual("interfering", self.classify(word, Conversion("甲乙丙", (2, 3))))

    def test_no_output_is_accepted(self):
        self.assertEqual("accepted", self.classify(Sentence("某某", "ㄇㄡˇ ㄇㄡˇ"), Conversion("", ())))

    def test_output_that_already_is_a_supplement_word(self):
        word = Sentence("臺北車站", "ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ")
        old = Conversion("台北車站", (2, 4))
        self.assertEqual("same", self.classify(word, old))
        self.assertEqual("same", self.classify(word, old, "台北車站"))
        # 有沒有改變用原字串比：只差台、臺也算改變。
        self.assertEqual("changed", self.classify(word, old, "臺北車站"))
        # 反方向：基準拼出「臺」、補充詞是「台」。
        word = Sentence("台北車站", "ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ")
        old = Conversion("臺北車站", (2, 4))
        self.assertEqual("changed", self.classify(word, old, "台北車站"))

    def test_output_that_is_another_supplement_word(self):
        word = Sentence("天晟", "ㄊㄧㄢ ㄔㄥˊ")
        other = Sentence("天成", "ㄊㄧㄢ ㄔㄥˊ")
        self.assertEqual("changed", self.classify(word, Conversion("天成", (2,)), "天晟", [other]))

    def test_interference_does_not_depend_on_the_experiment(self):
        word = Sentence("梅心聞", "ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ")
        for experiment in (None, "沒新聞", "梅心聞"):
            self.assertEqual("interfering",
                             self.classify(word, Conversion("沒新聞", (1, 3)), experiment))


class ControlTest(unittest.TestCase):
    READINGS = [str(i) for i in range(60)]

    def test_a_clean_engine_passes(self):
        results = [r * 2 for r in self.READINGS]
        convert = lambda readings: [r * 2 for r in readings]  # noqa: E731
        ev.check_order(convert, self.READINGS, results)
        self.assertEqual(50, ev.check_fresh_context(convert, self.READINGS, results))

    def test_left_overs_are_caught(self):
        def leaky(readings):
            return ["".join(readings[max(0, i - 1):i + 1]) for i in range(len(readings))]
        results = leaky(self.READINGS)
        with self.assertRaises(EvaluationError):
            ev.check_order(leaky, self.READINGS, results)
        with self.assertRaises(EvaluationError):
            ev.check_fresh_context(list, self.READINGS, results)


@unittest.skipUnless(os.environ.get("EVAL_ENGINE") and os.environ.get("DATA_DIR"),
                     "需要 EVAL_ENGINE 與 DATA_DIR")
class EngineTest(unittest.TestCase):
    READINGS = ["ㄋㄧˇ ㄏㄠˇ", "ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ", "ㄅㄧㄤˋ ㄋㄧˇ", "ㄇㄟˊ ㄒㄧㄣ ㄨㄣˊ"]

    def setUp(self):
        self.engine = ev.Engine(os.environ["EVAL_ENGINE"], os.environ["DATA_DIR"],
                                list(ev.DATA_SHA256))

    def test_sentences_and_segments(self):
        expected = [Conversion("你好", (2,)), Conversion("台北車站", (2, 4)), Conversion("", ()),
                    Conversion("沒新聞", (1, 3))]
        self.assertEqual(expected, self.engine.convert(self.READINGS))
        self.assertEqual(expected, self.engine.convert(self.READINGS, "fresh"))
        self.assertEqual([c.text for c in expected],
                         [c.text for c in self.engine.convert(self.READINGS, "app")])

    def test_the_controls_catch_a_missing_reset(self):
        def convert(readings):
            return self.engine.convert(readings, "no-reset")
        results = convert(self.READINGS)
        with self.assertRaises(EvaluationError):
            ev.check_order(convert, self.READINGS, results)
        with self.assertRaises(EvaluationError):
            ev.check_fresh_context(lambda r: self.engine.convert(r, "fresh"), self.READINGS, results)


if __name__ == "__main__":
    unittest.main()
