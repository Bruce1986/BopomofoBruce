#!/usr/bin/env python3
"""下載善解（BopoMola）釘選版本的來源檔到使用者快取。只在開發者手動重建時跑。

規則見 docs/IMPROVEMENT_PLAN-20261207-0544-bopomola-dict.md §2：依序下載；任何一個
非 200 或雜湊不符就停，不重試；429／403 寫冷卻檔，冷卻期間一個請求都不送。期滿後
只送一個試探，試探收到非 200、網路錯誤或雜湊不符都把冷卻加倍。沒有跳過冷卻的參數。原檔不進版控（含 CC BY-ND 的列與使用者回報的句子）。

用法：python3 fetch_sources.py
"""

import argparse
import datetime
import email.utils
import fcntl  # 只支援 macOS／Linux；沒有 flock 就不該執行，見 run() 的說明。
import hashlib
import http.client
import json
import math
import os
import pathlib
import sys
import time
import urllib.error
import urllib.request

COMMIT = "b310201fa2c3395e9a5d63eb7ac32b8faf3c872b"
BASE_URL = "https://raw.githubusercontent.com/Nanako0129/BopoMola"
SOURCES = {
    "data/lexicon/names-add.tsv": "4af62525d2e2c0b6ef1b3fd65677f43b768b8cd5f632e3c9479b5c81760f2e02",
    "data/lexicon/overlay-add.tsv": "bad4b44a8042d779bc63143bc79dea725f68d69907ab8425242eadb19e47c3e8",
    "data/packs/it-add.tsv": "8777420b2d669e40f12ab4cf3ee719c317f51a0d43bad8a0ea294e07001815e4",
    "data/packs/beauty-add.tsv": "303136947178c81f3163d46c41d07300da8394e1f809176305d1517799f1e605",
    "data/packs/meme-add.tsv": "ec94c59f966e5a8abd5c01756d009a6e076d746e53ee0dfb94168844181db9b5",
    "data/packs/meme-sources.tsv": "a3046a37afc81951254dc504f08cc9a966aee1f48d68f50d0860a50ca36fee7b",
    "LICENSES/data.md": "78806fbeb8eb3212addca92cc6e2b1b996a2565a000680eb278146a7a4afb8b6",
    "LICENSES/name-suggestion-index-BSD-3-Clause.txt": "54184ba4a9c16ab0c1520c011ec315a92b0359e2388160b134ca145cc4e91ef6",
    "eval/dev/homophones.txt": "42ddb8a5b4daf2475299fe6739439de05a10eda65373787771f35a99a72b5148",
    "eval/dev/existing.txt": "e7cc4dfadd76b85b43fa41b8d14ed81220ecca94e2a132f17eda3b6dff2f90f1",
    "eval/dev/user-typing.txt": "c061f66dfade21996803137320aa986a81a3e72e3e4e1dd559abd5dc04b68d08",
    "eval/dev/user-reported.txt": "08004326ec37f917913ccfef3e092afdedd8506aa016c5f9a95bebf20f1440fb",
    "eval/dev/names/stores.txt": "12f3cd942d2554c6d28d19f53b39b45cef7d34f0d6646a385204da39436da4df",
}

BLOCKED_STATUSES = (403, 429)
DEFAULT_COOLDOWN_SECONDS = 24 * 60 * 60
# Retry-After 給 0 或過去的時間時仍等這麼久，否則之後「加倍」會一直是 0。
MIN_COOLDOWN_SECONDS = 60
# 再長就會超出日期能表示的範圍，冷卻檔反而寫不出來。
MAX_COOLDOWN_SECONDS = 366 * 24 * 60 * 60
REQUEST_INTERVAL_SECONDS = 2
TIMEOUT_SECONDS = 60
TAIPEI = datetime.timezone(datetime.timedelta(hours=8))


class FetchStopped(Exception):
    """已停止；之後的請求都不送。"""


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """轉址當成非 200：跟著轉就會多送一個沒算到、沒記錄的請求。"""

    def redirect_request(self, *args, **kwargs):
        return None


def cache_root():
    # 相對路徑不採用：快取會跟著目前目錄走，換個目錄執行就看不到冷卻檔。
    base = os.environ.get("XDG_CACHE_HOME", "")
    if not os.path.isabs(base):
        base = os.path.join(os.path.expanduser("~"), ".cache")
    root = pathlib.Path(base) / "bopomofobruce" / "bopomola"
    # 原檔不進版控，冷卻檔要由所有 worktree 共用，所以不可以落在任何 checkout 裡。
    # worktree 的 .git 是檔案，所以只看存不存在。
    # 不可以只比對這支腳本所在的 repo：放進另一個 worktree 或主 checkout 就漏掉了。家目錄本身是
    # repo（例如管理 dotfiles）時也照擋，免得原檔被加進那個 repo；把 XDG_CACHE_HOME 設到它外面即可。
    if any((parent / ".git").exists() for parent in root.resolve().parents):
        raise OSError(f"快取目錄在 repo 裡面，請改設 XDG_CACHE_HOME：{root}")
    return root


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def _format_time(timestamp):
    return datetime.datetime.fromtimestamp(timestamp, TAIPEI).isoformat(timespec="seconds")


class Fetcher:
    def __init__(self, root, commit=COMMIT, sources=None, base_url=BASE_URL,
                 now=time.time, sleep=time.sleep):
        self.root = pathlib.Path(root)
        self.commit = commit
        self.sources = SOURCES if sources is None else sources
        self.base_url = base_url
        self.now = now
        self.sleep = sleep
        # 冷卻檔、紀錄與鎖以網站為單位，刻意不放進 commit 子目錄。
        self.cooldown_path = self.root / "cooldown.json"
        self.log_path = self.root / "requests.log"
        self.opener = urllib.request.build_opener(_NoRedirect)

    def missing(self):
        return [path for path, expected in self.sources.items()
                if not (self._target(path).is_file() and sha256_of(self._target(path)) == expected)]

    def run(self):
        """下載缺少的檔案，回傳送出的請求數；停下時丟出 FetchStopped。"""
        if not self.missing():
            return 0
        self.root.mkdir(parents=True, exist_ok=True)
        with open(self.root / "lock", "a") as lock:
            # 沒有這把鎖，兩個程序會同時送請求，冷卻期滿後也不只一個試探。所以不提供
            # 「平台沒有 fcntl 就略過」的寫法：在 Windows 上 import 就失敗，一個請求都不會送。
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise FetchStopped("另一個取檔程序正在執行") from None
            previous = self._read_cooldown()
            # 紀錄檔打不開就一個請求都不送（OSError 往上丟）：送了卻記不下來，等於沒算到。
            with open(self.log_path, "a", encoding="utf-8"):
                pass
            # 拿到鎖才算數：等鎖之前看到的清單，可能已被剛結束的另一個程序補齊。
            missing = self.missing()
            for index, path in enumerate(missing):
                if index > 0:
                    self.sleep(REQUEST_INTERVAL_SECONDS)
                # 冷卻期滿後的第一個請求是試探，成功才解除冷卻、繼續後面的。
                log_error = self._fetch(path, previous)
                if previous is not None:
                    self.cooldown_path.unlink()
                    previous = None
                if log_error is not None:
                    raise log_error
            return len(missing)

    def _target(self, path):
        return self.root / self.commit / path

    def _read_cooldown(self):
        """沒有冷卻檔回傳 None；冷卻中或讀不懂就停；期滿回傳前一次的冷卻長度（秒）。"""
        if not self.cooldown_path.exists():
            return None
        try:
            data = json.loads(self.cooldown_path.read_text(encoding="utf-8"))
            if not isinstance(data, dict):
                raise ValueError("不是物件")
            written, until = data["written_at"], data["until"]
            if isinstance(written, bool) or isinstance(until, bool):
                raise ValueError("不是數字")  # float(False) 是 0，會被當成早就期滿
            written, until = float(written), float(until)
            # NaN 與任何時刻比較都是假，會被當成期滿；無限大或太大的值印不成日期。
            if not (math.isfinite(written) and math.isfinite(until)):
                raise ValueError("不是有限的數字")
            if until < written:
                raise ValueError("解除時刻早於寫入時刻")
            until_text = _format_time(until)
        except (ValueError, KeyError, TypeError, OverflowError, OSError) as error:
            raise FetchStopped(f"冷卻檔讀不懂，請人工檢查：{self.cooldown_path}") from error
        if self.now() < until:
            raise FetchStopped(f"冷卻到 {until_text}，不送請求（{self.cooldown_path}）")
        return max(until - written, MIN_COOLDOWN_SECONDS)

    def _write_cooldown(self, url, reason, seconds):
        now = self.now()
        data = {
            "url": url,
            "reason": reason,
            "written_at": now,
            "until": now + seconds,
            "written_at_text": _format_time(now),
            "until_text": _format_time(now + seconds),
            "note": "冷卻期間 fetch_sources.py 不送任何請求。確定已解除（例如用瀏覽器開得到"
                    "同一個網址）而要提早重跑時，由人手動刪掉這個檔。",
        }
        partial = self.cooldown_path.with_name("cooldown.json.part")
        partial.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        partial.replace(self.cooldown_path)

    def _retry_after(self, headers):
        value = headers.get("Retry-After") if headers is not None else None
        if value is None:
            return None
        try:
            seconds = int(value)
        except ValueError:
            try:
                moment = email.utils.parsedate_to_datetime(value)
                if moment.tzinfo is None:
                    # HTTP 日期一律是 UTC；沒帶時區的寫法不可以當成本機時間。
                    moment = moment.replace(tzinfo=datetime.timezone.utc)
                seconds = moment.timestamp() - self.now()
            except (TypeError, ValueError, OverflowError):
                return None
        return min(max(seconds, MIN_COOLDOWN_SECONDS), MAX_COOLDOWN_SECONDS)

    def _stop(self, url, reason, previous, blocked=False, headers=None):
        seconds = None
        if previous is not None:
            seconds = min(max(2 * previous, self._retry_after(headers) or 0), MAX_COOLDOWN_SECONDS)
        elif blocked:
            seconds = self._retry_after(headers) or DEFAULT_COOLDOWN_SECONDS
        if seconds is not None:
            try:
                self._write_cooldown(url, reason, seconds)
            except OSError as error:
                raise FetchStopped(f"{reason}：{url}；冷卻檔寫不出來（{error}），"
                                   f"排除後請自行等到 {_format_time(self.now() + seconds)} 再重跑") from error
        raise FetchStopped(f"{reason}：{url}")

    def _log(self, url, outcome):
        with open(self.log_path, "a", encoding="utf-8") as log:
            log.write(f"{_format_time(self.now())}\t{url}\t{outcome}\n")

    def _fetch(self, path, previous):
        url = f"{self.base_url}/{self.commit}/{path}"
        target = self._target(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        partial = target.with_name(target.name + ".part")
        request = urllib.request.Request(url, headers={"User-Agent": "Python-urllib"})
        outcome = "中斷"
        headers = None
        reason = None
        body = b""
        try:
            try:
                with self.opener.open(request, timeout=TIMEOUT_SECONDS) as response:
                    outcome = str(response.status)
                    if response.status == 200:
                        body = b"".join(iter(lambda: response.read(1 << 20), b""))
            except urllib.error.HTTPError as error:
                outcome, headers = str(error.code), error.headers
                error.close()
            except (OSError, http.client.HTTPException, ValueError) as error:
                # ValueError：轉址的 Location 格式壞掉時 urllib 丟的。
                outcome = f"網路錯誤 {type(error).__name__}"
            blocked = outcome in map(str, BLOCKED_STATUSES)
            if outcome != "200":
                reason = f"HTTP {outcome}" if outcome.isdigit() else outcome
            elif hashlib.sha256(body).hexdigest() != self.sources[path]:
                reason = "SHA-256 不符"
                outcome = "200 SHA-256 不符"
            else:
                # 內容比對過、也離開接連線錯誤的 try 之後才寫檔：本機寫不進去不是試探失敗，不可以讓冷卻加倍。
                partial.write_bytes(body)
        except OSError as error:
            try:
                self._log(url, f"{outcome} 本機檔案錯誤 {type(error).__name__}")
            except OSError as log_error:
                raise OSError(f"{error}（這個請求沒記到紀錄檔：{log_error}）") from error
            raise
        except BaseException:
            # 被打斷（例如 Ctrl-C）時請求多半已經送出，一樣要留下一行。
            self._log(url, "中斷" if outcome == "中斷" else f"{outcome} 中斷")
            raise
        log_error = None
        try:
            self._log(url, outcome)
        except OSError as error:
            log_error = error
        # 紀錄寫不進去也要先留下冷卻檔，否則下一次執行會照樣送請求。
        if reason is not None:
            if log_error is not None:
                reason += f"（這個請求沒記到紀錄檔：{log_error}）"
            self._stop(url, reason, previous, blocked, headers)
        partial.replace(target)
        # 檔案已經到手；紀錄寫入的錯誤交給 run()，等它解除冷卻後再往上丟。
        return log_error


def main(arguments=None):
    # 先解析參數：--help 或打錯的參數都不可以開始下載。
    argparse.ArgumentParser(description="下載善解釘選版本的來源檔到使用者快取（不收任何參數）").parse_args(arguments)
    try:
        fetcher = Fetcher(cache_root())
        count = fetcher.run()
    except FetchStopped as error:
        print(f"停止：{error}", file=sys.stderr)
        return 1
    except OSError as error:
        # 快取目錄、紀錄檔或冷卻檔寫不進去：不留 traceback，也不當成下載成功。
        print(f"停止：本機檔案錯誤（{error}）", file=sys.stderr)
        return 1
    print(f"來源檔齊全：{fetcher.root / fetcher.commit}（這次送出 {count} 個請求）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
