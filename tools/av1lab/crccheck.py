#!/usr/bin/env python3
"""Decode a clip on the TV (headless rig) and compare per-frame CRC32 with a host
libdav1d decode. Usage: crccheck.py <local.mp4> [remote_dir]"""
import subprocess, sys, zlib, re, os

TV = os.environ["ANDROID_SERIAL"]
DEX = "/data/local/tmp/codectest.dex"

def host_crcs(path):
    p = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0",
                        "-show_entries", "stream=width,height", "-of", "csv=p=0", path],
                       capture_output=True, text=True)
    w, h = [int(x) for x in p.stdout.strip().split(",")[:2]]
    n = w * h * 3 // 2
    proc = subprocess.Popen(["ffmpeg", "-v", "error", "-c:v", "libdav1d", "-i", path,
                             "-pix_fmt", "yuv420p", "-f", "rawvideo", "-"],
                            stdout=subprocess.PIPE)
    out = []
    while True:
        buf = proc.stdout.read(n)
        if len(buf) < n:
            break
        out.append(zlib.crc32(buf) & 0xFFFFFFFF)
    proc.wait()
    return out, (w, h)

def tv_crcs(remote):
    cmd = f"export CLASSPATH={DEX}; app_process /system/bin CodecTest {remote} OMX.MS.AV1.Decoder buffer -1"
    r = subprocess.run(["adb", "-s", TV, "shell", cmd], capture_output=True, text=True, timeout=900)
    out = {}
    for line in (r.stdout + r.stderr).splitlines():
        m = re.match(r"CRC (\d+) (\d+) size=(\d+)", line.strip())
        if m:
            out[int(m.group(1))] = int(m.group(2))
    return [out[k] for k in sorted(out)]

def main():
    local = sys.argv[1]
    rdir = sys.argv[2] if len(sys.argv) > 2 else "/data/local/tmp/av1lab"
    remote = f"{rdir}/{os.path.basename(local)}"
    ref, (w, h) = host_crcs(local)
    got = tv_crcs(remote)
    n = min(len(ref), len(got))
    ok = sum(1 for i in range(n) if ref[i] == got[i])
    first_bad = next((i for i in range(n) if ref[i] != got[i]), None)
    verdict = "CLEAN" if ok == n and n > 0 else "BROKEN"
    print(f"{os.path.basename(local):28s} {w}x{h} frames host={len(ref)} tv={len(got)} "
          f"match={ok}/{n} first_mismatch={first_bad} -> {verdict}")

if __name__ == "__main__":
    main()
