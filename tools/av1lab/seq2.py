#!/usr/bin/env python3
"""Sequence-header flags for AV1 in any container, via an IVF remux."""
import subprocess, sys, os, importlib.util, struct
src = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "seqinfo.py")).read().split("for path in sys.argv")[0]
ns = {}; exec(src, ns)
BR, parse_seq = ns["BR"], ns["parse_seq"]

def obus(buf):
    p = 0
    while p < len(buf):
        hdr = buf[p]; otype = (hdr >> 3) & 0xF; has_size = (hdr >> 1) & 1
        j = p + 1
        if (hdr >> 2) & 1: j += 1
        if has_size:
            sz = 0; shift = 0
            while True:
                b = buf[j]; j += 1
                sz |= (b & 0x7F) << shift; shift += 7
                if not b & 0x80: break
        else:
            sz = len(buf) - j
        yield otype, buf[j:j + sz]
        p = j + sz

for path in sys.argv[1:]:
    d = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-c:v", "copy", "-f", "ivf", "pipe:1"], check=True, stdout=subprocess.PIPE).stdout
    p = 32; got = None
    while p + 12 <= len(d) and got is None:
        sz = struct.unpack("<I", d[p:p+4])[0]; p += 12
        for t, payload in obus(d[p:p+sz]):
            if t == 1:
                got = parse_seq(BR(payload)); break
        p += sz
    wh = subprocess.run(["ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=width,height","-of","csv=p=0",path],
                        capture_output=True, text=True).stdout.strip().replace(",", "x")
    if got:
        sb128, cdef, rest = got
        h = int(wh.split("x")[1]); sb = 128 if sb128 else 64; rows = -(-h // sb)
        print(f"{os.path.basename(path):20s} {wh:10s} SB={sb:3d} cdef={cdef} restoration={rest} rows={rows:3d}")
    else:
        print(f"{os.path.basename(path):20s} {wh:10s} no sequence header found")
