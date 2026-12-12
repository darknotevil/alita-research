#!/usr/bin/env python3
"""Offline exact-version HWC constructor patch. No device I/O.

Original addConfig implementation is retained. The new small Thumb adapter
repeats the existing virtual call with a checked list of periods.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import struct
import subprocess

from elftools.elf.elffile import ELFFile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
PROFILES = {
    "992671d22dc7c30f7165061eff2e927c9077a8e2bc9998820c25dda37633564d":
        {"name": "live7403", "hook": 0x24f22, "rx_end": 0x55f28,
         "add_config": 0x2207c, "get_configs": 0x23a64, "attribute_branch": 0x2654e},
    "3d5f62f4260d80d3195401de3777a7fa7b2454a4e5fd4a3664ddbd6954eb95d1":
        {"name": "backup_vendor", "hook": 0x24f72, "rx_end": 0x55f18,
         "add_config": 0x220cc, "get_configs": 0x23ab4, "attribute_branch": 0x2659e},
}
DEFAULT_PERIODS = [16666666, 10000000, 8333333, 8341667]
# Declared default-mode periods: 60Hz (previous behavior) or 120Hz. The first
# published config (modes[0], config0) is what the constructor/initConfigs
# selects, so it must equal the declared default.
DEFAULT_PERIOD_CHOICES = (16666666, 8333333)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def thumb_bl(source, target):
    delta = target - (source + 4)
    assert delta % 2 == 0 and -(1 << 24) <= delta < (1 << 24)
    s, i1, i2 = (delta >> 24) & 1, (delta >> 23) & 1, (delta >> 22) & 1
    j1, j2 = 1 ^ i1 ^ s, 1 ^ i2 ^ s
    return struct.pack("<HH", 0xf000 | (s << 10) | ((delta >> 12) & 1023),
                       0xd000 | (j1 << 13) | (j2 << 11) | ((delta >> 1) & 2047))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--input", type=Path, required=True)
    p.add_argument("--output", type=Path, default=HERE / "build/physical-families")
    p.add_argument("--periods", help="comma-separated integer ns; custom lists are explicitly scheduler-only")
    p.add_argument("--default-period-ns", type=int, choices=DEFAULT_PERIOD_CHOICES, default=16666666,
                   help="declared default mode period ns: 16666666 (60Hz, previous behavior) or "
                        "8333333 (120Hz); the first --periods entry must equal it")
    a = p.parse_args()
    original = a.input.resolve().read_bytes()
    digest = sha(original)
    assert digest in PROFILES, "Unsupported input SHA256; no approximate version matching"
    profile = PROFILES[digest]
    periods = [int(x) for x in a.periods.split(",")] if a.periods else DEFAULT_PERIODS
    assert 1 <= len(periods) <= 32 and periods[0] == a.default_period_ns, \
        "First period must equal the declared --default-period-ns"
    assert len(set(periods)) == len(periods) and all(0 < x < 2**31 for x in periods)
    assert original[profile["hook"]:profile["hook"] + 4] == bytes.fromhex("e0472068")
    attribute_branch = profile["attribute_branch"]
    assert original[attribute_branch:attribute_branch + 2] == bytes.fromhex("19d1")
    elf = ELFFile(io.BytesIO(original))
    assert elf.elfclass == 32 and elf["e_machine"] == "EM_ARM" and elf["e_type"] == "ET_DYN"
    loads = [(i, s) for i, s in enumerate(elf.iter_segments()) if s["p_type"] == "PT_LOAD"]
    rx_index, rx = next((i, s) for i, s in loads if s["p_flags"] == 5)
    assert rx["p_offset"] == rx["p_vaddr"] == 0
    assert rx["p_filesz"] == rx["p_memsz"] == profile["rx_end"]
    cave = (profile["rx_end"] + 3) & ~3
    out = a.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    (out / "periods.inc").write_text("".join(f".word {n}\n" for n in periods))
    env = os.environ.copy()
    env["TMPDIR"] = str(HERE / "tmp")
    Path(env["TMPDIR"]).mkdir(exist_ok=True)
    def run(argv):
        return subprocess.run(argv, check=True, capture_output=True, text=True, env=env).stdout
    run(["arm-linux-gnueabihf-as", "-mthumb", "-I", str(out), "-o", str(out / "stub.o"), str(HERE / "multimode_stub.S")])
    run(["arm-linux-gnueabihf-ld", "-Ttext=" + hex(cave), "--entry=multimode_stub", "-o", str(out / "stub.elf"), str(out / "stub.o")])
    stub_elf = ELFFile(io.BytesIO((out / "stub.elf").read_bytes()))
    assert not any(s["sh_type"] in ("SHT_REL", "SHT_RELA") and s["sh_size"] for s in stub_elf.iter_sections())
    stub = stub_elf.get_section_by_name(".text").data()
    end = cave + len(stub)
    assert end <= ((profile["rx_end"] + 4095) & ~4095), "Stub must fit existing final RX page"
    assert all(not (s["sh_flags"] & 2) or s["sh_addr"] + s["sh_size"] <= cave
               or s["sh_addr"] >= end for s in elf.iter_sections())
    assert original[cave:end] == b"\0" * len(stub), "Cave must be original zero padding"
    for _, segment in loads:
        if segment is rx:
            continue
        assert end <= segment["p_vaddr"] and end <= segment["p_offset"]
    patched = bytearray(original)
    hook = profile["hook"]
    patched[hook:hook + 4] = thumb_bl(hook, cave)
    # Primary getDisplayAttribute otherwise rewrites whichever Config was
    # queried when its global/scalar refresh cache changes. The unchanged
    # base getter already validates config/attribute and reads that map.
    # BNE -> B delegates every attribute without relabelling one Config.
    patched[attribute_branch:attribute_branch + 2] = bytes.fromhex("19e0")
    patched[cave:end] = stub
    phdr = elf["e_phoff"] + elf["e_phentsize"] * rx_index
    struct.pack_into("<II", patched, phdr + 16, end, end)
    artifact = out / "hwcomposer.m7642.so"
    artifact.write_bytes(patched)
    disasm = run(["arm-linux-gnueabihf-objdump", "-d", "-M", "force-thumb", str(out / "stub.elf")])
    (out / "stub.disasm.txt").write_text(disasm)
    manifest = {
        "schema_version": 1,
        "artifact": artifact.name,
        "original_source": str(a.input.resolve()),
        "original_sha256": digest,
        "patched_sha256": sha(patched),
        "file_size": len(patched),
        "profile": "scheduler-only" if a.periods else "physical-families-reporting",
        "version_profile": profile["name"],
        "readiness": "built_not_verified_not_live",
        "scope": "Primary-display mode publication/scheduling; no physical panel switching and no promise of application matcher support",
        "default_period_ns": a.default_period_ns,
        "modes": [{"id": i, "period_ns": n, "hz_numerator": 1000000000, "hz_denominator": n,
                   "width": 1920, "height": 1080} for i, n in enumerate(periods)],
        "hook": {"virtual_address": hook, "file_offset": hook, "original_bytes": original[hook:hook + 4].hex(),
                 "patched_bytes": patched[hook:hook + 4].hex(), "return_address": hook + 4},
        "attribute_patch": {"virtual_address": attribute_branch, "file_offset": attribute_branch,
                            "original_bytes": "19d1", "patched_bytes": "19e0", "size": 2,
                            "branch_target": attribute_branch + 0x36,
                            "purpose": "Delegate to unchanged base getter; preserve per-config periods across scalar-cache changes"},
        "stub": {"virtual_address": cave, "file_offset": cave, "size": len(stub), "sha256": sha(stub)},
        "rx_segment": {"index": rx_index, "old_filesz": profile["rx_end"], "new_filesz": end,
                       "program_header_offset": phdr},
        "unchanged_build_id_is_not_artifact_identity": True,
        "unwind": "Existing terminal EXIDX CANTUNWIND also covers padding; no unwind-through-adapter/OOM exception proof",
    }
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps({"artifact": str(artifact), "sha256": manifest["patched_sha256"], "stub_size": len(stub)}))


if __name__ == "__main__":
    main()
