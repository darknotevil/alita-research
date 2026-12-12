"""Install reviewed disabled AFR bundle; preserve current authoritative boot.sh.
Does NOT enable AFR, change MEMC, start playback, or install a custom XC table.
"""
import argparse
import os
import hashlib
import json
from pathlib import Path
import shlex
import subprocess
import uuid
REMOTE = '/data/local/adbroot/display_afr'
BOOT = '/sdcard/adbroot/boot.sh'


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--bundle', type=Path, required=True)
    p.add_argument('--run-reviewed', action='store_true')
    a = p.parse_args()
    assert a.run_reviewed, 'Review concrete bundle before deployment'
    manifest = json.loads((a.bundle / 'manifest.json').read_text())
    for name, digest in manifest['files'].items():
        assert Path(name).name == name
        assert hashlib.sha256((a.bundle / name).read_bytes()).hexdigest() == digest
    serial = ['adb', '-s', os.environ['ANDROID_SERIAL']]
    rows = []
    def run(args):
        proc = subprocess.run(args, capture_output=True, text=True, timeout=40)
        rows.append(dict(command=args, returncode=proc.returncode, stdout=proc.stdout, stderr=proc.stderr))
        (a.bundle / 'deploy-log.json').write_text(json.dumps(rows, indent=2)+'\n')
        assert proc.returncode == 0, rows[-1]
        return proc.stdout
    def root(command):
        return run(serial + ['shell', 'su 0 sh -c ' + shlex.quote(command)])
    assert root('sha256sum ' + BOOT).split()[0] == manifest['files']['boot.original.sh'], 'Live boot.sh changed; regenerate bundle'
    root('test ! -e ' + REMOTE)
    stage = '/data/local/tmp/display_afr_stage_' + uuid.uuid4().hex
    root('mkdir ' + stage)
    try:
        for name in ('afr.sh', 'baseline.json', 'baseline.mode', 'boot.patched.sh'):
            run(serial + ['push', str(a.bundle / name), stage + '/' + name])
            assert root('sha256sum ' + stage + '/' + name).split()[0] == manifest['files'][name]
        # Preserve rollback copy; refuse overwrite of an unrelated preexisting one.
        backup = BOOT + '.before-display-afr'
        root('test ! -e ' + backup)
        root('mkdir -p ' + REMOTE)
        for name in ('afr.sh', 'baseline.json', 'baseline.mode'):
            root('cp ' + stage + '/' + name + ' ' + REMOTE + '/' + name)
        root('chmod 700 ' + REMOTE + ' ' + REMOTE + '/afr.sh')
        root('chmod 600 ' + REMOTE + '/baseline.json ' + REMOTE + '/baseline.mode')
        root('cp ' + BOOT + ' ' + backup)
        assert root('sha256sum ' + BOOT).split()[0] == manifest['files']['boot.original.sh']
        root('sh -n ' + stage + '/boot.patched.sh')
        root('cp ' + stage + '/boot.patched.sh ' + BOOT + '.display-afr-new')
        root('mv ' + BOOT + '.display-afr-new ' + BOOT)
        assert root('sha256sum ' + BOOT).split()[0] == manifest['files']['boot.patched.sh']
        root('test ! -e ' + REMOTE + '/state/enabled')
        print('Installed disabled. Original boot saved at ' + backup)
    finally:
        # Only files created under our unique staging directory.
        root('rm -rf ' + stage)

if __name__ == '__main__':
    main()
