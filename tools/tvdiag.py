#!/usr/bin/env python3
"""Read TV Diagnostics HUD samples from an Android TV logcat buffer.

The TV Diagnostics overlay (package ``local.mitv.diagnostics``, version 0.1.6
or newer) publishes one JSON line per second to the main logcat buffer under
the tag ``TvDiag`` while its collector runs. This script reads those lines
from a host that has ``adb``. It is strictly read-only: nothing is started or
stopped on the TV and nothing is written there. Starting and stopping the
collector happens on the TV itself and is out of scope here.

Modes:
  snapshot   the newest sample; refuses a stale one, one from another boot,
             or a TV with no collector publishing
  dump       everything the buffer still holds; -L reads the previous boot
  watch      follow new lines until Ctrl-C or --seconds elapses

Device selection: pass --serial (before or after the mode) or export
ANDROID_SERIAL; with neither, adb must resolve a single device on its own.

Output: every TvDiag line (sample, meta, stopped, status) becomes one JSON
object per line on stdout, the log payload extended with log_epoch (logcat
wall-clock stamp) and log_pid. Filter on "type" == "sample" for readings.
"meta" carries per-field sources and app_version, "stopped" marks a clean
collector shutdown with last_sequence, "status" marks a not-ready collector.

Logcat lines survive their process, so the newest buffered sample can be
minutes old. snapshot checks freshness against the TV's own uptime scale
(/proc/uptime and sampled_elapsed_ms share one clock) and against boot_id;
treat a value as current only after snapshot accepts it. Overlay versions
older than 0.1.6 wrote files instead of logcat and are invisible here.

Example:
  tvdiag.py snapshot | jq '{sequence, cpu_load_pct, cpu_temp_c}'
"""
import argparse
import json
import os
import re
import subprocess
import sys
import threading

TAG = "TvDiag"
# -t counts buffered input lines before the tag filter; 1500 is roughly
# 20 seconds of this TV's vendor chatter, so the newest sample survives.
TAIL = 1500
DEFAULT_MAX_AGE = 5.0
LINE = re.compile(r"^\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+[A-Z]\s+" + TAG + r"\s+: (.*)$")
FILTER = [TAG + ":I", "*:S"]


def adb_argv(serial):
    argv = ["adb"]
    if serial:
        argv += ["-s", serial]
    return argv


def shell(adb, command):
    """Run one read-only adb shell command and return its text."""
    return subprocess.check_output(adb + ["shell", command], text=True, encoding="utf-8", errors="replace", timeout=30)


def popen(argv):
    return subprocess.Popen(argv, stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace", bufsize=1)


def parse(text):
    """Yield one dict per TvDiag logcat line, plus log_epoch and log_pid."""
    for raw in text.splitlines():
        hit = LINE.match(raw)
        if not hit:
            continue
        try:
            record = json.loads(hit.group(3))
        except ValueError:
            print("skipped a damaged logcat line: " + raw[:80], file=sys.stderr)
            continue
        if not isinstance(record, dict):
            continue
        record["log_epoch"] = float(hit.group(1))
        record["log_pid"] = int(hit.group(2))
        yield record


def emit(record):
    print(json.dumps(record, separators=(",", ":"), ensure_ascii=False), flush=True)


def snapshot(adb, args, out):
    """Print the newest buffered sample after freshness checks."""
    text = shell(adb, "cut -d' ' -f1 /proc/uptime; cat /proc/sys/kernel/random/boot_id; "
                      "logcat -d -b main -v threadtime -v epoch -t %d -s TvDiag:I *:S" % TAIL)
    lines = text.splitlines()
    uptime_ms, boot = float(lines[0]) * 1000, lines[1].strip()
    newest = None
    for record in parse("\n".join(lines[2:])):
        if record.get("type") == "sample":
            newest = record
    if newest is None:
        sys.exit("no TvDiag sample in the logcat buffer: the overlay collector is not "
                 "running or its lines have already left the buffer")
    if newest.get("boot_id") != boot:
        sys.exit("newest sample is from another boot (%s)" % newest.get("boot_id"))
    age = (uptime_ms - newest["sampled_elapsed_ms"]) / 1000
    if age < 0 or age > args.max_age:
        sys.exit("newest sample is %.1f s away from now (sequence %s): not a current "
                 "reading" % (abs(age), newest.get("sequence")))
    out(newest)


def dump(adb, args, out):
    """Print what the log buffer still holds, newest filtering optional."""
    last_boot = "-L " if args.last_boot else ""
    text = shell(adb, "date +%s; logcat -d " + last_boot
                      + "-b main -v threadtime -v epoch -s TvDiag:I *:S")
    lines = text.splitlines()
    now = float(lines[0])
    kept = 0
    for record in parse("\n".join(lines[1:])):
        if args.since is not None and record["log_epoch"] < now - args.since:
            continue
        out(record)
        kept += 1
    if not kept:
        print("no TvDiag lines in the requested window", file=sys.stderr)


def watch(adb, args, out):
    """Follow live TvDiag lines until Ctrl-C or --seconds elapses."""
    # -T 1 resumes at the newest buffered line so a watch shows only new
    # lines; --backlog replays the whole buffer from the oldest entry.
    start = [] if args.backlog else ["-T", "1"]
    stream = popen(adb + ["logcat", "-v", "threadtime", "-v", "epoch"] + start + ["-s"] + FILTER)
    stop = threading.Timer(args.seconds, stream.terminate) if args.seconds else None
    try:
        if stop:
            stop.start()
        for raw in stream.stdout:
            for record in parse(raw):
                out(record)
    except KeyboardInterrupt:
        pass
    finally:
        if stop:
            stop.cancel()
        stream.terminate()
        stream.wait(timeout=10)


def build_parser():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", help="adb serial number of the TV (overrides $ANDROID_SERIAL)")
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--serial", default=argparse.SUPPRESS, help="adb serial number of the TV")
    sub = parser.add_subparsers(dest="mode", required=True)
    snap = sub.add_parser("snapshot", parents=[common],
                          help="print the newest sample, refusing a stale one")
    snap.add_argument("--max-age", type=float, default=DEFAULT_MAX_AGE,
                      help="oldest acceptable sample age in seconds (default %(default)s)")
    dump_p = sub.add_parser("dump", parents=[common],
                            help="print everything the buffer still holds")
    dump_p.add_argument("--since", type=float, help="skip lines older than this many seconds")
    dump_p.add_argument("-L", "--last-boot", action="store_true",
                        help="read the previous boot's buffer")
    watch_p = sub.add_parser("watch", parents=[common], help="follow new lines live")
    watch_p.add_argument("--seconds", type=float, help="stop after this many seconds")
    watch_p.add_argument("--backlog", action="store_true",
                         help="start at the oldest buffered line instead of now")
    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    serial = args.serial or os.environ.get("ANDROID_SERIAL")
    adb = adb_argv(serial)
    {"snapshot": snapshot, "dump": dump, "watch": watch}[args.mode](adb, args, emit)


if __name__ == "__main__":
    main()
