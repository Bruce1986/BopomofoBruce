"""取檔腳本的停止條件測試。只連本機假伺服器。"""

import contextlib
import hashlib
import http.server
import io
import json
import os
import pathlib
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import fetch_sources  # noqa: E402
from fetch_sources import FetchStopped, Fetcher  # noqa: E402

BODIES = {f"dir/file{i}.txt": f"內容 {i}\n".encode() for i in range(4)}
SOURCES = {path: hashlib.sha256(body).hexdigest() for path, body in BODIES.items()}
DAY = 24 * 60 * 60
START = 1_800_000_000.0


class FakeSite:
    """第 n 個請求（從 1 起算）依 `faults[n]` 出錯，其餘照常回檔案。"""

    def __init__(self):
        self.requests = []
        self.faults = {}
        site = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                site.requests.append(self.path)
                fault = site.faults.get(len(site.requests))
                body = next((b for p, b in BODIES.items() if self.path.endswith(p)), b"")
                if fault == "drop":
                    self.close_connection = True
                    return
                if fault == "truncate":
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body[:-1])
                    return
                if fault == "wrong":
                    fault, body = (200, {}), b"wrong"
                status, headers = fault or (200, {})
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_port}"

    def close(self):
        self.server.shutdown()
        self.server.server_close()


class FetchTest(unittest.TestCase):
    def setUp(self):
        self.site = FakeSite()
        self.addCleanup(self.site.close)
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = pathlib.Path(temporary.name) / "cache"
        self.time = START
        # 本機設了 http_proxy 時，連假伺服器的請求不可以被送去代理。
        proxy = mock.patch.dict(os.environ, no_proxy="127.0.0.1", NO_PROXY="127.0.0.1")
        proxy.start()
        self.addCleanup(proxy.stop)

    def fetcher(self, commit="c1"):
        return Fetcher(self.root, commit, SOURCES, self.site.url, lambda: self.time, lambda _: None)

    def assert_stops(self, requests, commit="c1"):
        before = len(self.site.requests)
        with self.assertRaises(FetchStopped):
            self.fetcher(commit).run()
        self.assertEqual(requests, len(self.site.requests) - before)

    def cooldown(self):
        path = self.root / "cooldown.json"
        return json.loads(path.read_text(encoding="utf-8")) if path.exists() else None

    def block(self):
        self.site.faults = {1: (429, {})}
        self.assert_stops(1)
        self.site.faults = {}

    def test_downloads_everything_in_order_then_sends_nothing(self):
        self.assertEqual(4, self.fetcher().run())
        self.assertEqual([f"/c1/{path}" for path in BODIES], self.site.requests)
        for path, body in BODIES.items():
            self.assertEqual(body, (self.root / "c1" / path).read_bytes())
        self.assertEqual(0, self.fetcher().run())
        self.assertEqual(4, len(self.site.requests))
        log = (self.root / "requests.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(4, len(log))
        expected = [f"2027-01-15T16:00:00+08:00\t{self.site.url}/c1/{path}\t200" for path in BODIES]
        self.assertEqual(expected, log)

    def test_only_the_damaged_file_is_fetched_again(self):
        self.fetcher().run()
        (self.root / "c1/dir/file2.txt").write_bytes(b"damaged")
        self.assertEqual(1, self.fetcher().run())
        self.assertEqual("/c1/dir/file2.txt", self.site.requests[-1])

    def test_any_failure_stops_immediately(self):
        faults = [(429, {}), (403, {}), (500, {}), (503, {}), (404, {}), (204, {}),
                  (302, {"Location": "/c1/dir/file0.txt"}), "drop", "truncate", "wrong"]
        for fault in faults:
            for position in (1, 3):
                with self.subTest(fault=fault, position=position):
                    self.site.requests.clear()
                    self.root = self.root.with_name(f"cache-{fault}-{position}".replace("/", "_"))
                    self.site.faults = {position: fault}
                    self.assert_stops(position)
                    blocked = fault[0] in (429, 403)
                    self.assertEqual(blocked, self.cooldown() is not None)
                    failed = self.root / f"c1/dir/file{position - 1}.txt"
                    self.assertFalse(failed.exists())
                    log = (self.root / "requests.log").read_text(encoding="utf-8").splitlines()
                    self.assertEqual(position, len(log))
                    named = {"drop": "網路錯誤 RemoteDisconnected", "truncate": "200 SHA-256 不符",
                             "wrong": "200 SHA-256 不符"}
                    outcome = named[fault] if isinstance(fault, str) else str(fault[0])
                    self.assertEqual(["200"] * (position - 1) + [outcome],
                                     [line.split("\t")[2] for line in log])

    def test_default_cooldown_is_a_day_and_says_how_to_lift_it(self):
        self.block()
        cooldown = self.cooldown()
        self.assertEqual((START, START + DAY), (cooldown["written_at"], cooldown["until"]))
        self.assertIn("手動刪掉", cooldown["note"])
        self.assertIn("/c1/dir/file0.txt", cooldown["url"])

    def test_retry_after_is_followed(self):
        cases = {"7200": 7200, "Fri, 15 Jan 2027 09:00:00 GMT": 3600, "0": 60, "nonsense": DAY,
                 "Fri Jan 15 09:00:00 2027": 3600, "Fri, 15 Jan 2027 09:00:00 -0000": 3600,
                 "9" * 400: 366 * DAY, "Fri, 31 Dec 9999 23:59:59 GMT": 366 * DAY}
        # 固定在不是 UTC 的時區跑：沒帶時區的日期若被當成本機時間，在 UTC 的機器上看不出來。
        self.addCleanup(time.tzset)
        with mock.patch.dict(os.environ, TZ="Asia/Taipei"):
            time.tzset()
            for value, expected in cases.items():
                with self.subTest(value=value):
                    self.site.requests.clear()
                    self.root = self.root.with_name(f"cache-{value[:40]}")
                    self.site.faults = {1: (429, {"Retry-After": value})}
                    self.assert_stops(1)
                    self.assertEqual(START + expected, self.cooldown()["until"])

    def test_nothing_is_sent_during_the_cooldown(self):
        self.block()
        self.time += DAY - 1
        self.assert_stops(0)
        # 冷卻以網站為單位：換一個善解版本也不能繞過。
        self.assert_stops(0, commit="c2")

    def test_an_unreadable_cooldown_file_sends_nothing(self):
        self.root.mkdir(parents=True)
        for content in ("{", "[]", "{}", '{"written_at": 1}', '{"written_at": null, "until": 2}',
                        '{"written_at": 0, "until": NaN}', '{"written_at": NaN, "until": 0}',
                        '{"written_at": 0, "until": Infinity}', '{"written_at": 0, "until": 1e30}',
                        '{"written_at": 0, "until": false}', '{"written_at": false, "until": 1}',
                        '{"written_at": 2, "until": 1}'):
            with self.subTest(content=content):
                (self.root / "cooldown.json").write_text(content, encoding="utf-8")
                self.assert_stops(0)

    def test_nothing_is_sent_if_the_log_cannot_be_opened(self):
        self.root.mkdir(parents=True)
        (self.root / "requests.log").mkdir()
        with self.assertRaises(OSError):
            self.fetcher().run()
        self.assertEqual([], self.site.requests)

    def test_a_block_is_remembered_even_if_the_log_cannot_be_written(self):
        fetcher = self.fetcher()
        fetcher._log = mock.Mock(side_effect=OSError("磁碟滿了"))
        self.site.faults = {1: (429, {})}
        with self.assertRaisesRegex(FetchStopped, "HTTP 429（這個請求沒記到紀錄檔：磁碟滿了）"):
            fetcher.run()
        self.assertEqual(START + DAY, self.cooldown()["until"])
        self.assert_stops(0)

    def test_a_file_is_kept_even_if_the_log_cannot_be_written(self):
        fetcher = self.fetcher()
        fetcher._log = mock.Mock(side_effect=OSError("磁碟滿了"))
        with self.assertRaisesRegex(OSError, "磁碟滿了"):
            fetcher.run()
        self.assertEqual(1, len(self.site.requests))
        self.assertEqual(BODIES["dir/file0.txt"], (self.root / "c1/dir/file0.txt").read_bytes())

    def test_a_local_write_failure_is_not_a_failed_probe(self):
        self.block()
        self.time += DAY
        before = self.cooldown()
        obstacle = self.root / "c1/dir/file0.txt.part"
        obstacle.mkdir(parents=True, exist_ok=True)
        with self.assertRaises(IsADirectoryError):
            self.fetcher().run()
        self.assertEqual(2, len(self.site.requests))
        # 不加倍，也還不算解除：排除後的第一個請求仍是試探。
        self.assertEqual(before, self.cooldown())
        log = (self.root / "requests.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual("200 本機檔案錯誤 IsADirectoryError", log[-1].split("\t")[2])
        obstacle.rmdir()
        self.assertEqual(4, self.fetcher().run())
        self.assertIsNone(self.cooldown())

    def test_a_wrong_body_is_a_failed_probe_even_if_the_disk_is_full(self):
        self.block()
        self.time += DAY
        self.site.faults = {2: "wrong"}
        with mock.patch.object(pathlib.Path, "write_bytes", side_effect=OSError("磁碟滿了")):
            self.assert_stops(1)
        self.assertEqual(self.time + 2 * DAY, self.cooldown()["until"])

    def test_a_local_write_failure_is_still_named_if_the_log_cannot_be_written(self):
        fetcher = self.fetcher()
        fetcher._log = mock.Mock(side_effect=OSError("紀錄檔壞了"))
        with mock.patch.object(pathlib.Path, "write_bytes", side_effect=OSError("磁碟滿了")), \
                self.assertRaisesRegex(OSError, "磁碟滿了（這個請求沒記到紀錄檔：紀錄檔壞了）"):
            fetcher.run()
        self.assertEqual(1, len(self.site.requests))

    def test_a_good_probe_lifts_the_cooldown_even_if_the_log_cannot_be_written(self):
        self.block()
        self.time += DAY
        fetcher = self.fetcher()
        fetcher._log = mock.Mock(side_effect=OSError("磁碟滿了"))
        with self.assertRaisesRegex(OSError, "磁碟滿了"):
            fetcher.run()
        self.assertEqual(2, len(self.site.requests))
        self.assertIsNone(self.cooldown())

    def test_an_interruption_after_the_response_is_logged_as_one(self):
        with mock.patch.object(pathlib.Path, "write_bytes", side_effect=KeyboardInterrupt), \
                self.assertRaises(KeyboardInterrupt):
            self.fetcher().run()
        log = (self.root / "requests.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(["200 中斷"], [line.split("\t")[2] for line in log])
        self.assertFalse((self.root / "c1/dir/file0.txt").exists())

    def test_an_interrupted_request_is_logged(self):
        fetcher = self.fetcher()
        fetcher.opener = mock.Mock()
        fetcher.opener.open.side_effect = KeyboardInterrupt
        with self.assertRaises(KeyboardInterrupt):
            fetcher.run()
        log = (self.root / "requests.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual([f"2027-01-15T16:00:00+08:00\t{self.site.url}/c1/dir/file0.txt\t中斷"], log)

    def test_a_cooldown_that_cannot_be_written_still_stops_cleanly(self):
        self.root.mkdir(parents=True)
        (self.root / "cooldown.json.part").mkdir()
        self.site.faults = {1: (429, {})}
        with self.assertRaisesRegex(FetchStopped, "冷卻檔寫不出來"):
            self.fetcher().run()
        self.assertEqual(1, len(self.site.requests))

    def test_a_malformed_redirect_stops_like_any_other_failure(self):
        self.site.faults = {1: (302, {"Location": "//["})}
        self.assert_stops(1)

    def test_a_failed_probe_follows_a_longer_retry_after_and_the_limits(self):
        # 試探失敗：加倍與 Retry-After 取較長的；前一次太短也至少當 60 秒；總長有上限。
        for written, until, header, expected in ((0, DAY, str(5 * DAY), 5 * DAY),
                                                 (0, DAY, "60", 2 * DAY),
                                                 (0, 0, None, 120),
                                                 (0, 300 * DAY, None, 366 * DAY)):
            with self.subTest(until=until, header=header):
                self.site.requests.clear()
                self.time = START
                self.root = self.root.with_name(f"cache-limits-{until}-{header}")
                self.root.mkdir(parents=True)
                (self.root / "cooldown.json").write_text(
                    json.dumps({"written_at": written, "until": until}), encoding="utf-8")
                self.site.faults = {1: (429, {"Retry-After": header} if header else {})}
                self.assert_stops(1)
                self.assertEqual(START + expected, self.cooldown()["until"])

    def test_the_cooldown_stays_until_the_probe_has_succeeded(self):
        self.block()
        self.time += DAY
        fetcher = self.fetcher()
        seen = []
        fetch = fetcher._fetch

        def watching(path, previous):
            seen.append(self.cooldown() is not None)
            fetch(path, previous)
        fetcher._fetch = watching
        self.assertEqual(4, fetcher.run())
        self.assertEqual([True, False, False, False], seen)

    def test_after_the_cooldown_a_failed_probe_doubles_it(self):
        for fault in ((429, {}), (500, {}), "drop", "wrong"):
            with self.subTest(fault=fault):
                self.site.requests.clear()
                self.time = START
                self.root = self.root.with_name(f"cache-probe-{fault}")
                self.block()
                self.time += DAY
                self.site.faults = {2: fault}
                self.assert_stops(1)
                self.assertEqual(self.time + 2 * DAY, self.cooldown()["until"])
                self.time += 2 * DAY
                self.site.faults = {3: (403, {})}
                self.assert_stops(1)
                self.assertEqual(self.time + 4 * DAY, self.cooldown()["until"])

    def test_after_the_cooldown_a_good_probe_lifts_it(self):
        self.block()
        self.time += DAY
        self.assertEqual(4, self.fetcher().run())
        self.assertIsNone(self.cooldown())

    def test_two_processes_do_not_fetch_at_once(self):
        first = self.fetcher()
        first.sleep = lambda _: self.assert_stops(0)
        self.assertEqual(4, first.run())

    def test_files_another_process_just_fetched_are_not_fetched_again(self):
        first = self.fetcher()
        missing = first.missing
        calls = []

        def missing_then_someone_else_finishes():
            result = missing()
            if not calls:
                calls.append(1)
                self.assertEqual(4, self.fetcher().run())
            return result
        first.missing = missing_then_someone_else_finishes
        self.assertEqual(0, first.run())
        self.assertEqual(4, len(self.site.requests))

    def test_requests_are_spaced_out(self):
        waits = []
        fetcher = self.fetcher()
        fetcher.sleep = waits.append
        fetcher.run()
        self.assertEqual([2, 2, 2], waits)

    def test_the_exit_status(self):
        # main() 用預設值建 Fetcher；換掉預設值，才不會連到真的網站。
        with mock.patch.multiple(fetch_sources, SOURCES=SOURCES, cache_root=lambda: self.root), \
                mock.patch.object(Fetcher.__init__, "__defaults__",
                                  ("c1", None, self.site.url, time.time, lambda _: None)), \
                contextlib.redirect_stdout(io.StringIO()), \
                contextlib.redirect_stderr(io.StringIO()):
            self.site.faults = {1: (500, {})}
            for arguments, status in ((["--help"], 0), (["--dry-run"], 2), (["x"], 2)):
                with self.subTest(arguments), self.assertRaises(SystemExit) as stopped:
                    fetch_sources.main(arguments)
                self.assertEqual(status, stopped.exception.code)
            self.assertEqual([], self.site.requests)
            self.assertEqual(1, fetch_sources.main([]))
            self.assertEqual(0, fetch_sources.main([]))
            # 本機檔案錯誤：不留 traceback，也不是成功。
            (self.root / "c1/dir/file0.txt").write_bytes(b"damaged")
            (self.root / "requests.log").unlink()
            (self.root / "requests.log").mkdir()
            error = io.StringIO()
            with contextlib.redirect_stderr(error):
                self.assertEqual(1, fetch_sources.main([]))
            self.assertIn("本機檔案錯誤", error.getvalue())
        self.assertTrue(all(path.startswith("/c1/") for path in self.site.requests))

    def test_the_cache_is_shared_by_all_worktrees(self):
        self.assertTrue(fetch_sources.cache_root().is_absolute())
        with mock.patch.dict("os.environ", XDG_CACHE_HOME="relative/cache"):
            self.assertTrue(fetch_sources.cache_root().is_absolute())
        with mock.patch.dict("os.environ", XDG_CACHE_HOME="/somewhere"):
            self.assertEqual(pathlib.Path("/somewhere/bopomofobruce/bopomola"),
                             fetch_sources.cache_root())
        repository = pathlib.Path(__file__).resolve().parents[4]
        self.assertNotIn(repository, fetch_sources.cache_root().parents)

    def test_a_cache_inside_the_repository_is_refused(self):
        repository = pathlib.Path(__file__).resolve().parents[4]
        self.assertTrue((repository / "settings.gradle.kts").is_file())
        with tempfile.TemporaryDirectory() as outside:
            link = pathlib.Path(outside) / "link"
            link.symlink_to(repository, target_is_directory=True)
            for base in (repository, repository / "build", link):
                with self.subTest(base=base), \
                        mock.patch.dict("os.environ", XDG_CACHE_HOME=str(base)):
                    with self.assertRaisesRegex(OSError, "repo 裡面"):
                        fetch_sources.cache_root()
                    error = io.StringIO()
                    with contextlib.redirect_stderr(error):
                        self.assertEqual(1, fetch_sources.main([]))
                    self.assertIn("repo 裡面", error.getvalue())

    def test_a_cache_inside_any_checkout_is_refused(self):
        with tempfile.TemporaryDirectory() as parent:
            for name, make in (("checkout", pathlib.Path.mkdir), ("worktree", pathlib.Path.touch)):
                other = pathlib.Path(parent, name)
                other.mkdir()
                make(other / ".git")  # worktree 的 .git 是檔案
                with self.subTest(name), \
                        mock.patch.dict("os.environ", XDG_CACHE_HOME=str(other / "cache")), \
                        self.assertRaisesRegex(OSError, "repo 裡面"):
                    fetch_sources.cache_root()

    def test_another_case_of_the_same_directory_is_still_inside(self):
        with tempfile.TemporaryDirectory() as parent:
            repository = pathlib.Path(parent) / "Repo"
            (repository / ".git").mkdir(parents=True)
            other = pathlib.Path(parent) / "rEPO"
            if not other.exists():
                self.skipTest("這個檔案系統分大小寫")
            with mock.patch.dict("os.environ", XDG_CACHE_HOME=str(other / "cache")):
                with self.assertRaisesRegex(OSError, "repo 裡面"):
                    fetch_sources.cache_root()

    def test_the_pinned_table(self):
        self.assertEqual(13, len(fetch_sources.SOURCES))
        self.assertRegex(fetch_sources.COMMIT, r"^[0-9a-f]{40}$")
        for digest in fetch_sources.SOURCES.values():
            self.assertRegex(digest, r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()
