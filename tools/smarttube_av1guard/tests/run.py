#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile
import struct

ROOT = pathlib.Path(__file__).resolve().parents[1]
subprocess.run(['python3',str(ROOT/'tests/test_sequence.py')],check=True)
with tempfile.TemporaryDirectory(prefix='av1guard-tests-') as name:
    work = pathlib.Path(name)
    sources = list((ROOT/'src').rglob('*.java')) + list((ROOT/'tests/stubs').rglob('*.java'))
    sources += list((ROOT/'tests/host').rglob('*.java')) + [ROOT/'tests/GuardHarness.java']
    subprocess.run(['javac','-encoding','UTF-8','-d',str(work),*map(str,sources)],check=True)
    fixture=work/'youtube-av1c.bin'
    fixture.write_bytes(bytes.fromhex('810c0c000a0f00000062efbfe1bcc2fd1010101040'))
    from test_sequence import record
    good=work/"control-av1c.bin"
    good.write_bytes(record(3840,2160,128))
    subprocess.run(['java','-cp',str(work),'GuardHarness',str(fixture),str(good)],check=True)
