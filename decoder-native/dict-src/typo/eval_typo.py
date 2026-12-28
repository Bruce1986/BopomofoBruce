#!/usr/bin/env python3
"""量附近鍵預測（decoder-native/cmake/bpmf-native 的 typo.rs）。不進 APK。

拿正確的讀音隨機按錯一個鍵，看猜不猜得回來；也看沒打錯的會不會被改掉。測的就是出貨的那支程式，
經由它的 examples/typo_guess。「猜回來」指讀音完全相同。

用法：
  python3 eval_typo.py --guesser <typo_guess> --data-dir <放字典的目錄> \\
      --tsi-csv <libchewing>/data/dict/chewing/tsi.csv
回歸集含使用者回報的句子：這裡只印數字，不印句子。
"""

import argparse
import json
import math
import pathlib
import random
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "bopomola"))
import eval_bopomola as base  # noqa: E402
import fetch_sources  # noqa: E402

ROOT = HERE.parents[2]
LAYOUTS = tuple(ROOT / "keyboards/src/main/resources/keyboards" / f"zhuyin_4x10_{name}.json"
                for name in ("portrait", "landscape"))
DICTIONARIES = "word.dat,tsi.dat,bopomola.dat"
TONES = "ˇˋˊ˙"
ENDS = TONES + " "
# 2026-12-28 在 Flip 4 的 Google 注音輸入法上實測的第一、第二候選（見 docs 的計畫）。
GOOGLE = (("ㄍㄧㄣ ㄊㄧㄢ ", "今天"), ("ㄌㄠˋㄕ ", "老師"), ("ㄐㄧㄤ ㄊㄧㄢ ", "江天 今天"),
          ("ㄊㄧㄢ ㄐㄧˋ", "天際 天氣"))
THRESHOLDS = (0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, math.inf)
WORD_SAMPLE = 1500
TIMEOUT_SECONDS = 300


def zhuyin_rows(layout):
    """版面檔裡全是注音鍵的那幾排。"""
    rows = []
    for row in json.loads(layout.read_text("utf-8"))["rows"]:
        keys = [key["action"] for key in row]
        if all(key["type"] == "zhuyin" for key in keys):
            rows.append("".join(key["symbol"] for key in keys))
    return tuple(rows)


ROWS = zhuyin_rows(LAYOUTS[0])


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


def mistype(keys, rng):
    """隨機一個注音鍵按到相鄰的鍵。"""
    i = rng.choice([i for i, key in enumerate(keys) if neighbours(key)])
    return keys[:i] + rng.choice(neighbours(keys[i])) + keys[i + 1:]


def kind_of(key):
    """聲母、介音、韻母、聲調；同類的後打會蓋掉先打的。"""
    return "聲母" if "ㄅ" <= key <= "ㄙ" else "介音" if "ㄧ" <= key <= "ㄩ" else \
        "聲調" if key in TONES else "韻母" if "ㄚ" <= key <= "ㄦ" else None


def retypings(keys):
    """所有「按錯一鍵、不退格就補打」的按法，照打的就是對的：馬上補那一鍵、把整個音節重打一次，或打完音節才補
    （補的鍵旁邊有聲調時不算，那和聲調按錯分不出來）。"""
    found = set()
    start = 0
    for i, key in enumerate(keys):
        if key in ENDS:
            start = i + 1
            continue
        end = next(e for e in range(i, len(keys)) if keys[e] in ENDS)
        for wrong in neighbours(key):
            if kind_of(wrong) == kind_of(key):
                found.add(keys[:i] + wrong + keys[i:])
                found.add(keys[:i] + wrong + keys[i + 1:end] + keys[start:])
                if not set(neighbours(key)) & set(TONES):
                    found.add(keys[:i] + wrong + keys[i + 1:end] + key + keys[end:])
    return sorted(found)


def parse_guesses(output, count):
    """每行 (讀音, 分數差)；空行是沒有猜測。"""
    guesses = []
    for line in output.split("\n")[:-1]:
        reading, _, gain = line.partition("\t")
        guesses.append((reading, float(gain)) if line else (None, -math.inf))
    if len(guesses) != count:
        raise base.EvaluationError(f"送出 {count} 筆，只收到 {len(guesses)} 筆")
    return guesses


def guess_all(program, directory, typed):
    result = subprocess.run(
        [program, str(directory), DICTIONARIES], input="".join(k + "\n" for k in typed),
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8",
        timeout=TIMEOUT_SECONDS, check=True)
    return parse_guesses(result.stdout, len(typed)), result.stderr.strip()


def summarize(readings, clean, wrong):
    """{門檻: (沒打錯卻被改掉, 打錯救回第一)} 與救回前二的筆數。"""
    rows = {threshold: (sum(gain > threshold for _, gain in clean),
                        sum(gain > threshold and guess == reading
                            for reading, (guess, gain) in zip(readings, wrong)))
            for threshold in THRESHOLDS}
    # 門檻無限大＝只有照打的拼不成字才排第一。
    rows[math.inf] = (sum(gain == math.inf for _, gain in clean),
                      sum(gain == math.inf and guess == reading
                          for reading, (guess, gain) in zip(readings, wrong)))
    return rows, sum(guess == reading for reading, (guess, _) in zip(readings, wrong))


def report(name, readings, guess, rng, out):
    typed = [keys_of(reading) for reading in readings]
    readings, typed = zip(*((r, k) for r, k in zip(readings, typed) if any(map(neighbours, k))))
    count = len(readings)
    clean, clean_time = guess(typed)
    wrong, wrong_time = guess([mistype(keys, rng) for keys in typed])
    rows, second = summarize(readings, clean, wrong)
    out(f"## {name}：{count} 筆，平均 {sum(map(len, typed)) / count:.1f} 鍵；"
        f"打錯後救回前二 {second} ({second / count:.1%})")
    out(f"沒打錯 {clean_time}；打錯 {wrong_time}")
    out("門檻  沒打錯卻被改掉  打錯救回第一")
    for threshold, (changed, first) in rows.items():
        out(f"{threshold:>4}  {changed:>5} ({changed / count:6.1%})  {first:>5} ({first / count:6.1%})")
    out("沒打錯時最接近被改掉的分數差：" + "、".join(
        f"{gain:.1f}" for gain in sorted((g for _, g in clean), reverse=True)[:5]))
    # 使用者是一個音節一個音節看到候選的，中途也不該被改掉。
    halfway = [keys[:end] for keys in typed for end in range(1, len(keys)) if keys[end - 1] in ENDS]
    gains = sorted((gain for _, gain in guess(halfway)[0]), reverse=True)
    out(f"沒打錯、打到一半（{len(gains)} 處）被改掉：" + "、".join(
        f"門檻 {t} 有 {sum(g > t for g in gains)} 處" for t in THRESHOLDS if 12 <= t <= 20))


def report_retyped(name, readings, guess, rng, out):
    typed = []
    for reading in readings:
        ways = retypings(keys_of(reading))
        typed += rng.sample(ways, min(3, len(ways)))
    gains = [gain for _, gain in guess(typed)[0]]
    out(f"{name}，按錯後自己補打（{len(typed)} 筆）被改掉：" + "、".join(
        f"門檻 {t} 有 {sum(g > t for g in gains)} 筆" for t in THRESHOLDS if 12 <= t <= 20))


def main(argv=None):
    parser = argparse.ArgumentParser(description="量附近鍵預測")
    parser.add_argument("--guesser", required=True)
    parser.add_argument("--data-dir", required=True, type=pathlib.Path)
    parser.add_argument("--tsi-csv", required=True, type=pathlib.Path)
    parser.add_argument("--seed", type=int, default=20261228)
    arguments = parser.parse_args(argv)
    rng = random.Random(arguments.seed)
    for name, expected in base.DATA_SHA256.items():
        base.check_sha256(arguments.data_dir / name, expected)
    _, sentences = base.load_regression(fetch_sources.cache_root() / fetch_sources.COMMIT)
    frequencies = base.load_frequencies(arguments.tsi_csv)
    words = [w for w in frequencies if w[1].count(" ") == 1 and frequencies[w] > 0]
    sample = rng.choices(words, [frequencies[w] for w in words], k=WORD_SAMPLE)

    def guess(typed):
        return guess_all(arguments.guesser, arguments.data_dir, typed)

    report("回歸集整句", [s.reading for s in sentences], guess, rng, print)
    pairs = list(dict.fromkeys(r for _, r in sample))
    report("單獨的兩字詞（依詞頻抽）", pairs, guess, rng, print)
    report_retyped("整句", [s.reading for s in sentences], guess, rng, print)
    report_retyped("兩字詞", pairs, guess, rng, print)
    print("## Google 注音實測過的輸入")
    for (keys, expected), (reading, gain) in zip(GOOGLE, guess([k for k, _ in GOOGLE])[0]):
        print(f"{keys}  Google：{expected}  猜測：{reading}  分數差 {gain:.1f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
