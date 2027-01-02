"""評測工具的測試。

不需要 libchewing 的部分一律會跑。設了 EVAL_ENGINE（build_eval_engine.sh 印出的
路徑）與 DATA_DIR（word.dat、tsi.dat 所在目錄）才會跑 EngineTest。
"""

import contextlib
import hashlib
import io
import os
import pathlib
import sys
import tempfile
import unittest
from unittest import mock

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

    def test_what_is_parsed_is_what_was_verified(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "file"
            path.write_text("對的\n第二列\n", encoding="utf-8")
            lines = ev.read_verified(path, hashlib.sha256(path.read_bytes()).hexdigest())
            path.write_text("換掉了\n", encoding="utf-8")
            self.assertEqual(["對的\n", "第二列\n"], list(lines))
            with self.assertRaises(EvaluationError):
                ev.read_verified(path, ev.TSI_CSV_SHA256)

    def test_frequencies_keep_the_highest_of_a_repeated_entry(self):
        content = "# 詞,詞頻,讀音\n天天,3,ㄊㄧㄢ ㄊㄧㄢ\n天天,9,ㄊㄧㄢ ㄊㄧㄢ\n天天,5,ㄊㄧㄢ ㄊㄧㄢ\n添,2,ㄊㄧㄢ\n"
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "tsi.csv"
            path.write_text(content, encoding="utf-8")
            with self.assertRaises(EvaluationError):
                ev.load_frequencies(path)
            digest = hashlib.sha256(content.encode()).hexdigest()
            with mock.patch.object(ev, "TSI_CSV_SHA256", digest):
                self.assertEqual({("天天", "ㄊㄧㄢ ㄊㄧㄢ"): 9, ("添", "ㄊㄧㄢ"): 2},
                                 ev.load_frequencies(path))

    def test_malformed_frequency_lines_are_refused(self):
        for line in ("", "詞,1", "詞,1,ㄘˊ,多", "詞,很多,ㄘˊ"):
            with self.subTest(line=line), tempfile.TemporaryDirectory() as directory:
                path = pathlib.Path(directory) / "tsi.csv"
                path.write_text(f"# 註解\n{line}\n", encoding="utf-8")
                digest = hashlib.sha256(path.read_bytes()).hexdigest()
                with mock.patch.object(ev, "TSI_CSV_SHA256", digest):
                    with self.assertRaisesRegex(ev.EvaluationError, "tsi.csv:2 "):
                        ev.load_frequencies(path)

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
        ("戊己", "ㄨˋ ㄐㄧˇ"): COMMON, ("庚", "ㄍㄥ"): COMMON,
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
        word = Sentence("務己耕", "ㄨˋ ㄐㄧˇ ㄍㄥ")
        self.assertEqual("interfering", self.classify(word, Conversion("物幾耕", (1, 2, 3))))

    def test_longer_words_are_judged_by_the_baseline_segments_only(self):
        # 四個音節：兩段的詞頻都剛好在門檻上，算干擾。
        word = Sentence("抬北車棧", "ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ")
        self.assertEqual("interfering", self.classify(word, Conversion("台北車站", (2, 4))))
        # 讀音拆得成兩個常用詞，但基準沒有這樣分段；拆讀音的規則只用在三個音節。
        self.assertEqual("accepted", self.classify(word, Conversion("抬杯車站", (1, 2, 4))))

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


# 假引擎：基準組照表輸出；有掛 extra.dat 時，用它的內容（每列「讀音=輸出」）蓋過。
FAKE_ENGINE = """#!{python}
import os, pathlib, sys
directory, dictionaries, mode = sys.argv[1:]
# 「n w」是測試用的探針讀音：字典沒載入時，真的引擎會輸出別的詞，不是空字串。
table = {{"a b": "甲乙", "c d": "丙丁", "e f": "錯字", "n w": "舊詞"}}
fault = os.environ.get("FAKE_FAULT")
lines = sys.stdin.readlines()
is_loaded = "extra.dat" in dictionaries.split(",") and not (fault == "one-line" and len(lines) > 1)
if is_loaded:
    extra = (pathlib.Path(directory) / "extra.dat").read_text(encoding="utf-8")
    table.update(line.split("=") for line in extra.splitlines() if "=" in line)
if fault == "exit":
    sys.exit(1)
previous = ""
for line in lines[1:] if fault == "short" else lines:
    text = table.get(line.strip(), "")
    leaks = fault == "leak" or (fault == "leak-extra" and "extra.dat" in dictionaries.split(","))
    if leaks and mode == "shared":
        text, previous = previous + text, text
    if fault == "garbage":
        print(text)
        continue
    if fault == "fresh" and mode == "fresh":
        text += "x"
    print(text + "\\t")
"""


class EvaluateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = pathlib.Path(temporary.name)
        self.engine = self.write("engine", FAKE_ENGINE.format(python=sys.executable))
        self.engine.chmod(0o755)
        for name in ev.DATA_SHA256:
            self.write(f"data/{name}", name)
        commit = ev.fetch_sources.COMMIT
        contents = dict.fromkeys(ev.REGRESSION_FILES, "")
        contents["homophones.txt"] = "|甲乙|a b\n|丙丁|c d\n"
        contents["existing.txt"] = "|戊己|e f\n|甲乙|a b\n"
        for name, content in contents.items():
            self.write(f"cache/{commit}/eval/dev/{name}", content)
        hashes = {name: hashlib.sha256(name.encode()).hexdigest() for name in ev.DATA_SHA256}
        sources = {f"eval/dev/{name}": hashlib.sha256(content.encode()).hexdigest()
                   for name, content in contents.items()}
        for patch in (mock.patch.dict(ev.DATA_SHA256, hashes),
                      mock.patch.dict(ev.fetch_sources.SOURCES, sources),
                      mock.patch.object(ev.fetch_sources, "cache_root", lambda: self.root / "cache")):
            patch.start()
            self.addCleanup(patch.stop)

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def run_main(self, *extra, fault=""):
        out, err = io.StringIO(), io.StringIO()
        with mock.patch.dict(os.environ, FAKE_FAULT=fault), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            status = ev.main(["--engine", str(self.engine), "--data-dir", str(self.root / "data"),
                              *extra])
        return status, out.getvalue() + err.getvalue()

    def with_dictionary(self, content, fault=""):
        path = self.write("new.dat", content)
        return self.run_main("--extra-dict", str(path), "--probe", "新詞|n w", fault=fault)

    def test_baseline_counts(self):
        status, text = self.run_main()
        self.assertEqual(0, status, text)
        self.assertIn("回歸集 4 列，去重後 3 句", text)
        self.assertIn("基準組答對 2 句，答錯 1 句", text)
        self.assertIn("戊己  →  錯字", text)

    def test_gate_one(self):
        status, text = self.with_dictionary("n w=新詞\ne f=戊己\n")
        self.assertEqual(0, status, text)
        self.assertIn("變對 1 句", text)
        status, text = self.with_dictionary("n w=新詞\nc d=並丁\n")
        self.assertEqual(1, status, text)
        self.assertIn("丙丁  →  並丁", text)

    def test_a_dictionary_that_did_not_load_is_not_a_pass(self):
        status, text = self.with_dictionary("not a dictionary")
        self.assertEqual(2, status, text)
        self.assertIn("得到 舊詞", text)
        self.assertIn("沒載入", text)
        self.assertNotIn("門檻 1", text)

    def test_the_probe_goes_through_the_same_run_as_the_sentences(self):
        status, text = self.with_dictionary("n w=新詞\n", fault="one-line")
        self.assertEqual(2, status, text)
        self.assertIn("沒載入", text)

    def test_a_directory_libchewing_would_split_is_refused(self):
        # libchewing 用冒號切路徑，找不到字典就默默改用內建的小字典。
        temporary = self.root / "a:b"
        temporary.mkdir()
        with mock.patch.object(tempfile, "tempdir", str(temporary)):
            status, text = self.run_main()
        self.assertEqual(2, status, text)
        self.assertIn("冒號", text)

    def test_the_hashes_are_those_of_the_evaluated_copies(self):
        copy = ev.shutil.copyfile

        def run(rebuilt, content):
            def rebuild_then_copy(source, target):
                if pathlib.Path(source).name == rebuilt:
                    pathlib.Path(source).write_text(content, encoding="utf-8")
                return copy(source, target)

            with mock.patch.object(ev.shutil, "copyfile", rebuild_then_copy):
                return self.with_dictionary("n w=新詞\n")

        rebuilt = "n w=新詞\ne f=戊己\n"
        status, text = run("new.dat", rebuilt)
        self.assertEqual(0, status, text)
        self.assertIn("變對 1 句", text)
        self.assertIn(hashlib.sha256(rebuilt.encode()).hexdigest(), text)
        status, text = run("word.dat", "被改過")
        self.assertEqual(2, status, text)
        self.assertIn("SHA-256", text)

    def test_the_experiment_group_gets_the_same_controls(self):
        status, text = self.with_dictionary("n w=新詞\n", fault="leak-extra")
        self.assertEqual(2, status, text)
        self.assertIn("評測作廢：句序對照", text)
        self.assertIn("基準組答對 2 句", text)

    def test_a_missing_source_file_voids_the_evaluation(self):
        (self.root / f"cache/{ev.fetch_sources.COMMIT}/eval/dev/existing.txt").unlink()
        status, text = self.run_main()
        self.assertEqual(2, status, text)
        self.assertIn("評測作廢：", text)

    def test_an_unusable_cache_directory_voids_the_evaluation(self):
        with mock.patch.object(ev.fetch_sources, "cache_root", side_effect=OSError("在 repo 裡面")):
            status, text = self.run_main()
        self.assertEqual(2, status, text)
        self.assertIn("評測作廢：在 repo 裡面", text)

    def test_text_that_cannot_be_encoded_voids_the_evaluation(self):
        path = self.write("new.dat", "n w=新詞\n")
        status, text = self.run_main("--extra-dict", str(path), "--probe", "新詞|n \udcff")
        self.assertEqual(2, status, text)

    def test_the_probe_must_tell_the_groups_apart(self):
        path = self.write("new.dat", "n w=新詞\n")
        status, text = self.run_main("--extra-dict", str(path), "--probe", "甲乙|a b")
        self.assertEqual(2, status, text)
        with self.assertRaises(SystemExit):
            self.run_main("--extra-dict", str(path))
        status, text = self.run_main("--extra-dict", str(path), "--probe", "")
        self.assertEqual(2, status, text)
        self.assertIn("評測作廢：--probe:1 不是三欄", text)

    def test_broken_inputs_void_the_evaluation(self):
        for fault, message in (("leak", "句序對照"), ("fresh", "新建 context 對照"),
                               ("garbage", "引擎輸出讀不懂"), ("short", "送出 3 句，只收到 2 句"),
                               ("exit", "Command")):
            with self.subTest(fault=fault):
                status, text = self.run_main(fault=fault)
                self.assertEqual(2, status, text)
                self.assertIn("評測作廢：" + message, text)
        for name in ("data/word.dat", "data/tsi.dat",
                     f"cache/{ev.fetch_sources.COMMIT}/eval/dev/user-typing.txt"):
            with self.subTest(name=name):
                original = (self.root / name).read_text(encoding="utf-8")
                self.write(name, "被改過")
                status, text = self.run_main()
                self.assertEqual(2, status, text)
                self.assertIn("SHA-256", text)
                self.write(name, original)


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

    def test_the_user_dictionary_of_this_machine_is_left_alone(self):
        with tempfile.TemporaryDirectory() as user, \
                mock.patch.dict(os.environ, CHEWING_USER_PATH=user):
            self.engine.convert(self.READINGS)
            self.assertEqual([], os.listdir(user))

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
