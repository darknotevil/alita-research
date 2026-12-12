"""Offline deployment bundle from a freshly pulled authoritative boot.sh.
Never talks to the TV. Does not use stale adb_autostart/boot.sh.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
HERE = Path(__file__).resolve().parent
BEGIN = '# BEGIN DISPLAY_AFR_V1'
END = '# END DISPLAY_AFR_V1'


def patch_boot(original):
    assert original.count(BEGIN) == original.count(END) == 0, 'Existing hook: review/update separately'
    lines = original.splitlines(keepends=True)
    anchors = [i for i, line in enumerate(lines) if line.startswith('echo "[boot.sh] start ') and 'uid=' in line]
    assert len(anchors) == 1, 'Expected one authoritative boot start/uid line; inspect before placing hook'
    i = anchors[0] + 1
    return ''.join(lines[:i]) + '\n' + (HERE / 'boot-hook.sh').read_text() + '\n' + ''.join(lines[i:])



def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--boot', type=Path, required=True)
    p.add_argument('--baseline', type=Path, required=True, help='Fresh status.py JSON: DEFAULT/force0, currentMEMC0/0; table verification separately required')
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    assert not a.output.exists(), 'Refuse overwriting deployment evidence'
    baseline = json.loads(a.baseline.read_text())
    assert baseline['dms']['mode'] == 0 and baseline['dms']['forced_millihz'] == 0
    assert baseline['memc_current_source'] == {'switch': 0, 'effect': 0}
    assert baseline['boot_id_before'] == baseline['boot_id_after']
    assert baseline.get('freerun_cached_ordinal') == 0
    original = a.boot.read_text()
    patched = patch_boot(original)
    a.output.mkdir(parents=True)
    (a.output / 'boot.original.sh').write_text(original)
    (a.output / 'boot.patched.sh').write_text(patched)
    (a.output / 'baseline.json').write_text(json.dumps(baseline, indent=2) + '\n')
    (a.output / 'baseline.mode').write_text('DEFAULT\n')
    shutil.copyfile(HERE / 'afr.sh', a.output / 'afr.sh')
    for name in ('afr.sh', 'boot.patched.sh'):
        subprocess.run(['sh', '-n', str(a.output / name)], check=True)
    files = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in a.output.iterdir() if f.is_file()}
    (a.output / 'manifest.json').write_text(json.dumps(dict(files=files, install_root='/data/local/adbroot/display_afr', boot_target='/sdcard/adbroot/boot.sh', warnings=['No deployment performed', 'Verify current original XC table+flag0 before enabling; no custom table is installed by this bundle', 'Host status observes current source only', 'Host baseline must be fresh when enabling']), indent=2) + '\n')
    print(json.dumps(files, indent=2))

if __name__ == '__main__':
    main()
