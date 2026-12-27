#!/usr/bin/env python3
"""附近鍵預測的主機端原型（docs/IMPROVEMENT_PLAN-20261228-0330-zhuyin-typo.md）。不進 APK。

假設最多按錯一鍵、按到上下左右相鄰的鍵。把每個可能的原鍵換回去，丟掉拼不成音節的，剩下的
交給 libchewing 轉整句，再比較各句斷詞的詞頻分數。猜的比照打的高出門檻就排第一，否則排第二。

用法：
  python3 typo_prototype.py --engine <eval_engine> --data-dir <word.dat 與 tsi.dat 的目錄> \\
      --tsi-csv <libchewing>/data/dict/chewing/tsi.csv
回歸集含使用者回報的句子：這裡只印數字，不印句子。
"""

import argparse
import math
import pathlib
import random
import re
import sys
import tempfile
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "bopomola"))
import eval_bopomola as base  # noqa: E402
import fetch_sources  # noqa: E402

ROWS = ("ㄅㄉˇˋㄓˊ˙ㄚㄞㄢ", "ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ", "ㄇㄋㄎㄑㄕㄘㄨㄜㄠㄤ", "ㄈㄌㄏㄒㄖㄙㄩㄝㄡㄥ")
TONES = "ˇˋˊ˙"
SYLLABLE = re.compile("([ㄅ-ㄙ]?[ㄧㄨㄩ]?[ㄚ-ㄦ]?)([ˇˋˊ˙ ])")
# 2026-12-28 在 Flip 4 的 Google 注音輸入法上實測的第一、第二候選（見 docs 的計畫）。
GOOGLE = (("ㄍㄧㄣ ㄊㄧㄢ ", "今天"), ("ㄌㄠˋㄕ ", "老師"), ("ㄐㄧㄤ ㄊㄧㄢ ", "江天 今天"),
          ("ㄊㄧㄢ ㄐㄧˋ", "天際 天氣"))
THRESHOLDS = (0, 2, 4, 6, 8, 10, 12, 15, math.inf)
WORD_SAMPLE = 1500


def neighbours(key):
    """上下左右相鄰的注音鍵；空白、控制鍵與 ㄦ（在最下排）不算。"""
    for r, row in enumerate(ROWS):
        c = row.find(key)
        if c >= 0:
            return [ROWS[y][x] for y, x in ((r - 1, c), (r + 1, c), (r, c - 1), (r, c + 1))
                    if 0 <= y < len(ROWS) and 0 <= x < len(row)]
    return []


def keys_of(reading):
    """讀音 → 實際按的鍵；一聲按空白。"""
    return "".join(s if s[-1] in TONES else s + " " for s in reading.split(" "))


def reading_of(keys, valid):
    """按的鍵 → 讀音；拼不成有字的音節就回 None。"""
    syllables, end = [], 0
    while end < len(keys):
        match = SYLLABLE.match(keys, end)
        syllable = match and "".join(match.groups()).strip()
        if not syllable or syllable not in valid:
            return None
        syllables.append(syllable)
        end = match.end()
    return " ".join(syllables)


def corrections(keys, valid):
    """只換一鍵就能得到的其他讀音。"""
    found = {}
    for i, key in enumerate(keys):
        for other in neighbours(key):
            reading = reading_of(keys[:i] + other + keys[i + 1:], valid)
            if reading is not None:
                found[reading] = None
    return list(found)


class Scorer:
    """各斷詞的詞頻機率相乘（取對數）。沒有詞頻的詞當作出現半次。"""

    def __init__(self, frequencies):
        self.frequencies = frequencies
        self.total = math.log(sum(frequencies.values()))

    def score(self, reading, conversion):
        syllables = reading.split(" ")
        if len(conversion.text) != len(syllables):
            return -math.inf
        result, start = 0.0, 0
        for end in conversion.segment_ends:
            word = conversion.text[start:end], " ".join(syllables[start:end])
            result += math.log(self.frequencies.get(word, 0) or 0.5) - self.total
            start = end
        return result


class Predictor:
    def __init__(self, engine, scorer, valid):
        self.engine, self.scorer, self.valid = engine, scorer, valid
        self.cache, self.seconds, self.converted = {}, 0.0, 0

    def convert(self, readings):
        todo = [r for r in dict.fromkeys(readings) if r not in self.cache]
        if todo:
            start = time.perf_counter()
            results = self.engine.convert(todo)
            self.seconds += time.perf_counter() - start
            self.converted += len(todo)
            self.cache.update(zip(todo, results))

    def predict_all(self, typed):
        """每個輸入回傳 (照打的句子或 None, 最好的猜測或 None, 分數差, 候選讀音數)。"""
        options = [corrections(keys, self.valid) for keys in typed]
        originals = [reading_of(keys, self.valid) for keys in typed]
        self.convert([r for rs in options for r in rs] + [r for r in originals if r])

        def rated(reading):
            conversion = self.cache[reading]
            return self.scorer.score(reading, conversion), conversion.text

        for original, readings in zip(originals, options):
            own = rated(original) if original else (-math.inf, None)
            best = max(map(rated, readings), default=(-math.inf, None))
            if best[0] == -math.inf:
                best = -math.inf, None
            gain = math.inf if own[0] == -math.inf else best[0] - own[0]
            yield own[1], best[1], gain, len(readings)


def ranked(own, guess, gain, threshold):
    """候選順序。照打的沒有結果時，猜的一定第一。"""
    order = [guess, own] if gain > threshold else [own, guess]
    return [text for text in order if text]


def mistype(keys, rng):
    """隨機一個注音鍵按到相鄰的鍵。"""
    i = rng.choice([i for i, key in enumerate(keys) if neighbours(key)])
    return keys[:i] + rng.choice(neighbours(keys[i])) + keys[i + 1:]


def report(name, readings, predictor, rng, out):
    clean = [keys_of(r) for r in readings if reading_of(keys_of(r), predictor.valid) == r]
    clean = [keys for keys in clean if any(map(neighbours, keys))]
    wrong = [mistype(keys, rng) for keys in clean]
    good = list(predictor.predict_all(clean))
    bad = list(predictor.predict_all(wrong))
    count = len(clean)
    if not count:
        raise base.EvaluationError(f"{name} 沒有可用的讀音")
    target = [own for own, *_ in good]
    options = sorted(n for *_, n in good)
    out(f"## {name}：{count} 筆（略過 {len(readings) - count} 筆），平均 "
        f"{sum(map(len, clean)) / count:.1f} 鍵；每筆要多轉 {sum(options) / count:.0f} 種讀音"
        f"（中位 {options[count // 2]}、最多 {options[-1]}）")
    same = sum(own == t for (own, *_), t in zip(bad, target))
    broken = sum(own is None for own, *_ in bad)
    out(f"打錯一鍵：{broken} 筆照打的拼不成音節，{same} 筆照打就已經正確")
    out("門檻  沒打錯卻被改掉  打錯救回第一  打錯救回前二")
    for threshold in THRESHOLDS:
        changed = sum(ranked(*g[:3], threshold)[0] != t for g, t in zip(good, target))
        orders = [ranked(*b[:3], threshold) for b in bad]
        first = sum(o[:1] == [t] for o, t in zip(orders, target))
        second = sum(t in o for o, t in zip(orders, target))
        out(f"{threshold:>4}  {changed:>5} ({changed / count:6.1%})  "
            f"{first:>5} ({first / count:6.1%})  {second:>5} ({second / count:6.1%})")


def main(argv=None):
    parser = argparse.ArgumentParser(description="附近鍵預測的主機端原型")
    parser.add_argument("--engine", required=True)
    parser.add_argument("--data-dir", required=True, type=pathlib.Path)
    parser.add_argument("--tsi-csv", required=True, type=pathlib.Path)
    parser.add_argument("--seed", type=int, default=20261228)
    arguments = parser.parse_args(argv)
    rng = random.Random(arguments.seed)
    frequencies = base.load_frequencies(arguments.tsi_csv)
    valid = {reading for word, reading in frequencies
             if " " not in reading and not "ㄅ" <= word <= "ㄩ" and word not in TONES}
    _, sentences = base.load_regression(fetch_sources.cache_root() / fetch_sources.COMMIT)
    words = [w for w in frequencies if w[1].count(" ") == 1 and frequencies[w] > 0]
    sample = rng.choices(words, [frequencies[w] for w in words], k=WORD_SAMPLE)
    for name, expected in base.DATA_SHA256.items():
        base.check_sha256(arguments.data_dir / name, expected)
    with tempfile.TemporaryDirectory() as directory:
        for name in base.DATA_SHA256:
            (pathlib.Path(directory) / name).write_bytes((arguments.data_dir / name).read_bytes())
        engine = base.Engine(arguments.engine, directory, list(base.DATA_SHA256))
        predictor = Predictor(engine, Scorer(frequencies), valid)
        report("回歸集整句", [s.reading for s in sentences], predictor, rng, print)
        report("單獨的兩字詞（依詞頻抽）", list(dict.fromkeys(r for _, r in sample)),
               predictor, rng, print)
        print("## Google 注音實測過的輸入（門檻 12）")
        for (keys, expected), result in zip(
                GOOGLE, list(predictor.predict_all([k for k, _ in GOOGLE]))):
            print(f"{keys}  Google：{expected}  原型：{' '.join(ranked(*result[:3], 12))}"
                  f"  分數差 {result[2]:.1f}")
    print(f"轉換 {predictor.converted} 次，每次 "
          f"{predictor.seconds / predictor.converted * 1000:.3f} ms（這台 Mac）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
