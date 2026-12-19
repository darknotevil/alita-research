#!/usr/bin/env python3
"""Read AVB metadata from local images without verifying signatures.

Usage: python3 tools/avbparse.py vbmeta.img boot.img system.img
Shows header and footer fields and a bounded descriptor summary.
Property values, kernel arguments, salts, digests and key bytes are omitted.
Exit codes: 0 if metadata was found, 1 for no metadata, 2 for usage or I/O errors.
"""

import os
import struct
import sys

VBMETA_MAGIC = b"AVB0"
FOOTER_MAGIC = b"AVBf"
HEADER_SIZE = 256
FOOTER_SIZE = 64
MAX_DESC_BYTES = 1 << 20
MAX_SCAN_BYTES = 4096

ALGORITHMS = {
    0: "NONE",
    1: "SHA256_RSA2048",
    2: "SHA256_RSA4096",
    3: "SHA256_RSA8192",
    4: "SHA512_RSA2048",
    5: "SHA512_RSA4096",
    6: "SHA512_RSA8192",
}

DESCRIPTOR_TYPES = {
    0: "property",
    1: "hashtree",
    2: "hash",
    3: "kernel-cmdline",
    4: "chain",
}


class ParseError(Exception):
    pass


def u(fmt, blob, off):
    need = struct.calcsize(">" + fmt)
    if off < 0 or off + need > len(blob):
        raise ParseError("truncated field")
    return struct.unpack_from(">" + fmt, blob, off)


def text(raw):
    s = raw.split(b"\x00", 1)[0].decode("latin-1")
    return "".join(ch if 32 <= ord(ch) < 127 else "?" for ch in s)


def read_piece(f, size, off, n):
    """Bounded read, never past end of file."""
    if off < 0 or n < 0 or off >= size:
        return b""
    n = min(n, size - off)
    f.seek(off)
    data = f.read(n)
    if len(data) != n:
        raise ParseError("short read")
    return data


def parse_footer(f, size):
    if size < FOOTER_SIZE:
        return None, False
    try:
        raw = read_piece(f, size, size - FOOTER_SIZE, FOOTER_SIZE)
    except ParseError:
        return None, True
    if raw[:4] != FOOTER_MAGIC:
        return None, False
    vmaj, vmin = u("II", raw, 4)
    orig, voff, vsz = u("QQQ", raw, 12)
    lines = [
        "footer  libavb  %d.%d  original_size  %d  vbmeta_offset  %d"
        "  vbmeta_size  %d" % (vmaj, vmin, orig, voff, vsz)
    ]
    if vsz > MAX_DESC_BYTES or voff + vsz > size:
        lines.append("note  footer vbmeta range exceeds file (truncated)")
    return lines, False


def parse_vbmeta(f, size, off):
    """Return (lines, found, truncated)."""
    lines = []
    if off < 0 or off + HEADER_SIZE > size:
        return ["note  vbmeta header truncated"], False, True
    try:
        h = read_piece(f, size, off, HEADER_SIZE)
    except ParseError:
        return ["note  vbmeta header truncated"], False, True
    if h[:4] != VBMETA_MAGIC:
        return lines, False, False
    vmaj, vmin = u("II", h, 4)
    auth_sz, aux_sz = u("QQ", h, 12)
    (alg,) = u("I", h, 28)
    fields = u("QQQQQQQQQQQ", h, 32)
    sig_off, sig_sz, pk_off, pk_sz, _pkm_off, _pkm_sz, desc_off, desc_sz = fields[2:10]
    (rbi,) = u("Q", h, 112)
    (flags,) = u("I", h, 120)
    (rbi_loc,) = u("I", h, 124)
    lines.append(
        "vbmeta  offset  %d  libavb  %d.%d  algorithm  %s"
        % (off, vmaj, vmin, ALGORITHMS.get(alg, "unknown(%d)" % alg))
    )
    lines.append(
        "auth_block  %d bytes  aux_block  %d bytes  key_public  %d bytes"
        "  signature  %d bytes" % (auth_sz, aux_sz, pk_sz, sig_sz)
    )
    lines.append(
        "rollback_index  %d  location  %d  flags  0x%x" % (rbi, rbi_loc, flags)
    )
    lines.append(
        "flags_meaning  hashtree_disabled  %s  verification_disabled  %s"
        % (bool(flags & 1), bool(flags & 2))
    )
    lines.append("release  %s" % (text(h[128:176]) or "(empty)"))
    truncated = False
    aux_base = off + HEADER_SIZE + auth_sz
    if aux_base + aux_sz > size or auth_sz + aux_sz + HEADER_SIZE > size:
        lines.append("note  auth or aux block extends past end of file")
        truncated = True
    want = min(desc_sz, MAX_DESC_BYTES)
    if desc_sz > MAX_DESC_BYTES:
        lines.append("note  descriptor table capped at %d bytes" % MAX_DESC_BYTES)
    if desc_sz:
        try:
            d = read_piece(f, size, aux_base + desc_off, want)
        except ParseError:
            lines.append("note  descriptor table truncated")
            return lines, True, True
        if len(d) < min(desc_sz, MAX_DESC_BYTES):
            lines.append("note  descriptor table truncated")
            truncated = True
        o = 0
        while o + 16 <= len(d):
            tag, nfollow = u("QQ", d, o)
            if nfollow > len(d) - (o + 16):
                lines.append("note  descriptor table truncated")
                truncated = True
                break
            body = d[o + 16:o + 16 + nfollow]
            kind = DESCRIPTOR_TYPES.get(tag, "unknown(%d)" % tag)
            try:
                lines.extend(describe(kind, body))
            except ParseError:
                lines.append("note  descriptor %s truncated" % kind)
                truncated = True
                break
            o += 16 + nfollow
    return lines, True, truncated


def describe(kind, body):
    if kind == "property":
        return ["descriptor  property  contents  omitted"]
    if kind == "kernel-cmdline":
        (_, klen) = u("II", body, 0)
        return ["descriptor  kernel-cmdline  contents  omitted  length  %d" % klen]
    if kind == "chain":
        rl, pnl, pkl = u("III", body, 0)
        name = text(body[76:76 + pnl])
        return [
            "descriptor  chain  partition  %s  rollback_location  %d"
            "  key_bytes  %d" % (name, rl, pkl)
        ]
    if kind == "hash":
        (img_sz,) = u("Q", body, 0)
        halg = text(body[8:40])
        pnl, _sl, _dl, hflags = u("IIII", body, 40)
        name = text(body[116:116 + pnl])
        return [
            "descriptor  hash  partition  %s  algorithm  %s  image_size  %d"
            "  flags  0x%x" % (name, halg, img_sz, hflags)
        ]
    if kind == "hashtree":
        (dmv,) = u("I", body, 0)
        (img_sz,) = u("Q", body, 4)
        halg = text(body[56:88])
        pnl, _sl, _dl, hflags = u("IIII", body, 88)
        name = text(body[164:164 + pnl])
        return [
            "descriptor  hashtree  partition  %s  algorithm  %s"
            "  dm_verity_version  %d  image_size  %d  flags  0x%x"
            % (name, halg, dmv, img_sz, hflags)
        ]
    return ["descriptor  %s  contents  omitted" % kind]


def summarize_file(path):
    """Return (lines, status). status is ok, no-metadata or error."""
    lines = []
    try:
        f = open(path, "rb")
    except OSError as e:
        return ["file  %s  open failed  %s" % (path, e.strerror)], "error"
    found = False
    truncated = False
    with f:
        size = os.fstat(f.fileno()).st_size
        lines.append("file  %s  size  %d bytes" % (path, size))
        foot_lines, foot_trunc = parse_footer(f, size)
        truncated = truncated or foot_trunc
        if foot_lines:
            lines.extend(foot_lines)
        try:
            head = read_piece(f, size, 0, min(size, MAX_SCAN_BYTES))
        except ParseError:
            head = b""
        candidate = None
        if head[:4] == VBMETA_MAGIC:
            candidate = 0
        elif foot_lines and size >= FOOTER_SIZE:
            try:
                raw = read_piece(f, size, size - FOOTER_SIZE, FOOTER_SIZE)
                _orig, voff, _vsz = u("QQQ", raw, 12)
                if 0 <= voff and voff + HEADER_SIZE <= size:
                    probe = read_piece(f, size, voff, 4)
                    if probe == VBMETA_MAGIC:
                        candidate = voff
            except ParseError:
                truncated = True
        if candidate is None:
            idx = head.find(VBMETA_MAGIC)
            if 0 <= idx and idx + HEADER_SIZE <= len(head) and idx < MAX_SCAN_BYTES:
                candidate = idx
                lines.append("note  vbmeta header found near start at %d" % idx)
        if candidate is not None:
            got, found, trunc = parse_vbmeta(f, size, candidate)
            lines.extend(got)
            truncated = truncated or trunc
    if truncated:
        lines.append("note  parsing stopped early, image may be truncated")
    return lines, ("ok" if found else "no-metadata")


def main(argv):
    paths = []
    for a in argv[1:]:
        if a in ("-h", "--help"):
            print(__doc__.strip())
            return 0
        if a.startswith("-"):
            sys.stderr.write("unknown option %s, try -h\n" % a)
            return 2
        paths.append(a)
    if not paths:
        print(__doc__.strip())
        return 2
    statuses = []
    for p in paths:
        lines, status = summarize_file(p)
        for line in lines:
            print(line)
        print("")
        statuses.append(status)
    if any(s == "ok" for s in statuses):
        return 0
    if any(s == "error" for s in statuses):
        return 2
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
