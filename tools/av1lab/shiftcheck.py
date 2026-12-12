#!/usr/bin/env python3
import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from crccheck import host_crcs, tv_crcs
for local in sys.argv[1:]:
    remote = "/data/local/tmp/av1lab/" + os.path.basename(local)
    ref, (w, h) = host_crcs(local)
    got = tv_crcs(remote)
    best = (0, -1)
    for s in range(-4, 5):
        m = sum(1 for i in range(len(ref)) if 0 <= i + s < len(got) and ref[i] == got[i + s])
        if m > best[1]: best = (s, m)
    at0 = sum(1 for i in range(min(len(ref), len(got))) if ref[i] == got[i])
    print(f"{os.path.basename(local):22s} host={len(ref)} tv={len(got)} match@0={at0}/{len(ref)} bestshift={best[0]} match={best[1]}/{len(ref)}")
