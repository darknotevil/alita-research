#!/usr/bin/env python3
"""Does build N still ship calibration for our board?

    ./board_check.py --incr 7403 --board dz6k

Pulls only tvconfig.img out of the remote package and reports whether the board
codename appears in its model table and how many pq_/aq_/ldm_ blobs mention it.
A build that dropped the board is unflashable in practice: zero panel and audio
calibration for this hardware.
"""
import argparse
import re

import otalib


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--device", default="alita")
    ap.add_argument("--incr", required=True)
    ap.add_argument("--type", dest="buildtype", default="userdebug")
    ap.add_argument("--board", default="dz6k")
    args = ap.parse_args()

    url = otalib.package_url(args.device, args.incr, args.buildtype)
    z = otalib.RemoteZip(url)
    name = next((n for n in z.entries if n.endswith("tvconfig.img")), None)
    if not name:
        raise SystemExit(f"no tvconfig.img in {url}")

    blob = z.read(name)
    board = args.board.encode()
    hits = len(re.findall(re.escape(board), blob, re.IGNORECASE))
    model_row = re.search(rb"HARDWARE_ID\s*=\s*" + re.escape(board), blob, re.IGNORECASE)
    print(f"{args.device}-{args.incr}-{args.buildtype}: tvconfig.img {len(blob):,} B")
    print(f"  HARDWARE_ID={args.board} present: {'YES' if model_row else 'NO'}")
    print(f"  '{args.board}' string occurrences: {hits}")


if __name__ == "__main__":
    main()
