#!/usr/bin/env python3
"""善解補充字典的干擾名單、對照組與詞頻格點搜尋（計畫 §7 第 3 步）。只在開發機手動跑。

用法（ENGINE 是 ../../scripts/build_eval_engine.sh 印出的路徑）：
  python3 calibrate_bopomola.py interfering --libchewing <checkout> --engine ENGINE --data-dir <目錄>
  python3 calibrate_bopomola.py controls    ……
  python3 calibrate_bopomola.py grid        ……
`interfering` 重寫 interfering.tsv；另外兩個只印報告。`controls` 的報告含回歸集的句子
（部分是使用者回報的），不要加進版控。
"""

import argparse
import collections
import concurrent.futures
import itertools
import pathlib
import shutil
import subprocess
import sys
import tempfile

import build_bopomola_dict as build
import eval_bopomola as evaluation
import fetch_sources
from eval_bopomola import EvaluationError, Sentence, comparison_key

CAPS = (100, 321, 1000, 7617)
GAMMAS = (0.5, 1, 2)
# 對照組與格點搜尋的起點；build.CALIBRATION 是搜尋之後選定的。
START = {**dict.fromkeys(("names", "it", "beauty", "meme"), (321, 1)), "slang": (7617, 0.5)}
GRID_WORKERS = 4
MAX_FREQUENCY = 9_999_999  # libchewing 的上限
MAX_DAT_BYTES = 1_000_000  # 門檻 3
STORES = "eval/dev/names/stores.txt"

Outputs = collections.namedtuple("Outputs", "regression words sha256 size")
Point = collections.namedtuple("Point", "pack cap gamma outputs broken stores changed")


def sentence_of(key):
    word, reading = key
    return Sentence(word, " ".join(reading))


def poison(sentence, replacements):
    """把句子裡第一個找得到的字換掉，回傳假詞（整句）；都找不到回傳 None。"""
    for old, new in replacements:
        if old in sentence.text:
            return sentence.text.replace(old, new, 1)
    return None


def unused_readings(readings, count):
    """回傳 `count` 個不含在任何 `readings` 裡的 3 音節讀音。"""
    haystack = "\n".join(f" {reading} " for reading in readings)
    syllables = ("ㄅㄧㄤˋ", "ㄆㄧㄚˋ", "ㄋㄩㄣˊ", "ㄉㄧㄤˇ", "ㄌㄩㄢˊ")
    found = [reading for reading in map(" ".join, itertools.product(syllables, repeat=3))
             if f" {reading} " not in haystack]
    if len(found) < count:
        raise EvaluationError("找不到夠多沒用過的讀音")
    return found[:count]


def choose(points):
    """在過門檻的格點裡選。回傳（格點, 是不是評測選出來的）；沒有格點通過回傳 None。

    選受影響句數最少的；一樣時選 CAP 最低、再選 gamma 最接近 1 的。受影響句數有並列時，
    選出來的只是預設，不能說是評測選的。
    """
    passing = [point for point in points if passes(point)]
    if not passing:
        return None
    best = min(passing, key=lambda p: (p.changed, p.cap, abs(p.gamma - 1), p.gamma))
    tied = sum(point.changed == best.changed for point in passing)
    return best, len(passing) > 1 and tied == 1


def passes(point):
    correct, total = point.stores
    return not point.broken and 2 * correct >= total and point.outputs.size <= MAX_DAT_BYTES


class Bench:
    """固定的輸入（來源檔、評測集、基準組輸出），以及「給詞頻、跑出輸出」。"""

    def __init__(self, options, work):
        libchewing = options.libchewing.resolve()
        build.check_libchewing(libchewing)
        self.work = work
        self.program = options.engine
        for name, expected in evaluation.DATA_SHA256.items():
            evaluation.check_sha256(options.data_dir / name, expected)
            shutil.copyfile(options.data_dir / name, work / name)
        self.tool = build.build_tool(libchewing)
        self.inputs = build.load(libchewing)
        self.tsi_frequencies = evaluation.load_frequencies(libchewing / build.TSI_CSV)
        self.keys = sorted(self.inputs.kept, key=lambda key: key[::-1])
        self.words = [sentence_of(key) for key in self.keys]
        cache = fetch_sources.cache_root() / fetch_sources.COMMIT
        _, self.sentences = evaluation.load_regression(cache)
        evaluation.check_sha256(cache / STORES, fetch_sources.SOURCES[STORES])
        with open(cache / STORES, encoding="utf-8") as stream:
            stores = set(evaluation.parse_sentences(stream, STORES))
        self.is_store = [word in stores for word in self.words]
        self.baseline_regression = self.convert(None, self.sentences)
        self.baseline_words = self.convert(None, self.words)

    def convert(self, dictionary, sentences):
        """`dictionary` 是 work 裡的檔名；None 是基準組。"""
        names = [*evaluation.DATA_SHA256, *([dictionary] if dictionary else [])]
        engine = evaluation.Engine(self.program, self.work, names)
        return engine.convert([sentence.reading for sentence in sentences])

    def make(self, frequencies, name="extra"):
        csv_path, dat_path = self.work / f"{name}.csv", self.work / f"{name}.dat"
        csv_path.write_text(build.csv_text(frequencies), encoding="utf-8")
        build.build_dat(self.tool, csv_path, dat_path, stderr=subprocess.DEVNULL)
        return dat_path

    def run(self, frequencies, name="extra"):
        dat_path = self.make(frequencies, name)
        return Outputs(tuple(self.convert(dat_path.name, self.sentences)),
                       tuple(self.convert(dat_path.name, self.words)),
                       fetch_sources.sha256_of(dat_path), dat_path.stat().st_size)

    def frequencies(self, calibration, interfering):
        return build.frequencies(self.inputs.kept, self.inputs.scores, self.inputs.tsi,
                                 calibration, interfering)[0]

    def broken(self, outputs):
        return evaluation.regressions(self.sentences, self.baseline_regression, outputs.regression)

    def changed(self, outputs):
        return [sentence for sentence, old, new
                in zip(self.sentences, self.baseline_regression, outputs.regression)
                if old.text != new.text]

    def stores(self, conversions):
        """（輸出正確的店名數, 補充字典裡的店名數）。"""
        results = [new.text == word.text for is_store, word, new
                   in zip(self.is_store, self.words, conversions) if is_store]
        return sum(results), len(results)

    def classify(self, experiment=None):
        return evaluation.classify_collisions(self.words, self.baseline_words,
                                              self.tsi_frequencies, experiment)


# --- 干擾名單 -----------------------------------------------------------------


def write_interfering(bench, path):
    words = bench.classify().interfering
    path.write_text("".join(f"{word.text}\t{word.reading}\n" for word in words), encoding="utf-8")
    print(f"干擾常用詞串 {len(words)} 個 → {path}")


# --- 對照組（§5「驗證要能失敗」）------------------------------------------------


def require(condition, message):
    if not condition:
        raise EvaluationError(f"對照失敗：{message}")
    print(f"  通過：{message}")


def check_poison(bench):
    """門檻 1 必須抓到假詞，包括只差台／臺、只差週／周的。"""
    correct = [s for s, old in zip(bench.sentences, bench.baseline_regression) if old.text == s.text]
    kinds = {
        "字形不同": [("的", "得"), ("在", "再"), ("我", "窩")],
        "只差台／臺": [("台", "臺"), ("臺", "台")],
        "只差週／周": [("週", "周"), ("周", "週")],
    }
    for kind, replacements in kinds.items():
        candidates = [(s, poison(s, replacements)) for s in correct]
        candidates = [(s, fake) for s, fake in candidates if fake][:3]
        require(candidates, f"毒藥字典（{kind}）：找得到基準答對的句子")
        # 11 音節以內才放得進一個詞。
        fakes = {(fake, tuple(s.reading.split())): MAX_FREQUENCY
                 for s, fake in candidates if len(fake) <= 11}
        require(fakes, f"毒藥字典（{kind}）：至少一個假詞放得進字典")
        broken = {s.text for s, _ in bench.broken(bench.run(fakes))}
        missed = [s.text for s, fake in candidates if len(fake) <= 11 and s.text not in broken]
        require(not missed, f"毒藥字典（{kind}）：{len(fakes)} 個假詞都讓門檻 1 變紅")


def check_unrelated_dictionary(bench):
    """多掛一份讀音都用不到的字典，輸出不可以改變。"""
    readings = [s.reading for s in [*bench.sentences, *bench.words]]
    fakes = {("甲乙丙", tuple(reading.split())): MAX_FREQUENCY
             for reading in unused_readings(readings, 20)}
    outputs = bench.run(fakes)
    require(list(outputs.regression) == bench.baseline_regression
            and list(outputs.words) == bench.baseline_words,
            "正向對照：加了無關的字典，輸出和基準組逐句相同")


def check_gate_two(bench, start):
    """只差台臺、週周而被改掉的詞，都要出現在門檻 2 的清單，而且不在干擾名單。"""
    collisions = bench.classify(start.words)
    changed, interfering = set(collisions.changed), set(collisions.interfering)
    routes = collections.Counter()
    for word, old, new in zip(bench.words, bench.baseline_words, start.words):
        if (old.text == word.text or old.text == new.text
                or comparison_key(old.text) != comparison_key(word.text)):
            continue
        if word not in changed or word in interfering:
            raise EvaluationError(f"對照失敗：{word.text} 沒有進門檻 2")
        pair = next(f"{a}→{b}" for a, b in zip(old.text, new.text) if a != b)
        frequencies = [bench.tsi_frequencies.get(segment, 0)
                       for segment in evaluation._segments(old, word.reading)]
        is_common = min(frequencies) >= evaluation.COMMON_FREQUENCY
        routes[pair, "每段都常用" if is_common else "有一段不常用"] += 1
    require(routes, f"門檻 2 對照：{sum(routes.values())} 個只差字形的詞都在清單裡")
    for (pair, route), count in sorted(routes.items()):
        print(f"    {pair}、{route}：{count}")
    print(f"  門檻 2 清單共 {len(changed)} 個")


def run_controls(bench, interfering):
    check_poison(bench)
    check_unrelated_dictionary(bench)
    start = bench.run(bench.frequencies(START, interfering))
    check_gate_two(bench, start)
    # 以下只記錄，不設門檻；都不套干擾名單的下限。
    everything = dict.fromkeys(START, (MAX_FREQUENCY, 1))
    broken = bench.broken(bench.run(bench.frequencies(everything, frozenset())))
    print(f"  全部詞包拉到上限：門檻 1 變錯 {len(broken)} 句")
    plain = bench.run(bench.frequencies(START, frozenset()))
    for pack in START:
        outputs = bench.run(bench.frequencies(
            {**START, pack: (MAX_FREQUENCY, 1)}, frozenset()))
        count = sum(a.text != b.text for a, b in zip(plain.regression, outputs.regression))
        print(f"  只把 {pack} 拉到上限：回歸集 {count} 句輸出改變")
    for name in ("same", "changed", "interfering", "accepted"):
        print(f"  分流 {name}：{len(getattr(bench.classify(start.words), name))}")
    flipped = [new.text != old.text for word, old, new
               in zip(bench.words, bench.baseline_words, start.words)
               if (word.text, tuple(word.reading.split())) in interfering]
    print(f"  干擾名單裡，詞頻 1 之下仍翻動：{sum(flipped)}/{len(flipped)}")


# --- 格點搜尋（§4）-------------------------------------------------------------


def run_grid(bench, interfering):
    candidates = []
    for pack, cap, gamma in itertools.product(START, CAPS, GAMMAS):
        calibration = {**START, pack: (cap, gamma)}
        try:
            build.check_levels(bench.inputs.scores, calibration)
        except build.BuildError:
            continue
        candidates.append((pack, cap, gamma, bench.frequencies(calibration, interfering)))
    with concurrent.futures.ThreadPoolExecutor(GRID_WORKERS) as executor:
        results = list(executor.map(
            lambda numbered: bench.run(numbered[1][-1], f"grid{numbered[0]}"),
            enumerate(candidates)))
    check_hashes([(build.csv_text(candidate[-1]), outputs.sha256)
                  for candidate, outputs in zip(candidates, results)])
    print(f"基準組打得出的店名：{bench.stores(bench.baseline_words)}")
    for pack in START:
        report_pack(pack, [
            Point(pack, cap, gamma, outputs, len(bench.broken(outputs)),
                  bench.stores(outputs.words), len(bench.changed(outputs)))
            for (name, cap, gamma, _), outputs in zip(candidates, results) if name == pack])


def check_hashes(built):
    """CSV 不同而 .dat 相同，代表詞頻沒寫進字典。"""
    texts = {}
    for text, sha256 in built:
        if texts.setdefault(sha256, text) != text:
            raise EvaluationError("詞頻不同的兩個格點建出相同的 .dat")


def report_pack(pack, points):
    kinds = len({point.outputs.regression for point in points})
    print(f"{pack}：{len(points)} 個格點通過自檢，回歸集輸出有 {kinds} 種")
    reference = points[0].outputs if points else None
    for point in points:
        words = sum(a.text != b.text for a, b in zip(reference.words, point.outputs.words))
        print(f"  CAP={point.cap} gamma={point.gamma}：變錯 {point.broken}、受影響 {point.changed}、"
              f"店名 {point.stores[0]}/{point.stores[1]}、{point.outputs.size} bytes、"
              f"逐詞輸出與第一個格點差 {words}、{point.outputs.sha256[:12]}")
    chosen = choose(points)
    if chosen is None:
        print("  沒有格點通過，要回頭檢查過濾規則")
        return
    point, is_measured = chosen
    print(f"  選 CAP={point.cap} gamma={point.gamma}"
          f"（{'評測選出' if is_measured else '受影響句數並列，只是預設'}）")


def main(arguments=None):
    parser = argparse.ArgumentParser(description="善解補充字典的干擾名單、對照組與格點搜尋")
    parser.add_argument("action", choices=("interfering", "controls", "grid"))
    parser.add_argument("--libchewing", required=True, type=pathlib.Path)
    parser.add_argument("--engine", required=True)
    parser.add_argument("--data-dir", required=True, type=pathlib.Path)
    options = parser.parse_args(arguments)
    try:
        with tempfile.TemporaryDirectory() as work:
            bench = Bench(options, pathlib.Path(work))
            if options.action == "interfering":
                write_interfering(bench, build.INTERFERING)
            else:
                interfering = build.read_interfering(build.INTERFERING, bench.inputs.kept)
                {"controls": run_controls, "grid": run_grid}[options.action](bench, interfering)
    except (EvaluationError, build.BuildError, OSError, subprocess.SubprocessError) as error:
        print(f"停止：{error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
