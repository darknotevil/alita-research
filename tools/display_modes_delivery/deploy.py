"""Manifest-gated staging/recovery harness; default is an offline plan.

Stage writes only a new private /data directory. Activation is an explicit
HAL+SF restart exception which this project has NOT authorized. No boot hook.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess
import time
import uuid

from prepare import declared_default_period

FILES = ('controller.sh', 'expected.conf', 'original.so', 'hwcomposer.m7642.so')
SF_FILES = ('sf-original.so', 'libsurfaceflinger.so')
BOOT_FILES = ('boot_apply.sh', 'boot-controller.sha256')
PROBE = r'''set -eu
test "$(id -u)" = 0
pids=$(pidof mstar.hardware.hwcomposer.composer@2.3-service)
set -- $pids
test "$#" = 1
pid=$1
printf 'BOOT=%s\nBUILD=%s\nHARDWARE=%s\n' "$(cat /proc/sys/kernel/random/boot_id)" "$(getprop ro.build.version.incremental)" "$(getprop ro.hardware)"
printf 'TARGET_SHA=%s\n' "$(sha256sum /vendor/lib/hw/hwcomposer.m7642.so | awk '{print $1}')"
printf 'OVERRIDE=%s\nSELINUX=%s\n' "$(getprop vendor.mstar.override.refresh.rate)" "$(getenforce)"
printf 'NS_INIT=%s\nNS_HWC=%s\nNS_SELF=%s\nPID=%s\n' "$(readlink /proc/1/ns/mnt)" "$(readlink /proc/$pid/ns/mnt)" "$(readlink /proc/self/ns/mnt)" "$pid"
printf 'TARGET_LABEL=%s\n' "$(ls -Z /vendor/lib/hw/hwcomposer.m7642.so | awk '{print $1}')"
printf 'TARGET_FILE_MOUNTS=%s\n' "$(awk '$5=="/vendor/lib/hw/hwcomposer.m7642.so" {n++} END {print n+0}' /proc/self/mountinfo)"
printf 'SF_TARGET_SHA=%s\nSF_LABEL=%s\nSF_TARGET_BINDS=%s\nNS_SF=%s\n' "$(sha256sum /system/lib/libsurfaceflinger.so | awk '{print $1}')" "$(ls -Z /system/lib/libsurfaceflinger.so | awk '{print $1}')" "$(awk '$5=="/system/lib/libsurfaceflinger.so" {n++} END {print n+0}' /proc/self/mountinfo)" "$(readlink /proc/$(pidof surfaceflinger)/ns/mnt)"
'''


class Session:
    def __init__(self, serial, output):
        self.adb = ['adb', '-s', serial]
        self.output = output
        assert not output.exists(), 'Refuse duplicate evidence directory'
        output.mkdir(parents=True)
        self.events = []

    def run(self, args, label, timeout=40):
        result = subprocess.run(self.adb + args, capture_output=True, text=True, timeout=timeout)
        (self.output/(label+'.txt')).write_text(result.stdout+result.stderr)
        self.events.append(dict(epoch=time.time(), args=args, returncode=result.returncode, label=label))
        (self.output/'commands.json').write_text(json.dumps(self.events, indent=2)+'\n')
        assert result.returncode == 0, (label, result.stdout, result.stderr)
        return result.stdout

    def root(self, script, label):
        return self.run(['shell', 'su 0 sh -c ' + shlex.quote(script)], label)


def load_bundle(folder):
    spec = json.loads((folder/'bundle.json').read_text())
    assert spec['readiness'] == 'prepared_offline_not_staged_not_live', 'Delivery bundle was withdrawn or is not ready'
    assert spec['activation_default'] is False and spec['boot_hook_installed'] is False
    assert re.fullmatch('[a-f0-9]{64}', spec['original_sha256'])
    assert re.fullmatch('[a-f0-9]{64}', spec['patched_sha256'])
    default_period = declared_default_period(spec)
    periods = [m['period_ns'] for m in spec['modes']]
    assert 2 <= len(periods) <= 16 and periods[0] == default_period and len(set(periods)) == len(periods), 'First mode must match declared default'
    assert all(type(p) is int and 1_000_000 <= p <= 100_000_000 for p in periods)
    assert spec['remote_directory'] == '/data/local/adbroot/display_modes/' + spec['patched_sha256'][:20]
    assert spec['target'] == '/vendor/lib/hw/hwcomposer.m7642.so'
    for name in spec['files']:
        assert name in FILES + SF_FILES + BOOT_FILES + ('verification.json', 'source-manifest.json', 'sf-verification.json', 'sf-source-manifest.json')
        assert hashlib.sha256((folder/name).read_bytes()).hexdigest() == spec['files'][name], name
    assert spec['files']['verification.json'] == spec['verification_report_sha256']
    assert spec['files']['source-manifest.json'] == spec['source_manifest_sha256']
    source_manifest = json.loads((folder/'source-manifest.json').read_text())
    assert source_manifest['modes'] == spec['modes'], 'Source manifest covers another mode list'
    assert declared_default_period(source_manifest) == default_period, 'Source manifest covers another declared default'
    proof = json.loads((folder/'verification.json').read_text())
    assert proof['passed'] is True and proof['artifact_sha256'] == spec['patched_sha256']
    assert proof['original_sha256'] == spec['original_sha256']
    assert proof['modes'] == spec['modes']
    assert declared_default_period(proof) == default_period, 'Verification covers another declared default'
    assert spec['files']['original.so'] == spec['original_sha256']
    assert spec['files']['hwcomposer.m7642.so'] == spec['patched_sha256']
    if 'sf' in spec:
        sf = spec['sf']
        assert sf['target'] == '/system/lib/libsurfaceflinger.so' and sf['label'] == 'u:object_r:system_file:s0'
        assert spec['files']['sf-original.so'] == sf['original_sha256']
        assert spec['files']['libsurfaceflinger.so'] == sf['patched_sha256']
        assert spec['files']['sf-verification.json'] == sf['verification_report_sha256']
        assert spec['files']['sf-source-manifest.json'] == sf['source_manifest_sha256']
        proof = json.loads((folder/'sf-verification.json').read_text())
        assert proof['result'] == 'PASS' and proof['execution_cases'] > 0
    if 'boot' in spec:
        assert 'sf' in spec and spec['boot']['helper'] == 'boot_apply.sh'
        assert spec['boot']['enabled_by_staging'] is False
        assert spec['boot']['controller_sha256'] == spec['files']['controller.sh']
        assert (folder/'boot-controller.sha256').read_text() == spec['files']['controller.sh']+'\n'
    return spec


def preflight_next_boot(session, spec, current):
    """File-only staging while another known owned pair remains loaded/bound."""
    state = preflight(session, current, require_original=False, allow_active_sf=True)
    assert 'sf' in spec and 'sf' in current and 'boot' in spec
    assert spec['original_sha256'] == current['original_sha256']
    assert spec['sf']['original_sha256'] == current['sf']['original_sha256']
    assert spec['remote_directory'] != current['remote_directory']
    assert state['TARGET_SHA'] == current['patched_sha256'] and state['TARGET_FILE_MOUNTS'] == '1'
    assert state['SF_TARGET_SHA'] == current['sf']['patched_sha256'] and state['SF_TARGET_BINDS'] == '1'
    d = shlex.quote(current['remote_directory'])
    boot = state['BOOT']
    script = 'set -eu; test "$(sha256sum '+d+'/controller.sh | awk \'{print $1}\')" = '+current['files']['controller.sh']+'; '
    script += 'test "$(cat '+d+'/active.receipt)" = '+shlex.quote(boot+' '+current['patched_sha256'])+'; '
    script += 'test "$(cat '+d+'/sf.active.receipt)" = '+shlex.quote(boot+' '+current['sf']['patched_sha256'])+'; '
    script += 'test "$(stat -c \'%d:%i\' /vendor/lib/hw/hwcomposer.m7642.so)" = "$(stat -c \'%d:%i\' '+d+'/hwcomposer.m7642.so)"; '
    script += 'test "$(stat -c \'%d:%i\' /system/lib/libsurfaceflinger.so)" = "$(stat -c \'%d:%i\' '+d+'/libsurfaceflinger.so)"; '
    script += 'sh '+d+'/controller.sh verify-mapping; '
    # SF RX proof uses the same fixed device+inode algorithm as the controller.
    script += 'sfpid=$(pidof surfaceflinger); case "$sfpid" in \'\'|*[!0-9]*) exit 2;; esac; '
    script += 'dev=$(stat -c %d '+d+'/libsurfaceflinger.so); ino=$(stat -c %i '+d+'/libsurfaceflinger.so); '
    script += 'major=$(((dev >> 8) & 4095)); minor=$(((dev & 255) | ((dev >> 12) & 1048320))); mapdev=$(printf \'%02x:%02x\' "$major" "$minor"); matched=0; '
    script += 'while IFS=\' \' read -r range perms offset mapdevice mapinode rest; do case "$perms" in *x*) if test "$mapdevice" = "$mapdev" && test "$mapinode" = "$ino"; then matched=1; break; fi;; esac; done < /proc/$sfpid/maps; test "$matched" = 1; echo SF_PATCHED_RX_MAPPED=1'
    proof = session.root(script, 'next-boot-owned-current-pair')
    assert 'PATCHED_RX_MAPPED=1' in proof.splitlines() and 'SF_PATCHED_RX_MAPPED=1' in proof.splitlines()
    return state


def preflight(session, spec, require_original=True, allow_active_hwc=False, allow_active_sf=False):
    text = session.root(PROBE, 'preflight')
    state = dict(line.split('=', 1) for line in text.splitlines() if '=' in line)
    assert state['BUILD'] == '7403' and state['HARDWARE'] == 'm7642'
    assert re.fullmatch('[a-f0-9-]{36}', state['BOOT'])
    assert state['NS_INIT'] == state['NS_HWC'] == state['NS_SELF']
    assert state['TARGET_LABEL'] == 'u:object_r:same_process_hal_file:s0'
    assert state['SELINUX'] in ('Enforcing', 'Permissive'), 'Unknown SELinux state; do not toggle it'
    if require_original:
        if allow_active_hwc and state['TARGET_SHA'] == spec['patched_sha256']:
            assert state['TARGET_FILE_MOUNTS'] == '1'
            d = shlex.quote(spec['remote_directory'])
            owned = session.root('set -eu; test "$(cat '+d+'/active.receipt)" = '+shlex.quote(state['BOOT']+' '+spec['patched_sha256'])+'; sh '+d+'/controller.sh verify-mapping', 'preflight-owned-hwc')
            assert 'PATCHED_RX_MAPPED=1' in owned, 'Existing HWC candidate is not the owned loaded artifact'
        else:
            assert state['TARGET_SHA'] == spec['original_sha256'], 'Current file does not match patch input'
            assert state['TARGET_FILE_MOUNTS'] == '0', 'Refuse overmounting an existing target bind'
    if 'sf' in spec:
        assert state['SF_TARGET_SHA'] == spec['sf']['patched_sha256' if allow_active_sf else 'original_sha256']
        assert state['SF_LABEL'] == spec['sf']['label'] and state['SF_TARGET_BINDS'] == ('1' if allow_active_sf else '0')
        assert state['NS_SF'] == state['NS_INIT']
    state['activation_blockers'] = ['Standing project rule prohibits SF restart; new explicit exception required']
    if state['OVERRIDE']:
        state['activation_blockers'].append('Scalar override is nonempty; config0 would inherit it')
    state['selinux_action'] = 'preserve_actual_state_no_toggle'
    (session.output/'preflight.json').write_text(json.dumps(state, indent=2)+'\n')
    return state


def stage_sf(session, bundle, spec, expected_controller, state):
    """Only extend the owned existing HWC staging; never replace its SO inode."""
    assert 'sf' in spec and re.fullmatch('[a-f0-9]{64}', expected_controller or '')
    assert state['TARGET_SHA'] == spec['patched_sha256'] and state['TARGET_FILE_MOUNTS'] == '1'
    remote = spec['remote_directory']
    d = shlex.quote(remote)
    temp = '/data/local/tmp/hwcmodes-sf-'+uuid.uuid4().hex
    t = shlex.quote(temp)
    names = ('controller.sh', 'expected.conf')+SF_FILES
    session.root('set -eu; test "$(sha256sum '+d+'/controller.sh | awk \'{print $1}\')" = '+expected_controller+'; test ! -e '+t, 'sf-stage-initial-guards')
    session.run(['shell','mkdir '+t], 'sf-temporary-directory')
    installed = False
    try:
        for name in names:
            session.run(['push', str(bundle/name), temp+'/'+name], 'sf-push-'+name)
        suffix = spec['sf']['patched_sha256'][:20]
        old_controller = remote+'/controller.before-sf-'+suffix
        old_config = remote+'/expected.before-sf-'+suffix
        script = 'set -eu; test "$(cat /proc/sys/kernel/random/boot_id)" = '+shlex.quote(state['BOOT'])+'; '
        script += 'test "$(sha256sum '+d+'/controller.sh | awk \'{print $1}\')" = '+expected_controller+'; '
        script += 'test "$(sha256sum /vendor/lib/hw/hwcomposer.m7642.so | awk \'{print $1}\')" = '+spec['patched_sha256']+'; '
        script += 'test "$(cat '+d+'/active.receipt)" = '+shlex.quote(state['BOOT']+' '+spec['patched_sha256'])+'; '
        script += 'test ! -e '+d+'/libsurfaceflinger.so; test ! -e '+shlex.quote(old_controller)+'; mkdir '+d+'/activation.lock; ok=0; '
        script += 'cleanup_stage() { rc=$?; trap - EXIT; set +e; if test "$ok" != 1; then '
        script += 'if test -f '+shlex.quote(old_controller)+'; then cp '+shlex.quote(old_controller)+' '+d+'/controller.restore; chmod 700 '+d+'/controller.restore; mv '+d+'/controller.restore '+d+'/controller.sh; fi; '
        script += 'if test -f '+shlex.quote(old_config)+'; then cp '+shlex.quote(old_config)+' '+d+'/expected.restore; chmod 600 '+d+'/expected.restore; mv '+d+'/expected.restore '+d+'/expected.conf; fi; fi; rmdir '+d+'/activation.lock; exit "$rc"; }; trap cleanup_stage EXIT; '
        script += 'cp '+d+'/controller.sh '+shlex.quote(old_controller)+'; cp '+d+'/expected.conf '+shlex.quote(old_config)+'; '
        for name in names:
            script += 'cp '+shlex.quote(temp+'/'+name)+' '+shlex.quote(remote+'/'+name+'.next')+'; chown 0:0 '+shlex.quote(remote+'/'+name+'.next')+'; '
        script += 'chmod 700 '+d+'/controller.sh.next; chmod 600 '+d+'/expected.conf.next '+d+'/sf-original.so.next; chmod 644 '+d+'/libsurfaceflinger.so.next; chcon u:object_r:system_file:s0 '+d+'/libsurfaceflinger.so.next; '
        script += 'test "$(sha256sum '+d+'/libsurfaceflinger.so.next | awk \'{print $1}\')" = '+spec['sf']['patched_sha256']+'; '
        script += 'test "$(sha256sum '+d+'/sf-original.so.next | awk \'{print $1}\')" = '+spec['sf']['original_sha256']+'; '
        for name in ('sf-original.so','libsurfaceflinger.so','expected.conf','controller.sh'):
            script += 'mv '+shlex.quote(remote+'/'+name+'.next')+' '+shlex.quote(remote+'/'+name)+'; '
        script += 'sh '+d+'/controller.sh status; ok=1'
        session.root(script, 'install-sf-stage')
        installed = True
    finally:
        session.run(['shell', 'rm -f '+' '.join(shlex.quote(temp+'/'+name) for name in names)+'; rmdir '+t], 'sf-remove-temporary')
        (session.output/'sf-stage-state.json').write_text(json.dumps(dict(installed=installed, existing_hwc_bind_preserved=True, sf_mounted=False, service_restarted=False, partial_stage_may_exist=not installed), indent=2)+'\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle', type=Path, required=True)
    parser.add_argument('--action', choices=('plan', 'preflight', 'stage', 'stage-next-boot', 'stage-sf', 'activate-exception', 'revert', 'revert-sf'), default='plan')
    parser.add_argument('--current-bundle', type=Path, help='Owned currently loaded pair, required for file-only next-boot staging')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--run-reviewed', action='store_true')
    parser.add_argument('--owner-authorized-hal-and-sf-restart', action='store_true')
    parser.add_argument('--expected-boot')
    parser.add_argument('--normal-reboot-after-revert', action='store_true')
    parser.add_argument('--expected-controller')
    args = parser.parse_args()
    spec = load_bundle(args.bundle)
    if args.action == 'plan':
        print(json.dumps(dict(bundle=spec, no_device_io=True, next='Review artifact and this harness. preflight is read-only; stage never mounts/restarts.', exception_authorized=False), indent=2))
        return
    assert args.output is not None, 'Fresh evidence directory is required'
    if args.action not in ('preflight',):
        assert args.run_reviewed, 'Mutation requires --run-reviewed'
    if args.action == 'activate-exception':
        assert args.owner_authorized_hal_and_sf_restart, 'No inherited/general follow-plan authorization may replace the explicit HAL+SF exception'
        assert args.expected_boot, 'Explicit fresh expected boot is required'
    if args.action in ('revert', 'revert-sf'):
        assert args.expected_boot, 'Explicit fresh expected boot is required'
    if args.action == 'stage-next-boot':
        assert args.expected_boot and args.current_bundle, 'Next-boot staging requires current pair and fresh boot'
    session = Session(args.serial, args.output)
    remote = spec['remote_directory']
    qremote = shlex.quote(remote)
    if args.action in ('revert', 'revert-sf'):
        # Recovery must work with a dead HAL; do not call HAL-dependent preflight.
        text = session.root('sh ' + qremote + '/controller.sh '+args.action+' ' + shlex.quote(args.expected_boot), 'revert')
        if args.normal_reboot_after_revert:
            assert 'TARGET_RESTORED=1' in text
            session.run(['reboot'], 'normal-reboot')
        return
    state = preflight_next_boot(session, spec, load_bundle(args.current_bundle)) if args.action == 'stage-next-boot' else preflight(session, spec, allow_active_hwc='sf' in spec)
    if args.action == 'preflight':
        print(json.dumps(state, indent=2))
        return
    if args.expected_boot:
        assert args.expected_boot == state['BOOT']
    if args.action == 'stage-sf':
        stage_sf(session, args.bundle, spec, args.expected_controller, state)
        print('SF staged only; existing HWC SO/inode/bind preserved. No SF bind or reload yet.')
        return
    if args.action in ('stage', 'stage-next-boot'):
        temp = '/data/local/tmp/hwcmodes-' + uuid.uuid4().hex
        session.root('set -eu; test ! -e ' + qremote + '; test ! -e ' + shlex.quote(temp), 'paths-absent')
        session.run(['shell', 'mkdir ' + shlex.quote(temp)], 'temporary-directory')
        installed = False
        try:
            names = FILES+(SF_FILES if 'sf' in spec else ())+(BOOT_FILES if 'boot' in spec else ())
            for name in names:
                session.run(['push', str(args.bundle/name), temp+'/'+name], 'push-'+name)
            script = 'set -eu; umask 077; mkdir -p /data/local/adbroot/display_modes; mkdir ' + qremote + '; '
            script += ' '.join('cp ' + shlex.quote(temp+'/'+name) + ' ' + shlex.quote(remote+'/'+name) + ';' for name in names)
            script += ' chown 0:0 ' + qremote + ' ' + qremote + '/*; chmod 700 ' + qremote + ' ' + qremote + '/controller.sh; chmod 600 ' + qremote + '/expected.conf ' + qremote + '/original.so; chmod 644 ' + qremote + '/hwcomposer.m7642.so; chcon u:object_r:same_process_hal_file:s0 ' + qremote + '/hwcomposer.m7642.so; '
            if 'sf' in spec:
                script += 'chmod 600 '+qremote+'/sf-original.so; chmod 644 '+qremote+'/libsurfaceflinger.so; chcon u:object_r:system_file:s0 '+qremote+'/libsurfaceflinger.so; '
            if 'boot' in spec:
                script += 'chmod 700 '+qremote+'/boot_apply.sh; chmod 600 '+qremote+'/boot-controller.sha256; '
            script += 'sh ' + qremote + '/controller.sh status'
            session.root(script, 'install-stage')
            installed = True
        finally:
            session.run(['shell', 'rm -f ' + ' '.join(shlex.quote(temp+'/'+n) for n in names) + '; rmdir ' + shlex.quote(temp)], 'remove-temporary')
            (session.output/'stage-state.json').write_text(json.dumps(dict(installed=installed, remote_directory=remote, mounted=False, service_restarted=False, boot_hook_installed=False, partial_stage_may_exist=not installed), indent=2)+'\n')
        print('Stage complete. No mount, service action, enabled flag or boot hook; loaded libraries were not replaced.')
        return
    assert args.action == 'activate-exception'
    assert state['OVERRIDE'] == '' and state['SELINUX'] in ('Enforcing', 'Permissive')
    assert args.expected_boot == state['BOOT']
    from activate_detached import start_worker, observe
    handle = start_worker(session.adb, args.output, spec, args.expected_boot)
    result = observe(handle, args.output, seconds=50)
    print(json.dumps(result, indent=2))
    if result['status'] == 'terminal' and result.get('exit_code') == 0:
        session.run(['shell', 'dumpsys -t 3 display'], 'display-after')
        session.run(['shell', 'dumpsys -t 3 SurfaceFlinger --dispsync'], 'dispsync-after')
        print('Detached reload completed. Verify actual system mode publication; load success alone is not acceptance.')
    else:
        print('Keep this worker handle. Observation timeout never authorizes a duplicate worker or another restart.')


if __name__ == '__main__':
    main()
