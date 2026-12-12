#!/usr/bin/env python3
"""HEAD-sweep the OTA CDN and write a build timeline CSV.

    ./sweep.py --start 6117 --end 7428
    ./sweep.py --device alita --types user --start 7300 --end 7440 --out data/tail.csv

Every hit is a package that exists on the CDN, whether or not the upgrade API
ever advertises it.  Run this serially (--workers 1) when a result looks flaky:
high concurrency has produced false 0/404s on this CDN before.
"""
import argparse
import csv
import sys

import otalib


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--device", default="alita")
    ap.add_argument("--start", type=int, required=True)
    ap.add_argument("--end", type=int, required=True)
    ap.add_argument("--types", default="user,userdebug")
    ap.add_argument("--kind", default="full", help="full | incremental")
    ap.add_argument("--workers", type=int, default=24)
    ap.add_argument("--out", default="data/timeline.csv")
    ap.add_argument("--hits-only", action="store_true", default=True)
    args = ap.parse_args()

    types = [t for t in args.types.split(",") if t]
    jobs = [(i, t) for i in range(args.start, args.end + 1) for t in types]

    def probe(job):
        incr, bt = job
        url = otalib.package_url(args.device, incr, bt, args.kind)
        status, size, lm = otalib.head(url)
        return {"device": args.device, "incremental": incr, "buildtype": bt,
                "status": status, "size": size, "last_modified": lm or "", "url": url}

    rows = []
    done = 0
    for row in otalib.parallel(probe, jobs, args.workers):
        done += 1
        if row["status"] == 200:
            rows.append(row)
        if done % 100 == 0:
            print(f"  {done}/{len(jobs)} probed, {len(rows)} hits", file=sys.stderr)

    rows.sort(key=lambda r: (r["incremental"], r["buildtype"]))
    with open(args.out, "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()) if rows else
                           ["device", "incremental", "buildtype", "status", "size", "last_modified", "url"])
        w.writeheader()
        w.writerows(rows)
    print(f"{len(rows)} packages exist out of {len(jobs)} probed -> {args.out}")


if __name__ == "__main__":
    main()
