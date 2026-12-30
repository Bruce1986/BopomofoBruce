#!/usr/bin/env python3
"""把善解（BopoMola）的詞庫轉成 libchewing 的補充字典。只在開發者手動重建時跑。

規則見 docs/IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md §3、§4。先跑過
fetch_sources.py；這支不連網（cargo 缺套件時除外，版本由 libchewing 的 Cargo.lock 鎖定）。

用法：python3 build_bopomola_dict.py --libchewing <checkout，含 data 子模組>
產物：同目錄的 bopomola.csv、bopomola.dat、manifest.json。
"""

import argparse
import collections
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import unicodedata

import fetch_sources
from eval_bopomola import EvaluationError, read_verified

HERE = pathlib.Path(__file__).resolve().parent
REPOSITORY = HERE.parents[2]
# 兩份名單都由 calibrate_bopomola.py 產生。
INTERFERING = HERE / "interfering.tsv"
REMOVED = HERE / "removed.tsv"  # 會把原本打得對的結果改掉的詞（§5 門檻 2）
TSI_CSV = "data/dict/chewing/tsi.csv"
TSI_SHA256 = "c889a1ac3ae1901b3f8f62748bc41b958f010bf995f7f88dbaf9e3494f341428"
CALIBRATION_VERSION = "1"

NAMES = "data/lexicon/names-add.tsv"
OVERLAY = "data/lexicon/overlay-add.tsv"
MEME_CLASSES = "data/packs/meme-sources.tsv"
# 每個檔收哪些標籤；沒列到的標籤一律不收。
ALLOWED_LABELS = {
    NAMES: {"names", "creator", "store"},
    OVERLAY: {"slang"},
    "data/packs/it-add.tsv": {"it"},
    "data/packs/beauty-add.tsv": {"beauty"},
    "data/packs/meme-add.tsv": {"meme"},
}
FORBIDDEN_LABEL = "萌典補詞"  # CC BY-ND，不准改作
PACK_OF_LABEL = {"names": "names", "creator": "names", "store": "names",
                 "it": "it", "slang": "slang", "beauty": "beauty", "meme": "meme"}
# pack -> (CAP, gamma)。calibrate_bopomola.py grid 選的；各格點在回歸集上並列，所以是
# 「通過自檢的最低 CAP」這個預設，不是評測分出高下的結果。
CALIBRATION = {"names": (321, 1), "it": (100, 1), "beauty": (100, 1), "meme": (100, 0.5),
               "slang": (7617, 0.5)}
COMMON_FREQUENCY = 7617  # tsi.csv 詞頻的第 99 百分位

# 沒擋到任何列的規則也要出現在 manifest（寫 0）。
RULES = (f"標籤不收：{FORBIDDEN_LABEL}", "標籤不收：其他", "讀音無法解析", "音節數不等於字數", "迷因標為 offensive",
         "tsi.csv 已有的詞", "含非漢字", "同詞同讀音重複", "碰撞過濾（2 音節）",
         "門檻 2 移出")

SYLLABLE = re.compile("(?=[ㄅ-ㄩ])[ㄅ-ㄙ]?[ㄧㄨㄩ]?[ㄚ-ㄦ]?[ˊˇˋ˙]?")


class BuildError(Exception):
    """輸入不符預期；不產出任何檔案。"""


# frequencies() 會數的調整。
ADJUSTMENTS = ("與內建詞同讀音", "壓低到內建詞的詞頻", "干擾常用詞串，設為 1", "同讀音排序，減 1",
               "同讀音，已是 1 減不下去")

Row = collections.namedtuple("Row", "word reading score label")
Tsi = collections.namedtuple("Tsi", "words best_by_reading common_syllables")
Inputs = collections.namedtuple("Inputs", "tsi kept dropped scores")


def parse_rows(lines, name):
    rows = []
    for number, line in enumerate(lines, 1):
        fields = line.rstrip("\n").split("\t")
        if len(fields) != 4:
            raise BuildError(f"{name}:{number} 不是 4 欄")
        reading, word, score, label = fields
        rows.append(Row(word, tuple(reading.split("-")), float(score), label))
    return rows


def parse_offensive(lines):
    header, *rows = [line.rstrip("\n").split("\t") for line in lines]
    word, kind = header.index("word"), header.index("class")
    return {row[word] for row in rows if row[kind] == "offensive"}


def parse_tsi(lines):
    words, best, common = set(), {}, set()
    for line in lines:
        if line.startswith("#") or not line.strip():
            continue
        word, frequency, reading = line.rstrip("\n").split(",")[:3]
        # 讀音後面可能有「# 註解」。
        reading, frequency = tuple(reading.split("#")[0].split()), int(frequency)
        words.add(word)
        best[reading] = max(best.get(reading, 0), frequency)
        if len(reading) == 1 and frequency >= COMMON_FREQUENCY:
            common.add(reading[0])
    return Tsi(words, best, common)


def is_han(word):
    return all(unicodedata.name(c, "").startswith("CJK UNIFIED IDEOGRAPH") or c == "〇"
               for c in word)


def collides(reading, tsi):
    """§3 第 3.6 條：2 音節詞的讀音能由 tsi.csv 的常用詞或常用單字拼出。"""
    return len(reading) == 2 and (tsi.best_by_reading.get(reading, 0) >= COMMON_FREQUENCY
                                  or all(s in tsi.common_syllables for s in reading))


def select(rows_by_file, offensive, tsi):
    """依 §3 的順序過濾。回傳（{(詞, 讀音): [Row, 分數高的在前]}, 各規則擋下的列數）。"""
    dropped = dict.fromkeys(RULES, 0)
    kept = collections.defaultdict(list)
    for name, rows in rows_by_file.items():
        for row in rows:
            if row.label not in ALLOWED_LABELS[name]:
                # 不把來源檔的標籤文字原樣寫進 manifest。
                label = FORBIDDEN_LABEL if row.label == FORBIDDEN_LABEL else "其他"
                dropped[f"標籤不收：{label}"] += 1
            elif not all(SYLLABLE.fullmatch(s) for s in row.reading):
                dropped["讀音無法解析"] += 1
            elif len(row.reading) != len(row.word):
                dropped["音節數不等於字數"] += 1
            elif row.label == "meme" and row.word in offensive:
                dropped["迷因標為 offensive"] += 1
            elif row.word in tsi.words:
                dropped["tsi.csv 已有的詞"] += 1
            elif not is_han(row.word):
                dropped["含非漢字"] += 1
            else:
                kept[row.word, row.reading].append(row)
    dropped["同詞同讀音重複"] = sum(len(rows) - 1 for rows in kept.values())
    collisions = [key for key in kept if collides(key[1], tsi)]
    dropped["碰撞過濾（2 音節）"] = len(collisions)
    for key in collisions:
        del kept[key]
    for rows in kept.values():
        rows.sort(key=lambda row: -row.score)
    return dict(kept), dropped


def scale(score, top, cap, gamma):
    return min(max(round(cap * 10 ** (gamma * (score - top))), 1), cap)


def pack_scores(rows_by_file):
    """各詞包（只算收的標籤）出現過的分數，過濾前。"""
    scores = collections.defaultdict(set)
    for name, rows in rows_by_file.items():
        for row in rows:
            if row.label in ALLOWED_LABELS[name]:
                scores[PACK_OF_LABEL[row.label]].add(row.score)
    return scores


def check_levels(scores, calibration):
    """§4 自檢：換算後不可以把原本不同級的分數併成同一個詞頻。"""
    levels = {}
    for pack, values in scores.items():
        source = {round(value, 4) for value in values}
        converted = {scale(value, max(values), *calibration[pack]) for value in values}
        if len(source) != len(converted):
            raise BuildError(f"{pack}：來源分數 {len(source)} 級，換算後剩 {len(converted)} 級")
        levels[pack] = len(source)
    return levels


def frequencies(kept, scores, tsi, calibration, interfering=frozenset(), is_ordered=True):
    """回傳（{(詞, 讀音): 詞頻}, 各項調整的數量）。

    `interfering` 是「干擾常用詞串」名單，詞頻一律 1（§4）。`is_ordered=False` 不做同讀音
    排序，只給對照組用。
    """
    result, by_reading = {}, collections.defaultdict(list)
    counts = dict.fromkeys(ADJUSTMENTS, 0)
    for key, rows in kept.items():
        word, reading = key
        pack = PACK_OF_LABEL[rows[0].label]
        frequency = scale(rows[0].score, max(scores[pack]), *calibration[pack])
        if reading in tsi.best_by_reading:
            # 不搶既有詞；libchewing 把詞頻 0 當成 1。
            limit = max(tsi.best_by_reading[reading], 1)
            counts["與內建詞同讀音"] += 1
            counts["壓低到內建詞的詞頻"] += frequency > limit
            frequency = min(frequency, limit)
        if key in interfering:
            counts["干擾常用詞串，設為 1"] += 1
            frequency = 1
        result[key] = frequency
        by_reading[reading].append(key)
    # 補充詞之間同讀音、同詞頻時，libchewing 依 UTF-8 反序選；善解分數低的減 1，
    # 讓它依善解的偏好選（§9，owner 2026-12-25 裁決）。
    for keys in by_reading.values() if is_ordered else ():
        keys.sort(key=lambda key: (-result[key], -kept[key][0].score))
        for better, key in zip(keys, keys[1:]):
            if result[key] >= result[better]:
                lowered = max(result[better] - 1, 1)
                counts["同讀音排序，減 1" if lowered < result[better] else "同讀音，已是 1 減不下去"] += 1
                result[key] = lowered
    return result, counts


def csv_text(result):
    commit = fetch_sources.COMMIT[:8]
    lines = [
        "# dc:title,善解補充詞庫（BopomofoBruce 轉檔）",
        f"# dc:rights,Derived from BopoMola data (Nanako0129; commit {commit}) and the upstream "
        "sources listed in NOTICE; filtered and frequencies recalculated by BopomofoBruce",
        "# dc:license,CC-BY-SA-4.0",
        f"# dc:identifier,bopomola-{commit}-{CALIBRATION_VERSION}",
    ]
    for (word, reading), frequency in sorted(result.items(), key=lambda item: item[0][::-1]):
        lines.append(f"{word},{frequency},{' '.join(reading)}")
    return "\n".join(lines) + "\n"


def manifest_text(manifest, entries):
    """每個詞一行，讓 diff 看得懂。"""
    head = json.dumps(manifest, ensure_ascii=False, indent=2)
    body = ",\n".join("    " + json.dumps(entry, ensure_ascii=False) for entry in entries)
    return f'{head[:-2]},\n  "entries": [\n{body}\n  ]\n}}\n'


def output_of(*command, **options):
    return subprocess.run(command, check=True, stdout=subprocess.PIPE, encoding="utf-8",
                          **options).stdout.strip()


def check_clean(directory):
    # 未追蹤的檔也算：多一個 .cargo/config.toml 或 build.rs 就會改變建出來的工具。
    # 要明寫 all：使用者的 git 設定可能不列未追蹤的檔。
    # 被忽略的也要列：cargo 照樣會讀。只有 cargo 自己的輸出目錄例外。
    status = output_of("git", "status", "--porcelain", "--untracked-files=all",
                       "--ignored=matching", cwd=directory)
    if set(status.splitlines()) - {"!! target/"}:
        raise BuildError(f"libchewing 有未提交的改動：{directory}")


def check_libchewing(directory):
    """建 .dat 的工具必須來自 App 用的那個 libchewing commit，而且沒被改過。"""
    if not (directory / TSI_CSV).is_file():
        # 要先擋：子模組沒 init 時，下面的 git 會往上找到本 repo。
        raise BuildError(f"找不到 {directory / TSI_CSV}，"
                         "先跑 git submodule update --init --recursive")
    expected = output_of("git", "ls-tree", "--object-only", "HEAD",
                         "decoder-native/cmake/libchewing", cwd=REPOSITORY)
    actual = output_of("git", "rev-parse", "HEAD", cwd=directory)
    if actual != expected:
        raise BuildError(f"libchewing 是 {actual}，submodule 釘的是 {expected}")
    check_clean(directory)
    if fetch_sources.sha256_of(directory / TSI_CSV) != TSI_SHA256:
        raise BuildError(f"{TSI_CSV} 的 SHA-256 不符")
    return actual


def build_tool(libchewing):
    target = REPOSITORY / "decoder-native/build/chewing-cli"
    # 明寫這台的 --target：使用者的預設 target 可能是 Android，建出來的工具在這台跑不動。
    host = re.search("^host: (.+)$", output_of("rustc", "-vV"), re.M)[1]
    messages = output_of("cargo", "build", "--locked", "--release", "--target", host,
                         "-p", "chewing-cli", "--message-format=json-render-diagnostics",
                         cwd=libchewing,
                         # 指定 RUSTC：設定檔可以叫 cargo 用別的，manifest 記的是 PATH 上這一個。
                         env={**os.environ, "CARGO_TARGET_DIR": str(target), "RUSTC": "rustc"})
    # 不自己拼路徑：設了 build.target 時會多一層目錄，拼錯會用到以前建的舊工具。
    for message in map(json.loads, messages.splitlines()):
        if message.get("executable") and message["target"]["name"] == "chewing-cli":
            return pathlib.Path(message["executable"])
    raise BuildError("cargo 沒有回報 chewing-cli 的路徑")


def build_dat(tool, csv_path, dat_path, **options):
    subprocess.run([tool, "init-database", "--csv", csv_path, dat_path], check=True, **options)


def build_dat_twice(tool, csv_path, dat_path):
    """建兩次，要逐位元組相同，否則別人重建不出同一份。"""
    again = dat_path.with_name("again.dat")
    build_dat(tool, csv_path, dat_path)
    build_dat(tool, csv_path, again)
    if dat_path.read_bytes() != again.read_bytes():
        raise BuildError("同一份 CSV 建兩次的 .dat 不同")


def split_lines(text):
    # 只在 \n 換行；splitlines() 還會切其他字元。
    return text.removesuffix("\n").split("\n")


def read_source(path, expected):
    return split_lines(read_verified(path, expected).read())


def scope_line(kept):
    """名單檔的第一列：算名單時的收詞範圍（移出名單是移出前的範圍）。"""
    text = "".join(f"{word}\t{' '.join(reading)}\n" for word, reading in sorted(kept))
    return f"# scope {hashlib.sha256(text.encode()).hexdigest()}"


def parse_keys(lines, name):
    """每列 `詞<tab>讀音`。空行也算錯：這些檔由工具產生，不該有。"""
    keys = set()
    for line in lines:
        fields = line.split("\t")
        if len(fields) != 2:
            raise BuildError(f"{name} 有一列不是「詞<tab>讀音」：{line!r}")
        keys.add((fields[0], tuple(fields[1].split())))
    return keys


def read_list(path, kept, hashes=None):
    """第一列是 scope_line()，之後每列 `詞<tab>讀音`。收詞範圍變了就停，要重算名單。

    給 `hashes` 時，把解析的這一份內容的 SHA-256 記進去。
    """
    data = path.read_bytes()
    if hashes is not None:
        hashes[path] = hashlib.sha256(data).hexdigest()
    scope, *lines = split_lines(data.decode("utf-8"))
    if scope != scope_line(kept):
        raise BuildError(f"{path.name} 是用別的收詞範圍算的，先用 calibrate_bopomola.py 重算")
    return parse_keys(lines, path.name)


def remove(kept, dropped, keys):
    """拿掉門檻 2 移出的詞。名單裡有不在收詞範圍的詞就停：名單過期了。"""
    if not keys <= kept.keys():
        raise BuildError(f"移出名單有 {len(keys - kept.keys())} 個詞不在收詞範圍，要重算名單")
    return ({key: rows for key, rows in kept.items() if key not in keys},
            {**dropped, "門檻 2 移出": len(keys)})


def load(libchewing, removed=REMOVED):
    """讀來源檔並過濾。`removed` 是移出名單的路徑；None 代表不移出。"""
    fetcher = fetch_sources.Fetcher(fetch_sources.cache_root())
    if fetcher.missing():
        raise BuildError("來源檔不齊或雜湊不符，先跑 fetch_sources.py")
    source = fetcher.root / fetcher.commit
    tsi = parse_tsi(read_source(libchewing / TSI_CSV, TSI_SHA256))
    rows_by_file = {
        name: parse_rows(read_source(source / name, fetch_sources.SOURCES[name]), name)
        for name in ALLOWED_LABELS}
    offensive = parse_offensive(
        read_source(source / MEME_CLASSES, fetch_sources.SOURCES[MEME_CLASSES]))

    kept, dropped = select(rows_by_file, offensive, tsi)
    if removed is not None:
        kept, dropped = remove(kept, dropped, read_list(removed, kept))
    scores = pack_scores(rows_by_file)
    return Inputs(tsi, kept, dropped, scores)


def build(libchewing, output):
    commit = check_libchewing(libchewing)
    lists = {path: fetch_sources.sha256_of(path) for path in (INTERFERING, REMOVED)}
    tsi, kept, dropped, scores = load(libchewing)
    levels = check_levels(scores, CALIBRATION)
    interfering = read_list(INTERFERING, kept)
    result, adjusted = frequencies(kept, scores, tsi, CALIBRATION, interfering)

    with tempfile.TemporaryDirectory() as work:
        work = pathlib.Path(work)
        csv_path, dat_path = work / "bopomola.csv", work / "bopomola.dat"
        csv_path.write_text(csv_text(result), encoding="utf-8")
        tool = build_tool(libchewing)
        build_dat_twice(tool, csv_path, dat_path)
        manifest = {
            "bopomola_commit": fetch_sources.COMMIT,
            "sources": {name: fetch_sources.SOURCES[name]
                        for name in [*ALLOWED_LABELS, MEME_CLASSES]},
            "tsi_csv_sha256": TSI_SHA256,
            "libchewing_data_commit": output_of("git", "rev-parse", "HEAD:data", cwd=libchewing),
            "libchewing_commit": commit,
            "rustc": output_of("rustc", "--version", cwd=libchewing),
            "calibration": {
                "version": CALIBRATION_VERSION,
                "note": "格點搜尋時受影響句數並列，取通過自檢的最低 CAP；是預設，不是評測選出來的",
                "packs": {pack: {"cap": cap, "gamma": gamma, "levels": levels[pack]}
                          for pack, (cap, gamma) in CALIBRATION.items()},
            },
            "dropped": dropped,
            "words": len({word for word, _ in result}),
            "adjusted": adjusted,
            "interfering_sha256": lists[INTERFERING],
            "removed_sha256": lists[REMOVED],
            "csv_sha256": fetch_sources.sha256_of(csv_path),
            "dat_sha256": fetch_sources.sha256_of(dat_path),
            "entry_fields": ["詞", "讀音", "來源標籤，第一個是採用分數的那個"],
        }
        # 讀名單前算的雜湊到現在還一樣，讀到的才確定是 manifest 記的那一份。
        for path, sha256 in lists.items():
            if fetch_sources.sha256_of(path) != sha256:
                raise BuildError(f"建字典的期間 {path.name} 被改過，要重建")
        entries = [[word, " ".join(reading), *dict.fromkeys(row.label for row in rows)]
                   for (word, reading), rows in sorted(kept.items(), key=lambda i: i[0][::-1])]
        output.mkdir(parents=True, exist_ok=True)
        (output / "bopomola.csv").write_bytes(csv_path.read_bytes())
        (output / "bopomola.dat").write_bytes(dat_path.read_bytes())
        (output / "manifest.json").write_text(manifest_text(manifest, entries), encoding="utf-8")
    return manifest, len(entries)


def main(arguments=None):
    parser = argparse.ArgumentParser(description="重建善解補充字典")
    parser.add_argument("--libchewing", type=pathlib.Path, required=True,
                        help="libchewing checkout，要含 data 子模組")
    parser.add_argument("--output", type=pathlib.Path, default=HERE)
    options = parser.parse_args(arguments)
    try:
        manifest, count = build(options.libchewing.resolve(), options.output)
    except (BuildError, EvaluationError) as error:
        print(f"停止：{error}", file=sys.stderr)
        return 1
    print(json.dumps({key: manifest[key] for key in ("dropped", "words", "calibration",
                                                     "adjusted")},
                     ensure_ascii=False, indent=2))
    print(f"（詞、讀音）{count} 個")
    return 0


if __name__ == "__main__":
    sys.exit(main())
