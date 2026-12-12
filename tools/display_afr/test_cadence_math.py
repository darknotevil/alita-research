"""Offline checks for cadence_math.py: synthetic cases + real captured dumps.

No adb, no device, no writes. Real fixtures are existing captures in
the CADENCE_FIXTURES directory  (read-only); tests
skip if they are absent.
"""
import importlib.util
import json
import os
from pathlib import Path
import unittest

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('cadence_math', HERE / 'cadence_math.py')
cm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cm)

FIX = Path(os.environ.get("CADENCE_FIXTURES", HERE / "inputs"))
SENTINEL = cm.SENTINEL


def fixture(name):
    path = FIX / name
    if not path.exists():
        raise unittest.SkipTest('fixture not captured: %s' % path)
    return path.read_text()


def deltas_ms(text, column='desired'):
    parsed = cm.parse_latency(text)
    fr = cm.frames(parsed)
    key = 'desired' if column == 'desired' else 'actual'
    return [d['delta_ns'] / 1e6 for d in cm.intervals(fr['presented'], key)
            if not d['bridge']]


class SyntheticTests(unittest.TestCase):
    def capture(self, period, rows):
        lines = ['%d' % period]
        lines += ['%d\t%d\t%d' % r for r in rows]
        return '\n'.join(lines) + '\n'

    def test_sentinel_and_zeros_are_separated(self):
        rows = [(1000000, 1000000, 1000000), (0, 0, 0),
                (11666666, SENTINEL, 11666666), (13333333, 13333333, 13333333)]
        parsed = cm.parse_latency(self.capture(16666666, rows))
        self.assertEqual(parsed['counts']['zero_rows'], 1)
        self.assertEqual(parsed['counts']['pending_rows'], 1)
        self.assertEqual(parsed['counts']['presented_rows'], 2)
        fr = cm.frames(parsed)
        self.assertEqual([p['i'] for p in fr['presented']], [0, 3])
        self.assertEqual(fr['pending'][0]['desired'], 11666666)

    def test_bridge_interval_flagged_not_counted(self):
        rows = [(0, 0, 0), (1000000, 1000000, 1000000), (0, 0, 0),
                (18333333, 18333333, 18333333)]
        parsed = cm.parse_latency(self.capture(16666666, rows))
        fr = cm.frames(parsed)
        iv = cm.intervals(fr['presented'], 'desired')
        self.assertTrue(iv[0]['bridge'])
        self.assertEqual(iv[0]['gap_rows'], 1)

    def test_content_flat_wins_over_grid(self):
        # 24p native: 41.666ms == 5x8.333 grid too, but must report content_flat
        period = 8333333
        t = [1000000]
        rows = []
        for _ in range(30):
            t.append(t[-1] + 41666666)
            rows.append((t[-1], t[-1] + 12000000, t[-1]))
        v = cm.verdict([b[0] - a[0] for a, b in zip(rows, rows[1:])], 24.0, period)
        self.assertEqual(v['verdict'], 'content_flat')
        self.assertEqual(v['mults_content'], {1: 29})

    def test_grid_snap_32(self):
        period = 16666666
        t = [1000000]
        rows = []
        for i in range(120):
            t.append(t[-1] + (2 if i % 2 == 0 else 3) * period)
            rows.append((t[-1], t[-1] + 12000000, t[-1]))
        v = cm.verdict([d for d in
                        (b[0] - a[0] for a, b in zip(rows, rows[1:]))], 23.976, period)
        self.assertEqual(v['verdict'], 'grid_snap')
        self.assertEqual(v['mults_grid'], {2: 59, 3: 60})
        self.assertIn('3:2', v['pattern'])

    def test_mixed_verdict_when_nothing_fits(self):
        period = 16666666
        deltas = [13e6, 27e6, 41e6, 9e6, 31e6]
        v = cm.verdict(deltas, 23.976, period)
        self.assertEqual(v['verdict'], 'mixed')

    def test_insufficient_data(self):
        self.assertEqual(cm.verdict([], 24.0, 16666666)['verdict'], 'insufficient')

    def test_readiness_stats_and_degenerate_col3(self):
        rows = [(1000000, 13000000, 1000000), (26666666, 38666666, 26666666)]
        parsed = cm.parse_latency(self.capture(16666666, rows))
        stats = cm.readiness_stats(cm.frames(parsed)['presented'])
        self.assertEqual(stats['n'], 2)
        self.assertEqual(stats['offset_ms_median'], 12.0)
        parsed2 = cm.parse_latency(fixture('active-baseline-23976-latency-1.txt'))
        self.assertEqual(parsed2['counts']['ready_equals_desired'],
                         parsed2['counts']['presented_rows'])

    def test_freshness_drift(self):
        ok = cm.freshness_drift(1000e9, 1010e9, 10.0)
        self.assertTrue(ok['fresh'])
        self.assertFalse(cm.freshness_drift(1000e9, 1000.05e9, 10.0)['fresh'])

    def test_freshness_age(self):
        self.assertTrue(cm.freshness_age(100e9, 101e9, 3.0)['fresh'])
        self.assertFalse(cm.freshness_age(100e9, 104e9, 3.0)['fresh'])
        self.assertFalse(cm.freshness_age(104e9, 100e9, 3.0)['fresh'])

    def test_pts(self):
        flat = [i * 41708333 for i in range(10)]
        self.assertEqual(cm.pts_verdict([d['delta_ms'] for d in
                                         cm.pts_deltas_ms(flat)], 23.976)['verdict'],
                         'pts_flat_1x')
        repeat = [i * 41708333 for i in range(10) if i % 2 == 0]
        self.assertEqual(cm.pts_verdict([d['delta_ms'] for d in
                                         cm.pts_deltas_ms(repeat)], 23.976)['verdict'],
                         'pts_repeat_2x')
        gapped = [1000000, 42708333, 126125000]  # one frame dropped
        self.assertEqual(cm.pts_verdict([d['delta_ms'] for d in
                                         cm.pts_deltas_ms(gapped)], 23.976)['verdict'],
                         'pts_mixed')


class RealCaptureTests(unittest.TestCase):
    def test_23976_is_32_pulldown(self):
        text = fixture('active-baseline-23976-latency-1.txt')
        row = cm.summarize('23976-real', text, 23.976)
        self.assertEqual(row['verdict'], 'grid_snap')
        self.assertIn('3:2', row['pattern'])
        self.assertEqual(row['mults_grid'], {2: 58, 3: 57})
        self.assertEqual(row['reported_period_ms'], 16.667)

    def test_24_off_gpu_is_32_too(self):
        row = cm.summarize('24-off-real', fixture('off-test-24-latency-1.txt'), 24.0)
        self.assertEqual(row['verdict'], 'grid_snap')
        self.assertEqual(row['mults_grid'], {2: 58, 3: 57})

    def test_5994_has_three_outliers(self):
        row = cm.summarize('5994-real', fixture('active-baseline-5994-latency-1.txt'), 59.94)
        self.assertEqual(row['verdict'], 'grid_snap')
        self.assertEqual(row['mults_content'], {1: 122})
        # Exclude the pending tail. Three of the 125 intervals miss the grid.
        self.assertEqual(row["fit_fraction"], 0.976)

    def test_50_on_60_grid_is_23333_pattern(self):
        row = cm.summarize('50-real', fixture('active-baseline-50-latency-1.txt'), 50.0)
        self.assertEqual(row['verdict'], 'grid_snap')
        self.assertEqual(row['mults_grid'], {1: 97, 2: 23})
        self.assertIn('2:3:3:3:3', row['pattern'])

    def test_25_under_override120_is_4x5x(self):
        row = cm.summarize('25-override', fixture('overrideboot-25-a-latency-1.txt'), 25.0)
        self.assertEqual(row['verdict'], 'grid_snap')
        self.assertEqual(row['mults_grid'], {4: 23, 5: 92})

    def test_first_read_after_open_is_all_zeros(self):
        row = cm.summarize('warmup', fixture('active-baseline-23976-latency-0.txt'), 23.976)
        self.assertEqual(row['n_zero_rows'], 127)
        self.assertEqual(row['n_presented'], 0)
        self.assertEqual(row['verdict'], 'insufficient')
        self.assertIsNone(row['fresh'])

    def test_pending_tail_counted(self):
        parsed = cm.parse_latency(fixture('active-baseline-50-latency-1.txt'))
        self.assertEqual(parsed['counts']['pending_rows'], 1)

    def test_cli_json(self):
        import subprocess, sys
        path = FIX / 'active-baseline-5994-latency-1.txt'
        if not path.exists():
            raise unittest.SkipTest('fixture missing')
        out = subprocess.run(
            [sys.executable, str(HERE / 'cadence_math.py'), str(path),
             '--fps', '59.94', '--json'],
            capture_output=True, text=True, check=True)
        rows = json.loads(out.stdout)
        self.assertEqual(rows[0]['verdict'], 'grid_snap')
        self.assertTrue(rows[0]['interval_ms_hist'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
