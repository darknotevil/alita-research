"""Offline delivery bundle from the exact patch manifest; never contacts TV.

The generated bundle does not register any boot hook and defaults to no mount or
reload. A late bind alone cannot affect an already loaded composer library.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def resolve_input(manifest_path, value):
    path = Path(value)
    candidates = [path] if path.is_absolute() else [manifest_path.parent/path, REPO/path]
    return next((p.resolve() for p in candidates if p.is_file()), None)


def declared_default_period(spec):
    """Legacy records mean60Hz; changing default requires explicit integer data."""
    value = spec.get('default_period_ns', 16666666)
    assert type(value) is int and value in (16666666, 8333333), 'Unsupported declared default period'
    return value


def prepare(manifest_path, output, sf_manifest_path=None, with_boot=False):
    manifest_path = manifest_path.resolve()
    spec = json.loads(manifest_path.read_text())
    assert not output.exists(), 'Refuse duplicate delivery bundle'
    assert spec['readiness'] == 'offline_verified_not_live', 'Unverified artifact cannot be staged'
    original = resolve_input(manifest_path, spec['original_source'])
    patched = resolve_input(manifest_path, spec['artifact'])
    assert original and patched, 'Manifest inputs must already exist'
    for key in ('original_sha256', 'patched_sha256'):
        assert re.fullmatch('[a-f0-9]{64}', spec[key]), key
    assert sha(original) == spec['original_sha256']
    assert sha(patched) == spec['patched_sha256']
    verification = spec['verification']
    report_path = resolve_input(manifest_path, verification['report'])
    assert report_path and sha(report_path) == verification['report_sha256'], 'Verification report hash mismatch'
    proof = json.loads(report_path.read_text())
    assert verification['artifact_sha256'] == proof['artifact_sha256'] == spec['patched_sha256']
    assert proof['passed'] is True and proof['original_sha256'] == spec['original_sha256']
    assert proof['modes'] == spec['modes'], 'Verification covers another mode list'
    default_period = declared_default_period(spec)
    assert declared_default_period(proof) == default_period, 'Verification covers another declared default'
    periods = [m['period_ns'] for m in spec['modes']]
    assert 2 <= len(periods) <= 16 and periods[0] == default_period, 'First mode must match declared default'
    assert all(type(p) is int and 1_000_000 <= p <= 100_000_000 for p in periods)
    assert len(set(periods)) == len(periods), 'Duplicate logical modes'
    assert all(m['width'] == 1920 and m['height'] == 1080 for m in spec['modes'])
    sf = None
    if sf_manifest_path is not None:
        sf_manifest_path = sf_manifest_path.resolve()
        sf = json.loads(sf_manifest_path.read_text())
        assert sf['readiness'] == 'offline_verified_not_live'
        assert sf['target'] == '/system/lib/libsurfaceflinger.so'
        sf_original = resolve_input(sf_manifest_path, sf['original_source'])
        sf_patched = resolve_input(sf_manifest_path, sf['artifact'])
        sf_report = resolve_input(sf_manifest_path, sf['verification']['report'])
        assert sf_original and sf_patched and sf_report
        assert sha(sf_original) == sf['original_sha256'] and sha(sf_patched) == sf['patched_sha256']
        assert sha(sf_report) == sf['verification']['report_sha256']
        assert sf['verification']['artifact_sha256'] == sf['patched_sha256']
        sf_proof = json.loads(sf_report.read_text())
        assert sf_proof['result'] == 'PASS' and sf_proof['execution_cases'] > 0
    for path in (original, patched):
        raw = path.read_bytes()
        assert raw[:6] == b'\x7fELF\x01\x01' and struct.unpack_from('<HH', raw, 16) == (3, 40), 'ELF32 little-endian ARM ET_DYN required'
    output.mkdir(parents=True)
    shutil.copyfile(original, output/'original.so')
    shutil.copyfile(patched, output/'hwcomposer.m7642.so')
    shutil.copyfile(HERE/'controller.sh', output/'controller.sh')
    shutil.copyfile(manifest_path, output/'source-manifest.json')
    shutil.copyfile(report_path, output/'verification.json')
    (output/'expected.conf').write_text('ORIGINAL_SHA='+spec['original_sha256']+'\nPATCHED_SHA='+spec['patched_sha256']+'\n')
    if sf is not None:
        for path in (sf_original, sf_patched):
            raw = path.read_bytes()
            assert raw[:6] == b'\x7fELF\x01\x01' and struct.unpack_from('<HH', raw, 16) == (3, 40)
        shutil.copyfile(sf_original, output/'sf-original.so')
        shutil.copyfile(sf_patched, output/'libsurfaceflinger.so')
        shutil.copyfile(sf_manifest_path, output/'sf-source-manifest.json')
        shutil.copyfile(sf_report, output/'sf-verification.json')
        with (output/'expected.conf').open('a') as f:
            f.write('SF_ORIGINAL_SHA='+sf['original_sha256']+'\nSF_PATCHED_SHA='+sf['patched_sha256']+'\n')
    if with_boot:
        assert sf is not None, 'Boot payload requires the reviewed paired HWC+SF bundle'
        shutil.copyfile(HERE/'boot_apply.sh', output/'boot_apply.sh')
        (output/'boot-controller.sha256').write_text(sha(output/'controller.sh')+'\n')
    remote = '/data/local/adbroot/display_modes/' + spec['patched_sha256'][:20]
    result = dict(schema_version=1, source_manifest=str(manifest_path), source_manifest_sha256=sha(manifest_path), verification_report_sha256=sha(report_path), original_sha256=spec['original_sha256'], patched_sha256=spec['patched_sha256'], profile=spec['profile'], scope=spec['scope'], modes=spec['modes'], remote_directory=remote, target='/vendor/lib/hw/hwcomposer.m7642.so', service='vendor.hwcomposer-2-3', activation_default=False, boot_hook_installed=False, standing_no_sf_restart=True, activation_requires='NEW explicit owner permission for HAL+SF restart; generic follow-plan is insufficient', readiness='prepared_offline_not_staged_not_live', files={p.name:sha(p) for p in sorted(output.iterdir()) if p.is_file()})
    result['default_period_ns'] = default_period
    if sf is not None:
        result['sf'] = dict(target=sf['target'], original_sha256=sf['original_sha256'], patched_sha256=sf['patched_sha256'], verification_report_sha256=sha(sf_report), source_manifest_sha256=sha(sf_manifest_path), label='u:object_r:system_file:s0')
    if with_boot:
        result['boot'] = dict(helper='boot_apply.sh', controller_pin='boot-controller.sha256', controller_sha256=sha(output/'controller.sh'), enabled_file='boot.enabled', enabled_by_staging=False, per_boot_attempt_once=True, cross_boot_incomplete_attempt_blocks=True, stabilization_seconds=60)
    (output/'bundle.json').write_text(json.dumps(result, indent=2)+'\n')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--sf-manifest', type=Path)
    parser.add_argument('--boot-hook-payload', action='store_true', help='Bundle the opt-in helper only; does not install/enable a boot hook')
    args = parser.parse_args()
    print(json.dumps(prepare(args.manifest, args.output, args.sf_manifest, args.boot_hook_payload), indent=2))
