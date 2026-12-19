#!/usr/bin/env python3
"""Synthetic unit tests for avbparse.

Every image used here is generated in-memory from scratch. No device dumps,
no external data files. Run with python3 test_avbparse.py.
"""

import os
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import avbparse as ap  # noqa: E402


def pad8(b):
    return b + b"\x00" * ((8 - len(b) % 8) % 8)


def desc_hash(name, alg=b"sha256", image_size=0x2000, flags=0):
    body = struct.pack(">Q", image_size) + alg.ljust(32, b"\x00")
    body += struct.pack(">IIII", len(name), 32, 32, flags) + b"\x00" * 60
    body += name + b"\x11" * 32 + b"\x22" * 32
    return struct.pack(">QQ", 2, len(pad8(body))) + pad8(body)


def desc_hashtree(name, alg=b"sha1", image_size=0x400000, dmv=1, flags=0):
    body = struct.pack(">I", dmv) + struct.pack(">QQQ", image_size, 0, 0x8000)
    body += struct.pack(">III", 4096, 4096, 2)
    body += struct.pack(">QQ", 0, 0x9000)
    body += alg.ljust(32, b"\x00")
    body += struct.pack(">IIII", len(name), 32, 32, flags) + b"\x00" * 60
    body += name + b"\x33" * 32 + b"\x44" * 32
    return struct.pack(">QQ", 1, len(pad8(body))) + pad8(body)


def desc_chain(name, rollback=0, key_bytes=520):
    body = struct.pack(">III", rollback, len(name), key_bytes) + b"\x00" * 64
    body += name + b"\x55" * key_bytes
    return struct.pack(">QQ", 4, len(pad8(body))) + pad8(body)


def desc_property(key, value):
    body = struct.pack(">QQ", len(key), len(value))
    body += key + b"\x00" + value + b"\x00"
    return struct.pack(">QQ", 0, len(pad8(body))) + pad8(body)


def desc_cmdline(cmdline, flags=1):
    body = struct.pack(">II", flags, len(cmdline)) + b"\x00" * 60
    body += cmdline
    return struct.pack(">QQ", 3, len(pad8(body))) + pad8(body)


def make_vbmeta(descs=b"", alg=2, rbi=7, flags=0, release=b""):
    auth = b"\x77" * 512
    aux = pad8(descs)
    header = ap.VBMETA_MAGIC + struct.pack(">II", 1, 0)
    header += struct.pack(">QQ", len(auth), len(aux))
    header += struct.pack(">I", alg)
    header += struct.pack(">QQQQQQQQQQQ", 0, 0, 0, 512, 0, 512, 0, 0, 0,
                          len(aux), rbi)
    header += struct.pack(">II", flags, 0)
    header += release.ljust(48, b"\x00") + b"\x00" * 80
    assert len(header) == ap.HEADER_SIZE, len(header)
    return header + auth + aux


def make_footer(orig, voff, vsz):
    foot = ap.FOOTER_MAGIC + struct.pack(">II", 1, 0)
    foot += struct.pack(">QQQ", orig, voff, vsz) + b"\x00" * 28
    assert len(foot) == ap.FOOTER_SIZE, len(foot)
    return foot


def write_temp(blob):
    fd, path = tempfile.mkstemp(suffix=".img")
    with os.fdopen(fd, "wb") as f:
        f.write(blob)
    return path


class AvbparseTest(unittest.TestCase):
    def setUp(self):
        self._temps = []

    def tearDown(self):
        for p in self._temps:
            os.unlink(p)

    def temp(self, blob):
        p = write_temp(blob)
        self._temps.append(p)
        return p

    def lines_for(self, blob):
        lines, status = ap.summarize_file(self.temp(blob))
        return "\n".join(lines), status

    def test_vbmeta_at_zero_with_hash_descriptor(self):
        blob = make_vbmeta(desc_hash(b"dtbo"))
        out, status = self.lines_for(blob)
        self.assertEqual(status, "ok")
        self.assertIn("algorithm  SHA256_RSA4096", out)
        self.assertIn("partition  dtbo", out)
        self.assertIn("descriptor  hash", out)
        self.assertNotIn("1111", out)
        self.assertNotIn("2222", out)

    def test_chain_and_hashtree_names(self):
        descs = (desc_chain(b"boot") + desc_chain(b"vendor", rollback=1)
                 + desc_chain(b"recovery") + desc_hashtree(b"system"))
        out, status = self.lines_for(make_vbmeta(descs))
        self.assertEqual(status, "ok")
        for part in (b"boot", b"vendor", b"recovery", b"system"):
            self.assertIn("partition  " + part.decode(), out)
        self.assertIn("descriptor  chain", out)
        self.assertIn("descriptor  hashtree", out)
        self.assertNotIn("55" * 8, out)

    def test_property_and_cmdline_contents_omitted(self):
        descs = desc_property(b"com.android.build.system.os_version",
                              b"9") + desc_cmdline(b"root=/dev/dm-0 secret")
        out, status = self.lines_for(make_vbmeta(descs, alg=0))
        self.assertEqual(status, "ok")
        self.assertIn("contents  omitted", out)
        self.assertNotIn("os_version", out)
        self.assertNotIn("secret", out)
        self.assertIn("descriptor  kernel-cmdline", out)
        self.assertIn("algorithm  NONE", out)

    def test_footer_moves_vbmeta_offset(self):
        payload = b"\x00" * 8192
        vb = make_vbmeta(desc_hash(b"dtbo"), release=b"one-liner")
        blob = payload + vb + make_footer(8192, 8192, len(vb))
        out, status = self.lines_for(blob)
        self.assertEqual(status, "ok")
        self.assertIn("vbmeta_offset  8192", out)
        self.assertIn("original_size  8192", out)
        self.assertIn("release  one-liner", out)
        self.assertIn("offset  8192", out)

    def test_truncated_header(self):
        out, status = self.lines_for(make_vbmeta()[:100])
        self.assertEqual(status, "no-metadata")

    def test_truncated_descriptor_table_stops_safely(self):
        blob = make_vbmeta(desc_hash(b"dtbo"))
        out, status = self.lines_for(blob[:-40])
        self.assertIn("truncated", out)
        self.assertEqual(status, "ok")

    def test_descriptor_length_past_buffer(self):
        descs = struct.pack(">QQ", 2, 1 << 20) + b"\x00" * 64
        out, status = self.lines_for(make_vbmeta(descs))
        self.assertEqual(status, "ok")
        self.assertIn("truncated", out)

    def test_footer_points_out_of_file(self):
        vb = make_vbmeta()
        blob = b"\x00" * 5000 + vb + make_footer(5000, 1 << 30, 1 << 20)
        out, status = self.lines_for(blob)
        self.assertEqual(status, "no-metadata")
        self.assertIn("exceeds file", out)

    def test_flags_show_disabled_verification(self):
        out, _ = self.lines_for(make_vbmeta(flags=3))
        self.assertIn("flags  0x3", out)
        self.assertIn("hashtree_disabled  True", out)
        self.assertIn("verification_disabled  True", out)

    def test_random_bytes_report_no_metadata(self):
        out, status = self.lines_for(os.urandom(2048))
        self.assertEqual(status, "no-metadata")

    def test_rollback_index_and_key_sizes(self):
        out, _ = self.lines_for(make_vbmeta(rbi=5))
        self.assertIn("rollback_index  5", out)
        self.assertIn("key_public  512 bytes", out)
        self.assertIn("signature  512 bytes", out)

    def test_main_exit_codes(self):
        good = self.temp(make_vbmeta())
        bad = self.temp(os.urandom(512))
        missing = os.path.join(tempfile.gettempdir(), "no-such-image-avb.img")
        old = sys.argv
        try:
            sys.argv = ["avbparse.py", good]
            self.assertEqual(ap.main(sys.argv), 0)
            sys.argv = ["avbparse.py", bad]
            self.assertEqual(ap.main(sys.argv), 1)
            sys.argv = ["avbparse.py", missing]
            self.assertEqual(ap.main(sys.argv), 2)
            sys.argv = ["avbparse.py", "-h"]
            self.assertEqual(ap.main(sys.argv), 0)
            sys.argv = ["avbparse.py"]
            self.assertEqual(ap.main(sys.argv), 2)
        finally:
            sys.argv = old


if __name__ == "__main__":
    unittest.main(verbosity=2)
