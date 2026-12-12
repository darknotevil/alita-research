#!/usr/bin/env python3
"""Read use_128x128_superblock straight out of the av1C box (= ExoPlayer's
Format.initializationData for AV1)."""
import sys, os
src = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "seqinfo.py")).read().split("for path in sys.argv")[0]
ns = {}; exec(src, ns); BR, parse_seq = ns["BR"], ns["parse_seq"]

def from_bytes(d):
    i = d.find(b"av1C")
    if i < 0: return None, None
    p = i + 4 + 4                      # 'av1C' tag + 4-byte AV1CodecConfigurationRecord header
    h = d[p]; otype = (h >> 3) & 0xF; has_size = (h >> 1) & 1
    j = p + 1
    if (h >> 2) & 1: j += 1
    sz = 0
    if has_size:
        sh = 0
        while True:
            b = d[j]; j += 1; sz |= (b & 0x7F) << sh; sh += 7
            if not b & 0x80: break
    if otype != 1: return None, None
    return parse_seq(BR(d[j:j+sz])), i + 4 + 4 + (j - p) + sz

if __name__ == "__main__":
    for f in sys.argv[1:]:
        d = open(f, "rb").read()
        r, need = from_bytes(d)
        print(f"{os.path.basename(f):24s} {'sb128=%d cdef=%d' % (r[0], r[1]) if r else 'FAILED':22s} av1C ends at byte {need}")
