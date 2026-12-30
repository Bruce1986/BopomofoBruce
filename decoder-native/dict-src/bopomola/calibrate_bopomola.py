#!/usr/bin/env python3
"""善解補充字典的名單、對照組、詞頻格點搜尋與正式評測（計畫 §7 第 3、4 步）。只在開發機手動跑。

用法（ENGINE 是 ../../scripts/build_eval_engine.sh 印出的路徑）：
  python3 calibrate_bopomola.py removed --libchewing <checkout> --engine ENGINE --data-dir <目錄>
  python3 calibrate_bopomola.py interfering ……
  python3 calibrate_bopomola.py controls    ……
  python3 calibrate_bopomola.py grid        ……
  python3 calibrate_bopomola.py gates       ……
`removed`、`interfering` 重寫同名的 .tsv；收詞範圍一變就要依序重跑這兩個，再跑
build_bopomola_dict.py。`gates` 評測進版控的 bopomola.dat，沒過就以 1 結束。其他只印報告。
`controls` 不套用移出名單（它要用那些詞來驗門檻 2）。`controls`、`gates` 的報告含回歸集的句子
（部分來自使用者回報），不要整份加進版控。
"""

import argparse
import collections
import concurrent.futures
import itertools
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile

import build_bopomola_dict as build
import eval_bopomola as evaluation
import fetch_sources
from eval_bopomola import EvaluationError, Sentence

CAPS = (100, 321, 1000, 7617)
GAMMAS = (0.5, 1, 2)
# 對照組與格點搜尋的起點；build.CALIBRATION 是搜尋之後選定的。
START = {**dict.fromkeys(("names", "it", "beauty", "meme"), (321, 1)), "slang": (7617, 0.5)}
GRID_WORKERS = 4
MAX_FREQUENCY = 9_999_999  # libchewing 的上限
MAX_DAT_BYTES = 1_000_000  # 門檻 3
# 視為同一字的兩組，兩個方向（owner 裁決）。
VARIANTS = {("台", "臺"), ("臺", "台"), ("週", "周"), ("周", "週")}
STORES = "eval/dev/names/stores.txt"

# all_words 是門檻 2 用的完整範圍；沒有移出詞時就是 words。
Outputs = collections.namedtuple("Outputs", "regression words sha256 size all_words",
                                 defaults=(None,))
Point = collections.namedtuple("Point", "pack cap gamma outputs broken stores changed")


def sentence_of(key):
    word, reading = key
    return Sentence(word, " ".join(reading))


def key_of(sentence):
    return sentence.text, tuple(sentence.reading.split())


def poison(sentence, replacements):
    """把句子裡第一個找得到的字換掉，回傳假詞（整句）；都找不到回傳 None。"""
    for old, new in replacements:
        if old in sentence.text:
            return sentence.text.replace(old, new, 1)
    return None


def unused_readings(readings, count):
    """回傳 `count` 個不含在任何 `readings` 裡的 3 音節讀音。"""
    haystack = "\n".join(f" {reading} " for reading in readings)
    # 要用內建字典有的音，否則 libchewing 會丟掉整個音節，假詞永遠打不出來。
    syllables = ("ㄌㄩㄢˊ", "ㄋㄨㄢˇ", "ㄙㄨㄥˇ", "ㄆㄧㄝˇ", "ㄍㄨㄤˇ")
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


def is_loaded(correct, total):
    """字典有沒有真的載入：裡面的店名至少一半打得出來（基準組不到一成）。"""
    return 2 * correct >= total > 0


def passes(point):
    return (not point.broken and is_loaded(*point.stores)
            and point.outputs.size <= MAX_DAT_BYTES)


class Bench:
    """固定的輸入（來源檔、評測集、基準組輸出），以及「給詞頻、跑出輸出」。"""

    def __init__(self, options, work, is_full=False):
        libchewing = options.libchewing.resolve()
        build.check_libchewing(libchewing)
        self.work = work
        self.program = options.engine
        for name, expected in evaluation.DATA_SHA256.items():
            shutil.copyfile(options.data_dir / name, work / name)
            evaluation.check_sha256(work / name, expected)
        self.tool = build.build_tool(libchewing)
        self.inputs = build.load(libchewing, None)
        self.tsi_frequencies = evaluation.load_frequencies(libchewing / build.TSI_CSV)
        cache = fetch_sources.cache_root() / fetch_sources.COMMIT
        _, self.sentences = evaluation.load_regression(cache)
        self.store_list = set(evaluation.parse_sentences(
            evaluation.read_verified(cache / STORES, fetch_sources.SOURCES[STORES]), STORES))
        self.baseline_regression = self.convert(None, self.sentences)
        self.use(self.inputs.kept)
        # 移出前的完整範圍。門檻 2 一律用它：只看留下的詞，就看不到移出的讀音後來變成什麼。
        self.all_words, self.all_baseline = self.words, self.baseline_words
        self.list_sha256 = {}  # 解析的那一份名單的雜湊
        if not is_full:
            kept, _ = build.remove(self.inputs.kept, self.inputs.dropped,
                                   build.read_list(build.REMOVED, self.inputs.kept, self.list_sha256))
            self.use(kept)
        self.check_context(None, Outputs(self.baseline_regression, self.baseline_words, None, 0,
                                         self.all_baseline))

    def use(self, kept):
        """換收詞範圍。"""
        self.inputs = self.inputs._replace(kept=kept)
        self.keys = sorted(kept, key=lambda key: key[::-1])
        self.words = [sentence_of(key) for key in self.keys]
        self.is_store = [word in self.store_list for word in self.words]
        self.baseline_words = self.convert(None, self.words)

    def engine(self, dictionary):
        """`dictionary` 是 work 裡的檔名；None 是基準組。"""
        names = [*evaluation.DATA_SHA256, *([dictionary] if dictionary else [])]
        return evaluation.Engine(self.program, self.work, names)

    def convert(self, dictionary, sentences):
        return self.engine(dictionary).convert([sentence.reading for sentence in sentences])

    def convert_all(self, dictionary, *batches):
        """同一個行程跑完幾批。字典載入失敗時不報錯，但其中一批看得出來，其他批就一定也看得出來。"""
        results = iter(self.convert(dictionary, list(itertools.chain(*batches))))
        return [tuple(itertools.islice(results, len(batch))) for batch in batches]

    def check_context(self, dictionary, outputs):
        """句序反轉、每句新建 context，都必須和共用 context 相同。回傳抽樣的句數。"""
        checked = 0
        batches = [(self.sentences, outputs.regression), (self.words, outputs.words)]
        if self.all_words is not self.words:  # 門檻 2 實際跑的那一批
            batches.append((self.all_words, outputs.all_words))
        for sentences, results in batches:
            engine = self.engine(dictionary)
            readings, results = [sentence.reading for sentence in sentences], list(results)
            evaluation.check_order(engine.convert, readings, results)
            checked += evaluation.check_fresh_context(
                lambda sample, engine=engine: engine.convert(sample, "fresh"), readings, results)
        return checked

    def make(self, frequencies, name="extra"):
        csv_path, dat_path = self.work / f"{name}.csv", self.work / f"{name}.dat"
        csv_path.write_text(build.csv_text(frequencies), encoding="utf-8")
        build.build_dat(self.tool, csv_path, dat_path, stderr=subprocess.DEVNULL)
        return dat_path

    def run(self, frequencies, name="extra"):
        return self.outputs_of(self.make(frequencies, name))

    def outputs_of(self, dat_path):
        """work 裡的字典跑出來的全部輸出，同一個行程。"""
        batches = [self.sentences, self.words]
        if self.all_words is not self.words:
            batches.append(self.all_words)
        regression, words, *rest = self.convert_all(dat_path.name, *batches)
        return Outputs(regression, words, fetch_sources.sha256_of(dat_path),
                       dat_path.stat().st_size, rest[0] if rest else words)

    def frequencies(self, calibration, interfering, is_ordered=True):
        return build.frequencies(self.inputs.kept, self.inputs.scores, self.inputs.tsi,
                                 calibration, interfering, is_ordered)[0]

    def route(self, word, old):
        """門檻 2 的例外不存在時，這個詞會走哪一條分流。"""
        def is_common(syllables):
            return (self.inputs.tsi.best_by_reading.get(tuple(syllables), 0)
                    >= evaluation.COMMON_FREQUENCY)
        # 順序和 evaluation.classify_collisions() 相同。
        rarest = min(self.tsi_frequencies.get(segment, 0)
                     for segment in evaluation._segments(old, word.reading))
        if rarest >= evaluation.COMMON_FREQUENCY:
            return "每段都常用"
        syllables = word.reading.split()
        if len(syllables) == 3 and any(is_common(syllables[:cut]) and is_common(syllables[cut:])
                                       for cut in (1, 2)):
            return "3 音節可拆"
        return "有一段不常用"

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

    def all_stores(self, conversions):
        """同上，但含已移出的店名：移出再多，門檻也不會變鬆。`conversions` 是 all_words 的。"""
        results = [new.text == word.text for word, new in zip(self.all_words, conversions)
                   if word in self.store_list]
        return sum(results), len(results)

    def changed_results(self, outputs):
        """門檻 2：基準輸出已等於某個補充詞（含已移出的），加了字典卻改變。"""
        experiment = outputs.all_words
        changed = set(evaluation.classify_collisions(self.all_words, self.all_baseline,
                                                     self.tsi_frequencies, experiment).changed)
        return [(word, old, new) for word, old, new
                in zip(self.all_words, self.all_baseline, experiment) if word in changed]

    def classify(self, experiment=None):
        return evaluation.classify_collisions(self.words, self.baseline_words,
                                              self.tsi_frequencies, experiment)


# --- 干擾名單 -----------------------------------------------------------------


def write_list(path, kept, keys):
    """寫成 build.read_list() 讀的格式。`kept` 是算名單時的收詞範圍。"""
    lines = [build.scope_line(kept), *(f"{word}\t{' '.join(reading)}" for word, reading in keys)]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_interfering(bench, path):
    words = bench.classify().interfering
    write_list(path, bench.inputs.kept, map(key_of, words))
    print(f"干擾常用詞串 {len(words)} 個 → {path}")


def check_interfering(bench, interfering):
    """檔頭只證明收詞範圍沒變，少一列看不出來，所以重算一次比對。"""
    expected = {key_of(word) for word in bench.classify().interfering}
    if interfering != expected:
        raise EvaluationError(f"干擾名單和重算的差 {len(interfering ^ expected)} 個詞，"
                              "先重跑 interfering")


def blame(old, new, reading, kept):
    """`new` 裡與 `old` 不同、而且是補充詞的段：是它們改掉了基準的結果。"""
    found, start = set(), 0
    for text, syllables in evaluation._segments(new, reading):
        key = text, tuple(syllables.split())
        if key in kept and old.text[start:start + len(text)] != text:
            found.add(key)
        start += len(text)
    return found


def write_removed(bench, path):
    """找出會改掉原本正確結果的補充詞（門檻 2），移出後再跑，直到一個都不剩。"""
    kept, removed = bench.inputs.kept, set()
    while True:
        bench.use({key: rows for key, rows in kept.items() if key not in removed})
        interfering = {key_of(word) for word in bench.classify().interfering}
        outputs = bench.run(bench.frequencies(build.CALIBRATION, interfering), "extra")
        if not is_loaded(*bench.stores(outputs.words)):
            # 沒載入時什麼都不會變，會把名單覆寫成空的。
            raise EvaluationError("補充字典沒有載入，不寫移出名單")
        # 句與句之間有殘留時，會把無辜的詞也移出，之後的評測看不出來。
        bench.check_context("extra.dat", outputs)
        changes = bench.changed_results(outputs)
        if not changes:
            break
        for word, old, new in changes:
            # 移出的是實驗組打出來的那個寫法；同讀音的另一個寫法留著。
            found = blame(old, new, word.reading, bench.inputs.kept)
            if not found:
                raise EvaluationError(f"找不到是哪個補充詞把 {old.text} 變成 {new.text}")
            removed |= found
    write_list(path, kept, sorted(removed, key=lambda key: key[::-1]))
    print(f"門檻 2 移出 {len(removed)} 個 → {path}")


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
    fakes = [Sentence("甲乙丙", reading) for reading in unused_readings(readings, 20)]
    dat_path = bench.make({key_of(s): MAX_FREQUENCY for s in fakes}, "unrelated")
    # 假詞和要比的兩批在同一個行程跑，才證明得了比的那一次有載入；沒載入時「輸出不變」什麼都沒證明。
    regression, words, probes = bench.convert_all(
        dat_path.name, bench.sentences, bench.words, fakes)
    require([c.text for c in probes] == [s.text for s in fakes], "正向對照：假詞自己打得出來")
    require(list(regression) == bench.baseline_regression and list(words) == bench.baseline_words,
            "正向對照：加了無關的字典，輸出和基準組逐句相同")


def variant_change(old, new):
    """`old` 變成 `new` 只差台臺、週周時回傳方向，例如「台→臺」；否則 None。

    刻意不用 comparison_key()：它是這道對照要驗的東西。
    """
    pairs = {(a, b) for a, b in zip(old, new) if a != b}
    if len(old) != len(new) or not pairs or not pairs <= VARIANTS:
        return None
    return "→".join(min(pairs))


def check_gate_two(bench, start, unordered, interfering):
    """基準打得對、實驗組改掉的詞，都要進門檻 2 的清單，而且不在進版控的干擾名單。"""
    changed = set(bench.classify(start.words).changed)
    routes = collections.Counter()
    for word, old, new in zip(bench.words, bench.baseline_words, start.words):
        direction = variant_change(old.text, word.text)
        if direction is None or old.text == new.text:
            continue
        if word not in changed or key_of(word) in interfering:
            raise EvaluationError(f"對照失敗：{word.text} 沒有進門檻 2")
        # 只有「字典只收一個字形」的詞才算例子；兩個字形都收的在下面另外對照。
        if (old.text, tuple(word.reading.split())) not in bench.keys:
            routes[direction, bench.route(word, old)] += 1
    for direction in map("→".join, sorted(VARIANTS)):
        require(any(found == direction for found, _ in routes), f"門檻 2 對照：有「{direction}」的例子")
    # 「3 音節可拆」在這份資料裡沒有例子，只有單元測試守著。
    require({route for _, route in routes} >= {"有一段不常用", "每段都常用"},
            "門檻 2 對照：「有一段不常用」「每段都常用」都有例子")
    for (direction, route), count in sorted(routes.items()):
        print(f"    {direction}、{route}：{count}")
    print(f"  門檻 2 清單共 {len(changed)} 個")

    # 兩個字形都收的詞，在同讀音排序之前也要進清單。
    changed = set(bench.classify(unordered.words).changed)
    both = [word for word, old, new in zip(bench.words, bench.baseline_words, unordered.words)
            if old.text == word.text and variant_change(old.text, new.text)]
    require(both and changed.issuperset(both),
            f"門檻 2 對照：排序前，兩個字形都收而被改掉的 {len(both)} 個詞都在清單裡")


def report_coverage(bench, interfering):
    """回歸集靜態碰得到哪些補充詞（讀音包含關係），沒碰到的詞包要寫明。"""
    covered = collections.defaultdict(set)
    hit = set()
    for key in bench.keys:
        needle = f" {' '.join(key[1])} "
        sentences = {s.text for s in bench.sentences if needle in f" {s.reading} "}
        if sentences:
            hit.add(key)
            covered[build.PACK_OF_LABEL[bench.inputs.kept[key][0].label]] |= sentences
    for pack in START:
        print(f"  回歸集碰得到 {pack} 的句子：{len(covered[pack])}")
    print(f"  合計 {len(set().union(*covered.values()))} 句、{len(hit)} 個補充詞，"
          f"其中 {len(hit & interfering)} 個在干擾名單")


def run_controls(bench, interfering):
    def run(*arguments):
        outputs = bench.run(*arguments)
        if not is_loaded(*bench.stores(outputs.words)):
            # 沒載入時輸出等於基準組，會印出「0 句」這種假結論。
            raise EvaluationError("對照失敗：補充字典沒有載入")
        return outputs

    check_poison(bench)
    check_unrelated_dictionary(bench)
    start = run(bench.frequencies(START, interfering), "start")
    unordered = run(bench.frequencies(START, interfering, is_ordered=False))
    check_gate_two(bench, start, unordered, interfering)
    print(f"  起始參數：新建 context 與句序對照通過（{bench.check_context('start.dat', start)} 句）")
    # 以下只記錄，不設門檻；都不套干擾名單的下限。
    report_coverage(bench, interfering)
    # 只換 CAP、不動 gamma，才量得到詞頻上限本身的影響。
    highest = {pack: (MAX_FREQUENCY, gamma) for pack, (_, gamma) in START.items()}
    broken = bench.broken(run(bench.frequencies(highest, frozenset())))
    print(f"  全部詞包拉到上限：門檻 1 變錯 {len(broken)} 句")
    for sentence, actual in broken:
        print(f"    {sentence.text}  →  {actual}")
    plain = run(bench.frequencies(START, frozenset()))
    for pack in START:
        outputs = run(bench.frequencies({**START, pack: highest[pack]}, frozenset()))
        count = sum(a.text != b.text for a, b in zip(plain.regression, outputs.regression))
        print(f"  只把 {pack} 拉到上限：回歸集 {count} 句輸出改變")
    collisions = bench.classify(start.words)
    for name in collisions._fields:
        print(f"  分流 {name}：{len(getattr(collisions, name))}")
    flipped = [new.text != old.text for word, old, new
               in zip(bench.words, bench.baseline_words, start.words) if key_of(word) in interfering]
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
        candidates.append((pack, cap, gamma, calibration,
                           bench.frequencies(calibration, interfering)))
    with concurrent.futures.ThreadPoolExecutor(GRID_WORKERS) as executor:
        results = list(executor.map(
            lambda numbered: bench.run(numbered[1][-1], f"grid{numbered[0]}"),
            enumerate(candidates)))
    check_hashes([(tuple(candidate[3].items()), outputs.sha256)
                  for candidate, outputs in zip(candidates, results)])
    print(f"基準組打得出的店名：{bench.all_stores(bench.all_baseline)}")
    dictionaries = {outputs.sha256: f"grid{i}.dat" for i, outputs in enumerate(results)}
    chosen = {}
    for pack in START:
        point = report_pack(pack, [
            Point(pack, cap, gamma, outputs, len(bench.broken(outputs)),
                  bench.all_stores(outputs.all_words), len(bench.changed(outputs)))
            for (name, cap, gamma, *_), outputs in zip(candidates, results) if name == pack])
        if point:
            chosen[point.outputs.sha256] = point.outputs
    # 每個格點都重跑一次太慢，只驗選中的；別的格點若有殘留，頂多是沒被選到。
    for sha256, outputs in chosen.items():
        count = bench.check_context(dictionaries[sha256], outputs)
        print(f"選中的 {sha256[:12]}：新建 context 與句序對照通過（{count} 句）")


def check_hashes(built):
    """參數不同而 .dat 相同，代表有參數沒用上，或詞頻沒寫進字典。`built` 是（五個詞包的參數, 雜湊）。"""
    parameters = {}
    for calibration, sha256 in built:
        if parameters.setdefault(sha256, calibration) != calibration:
            raise EvaluationError(
                f"參數不同的兩個格點建出相同的 .dat：{parameters[sha256]}、{calibration}")


def report_pack(pack, points):
    """印出一個詞包的格點，回傳選中的那一個；都沒通過時回傳 None。"""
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
        return None
    point, is_measured = chosen
    print(f"  選 CAP={point.cap} gamma={point.gamma}"
          f"（{'評測選出' if is_measured else '受影響句數並列，只是預設'}）")
    return point


# --- 正式評測（§5 啟用門檻）-----------------------------------------------------


def run_gates(bench, interfering):
    """評測進版控的 bopomola.dat。回傳四道門檻是不是都過。"""
    dat_path = build.HERE / "bopomola.dat"
    manifest = json.loads((build.HERE / "manifest.json").read_text(encoding="utf-8"))
    final_path = bench.work / "final.dat"
    shutil.copyfile(dat_path, final_path)
    for name, path in (("interfering", build.INTERFERING), ("removed", build.REMOVED)):
        if bench.list_sha256[path] != manifest[f"{name}_sha256"]:
            raise EvaluationError(f"{path.name} 和建字典時不同，先重建")
    outputs = bench.outputs_of(final_path)  # 評測的是副本，原檔可能剛好在這時被重建
    print(f"{dat_path.name}  {outputs.sha256}")
    print(f"新建 context 與句序對照通過（{bench.check_context('final.dat', outputs)} 句）")
    correct, total = bench.all_stores(outputs.all_words)
    before, _ = bench.all_stores(bench.all_baseline)
    missed = [f"{word.text}→{new.text}" for word, new in zip(bench.all_words, outputs.all_words)
              if word in bench.store_list and new.text != word.text]
    broken = bench.broken(outputs)
    changed = [f"{old.text}→{new.text}" for _, old, new in bench.changed_results(outputs)]
    gates = {
        f"門檻 0：雜湊等於 manifest，店名 {correct}/{total}（基準組 {before}）":
            outputs.sha256 == manifest["dat_sha256"] and is_loaded(correct, total),
        f"門檻 1：變錯 {len(broken)} 句": not broken,
        f"門檻 2：改掉原本正確結果的詞 {len(changed)} 個": not changed,
        f"門檻 3：{outputs.size} bytes": outputs.size <= MAX_DAT_BYTES,
    }
    for text, is_passed in gates.items():
        print(f"{'通過' if is_passed else '不通過'}  {text}")
    report_broken(bench, outputs, broken)
    print(f"  打不出來的店名：{'、'.join(missed)}")
    print(f"  門檻 2 的詞：{'、'.join(changed)}")
    report_details(bench, outputs, interfering)
    return all(gates.values())


def report_broken(bench, outputs, broken):
    """門檻 1 變錯的句子，和造成它的補充詞。"""
    sentences = {sentence for sentence, _ in broken}
    for sentence, old, new in zip(bench.sentences, bench.baseline_regression, outputs.regression):
        if sentence in sentences:
            words = sorted(word for word, _ in blame(old, new, sentence.reading, bench.inputs.kept))
            print(f"  變錯：{sentence.text} → {new.text}（補充詞：{'、'.join(words) or '找不到'}）")


def report_details(bench, outputs, interfering):
    """只報告、不設門檻的數字。"""
    for s, old, new in zip(bench.sentences, bench.baseline_regression, outputs.regression):
        if old.text != s.text and old.text != new.text:
            print(f"  基準答錯而輸出改變：{s.text}：{old.text} → {new.text}")
    collisions = bench.classify(outputs.words)
    print("  分流：" + "、".join(f"{name} {len(getattr(collisions, name))}"
                              for name in collisions._fields))
    rows = list(zip(bench.words, bench.baseline_words, outputs.words))
    key = evaluation.comparison_key
    gained = [key(w.text) for w, old, new in rows if key(old.text) != key(w.text) == key(new.text)]
    # 同一個詞可能有好幾個讀音，或兩個字形都收；基準用其中一個就打得出的，不是新的詞。
    known = {key(w.text) for w, old, _ in rows if key(old.text) == key(w.text)}
    print(f"  覆蓋增量：{len(gained)} 個（詞、讀音），"
          f"基準用哪個讀音都打不出的詞 {len(set(gained) - known)} 個（共 {len(rows)} 個）")
    shared = [old.text != new.text for w, old, new in rows
              if key_of(w)[1] in bench.inputs.tsi.best_by_reading]
    print(f"  與內建詞同讀音的詞翻動：{sum(shared)}/{len(shared)}")
    flipped = [old.text != new.text for w, old, new in rows if key_of(w) in interfering]
    print(f"  干擾常用詞串翻動：{sum(flipped)}/{len(flipped)}")
    by_length = collections.defaultdict(list)
    for w, old, new in rows:
        by_length[len(w.text)].append(old.text != new.text)
    for length, flips in sorted(by_length.items()):
        print(f"  {length} 音節翻動：{sum(flips)}/{len(flips)}")


def main(arguments=None):
    parser = argparse.ArgumentParser(description="善解補充字典的名單、對照組、格點搜尋與正式評測")
    parser.add_argument("action", choices=("removed", "interfering", "controls", "grid", "gates"))
    parser.add_argument("--libchewing", required=True, type=pathlib.Path)
    parser.add_argument("--engine", required=True)
    parser.add_argument("--data-dir", required=True, type=pathlib.Path)
    options = parser.parse_args(arguments)
    try:
        with tempfile.TemporaryDirectory() as work:
            is_full = options.action in ("removed", "controls")
            bench = Bench(options, pathlib.Path(work), is_full)
            if options.action == "removed":
                write_removed(bench, build.REMOVED)
            elif options.action == "interfering":
                write_interfering(bench, build.INTERFERING)
            elif options.action == "controls":
                run_controls(bench, {key_of(word) for word in bench.classify().interfering})
            else:
                interfering = build.read_list(build.INTERFERING, bench.inputs.kept,
                                              bench.list_sha256)
                check_interfering(bench, interfering)
                if options.action == "grid":
                    run_grid(bench, interfering)
                elif not run_gates(bench, interfering):
                    return 1
    except (EvaluationError, build.BuildError, OSError, subprocess.SubprocessError) as error:
        print(f"停止：{error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
