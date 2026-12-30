#!/usr/bin/env python3
"""善解補充字典的評測工具（計畫 §5）。只在開發機手動跑，不進 Gradle、CI 或 APK。

目前只跑基準組（計畫 §7 第 1 步）：回歸集的答對／答錯句數，以及工具自己的對照。
給 --extra-dict 時另跑實驗組，並檢查門檻 1（基準答對的句子一句都不能變錯）；要一起給
--probe，一個只有那份字典才有的詞，用來確認字典真的載入了。門檻 0、2、3 還沒做。
碰撞差異的分流是 classify_collisions()，等第 2 步產出補充詞清單後才有輸入。

用法：
  python3 fetch_sources.py
  python3 eval_bopomola.py --engine "$(../../scripts/build_eval_engine.sh)" \\
      --data-dir ../../src/main/assets/chewing
輸出含回歸集的句子（部分是使用者回報的），不要把它加進版控；PR 只寫數字。
"""

import argparse
import collections
import hashlib
import io
import os
import pathlib
import random
import shutil
import subprocess
import sys
import tempfile

import fetch_sources

# 與 scripts/fetch_chewing_data.sh 釘住的期望值相同（tests 會核對）。
DATA_SHA256 = {
    "word.dat": "5a60f84f9a4927404063cc0a9845714dbc36c99548f25fe962e1df70cc4bc821",
    "tsi.dat": "641ee9784b77e21fdd8b8e4393ed7776b5016b05f26e771fecdcb4874bac8081",
}
TSI_CSV_SHA256 = "c889a1ac3ae1901b3f8f62748bc41b958f010bf995f7f88dbaf9e3494f341428"
REGRESSION_FILES = ("homophones.txt", "existing.txt", "user-typing.txt", "user-reported.txt")
COMMON_FREQUENCY = 7617  # tsi.csv 詞頻的第 99 百分位
FRESH_SAMPLE_SIZE = 50
ENGINE_TIMEOUT_SECONDS = 600

Sentence = collections.namedtuple("Sentence", "text reading")
Conversion = collections.namedtuple("Conversion", "text segment_ends")
Collisions = collections.namedtuple("Collisions", "same changed interfering accepted")


class EvaluationError(Exception):
    """評測作廢：輸入不對，或工具自己的對照沒過。"""


# --- 讀檔 -------------------------------------------------------------------


def check_sha256(path, expected):
    actual = fetch_sources.sha256_of(path)
    if actual != expected:
        raise EvaluationError(f"{path} 的 SHA-256 是 {actual}，應為 {expected}")


def read_verified(path, expected):
    """核對過的那一份內容，逐列；不再重新開檔，中間換了檔也不會用到沒核對過的。"""
    data = pathlib.Path(path).read_bytes()
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected:
        raise EvaluationError(f"{path} 的 SHA-256 是 {actual}，應為 {expected}")
    return io.StringIO(data.decode("utf-8"))


def parse_sentences(lines, source):
    """每列 `前文|句子|讀音`；libchewing 沒有前文能力，前文不用。"""
    sentences = []
    for number, line in enumerate(lines, 1):
        fields = line.rstrip("\n").split("|")
        if len(fields) != 3:
            raise EvaluationError(f"{source}:{number} 不是三欄")
        _, text, reading = fields
        reading = " ".join(reading.split())
        if len(text) != len(reading.split(" ")):
            raise EvaluationError(f"{source}:{number} 的字數與音節數不同")
        sentences.append(Sentence(text, reading))
    return sentences


def unique_by_text(sentences):
    """依句子去重，留第一次出現的；同一句有不同讀音就停，不替它選。"""
    unique = {}
    for sentence in sentences:
        if unique.setdefault(sentence.text, sentence).reading != sentence.reading:
            raise EvaluationError(f"同一句有兩種讀音：{sentence.text}")
    return list(unique.values())


def load_regression(cache):
    sentences = []
    for name in REGRESSION_FILES:
        path = f"eval/dev/{name}"
        lines = read_verified(cache / path, fetch_sources.SOURCES[path])
        sentences += parse_sentences(lines, name)
    return len(sentences), unique_by_text(sentences)


def load_frequencies(path):
    """tsi.csv 的 {(詞, 讀音): 詞頻}。"""
    frequencies = {}
    for number, line in enumerate(read_verified(path, TSI_CSV_SHA256), 1):
        if line.startswith("#"):
            continue
        try:
            word, text, reading = line.rstrip("\n").split(",")
            frequency = int(text)
        except ValueError as error:
            raise EvaluationError(f"tsi.csv:{number} 讀不懂：{line!r}") from error
        key = word, reading
        frequencies[key] = max(frequency, frequencies.get(key, 0))
    return frequencies


# --- 引擎 -------------------------------------------------------------------


class Engine:
    """跑 eval_engine；`directory` 裡放好要啟用的字典檔。"""

    def __init__(self, program, directory, dictionaries):
        if ":" in str(directory):
            # libchewing 會從冒號切開，找不到字典就默默改用內建的小字典，結束碼仍是 0。
            raise EvaluationError(f"字典目錄不可以含冒號，請改設 TMPDIR：{directory}")
        self.program = program
        self.directory = directory
        self.dictionaries = dictionaries

    def convert(self, readings, mode="shared"):
        # libchewing 會開使用者字典檔，給它一個空目錄，別碰到本機的。CHEWING_USER_PATH 優先於
        # /Library/ChewingOSX 與家目錄，只換 HOME 擋不住前兩者。
        with tempfile.TemporaryDirectory() as home:
            result = subprocess.run(
                [self.program, str(self.directory), ",".join(self.dictionaries), mode],
                input="".join(reading + "\n" for reading in readings),
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, encoding="utf-8",
                env={**os.environ, "HOME": home, "XDG_DATA_HOME": home,
                     "CHEWING_USER_PATH": home},
                timeout=ENGINE_TIMEOUT_SECONDS, check=True)
        lines = result.stdout.splitlines()
        if len(lines) != len(readings):
            raise EvaluationError(f"送出 {len(readings)} 句，只收到 {len(lines)} 句")
        conversions = []
        for line in lines:
            try:
                text, ends = line.split("\t")
                segment_ends = tuple(map(int, filter(None, ends.split(","))))
            except ValueError as error:
                raise EvaluationError(f"引擎輸出讀不懂：{line!r}") from error
            conversions.append(Conversion(text, segment_ends))
        return conversions


# --- 對照 -------------------------------------------------------------------


def _differences(readings, expected, actual):
    return [reading for reading, a, b in zip(readings, expected, actual) if a != b]


def check_order(convert, readings, results):
    """句序反轉後，逐句輸出必須相同；不同代表句與句之間有殘留。"""
    differences = _differences(readings, results, convert(readings[::-1])[::-1])
    if differences:
        raise EvaluationError(f"句序對照：{len(differences)} 句不同，例如 {differences[0]}")


def check_fresh_context(convert_fresh, readings, results, size=FRESH_SAMPLE_SIZE):
    """抽一批句子各用新的 context 重跑，必須與共用 context 相同。"""
    sample = sorted(random.Random(0).sample(range(len(readings)), min(size, len(readings))))
    differences = _differences([readings[i] for i in sample], [results[i] for i in sample],
                               convert_fresh([readings[i] for i in sample]))
    if differences:
        raise EvaluationError(f"新建 context 對照：{len(differences)} 句不同，例如 {differences[0]}")
    return len(sample)


# --- 門檻與分流 ---------------------------------------------------------------


def regressions(sentences, baseline, experiment):
    """門檻 1：基準答對、實驗答錯的句子。一律用原字串比，不做台臺、週周正規化。"""
    return [(s, new.text) for s, old, new in zip(sentences, baseline, experiment)
            if old.text == s.text and new.text != s.text]


def improvements(sentences, baseline, experiment):
    return [s for s, old, new in zip(sentences, baseline, experiment)
            if old.text != s.text and new.text == s.text]


def comparison_key(text):
    """台臺、週周各自視為同一字（owner 裁決）。只用來比「基準輸出是不是某個補充詞」。"""
    return text.replace("臺", "台").replace("周", "週")


def _segments(conversion, reading):
    syllables = reading.split(" ")
    start = 0
    for end in conversion.segment_ends:
        yield conversion.text[start:end], " ".join(syllables[start:end])
        start = end


def classify_collisions(words, baseline, frequencies, experiment=None):
    """把補充詞分流（計畫 §5「碰撞差異測試」）。

    `words` 是 Sentence 的清單，`baseline`／`experiment` 是同順序的轉換結果。
    - same：基準輸出已等於某個補充詞，實驗組也沒改變（沒給實驗組時不判斷有沒有改變）。
    - changed：基準輸出已等於某個補充詞，實驗組卻改變（原字串比），進門檻 2。
    - interfering：干擾常用詞串，詞頻要設為 1。
    - accepted：其餘，自動接受。
    `interfering` 不看實驗組，所以與校準參數無關。
    """
    supplement = {comparison_key(word.text) for word in words}
    best = collections.defaultdict(int)
    for (_, reading), frequency in frequencies.items():
        best[reading] = max(best[reading], frequency)

    def is_common(reading):
        return best.get(reading, 0) >= COMMON_FREQUENCY

    result = Collisions([], [], [], [])
    for index, (word, old) in enumerate(zip(words, baseline)):
        syllables = word.reading.split(" ")
        if comparison_key(old.text) in supplement:
            is_changed = experiment is not None and experiment[index].text != old.text
            (result.changed if is_changed else result.same).append(word)
        elif old.segment_ends and all(
                frequencies.get(segment, 0) >= COMMON_FREQUENCY
                for segment in _segments(old, word.reading)):
            result.interfering.append(word)
        elif len(syllables) == 3 and any(
                is_common(" ".join(syllables[:cut])) and is_common(" ".join(syllables[cut:]))
                for cut in (1, 2)):
            result.interfering.append(word)
        else:
            result.accepted.append(word)
    return result


# --- 命令列 -------------------------------------------------------------------


def check_loaded(baseline, experiment, probe):
    """libchewing 載不進字典時不報錯，實驗組就等於基準組，門檻 1 會空過。

    `baseline`／`experiment` 是探針和回歸集同一次執行的輸出，才證明得了那一次有載入。
    """
    if baseline.text == probe.text:
        raise EvaluationError(f"探針詞 {probe.text} 基準組就打得出來，換一個")
    if experiment.text != probe.text:
        raise EvaluationError(
            f"實驗組打不出探針詞 {probe.text}（得到 {experiment.text}），字典可能沒載入")


def evaluate(program, data_dir, cache, extra_dictionary=None, probe=None, out=print):
    rows, sentences = load_regression(cache)
    count = len(sentences)
    readings = [sentence.reading for sentence in sentences]
    if probe is not None:
        readings.append(probe.reading)  # 只驗字典有沒有載入，不計分
    with tempfile.TemporaryDirectory() as temporary:
        directory = pathlib.Path(temporary)
        # 先複製、再對副本算雜湊：原檔可能剛好在這時被重建，報告的必須是實際評測的那一份。
        for name, expected in DATA_SHA256.items():
            shutil.copyfile(data_dir / name, directory / name)
            check_sha256(directory / name, expected)
            out(f"{name}  {expected}")

        def run(dictionaries):
            engine = Engine(program, directory, dictionaries)
            results = engine.convert(readings)
            check_order(engine.convert, readings, results)
            sampled = check_fresh_context(lambda r: engine.convert(r, "fresh"), readings, results)
            return engine, results[:count], results[count:], sampled

        engine, baseline, old_probe, sampled = run(list(DATA_SHA256))
        wrong = [(s, c.text) for s, c in zip(sentences, baseline) if c.text != s.text]
        out(f"回歸集 {rows} 列，去重後 {count} 句")
        out(f"基準組答對 {count - len(wrong)} 句，答錯 {len(wrong)} 句")
        out(f"句序對照通過；新建 context 對照通過（{sampled} 句）")
        app = engine.convert(readings[:count], "app")
        differs = [s for s, a, b in zip(sentences, baseline, app) if a.text != b.text]
        out(f"與 bpmf_input() 第一候選不同：{len(differs)} 句")
        for sentence, actual in wrong:
            out(f"  答錯  {sentence.text}  →  {actual or '（沒有輸出）'}")
        if extra_dictionary is None:
            return True

        shutil.copyfile(extra_dictionary, directory / "extra.dat")
        check = fetch_sources.sha256_of(directory / "extra.dat")
        _, experiment, new_probe, _ = run([*DATA_SHA256, "extra.dat"])
        check_loaded(old_probe[0], new_probe[0], probe)
        broken = regressions(sentences, baseline, experiment)
        out(f"實驗組字典 {extra_dictionary}  {check}")
        out(f"變對 {len(improvements(sentences, baseline, experiment))} 句")
        out(f"門檻 1：{'不通過' if broken else '通過'}，變錯 {len(broken)} 句")
        for sentence, actual in broken:
            out(f"  變錯  {sentence.text}  →  {actual or '（沒有輸出）'}")
        return not broken


def main(argv=None):
    parser = argparse.ArgumentParser(description="善解補充字典的評測工具")
    parser.add_argument("--engine", required=True, help="build_eval_engine.sh 印出的路徑")
    parser.add_argument("--data-dir", required=True, type=pathlib.Path,
                        help="放 word.dat 與 tsi.dat 的目錄")
    parser.add_argument("--extra-dict", type=pathlib.Path, help="實驗組多掛的 .dat")
    parser.add_argument("--probe", metavar="詞|讀音", help="只有 --extra-dict 才有的詞")
    arguments = parser.parse_args(argv)
    if (arguments.extra_dict is None) != (arguments.probe is None):
        parser.error("--extra-dict 與 --probe 要一起給")
    try:
        cache = fetch_sources.cache_root() / fetch_sources.COMMIT
        # 用 is None 判斷：空字串（例如沒設值的 shell 變數）要當成格式不對，不是沒給。
        probe = (None if arguments.probe is None
                 else parse_sentences([f"|{arguments.probe}"], "--probe")[0])
        passed = evaluate(arguments.engine, arguments.data_dir, cache, arguments.extra_dict, probe)
    # UnicodeError：終端機編碼印不出中文，或讀音不是合法文字；沒接住會以 1 結束，和門檻不通過混在一起。
    except (EvaluationError, OSError, subprocess.SubprocessError, UnicodeError) as error:
        print(f"評測作廢：{error}", file=sys.stderr)
        return 2
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
