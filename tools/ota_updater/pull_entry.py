#!/usr/bin/env python3
"""Pull ONE file out of a remote OTA package without downloading the package.

    ./pull_entry.py --incr 7403 --type userdebug --list
    ./pull_entry.py --incr 7403 --type userdebug --entry tvconfig.img --out /tmp/tvconfig-7403.img

Use this to check a candidate build's board calibration before committing to a
1.4 GB download: pull tvconfig.img and look for the board codename in
config/model_sum.ini (see board_check.py).
"""
import argparse
import sys

import otalib


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--device", default="alita")
    ap.add_argument("--incr", required=True)
    ap.add_argument("--type", dest="buildtype", default="userdebug")
    ap.add_argument("--kind", default="full")
    ap.add_argument("--entry")
    ap.add_argument("--out")
    ap.add_argument("--list", action="store_true")
    args = ap.parse_args()

    url = otalib.package_url(args.device, args.incr, args.buildtype, args.kind)
    z = otalib.RemoteZip(url)

    if args.list or not args.entry:
        for name, e in sorted(z.entries.items(), key=lambda kv: -kv[1]["usize"]):
            print(f"{e['usize']:>13,}  {'stored' if e['method'] == 0 else 'deflate':8}  {name}")
        return

    data = z.read(args.entry)
    if args.out:
        with open(args.out, "wb") as f:
            f.write(data)
        print(f"{len(data):,} bytes -> {args.out}")
    else:
        sys.stdout.buffer.write(data)


if __name__ == "__main__":
    main()
