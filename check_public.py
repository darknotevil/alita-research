#!/usr/bin/env python3
"""Check the parent Git index before publishing. Does not read submodule files."""
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


BLOCKED = re.compile(
    r"(?i)(^|/)(\.agent|\.env[^/]*|logs?|dumps?|evidence|validation|sysroot|"
    r"jadx[^/]*|smali[^/]*|build|out|research|secrets?\.properties|local\.properties)(/|$)"
    r"|\.(apk|idsig|dex|smali|vdex|odex|oat|class|so|ko|jar|aar|img|bin|zip|7z|"
    r"jks|keystore|ks|pem|key|p12|log|csv|jsonl|pcap|mp4|wav|pcm)$"
)
SENSITIVE = re.compile(
    rb"(?i)/(?:home|Users)/[^/\s]+/|\b[\w-]+\.lan\b|"
    rb"\b(?:192\.168|10\.\d+|172\.(?:1[6-9]|2\d|3[01]))\.\d+\.\d+\b|"
    rb"\b(?:[a-f0-9]{2}:){5}[a-f0-9]{2}\b|"
    rb"\b[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\b|"
    rb"(?:serial(?:no|number)?|android_id|imei)\s*[:=]\s*['\"]?[a-z0-9]{8,}\b|"
    rb"-----BEGIN [A-Z ]*PRIVATE KEY-----|github_pat_[\w]{20,}|gh[pousr]_[\w]{20,}|"
    rb"https?://[^/\s]+@"
)


def main():
    failures = []
    count = 0
    links = set()
    for entry in git("ls-files", "-s", "-z").split(b"\0"):
        if not entry:
            continue
        meta, raw = entry.split(b"\t", 1)
        mode, oid, stage = meta.decode().split()
        path = raw.decode()
        if stage != "0":
            failures.append((path, "unmerged index"))
        elif mode == "160000":
            links.add(path)
        elif mode == "120000" or BLOCKED.search(path):
            failures.append((path, "private path, artifact or symlink"))
        else:
            count += 1
            data = git("cat-file", "blob", oid)
            if b"\0" in data or len(data) > 1024 * 1024:
                failures.append((path, "binary or large file"))
            for line, value in enumerate(data.splitlines(), 1):
                if SENSITIVE.search(value):
                    failures.append((path, f"review line {line}"))
    config = git("config", "--blob", ":.gitmodules", "--get-regexp", r"^submodule\..*\.(path|url)$")
    fields = dict(line.split(" ", 1) for line in config.decode().splitlines())
    paths = {v for k, v in fields.items() if k.endswith(".path")}
    for key, path in fields.items():
        if key.endswith(".path"):
            url = fields.get(key[:-4] + "url", "")
            if not re.fullmatch(r"https://(?:github\.com|android\.googlesource\.com)/[\w./-]+", url):
                failures.append((path, "check submodule URL"))
    for path in links ^ paths:
        failures.append((path, "gitlink and .gitmodules disagree"))
    for path, issue in failures:
        print(f"{path}: {issue}", file=sys.stderr)
    print(f"{count} parent files, {len(links)} gitlinks, {len(failures)} flags")
    return int(bool(failures))


if __name__ == "__main__":
    sys.exit(main())
