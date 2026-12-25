"""取檔腳本的停止條件測試。只連本機假伺服器。"""

import contextlib
import hashlib
import http.server
import io
import json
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
        self.assertTrue(all(line.endswith("\t200") for line in log), log)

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

    def test_default_cooldown_is_a_day_and_says_how_to_lift_it(self):
        self.block()
        cooldown = self.cooldown()
        self.assertEqual((START, START + DAY), (cooldown["written_at"], cooldown["until"]))
        self.assertIn("手動刪掉", cooldown["note"])
        self.assertIn("/c1/dir/file0.txt", cooldown["url"])

    def test_retry_after_is_followed(self):
        cases = {"7200": 7200, "Fri, 15 Jan 2027 09:00:00 GMT": 3600, "0": 60, "nonsense": DAY,
                 "9" * 400: 366 * DAY, "Fri, 31 Dec 9999 23:59:59 GMT": 366 * DAY}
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
        (self.root / "cooldown.json").write_text("{", encoding="utf-8")
        self.assert_stops(0)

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
        self.assertTrue(all(path.startswith("/c1/") for path in self.site.requests))

    def test_the_cache_is_shared_by_all_worktrees(self):
        self.assertTrue(fetch_sources.cache_root().is_absolute())
        repository = pathlib.Path(__file__).resolve().parents[4]
        self.assertNotIn(repository, fetch_sources.cache_root().parents)

    def test_the_pinned_table(self):
        self.assertEqual(13, len(fetch_sources.SOURCES))
        self.assertRegex(fetch_sources.COMMIT, r"^[0-9a-f]{40}$")
        for digest in fetch_sources.SOURCES.values():
            self.assertRegex(digest, r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()
