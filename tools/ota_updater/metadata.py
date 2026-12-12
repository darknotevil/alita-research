#!/usr/bin/env python3
"""Enrich a timeline CSV with each package's own build metadata.

    ./metadata.py --in data/timeline.csv --out data/timeline_meta.csv

Pulls META-INF/com/android/metadata out of each remote zip by range request
(~3 small requests per package, nothing is downloaded in full) and records
post-build / post-security-patch-level / pre-device.

post-security-patch-level is a BRANCH MARKER, not a date: two hardware SKU
tracks share one incremental counter.  2020-01 is this TV's board (dz6k),
2020-05 is a different SKU lineup.  Do not read the counter as chronology.
"""
import argparse
import csv

import otalib

FIELDS = ["post-build", "post-build-incremental", "post-security-patch-level",
          "pre-device", "post-timestamp", "ota-type"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--in", dest="src", default="data/timeline.csv")
    ap.add_argument("--out", default="data/timeline_meta.csv")
    ap.add_argument("--buildtype", default="user", help="only enrich rows of this buildtype")
    ap.add_argument("--workers", type=int, default=12)
    args = ap.parse_args()

    with open(args.src) as f:
        rows = [r for r in csv.DictReader(f) if r["buildtype"] == args.buildtype]

    def fetch(row):
        out = dict(row)
        try:
            z = otalib.RemoteZip(row["url"])
            meta = otalib.parse_metadata(z.read("META-INF/com/android/metadata"))
            for k in FIELDS:
                out[k] = meta.get(k, "")
            out["error"] = ""
        except Exception as e:
            for k in FIELDS:
                out[k] = ""
            out["error"] = f"{type(e).__name__}: {e}"
        return out

    enriched = list(otalib.parallel(fetch, rows, args.workers))
    enriched.sort(key=lambda r: int(r["incremental"]))
    with open(args.out, "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(enriched[0].keys()))
        w.writeheader()
        w.writerows(enriched)

    branches = {}
    for r in enriched:
        branches[r["post-security-patch-level"]] = branches.get(r["post-security-patch-level"], 0) + 1
    print(f"{len(enriched)} packages -> {args.out}")
    print("branch (post-security-patch-level) histogram:", branches)


if __name__ == "__main__":
    main()
