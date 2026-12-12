#!/usr/bin/env python3
"""Independent syntax fixtures plus real AV1 mp4 headers against the Java gate."""
import pathlib
import struct
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
PROJECT = ROOT.parents[1]


def bits(value, width):
    return f'{value:0{width}b}'


def record(width, height, sb, *, reduced=False, timing=False, model=False,
           display_delay=False, frame_id=False, points=1, extension=False):
    # Construct from AV1 syntax, including branches absent from our old lab parser.
    s = '000' + ('11' if reduced else '00')
    if reduced:
        s += bits(8, 5)
    else:
        s += bits(int(timing), 1)
        if timing:
            s += bits(1001, 32) + bits(24000, 32) + '1' + '010'  # uvlc(1)
            s += bits(int(model), 1)
            if model:
                s += bits(6, 5) + bits(1001, 32) + bits(7, 5) + bits(8, 5)
        s += bits(int(display_delay), 1) + bits(points - 1, 5)
        for _ in range(points):
            s += bits(0, 12) + bits(12, 5) + '0'
            if timing and model:
                s += '1' + bits(20, 7) + bits(30, 7) + '0'
            if display_delay:
                s += '1' + bits(3, 4)
    wb, hb = max(1, (width-1).bit_length()), max(1, (height-1).bit_length())
    s += bits(wb-1, 4) + bits(hb-1, 4) + bits(width-1, wb) + bits(height-1, hb)
    if not reduced:
        s += bits(int(frame_id), 1)
        if frame_id:
            s += bits(4, 4) + bits(3, 3)
    s += bits(int(sb == 128), 1)
    s += '0' * ((-len(s)) % 8)
    payload = int(s, 2).to_bytes(len(s)//8, 'big')
    size = len(payload)
    leb = bytearray()
    while size > 127:
        leb.append((size & 127) | 128)
        size >>= 7
    leb.append(size)
    obu = bytes([0x0e if extension else 0x0a]) + (b'\0' if extension else b'') + leb + payload
    return b'\x81\x0c\x0c\0' + obu


class SequenceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.build = pathlib.Path(cls.tmp.name)
        subprocess.run(['javac', '-d', str(cls.build),
                        str(ROOT/'src/av1guard/SequenceHeader.java'),
                        str(ROOT/'tests/SequenceProbe.java')], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def probe(self, data):
        sample = self.build/'config.bin'
        sample.write_bytes(data)
        result = subprocess.run(['java', '-cp', str(self.build), 'SequenceProbe', str(sample)],
                                text=True, capture_output=True, check=True).stdout.strip()
        return None if result == 'UNKNOWN' else tuple(map(int, result.split()))

    def test_measured_boundaries(self):
        for sb, h, rows in [(64,1088,17), (64,1089,18), (64,1152,18),
                            (64,1440,23), (64,2160,34), (128,2160,17), (128,2177,18)]:
            with self.subTest(sb=sb, height=h):
                self.assertEqual(self.probe(record(3840,h,sb)), (sb,3840,h,rows))

    def test_full_sequence_syntax_branches(self):
        for opts in [dict(reduced=True), dict(timing=True), dict(timing=True,model=True),
                     dict(display_delay=True,points=32), dict(frame_id=True,extension=True),
                     dict(timing=True,model=True,display_delay=True,frame_id=True,points=2)]:
            with self.subTest(opts=opts):
                self.assertEqual(self.probe(record(3840,2160,128,**opts)), (128,3840,2160,17))

    def test_invalid_data_is_unknown(self):
        good = record(3840,2160,64)
        for broken in [b'', b'\x81\0\0\0', b'\x01'+good[1:], good[:-1],
                       good[:4]+b'\x8a\0', good[:4]+b'\x0a'+b'\xff'*9,
                       good + record(3840,2160,128)[4:]]:
            with self.subTest(data=broken.hex()):
                self.assertIsNone(self.probe(broken))

    def test_real_youtube_header(self):
        # Itag 401, dFo6XV4pWB0, lmt 1792522128446432, captured 2026-11-06.
        config = bytes.fromhex('810c0c000a0f00000062efbfe1bcc2fd1010101040')
        self.assertEqual(self.probe(config), (64,3840,2160,34))

if __name__ == "__main__": unittest.main()
