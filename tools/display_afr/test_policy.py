"""Offline state-machine checks; executes real shell script against temp files."""
import importlib.util
import ast
import os
from pathlib import Path
import subprocess
import tempfile
import sys
import struct
from unittest.mock import patch
import unittest
HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('prepare', HERE / 'prepare.py')
prepare = importlib.util.module_from_spec(spec); spec.loader.exec_module(prepare)

class PolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.dms = self.root / 'dms'; self.dms.write_text('baseline')
        self.pq = self.root / 'pq'
        self.pq.write_text('#!/bin/sh\necho "$1 BEFORE=${TEST_MEMC_VALUE:-0}"\n')
        self.pq.chmod(0o700)
        (self.root / 'baseline.json').write_text('{}')
        (self.root / 'baseline.mode').write_text('DEFAULT\n')
        script = (HERE / 'afr.sh').read_text().replace('AFR_DIR=/data/local/adbroot/display_afr', 'AFR_DIR=' + str(self.root)).replace('DMS=/proc/utopia_mdb/dms', 'DMS=' + str(self.dms)).replace('PQ=/data/local/tmp/pq', 'PQ=' + str(self.pq)).replace('"$(id -u)"', '"0"')
        self.script = self.root / 'afr.sh'; self.script.write_text(script)

    def run_action(self, action, memc='0'):
        return subprocess.run(['sh', str(self.script), action], env=dict(os.environ, TEST_MEMC_VALUE=memc), capture_output=True, text=True)

    def test_enable_disable_exact_requested_baseline(self):
        self.assertEqual(self.run_action('enable').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'SWFRC OFF\n')
        self.assertTrue((self.root / 'state/enabled').exists())
        self.assertEqual(self.run_action('disable').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'SWFRC DEFAULT\n')
        self.assertFalse((self.root / 'state/enabled').exists())

    def test_memc_on_refuses_enable_without_pq_write(self):
        self.assertNotEqual(self.run_action('enable', '1').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'baseline')
        self.assertFalse((self.root / 'state/enabled').exists())

    def test_disabled_boot_does_not_change_driver(self):
        self.assertEqual(self.run_action('boot').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'baseline')

    def test_enabled_boot_reapplies_once(self):
        self.assertEqual(self.run_action('enable').returncode, 0)
        self.dms.write_text('newbootdefault')
        self.assertEqual(self.run_action('boot').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'SWFRC OFF\n')

    def test_disable_removes_intent_even_when_endpoint_gone(self):
        self.assertEqual(self.run_action('enable').returncode, 0)
        self.dms.unlink()
        self.assertNotEqual(self.run_action('disable').returncode, 0)
        self.assertFalse((self.root / 'state/enabled').exists())

    def test_previous_boot_lock_recovered(self):
        lock = self.root / 'state/lock'; lock.mkdir(parents=True)
        (lock / 'boot').write_text('previous-boot')
        self.assertEqual(self.run_action('enable').returncode, 0)
        self.assertFalse(lock.exists())

    def test_same_boot_lock_refused(self):
        lock = self.root / 'state/lock'; lock.mkdir(parents=True)
        (lock / 'boot').write_text(Path('/proc/sys/kernel/random/boot_id').read_text())
        self.assertNotEqual(self.run_action('enable').returncode, 0)
        self.assertEqual(self.dms.read_text(), 'baseline')

    def test_status_distinguishes_unverified_effective_state(self):
        out = self.run_action('status')
        self.assertEqual(out.returncode, 0)
        self.assertIn('requested_dms_actual=requires_host_status_readback', out.stdout)
        self.assertIn('memc_scope=current_input_group_and_picture_mode_only', out.stdout)
        self.assertEqual(self.dms.read_text(), 'baseline')

    def test_hook_inserted_early_and_cannot_duplicate(self):
        old = '#!/system/bin/sh\necho "[boot.sh] start $(date) uid=$(id -u)"\nsleep 10\necho done\n'
        new = prepare.patch_boot(old)
        self.assertLess(new.index(prepare.BEGIN), new.index('sleep 10'))
        self.assertIn('sleep 10\necho done\n', new)
        with self.assertRaises(AssertionError): prepare.patch_boot(new)

if __name__ == "__main__": unittest.main()
