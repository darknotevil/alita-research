#!/usr/bin/env python3
"""Offline tests for tvdiag.py: synthetic logcat text and a mocked adb.

Run from the repository root:
  python3 -m unittest discover tools
or directly:
  python3 tools/test_tvdiag.py

No device, network or adb binary is touched; every host command path is
replaced by an in-process fake.
"""
import argparse
import io
import json
import os
import sys
import unittest
from contextlib import redirect_stderr
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import tvdiag

BOOT = "synthetic-boot"
OTHER_BOOT = "previous-boot"
SERIAL = "tv-01"


def log_line(epoch, pid, payload, prio="I"):
    return "         %.3f %d 12422 %s TvDiag  : %s" % (epoch, pid, prio, payload)


def sample_line(epoch, pid, sequence, elapsed, boot=BOOT):
    payload = json.dumps({"type": "sample", "schema": 1, "sequence": sequence,
                          "sampled_elapsed_ms": elapsed, "boot_id": boot,
                          "cpu_load_pct": 12.5})
    return log_line(epoch, pid, payload)


def meta_line(epoch, pid):
    payload = json.dumps({"type": "meta", "schema": 1, "sequence": 1,
                          "sampled_elapsed_ms": 1000, "boot_id": BOOT,
                          "app_version": "0.1.6-alita", "hidden": False,
                          "sources": {"cpu_load_pct": "/proc/stat delta"}})
    return log_line(epoch, pid, payload)


def stopped_line(epoch, pid, last_sequence):
    payload = json.dumps({"type": "stopped", "last_sequence": last_sequence,
                          "stopped_elapsed_ms": 545428})
    return log_line(epoch, pid, payload)


def status_line(epoch, pid):
    return log_line(epoch, pid, json.dumps({"type": "status", "schema": 1}), prio="W")


class FakeShell:
    """Replaces tvdiag.shell and records every command it sees."""

    def __init__(self, reply):
        self.reply, self.commands = reply, []

    def __call__(self, adb, command):
        self.commands.append((list(adb), command))
        return self.reply


class FakeStream:
    """Replaces tvdiag.popen with an already-buffered stream."""

    def __init__(self, lines):
        self.stdout = iter(lines)
        self.argv = None
        self.terminate_calls = 0

    def __call__(self, argv):
        self.argv = list(argv)
        return self

    def terminate(self):
        self.terminate_calls += 1

    def wait(self, timeout=None):
        return 0


class ParseTests(unittest.TestCase):
    def test_mixed_buffer(self):
        text = "\n".join([
            "05-12 21:03:47.123  480  480 D vendor  : noise",
            meta_line(1000.0, 401),
            sample_line(1001.0, 401, 1, 1000),
            "05-12 21:03:48.000  480  480 I TvDiag  : {broken",
            log_line(1002.0, 401, "[1, 2]"),
            status_line(1003.0, 401),
            sample_line(1004.0, 401, 3, 4000),
            stopped_line(1005.0, 401, 3),
        ])
        with redirect_stderr(io.StringIO()):
            records = list(tvdiag.parse(text))
        self.assertEqual([r["type"] for r in records],
                         ["meta", "sample", "status", "sample", "stopped"])
        self.assertEqual(records[-2]["log_epoch"], 1004.0)
        self.assertEqual(records[-2]["log_pid"], 401)
        self.assertEqual(records[-1]["last_sequence"], 3)

    def test_damaged_line_is_reported(self):
        err = io.StringIO()
        with redirect_stderr(err):
            records = list(tvdiag.parse(log_line(1.0, 9, "{oops")))
        self.assertEqual(records, [])
        self.assertIn("skipped", err.getvalue())


class SnapshotTests(unittest.TestCase):
    def buffer(self, uptime, boot, log_text):
        return "%.6f\n%s\n%s\n" % (uptime, boot, log_text)

    def run_snapshot(self, text, extra=()):
        fake = FakeShell(text)
        records = []
        argv = ["snapshot"] + list(extra)
        with mock.patch.object(tvdiag, "shell", fake):
            tvdiag.snapshot(["adb", "-s", SERIAL],
                            tvdiag.build_parser().parse_args(argv),
                            records.append)
        return fake, records

    def test_fresh_sample_is_emitted(self):
        text = self.buffer(543.600000, BOOT,
                           meta_line(540.0, 401) + "\n" + sample_line(543.0, 401, 74, 543000))
        fake, records = self.run_snapshot(text)
        self.assertEqual(len(records), 1)
        self.assertEqual(records[0]["sequence"], 74)
        # One read-only command: uptime, boot id, buffered logcat dump.
        self.assertEqual(len(fake.commands), 1)
        adb, command = fake.commands[0]
        self.assertEqual(adb, ["adb", "-s", SERIAL])
        self.assertIn("/proc/uptime", command)
        self.assertIn("boot_id", command)
        self.assertIn("logcat -d -b main", command)
        self.assertNotIn("logcat -L", command)
        self.assertNotIn("am ", command)

    def test_newest_of_several_samples_wins(self):
        text = self.buffer(10.0, BOOT,
                           sample_line(8.0, 401, 1, 8000) + "\n" + sample_line(9.5, 401, 2, 9500))
        _, records = self.run_snapshot(text)
        self.assertEqual(records[0]["sequence"], 2)

    def test_age_exactly_at_limit_passes(self):
        text = self.buffer(10.0, BOOT, sample_line(9.0, 401, 1, 5000))
        _, records = self.run_snapshot(text, ["--max-age", "5"])
        self.assertEqual(len(records), 1)

    def test_stale_sample_is_refused(self):
        text = self.buffer(543.6, BOOT, sample_line(500.0, 401, 1, 500000))
        with self.assertRaises(SystemExit) as ctx:
            self.run_snapshot(text)
        self.assertIn("43.6 s", str(ctx.exception))

    def test_other_boot_is_refused(self):
        text = self.buffer(543.6, BOOT, sample_line(543.0, 401, 1, 543000, boot=OTHER_BOOT))
        with self.assertRaises(SystemExit) as ctx:
            self.run_snapshot(text)
        self.assertIn("another boot", str(ctx.exception))

    def test_no_sample_is_refused(self):
        text = self.buffer(543.6, BOOT, meta_line(543.0, 401))
        with self.assertRaises(SystemExit) as ctx:
            self.run_snapshot(text)
        self.assertIn("no TvDiag sample", str(ctx.exception))


class DumpTests(unittest.TestCase):
    def run_dump(self, lines, extra=()):
        text = "1000\n" + "\n".join(lines) + "\n"
        fake = FakeShell(text)
        records = []
        with mock.patch.object(tvdiag, "shell", fake):
            tvdiag.dump(["adb"], tvdiag.build_parser().parse_args(["dump"] + list(extra)),
                        records.append)
        return fake, records

    def test_since_keeps_recent_lines_only(self):
        lines = [sample_line(800.0, 401, 1, 1), sample_line(999.5, 401, 2, 2),
                 stopped_line(999.9, 401, 2)]
        _, records = self.run_dump(lines, ["--since", "100"])
        self.assertEqual([r["sequence"] if r["type"] == "sample" else r["type"]
                          for r in records], [2, "stopped"])

    def test_without_since_keeps_everything(self):
        lines = [sample_line(1.0, 401, 1, 1), meta_line(2.0, 401)]
        _, records = self.run_dump(lines)
        self.assertEqual(len(records), 2)

    def test_last_boot_flag_reaches_logcat(self):
        fake, _ = self.run_dump([stopped_line(1.0, 401, 1)], ["-L"])
        self.assertIn("logcat -d -L -b main", fake.commands[0][1])

    def test_empty_window_is_reported(self):
        err = io.StringIO()
        with redirect_stderr(err):
            _, records = self.run_dump([sample_line(1.0, 401, 1, 1)], ["--since", "5"])
        self.assertEqual(records, [])
        self.assertIn("no TvDiag lines", err.getvalue())


class WatchTests(unittest.TestCase):
    def run_watch(self, lines, extra=()):
        fake = FakeStream([line + "\n" for line in lines])
        records = []
        argv = ["watch"] + list(extra)
        with mock.patch.object(tvdiag, "popen", fake):
            tvdiag.watch(["adb", "-s", SERIAL],
                         tvdiag.build_parser().parse_args(argv),
                         records.append)
        return fake, records

    def test_lines_become_records(self):
        lines = [sample_line(1.0, 401, 1, 1000), "noise\n", status_line(2.0, 401)]
        _, records = self.run_watch(lines, ["--seconds", "30"])
        self.assertEqual([r["type"] for r in records], ["sample", "status"])

    def test_default_starts_at_newest_buffered_line(self):
        fake, _ = self.run_watch([sample_line(1.0, 401, 1, 1000)])
        self.assertIn("-T", fake.argv)
        self.assertEqual(fake.argv[fake.argv.index("-T") + 1], "1")
        self.assertIn("TvDiag:I", fake.argv)
        self.assertIn("*:S", fake.argv)
        self.assertIn("logcat", fake.argv)

    def test_backlog_replays_the_buffer(self):
        fake, _ = self.run_watch([sample_line(1.0, 401, 1, 1000)], ["--backlog"])
        self.assertNotIn("-T", fake.argv)

    def test_seconds_sets_a_stopper(self):
        fake, _ = self.run_watch([sample_line(1.0, 401, 1, 1000)], ["--seconds", "60"])
        # The stream ends first, so the 60 s timer is canceled before firing;
        # only the cleanup stop remains.
        self.assertEqual(fake.terminate_calls, 1)


class CliTests(unittest.TestCase):
    def test_serial_before_and_after_mode(self):
        for argv in (["--serial", SERIAL, "snapshot"], ["snapshot", "--serial", SERIAL]):
            args = tvdiag.build_parser().parse_args(argv)
            self.assertEqual(args.mode, "snapshot")
            self.assertEqual(args.serial, SERIAL)

    def test_serial_falls_back_to_environment(self):
        args = tvdiag.build_parser().parse_args(["watch", "--seconds", "1"])
        self.assertIsNone(args.serial)
        with mock.patch.dict(os.environ, {"ANDROID_SERIAL": SERIAL}):
            serial = args.serial or os.environ.get("ANDROID_SERIAL")
        self.assertEqual(serial, SERIAL)
        self.assertEqual(tvdiag.adb_argv(serial), ["adb", "-s", SERIAL])
        self.assertEqual(tvdiag.adb_argv(None), ["adb"])

    def test_main_resolves_serial_and_routes_mode(self):
        with mock.patch.dict(os.environ, {"ANDROID_SERIAL": SERIAL}), \
                mock.patch.object(tvdiag, "snapshot") as snap:
            tvdiag.main(["snapshot", "--max-age", "3"])
        adb, args, out = snap.call_args[0]
        self.assertEqual(adb, ["adb", "-s", SERIAL])
        self.assertEqual(args.max_age, 3.0)
        self.assertEqual(out, tvdiag.emit)


if __name__ == "__main__":
    unittest.main()
