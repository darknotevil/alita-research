"""Detached activation survives the known adb/zygote/netd reload interruption.

Only launch creates a worker. Observation always polls the same saved handle;
timeouts neither kill that worker nor issue another restart.
"""
import argparse
import json
from pathlib import Path
import re
import shlex
import subprocess
import time
import uuid


class Client:
    def __init__(self, adb, output):
        self.adb = adb
        self.output = output
        output.mkdir(parents=True, exist_ok=True)
        self.events = []

    def root(self, script, label, timeout=7):
        index = len(self.events)
        process = subprocess.Popen(self.adb+['shell', 'su 0 sh -c '+shlex.quote(script)], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        timed_out = False
        try:
            stdout, stderr = process.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            # This is only the owned observer/launcher adb CLIENT, not worker.
            process.terminate()
            try:
                stdout, stderr = process.communicate(timeout=2)
            except subprocess.TimeoutExpired:
                process.kill()
                stdout, stderr = process.communicate(timeout=2)
        prefix = str(index).zfill(3)+'-'+label
        (self.output/(prefix+'.stdout')).write_bytes(stdout)
        (self.output/(prefix+'.stderr')).write_bytes(stderr)
        event = dict(label=label, script=script, epoch=time.time(), returncode=process.returncode, timed_out=timed_out)
        self.events.append(event)
        (self.output/'commands.json').write_text(json.dumps(self.events, indent=2)+'\n')
        return stdout.decode(errors='replace'), event


def worker_script(directory, run, expected_boot):
    d = shlex.quote(directory)
    r = shlex.quote(run)
    flag = ' --owner-authorized-hal-and-sf-restart'
    worker = 'trap "" HUP\numask 077\n'
    worker += 'printf "%s\\n" "$$" > '+r+'/pid\n'
    worker += 'awk \'{print $22}\' /proc/$$/stat > '+r+'/starttime\n'
    worker += 'printf running > '+r+'/state\n'
    worker += 'sh '+d+'/controller.sh activate-exception '+shlex.quote(expected_boot)+flag+'\n'
    worker += 'rc=$?\nprintf "%s\\n" "$rc" > '+r+'/terminal.exit.tmp\n'
    worker += 'mv '+r+'/terminal.exit.tmp '+r+'/terminal.exit\nprintf terminal > '+r+'/state\nexit "$rc"\n'
    return worker


def start_worker(adb, output, spec, expected_boot):
    assert re.fullmatch('[a-f0-9-]{36}', expected_boot)
    handle_file = output/'worker-handle.json'
    assert not handle_file.exists(), 'Worker already has a handle; observe it instead of launching again'
    run = spec['remote_directory']+'/runs/'+uuid.uuid4().hex
    handle = dict(schema_version=1, adb=adb, expected_boot=expected_boot, artifact_sha256=spec['patched_sha256'], controller_sha256=spec['files']['controller.sh'], directory=spec['remote_directory'], remote_run=run, launch_epoch=time.time(), scope='One explicitly authorized HAL+SF restart; no auto retry')
    if 'sf' in spec:
        handle['sf_artifact_sha256'] = spec['sf']['patched_sha256']
    # Persist BEFORE launch: transport loss cannot erase the worker identity.
    handle_file.write_text(json.dumps(handle, indent=2)+'\n')
    d = shlex.quote(spec['remote_directory'])
    r = shlex.quote(run)
    flag = ' --owner-authorized-hal-and-sf-restart'
    worker = worker_script(spec['remote_directory'], run, expected_boot)
    # Ignore HUP before setsid too, so no exec/start race inherits default HUP.
    script = 'trap "" HUP; set -eu; test -x /system/bin/setsid; test -x /system/bin/sh; '
    script += 'test "$(cat /proc/sys/kernel/random/boot_id)" = '+shlex.quote(expected_boot)+'; '
    script += 'test "$(sha256sum '+d+'/controller.sh | awk \'{print $1}\')" = '+spec['files']['controller.sh']+'; '
    script += 'mkdir -p '+d+'/runs; mkdir '+r+'; chmod 700 '+r+'; '
    script += 'printf "%s\\n" "$$" > '+r+'/launcher.pid; printf preparing > '+r+'/state; '
    script += 'sh '+d+'/controller.sh arm-exception '+shlex.quote(expected_boot)+flag+'; '
    script += 'printf %s '+shlex.quote(worker)+' > '+r+'/worker.sh; chmod 700 '+r+'/worker.sh; '
    script += 'printf starting > '+r+'/state; '
    script += '/system/bin/setsid /system/bin/sh '+r+'/worker.sh </dev/null >'+r+'/worker.log 2>&1 & '
    script += 'printf "%s\\n" "$!" > '+r+'/dispatch.pid; echo WORKER_DISPATCHED'
    client = Client(adb, output/'launch')
    stdout, event = client.root(script, 'start-detached-worker', timeout=7)
    handle['launch_result'] = event
    handle['dispatch_confirmed'] = 'WORKER_DISPATCHED' in stdout
    handle_file.write_text(json.dumps(handle, indent=2)+'\n')
    return handle_file


def observe(handle_file, output, seconds=50):
    handle = json.loads(handle_file.read_text())
    run = handle['remote_run']
    assert run.startswith(handle['directory']+'/runs/') and re.fullmatch('[a-f0-9]{32}', run.rsplit('/',1)[1])
    client = Client(handle['adb'], output/('observe-'+uuid.uuid4().hex[:8]))
    r = shlex.quote(run)
    d = shlex.quote(handle['directory'])
    script = 'printf "OBS_BOOT=%s\\n" "$(cat /proc/sys/kernel/random/boot_id)"; '
    script += 'printf "STATE=%s\\n" "$(cat '+r+'/state 2>/dev/null || true)"; '
    script += 'p=$(cat '+r+'/pid 2>/dev/null || true); printf "PID=%s\\n" "$p"; '
    script += 'printf "DISPATCH_PID=%s\\n" "$(cat '+r+'/dispatch.pid 2>/dev/null || true)"; '
    script += 'case "$p" in \'\'|*[!0-9]*) ;; *) '
    script += 'printf "EXPECTED_START=%s\\n" "$(cat '+r+'/starttime 2>/dev/null || true)"; '
    script += 'printf "CURRENT_START=%s\\n" "$(awk \'{print $22}\' /proc/$p/stat 2>/dev/null || true)";; esac; '
    script += 'printf "TERMINAL_EXIT=%s\\n" "$(cat '+r+'/terminal.exit 2>/dev/null || true)"; '
    script += 'printf "TARGET_SHA=%s\\n" "$(sha256sum /vendor/lib/hw/hwcomposer.m7642.so | awk \'{print $1}\')"; '
    if 'sf_artifact_sha256' in handle:
        script += 'printf "SF_TARGET_SHA=%s\\n" "$(sha256sum /system/lib/libsurfaceflinger.so | awk \'{print $1}\')"; '
    script += 'echo JOURNAL_TAIL; tail -n 40 '+d+'/activation.journal 2>/dev/null || true; echo WORKER_LOG_TAIL; tail -n 40 '+r+'/worker.log 2>/dev/null || true'
    result = dict(handle=str(handle_file), status='observation_timed_out_unknown', observations=[], worker_was_not_restarted_or_killed=True)
    deadline = time.monotonic()+seconds
    while time.monotonic()<deadline:
        text, event = client.root(script, 'observe-existing-worker', timeout=5)
        # Parse only header fields; journal/log contents are preserved raw.
        header = text.split('JOURNAL_TAIL',1)[0]
        state = dict(line.split('=',1) for line in header.splitlines() if '=' in line)
        state['worker_identity_matches'] = bool(state.get('EXPECTED_START') and state.get('CURRENT_START') == state['EXPECTED_START'])
        result['observations'].append(dict(state=state, event=event))
        if event['returncode']==0 and not event['timed_out']:
            if state.get('OBS_BOOT') and state['OBS_BOOT']!=handle['expected_boot']:
                result['status']='worker_lost_on_verified_boot_change'
                break
            if re.fullmatch('[0-9]+', state.get('TERMINAL_EXIT','')):
                result['status']='terminal'
                result['exit_code']=int(state['TERMINAL_EXIT'])
                break
        (output/'worker-observation.json').write_text(json.dumps(result, indent=2)+'\n')
        time.sleep(1)
    (output/'worker-observation.json').write_text(json.dumps(result, indent=2)+'\n')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--handle', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--seconds', type=int, default=50)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    print(json.dumps(observe(args.handle, args.output, args.seconds), indent=2))
