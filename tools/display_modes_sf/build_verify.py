#!/usr/bin/env python3
"""Exact vendor SF patch and bounded real-instruction verification; no ADB."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import struct
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'tools/display_modes/deps'))
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_HOOK_CODE
from unicorn.arm_const import *

INPUT_SHA = '344c086477516622b01b57f89f0190f8e0181302ebb878703f508556d6e33f5d'
VA = 0x76150
PERIODS = [16666666, 10000000, 8333333, 8341667, 16683333, 41708333]

def sha(b):
    return hashlib.sha256(b).hexdigest()

def offset(blob, va):
    elf = ELFFile(io.BytesIO(blob))
    for s in elf.iter_segments():
        if s['p_type'] == 'PT_LOAD' and s['p_vaddr'] <= va < s['p_vaddr'] + s['p_filesz']:
            return s['p_offset'] + va - s['p_vaddr']
    raise ValueError(hex(va))

def run(blob, bias, primary, period, global_period):
    u = Uc(UC_ARCH_ARM, UC_MODE_THUMB)
    elf = ELFFile(io.BytesIO(blob))
    end = max(s['p_vaddr'] + s['p_memsz'] for s in elf.iter_segments() if s['p_type'] == 'PT_LOAD')
    u.mem_map(bias, (end + 4095) & ~4095)
    for s in elf.iter_segments():
        if s['p_type'] == 'PT_LOAD':
            u.mem_write(bias + s['p_vaddr'], s.data())
    heap, sp = 0x30000000, 0x40008000
    u.mem_map(heap, 4096)
    u.mem_map(0x40000000, 0x10000)
    def w32(a, v): u.mem_write(a, struct.pack('<I', v))
    w32(heap, heap + 128)
    u.mem_write(heap + 128 + 24, struct.pack('<q', period))
    w32(sp + 20, heap + 256)
    w32(heap + 256, heap + 512)
    w32(sp + 28, heap + 768)
    u.reg_write(UC_ARM_REG_R4, 0 if primary else 1)
    u.reg_write(UC_ARM_REG_R10, heap)
    u.reg_write(UC_ARM_REG_SP, sp)
    u.reg_write(UC_ARM_REG_FPEXC, 1 << 30)
    u.reg_write(UC_ARM_REG_D11, struct.unpack('<Q', struct.pack('<d', 1e9))[0])
    u.reg_write(UC_ARM_REG_S24, struct.unpack('<I', struct.pack('<f', 320.0))[0])
    u.reg_write(UC_ARM_REG_S26, struct.unpack('<I', struct.pack('<f', 321.0))[0])
    calls = []
    trace = []
    def ret64(v):
        u.reg_write(UC_ARM_REG_R0, v & 0xffffffff)
        u.reg_write(UC_ARM_REG_R1, v >> 32)
        u.reg_write(UC_ARM_REG_PC, u.reg_read(UC_ARM_REG_LR))
    def hook(uc, address, size, data):
        relative = address - bias
        trace.append(relative)
        if relative == 0x5a130:
            assert u.reg_read(UC_ARM_REG_R0) == heap + 512
            assert u.reg_read(UC_ARM_REG_R1) == 0
            calls.append('global_getRefreshPeriod')
            ret64(global_period)
        elif relative == 0xe22cc:
            value = u.reg_read(UC_ARM_REG_R0) | (u.reg_read(UC_ARM_REG_R1) << 32)
            if value & (1 << 63): value -= 1 << 64
            # Explicit AEABI int64->double helper fixture; floating division,
            # conversion and stack stores execute from the real ELF below.
            ret64(struct.unpack('<Q', struct.pack('<d', float(value)))[0])
    u.hook_add(UC_HOOK_CODE, hook)
    u.emu_start(bias + 0x76147, bias + 0x7617e, count=100)
    assert u.reg_read(UC_ARM_REG_PC) == bias + 0x7617e
    actual = struct.unpack('<f', u.mem_read(sp + 56, 4))[0]
    assert bytes(u.mem_read(sp + 48, 8)) == struct.pack('<ff', 320., 321.)
    assert u.reg_read(UC_ARM_REG_SP) == sp
    assert u.reg_read(UC_ARM_REG_R4) == (0 if primary else 1)
    assert u.reg_read(UC_ARM_REG_R10) == heap
    return actual, calls, trace

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--input', type=Path, required=True)
    args = ap.parse_args()
    original = args.input.read_bytes()
    assert sha(original) == INPUT_SHA
    pos = offset(original, VA)
    assert pos == 0x6e150
    assert original[pos:pos+2] == bytes.fromhex('04d0')
    numerator_offset = offset(original, 0x76268)
    assert struct.unpack('<d', original[numerator_offset:numerator_offset+8])[0] == 1e9
    patched = bytearray(original)
    patched[pos:pos+2] = bytes.fromhex('00bf')
    patched = bytes(patched)
    assert [i for i, (a,b) in enumerate(zip(original, patched)) if a != b] == [pos, pos+1]
    # Equal-sized in-place modification leaves ELF layout, dynamic symbols,
    # relocations, imports and all other bytes exactly unchanged.
    rows = []
    for bias in (0x10000000, 0x12000000):
        for global_period in (16666666, 8333333):
            for primary in (True, False):
                for period in PERIODS:
                    for label, blob in [('original', original), ('patched', patched)]:
                        actual, calls, trace = run(blob, bias, primary, period, global_period)
                        uses_global = label == 'original' and primary
                        expected_period = global_period if uses_global else period
                        expected = struct.unpack('<f', struct.pack('<f', 1e9 / expected_period))[0]
                        assert actual == expected, (label, period, actual, expected)
                        assert len(calls) == int(uses_global)
                        assert (0x76152 in trace) == (not uses_global)
                        assert 0x76172 in trace and 0x76176 in trace and 0x7617a in trace
                        rows.append(dict(bias=hex(bias), variant=label, primary=primary,
                                         period_ns=period, global_period_ns=global_period,
                                         refresh_hz=actual, global_calls=len(calls)))
    out = HERE / 'build'
    out.mkdir(exist_ok=True)
    artifact = out / 'libsurfaceflinger.so'
    artifact.write_bytes(patched)
    report = dict(result='PASS', execution_cases=len(rows), cases=rows,
                  scope='Real Thumb rate branch and VFP arithmetic; helper fixtures for global refresh and AEABI l2d. No Android runtime proof.')
    report_path = out / 'verification.json'
    report_path.write_text(json.dumps(report, indent=2) + '\n')
    dis = Cs(CS_ARCH_ARM, CS_MODE_THUMB)
    evidence = {}
    for label, blob in [('original', original), ('patched', patched)]:
        p = offset(blob, 0x76146)
        evidence[label] = [f'{i.address:08x}: {i.bytes.hex()} {i.mnemonic} {i.op_str}' for i in dis.disasm(blob[p:p+0x38], 0x76146)]
    (out / 'disassembly.json').write_text(json.dumps(evidence, indent=2) + '\n')
    manifest = dict(original_sha256=sha(original), patched_sha256=sha(patched),
                    original_size=len(original), patched_size=len(patched),
                    file_size=len(patched),
                    artifact='libsurfaceflinger.so',
                    original_source=str(args.input.resolve()),
                    target='/system/lib/libsurfaceflinger.so',
                    verification=dict(report='verification.json',
                                      report_sha256=sha(report_path.read_bytes()),
                                      artifact_sha256=sha(patched)),
                    patch_virtual_address=hex(VA),
                    patch_file_offset=hex(pos), original_bytes='04d0', patched_bytes='00bf',
                    verification_sha256=sha(report_path.read_bytes()),
                    readiness='offline_verified_not_live', execution_cases=len(rows),
                    no_import_or_relocation_changes=True,
                    purpose='Use each current Config vsync period for primary DisplayInfo refreshRate')
    (out / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(json.dumps(manifest, indent=2))

if __name__ == '__main__': main()
