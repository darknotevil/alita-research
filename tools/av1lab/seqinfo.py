#!/usr/bin/env python3
"""Print use_128x128_superblock / enable_cdef from an AV1 mp4's sequence header."""
import subprocess, sys, os

class BR:
    def __init__(s, d): s.d, s.p = d, 0
    def f(s, n):
        v = 0
        for _ in range(n):
            v = (v << 1) | ((s.d[s.p >> 3] >> (7 - (s.p & 7))) & 1); s.p += 1
        return v

def parse_seq(b):
    prof = b.f(3); still = b.f(1); reduced = b.f(1)
    if reduced:
        b.f(5)
    else:
        timing = b.f(1)
        assert not timing, "timing_info unsupported here"
        initial_display_delay_present = b.f(1)
        ops = b.f(5) + 1
        for i in range(ops):
            b.f(12)                      # operating_point_idc
            lvl = b.f(5)
            if lvl > 7: b.f(1)           # seq_tier
            if initial_display_delay_present and b.f(1): b.f(4)
    wbits = b.f(4) + 1; hbits = b.f(4) + 1
    b.f(wbits); b.f(hbits)               # max_frame_width/height_minus_1
    if not reduced:
        if b.f(1):                       # frame_id_numbers_present_flag
            b.f(4); b.f(3)
    sb128 = b.f(1)
    b.f(1); b.f(1)                       # filter_intra, intra_edge_filter
    if not reduced:
        b.f(1); b.f(1); b.f(1); b.f(1)   # interintra, masked, warped, dual_filter
        order_hint = b.f(1)
        if order_hint: b.f(1); b.f(1)    # jnt_comp, ref_frame_mvs
        csct = b.f(1); force_sct = 2 if csct else b.f(1)
        if force_sct > 0:
            cim = b.f(1)
            if not cim: b.f(1)
        if order_hint: b.f(3)
    b.f(1)                               # enable_superres
    cdef = b.f(1)
    rest = b.f(1)
    return sb128, cdef, rest

for path in sys.argv[1:]:
    d = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-c:v", "copy", "-f", "obu", "pipe:1"], check=True, stdout=subprocess.PIPE).stdout
    i = 0
    got = None
    while i < len(d) and got is None:
        hdr = d[i]; otype = (hdr >> 3) & 0xF; has_size = (hdr >> 1) & 1
        j = i + 1
        if (hdr >> 2) & 1: j += 1        # extension
        sz = 0
        if has_size:
            shift = 0
            while True:
                byte = d[j]; j += 1
                sz |= (byte & 0x7F) << shift; shift += 7
                if not byte & 0x80: break
        else:
            sz = len(d) - j
        if otype == 1:
            got = parse_seq(BR(d[j:j + sz]))
        i = j + sz
    sb128, cdef, rest = got
    print(f"{os.path.basename(path):28s} use_128x128_superblock={sb128} enable_cdef={cdef} enable_restoration={rest}")
