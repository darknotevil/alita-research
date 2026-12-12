"""Host-side cadence math for `dumpsys SurfaceFlinger --latency` captures.

Offline analysis only: the parent session performs playback/adb capture; this
module parses and classifies captured text. No adb, no device I/O, no writes.

Wire format on alita (Android 9), verified against real captures in
tools/av1_driver_research/work/display120-live-20261210/*-latency-*.txt:

    line 1: one int64 -- SF-REPORTED refresh period in ns (16.67ms here even
            when the panel really runs 100/120Hz; it lies, see
            the results summary)
    line 2+: "<desiredPresentTime>\\t<actualPresentTime>\\t<frameReadyTime>"
             int64 ns, CLOCK_MONOTONIC domain
      col1 desiredPresentTime -- the player's requested schedule ("intent")
      col2 actualPresentTime  -- when photons were handed to the display path
      col3 frameReadyTime     -- buffer readiness ("readiness")
  - unpopulated history appears as rows of "0\\t0\\t0"; observed as whole
    127-row blocks on the first read after a layer is (re)created.
  - 9223372036854775807 (INT64_MAX) marks "not yet": pending frames at the
    tail, almost always in col2.
  - device quirk: on completed rows col3 == col1 on this TV, so col3 cannot
    separate readiness from intent here; readiness is judged via col2-col1
    offsets and the pending flag instead.

The verdict discriminator is col1 (intent), never raw col2 deltas: measured
col2 intervals carry fence noise (16.2..17.7ms spread) while col1 is
quantized exactly to the reported vsync grid.
"""
import json
import re
import statistics

SENTINEL = (1 << 63) - 1          # 9223372036854775807 == "not yet"
ZERO_ROW = (0, 0, 0)
WARMUP_MIN_ROWS = 20              # below this -> 'insufficient'
CONTENT_RATES = (23.976, 24.0, 25.0, 29.97, 30.0, 50.0, 59.94, 60.0)
GRID_TOL = 0.05                   # +-5% quantization tolerance vs grid
CONTENT_TOL = 0.03                # +-3% for "flat at content rate"
FIT_FRACTION = 0.8                # >=80% of deltas must fit for a verdict


def _valid(ts):
    """A timestamp is usable only strictly inside (0, SENTINEL)."""
    return 0 < ts < SENTINEL


def parse_latency(text):
    """Parse one `dumpsys SurfaceFlinger --latency <layer>` capture.

    Returns dict(period_ns, rows, counts). Raises ValueError if the header
    (a lone integer line) is missing -- the format is fixed, do not guess.
    """
    lines = [l for l in text.splitlines() if l.strip()]
    if not lines or not re.fullmatch(r'-?\d+', lines[0].strip()):
        raise ValueError('missing refresh-period header; not a --latency capture')
    header = lines[0].split()
    period_ns = int(header[0])
    skew_ns = int(header[1]) if len(header) > 1 else None   # not seen on this TV
    rows = []
    for line in lines[1:]:
        parts = line.split()
        if len(parts) != 3 or not all(re.fullmatch(r'-?\d+', p) for p in parts):
            raise ValueError('malformed latency row: %r' % line)
        rows.append(tuple(int(p) for p in parts))
    counts = dict(
        rows=len(rows),
        zero_rows=sum(r == ZERO_ROW for r in rows),
        pending_rows=sum(_valid(r[0]) and not _valid(r[1]) for r in rows),
        presented_rows=sum(_valid(r[0]) and _valid(r[1]) for r in rows),
        ready_equals_desired=sum(_valid(r[0]) and _valid(r[1]) and r[2] == r[0] for r in rows),
    )
    return dict(period_ns=period_ns, skew_ns=skew_ns, rows=rows, counts=counts)


def frames(parsed):
    """Split parsed rows into presented / pending / invalid, dropping zeros.

    presented: valid col1 and col2 (used for intent cadence and offsets)
    pending:   valid col1, col2 sentinel (live-queue proof; not cadence data)
    invalid:   zeros and anything else (startup padding, negative)
    Each presented row keeps its source index so bridged intervals can be
    flagged when a zero/sentinel row sits between neighbours.
    """
    presented, pending, invalid = [], [], 0
    for i, row in enumerate(parsed['rows']):
        d, a, r = row
        if _valid(d) and _valid(a):
            presented.append(dict(i=i, desired=d, actual=a, ready=r))
        elif _valid(d) and not _valid(a):
            pending.append(dict(i=i, desired=d))
        else:
            invalid += 1
    return dict(presented=presented, pending=pending, invalid=invalid)


def intervals(points, key):
    """Consecutive deltas over a filtered point list, in ns.

    A delta is `bridge` when the source rows were not adjacent -- a dropped
    zero/sentinel row between neighbours makes the delta a multiple of the
    period for arithmetic reasons, not because the player repeated a frame.
    Bridges are reported but excluded from pattern verdicts.
    """
    out = []
    for a, b in zip(points, points[1:]):
        out.append(dict(
            delta_ns=b[key] - a[key],
            bridge=(b['i'] - a['i']) != 1,
            gap_rows=b['i'] - a['i'] - 1,
        ))
    return out


def _fit_multiples(deltas_ns, base_ns, tol):
    """Round each delta to the nearest multiple of base; return (mults, outliers)."""
    mults, outliers = [], []
    for d in deltas_ns:
        n = round(d / base_ns)
        if n >= 1 and abs(d - n * base_ns) <= tol * base_ns:
            mults.append(n)
        else:
            outliers.append(d)
    return mults, outliers


def _hist(values):
    out = {}
    for v in values:
        out[v] = out.get(v, 0) + 1
    return dict(sorted(out.items()))


def _pattern_name(mults, grid_ms, content_ms):
    """Human name for a grid-multiplier histogram, e.g. 3:2 pulldown."""
    keys = sorted(mults)
    counts = [mults[k] for k in keys]
    if keys == [2, 3] and max(counts) / max(1, min(counts)) < 2 and 38 <= content_ms <= 45:
        return '3:2 pulldown (33.33/50.0ms alternating)'
    if keys == [1, 2] and counts[0] > 2 * counts[1] and 18 <= content_ms <= 22:
        return '2:3:3:3:3 (50p on 60Hz grid: 16.67x4 + 33.33x1)'
    return 'snapped to %.2fms grid, multipliers %s' % (grid_ms, mults)


def verdict(desired_deltas_ns, content_fps, reported_period_ns,
            grid_tol=GRID_TOL, content_tol=CONTENT_TOL):
    """Classify intent (col1) cadence for one capture.

    Priority:
      content_flat -- every delta ~= 1x content frame period (41.67/40.0/16.69ms
                      flat; the "good" outcome)
      grid_snap    -- deltas are integer multiples of the SF-REPORTED period but
                      not of the content period (33.33/50.0 = 2x/3x of 16.67ms;
                      the 3:2 outcome; also 4x/5x cases like 25p under =120)
      mixed        -- neither fits for >=FIT_FRACTION of deltas
    Reported-period multiples ARE also checked against content rate because on
    a truthful panel both fits coincide (41.71ms == 5x8.33ms); content_flat
    wins, which is the intended semantics: "player got a flat content-rate
    schedule" regardless of grid.
    """
    base_ns = 1e9 / content_fps
    if not desired_deltas_ns:
        return dict(verdict='insufficient', mults_content=None, mults_grid=None,
                    pattern=None, outliers_ns=[], fit_fraction=0.0)
    mc, oc = _fit_multiples(desired_deltas_ns, base_ns, content_tol)
    if not oc and all(m == 1 for m in mc):
        return dict(verdict='content_flat', mults_content={1: len(mc)}, mults_grid=None,
                    pattern='flat at %.3fms content period' % (base_ns / 1e6),
                    outliers_ns=[], fit_fraction=1.0)
    grid_ns = reported_period_ns if reported_period_ns else base_ns
    mg, og = _fit_multiples(desired_deltas_ns, grid_ns, grid_tol)
    fit = len(mg) / len(desired_deltas_ns)
    if fit >= FIT_FRACTION:
        mults_grid = _hist(mg)
        return dict(verdict='grid_snap', mults_content=_hist(mc) if mc else None,
                    mults_grid=mults_grid,
                    pattern=_pattern_name(mults_grid, grid_ns / 1e6, base_ns / 1e6),
                    outliers_ns=og, fit_fraction=fit)
    return dict(verdict='mixed', mults_content=_hist(mc) or None,
                mults_grid=_hist(mg) or None, pattern=None,
                outliers_ns=og, fit_fraction=fit)


def readiness_stats(presented):
    """col2-col1 offsets (schedule error / readiness proxy) and col3 degeneracy.

    Statistics only, never per-frame claims: col2 carries fence noise.
    """
    if not presented:
        return dict(n=0)
    offsets_ms = [(p['actual'] - p['desired']) / 1e6 for p in presented]
    return dict(
        n=len(presented),
        offset_ms_median=round(statistics.median(offsets_ms), 3),
        offset_ms_min=round(min(offsets_ms), 3),
        offset_ms_max=round(max(offsets_ms), 3),
    )


def freshness_drift(last_ns_a, last_ns_b, wall_s, tol=0.2):
    """Two-capture freshness check, pure CLOCK_MONOTONIC, no external clock.

    max(desired) of capture B minus that of capture A must advance by ~wall
    seconds between the captures. Never compare against `date` (wall clock) --
    SF timestamps are CLOCK_MONOTONIC and the domains do not mix.
    """
    expected = wall_s * 1e9
    advance = last_ns_b - last_ns_a
    ok = advance > 0 and abs(advance - expected) <= tol * expected
    return dict(fresh=ok, advance_ms=round(advance / 1e6, 1),
                expected_ms=round(expected / 1e6, 1))


def freshness_age(last_ns, now_monotonic_ns, max_age_s=3.0):
    """Age of the newest presented frame against a same-domain now.

    now_monotonic_ns must come from the CLOCK_MONOTONIC domain (e.g. the
    newest timestamp of a same-shell `dumpsys SurfaceFlinger --dispsync`
    read, the proven reference in audit_memc.py), never from wall time.
    """
    age = (now_monotonic_ns - last_ns) / 1e9
    return dict(age_s=round(age, 3), fresh=0 <= age <= max_age_s)


def summarize(label, capture_text, content_fps, now_monotonic_ns=None,
              max_age_s=3.0):
    """One evidence row: exact JSON-serializable columns for result-style logs."""
    parsed = parse_latency(capture_text)
    fr = frames(parsed)
    des = [p['desired'] for p in fr['presented']]
    deltas = [d['delta_ns'] for d in intervals(fr['presented'], 'desired')
              if not d['bridge']]
    bridged = [d for d in intervals(fr['presented'], 'desired') if d['bridge']]
    v = verdict(des and deltas or [], content_fps, parsed['period_ns'])
    last = max(des) if des else None
    age = freshness_age(last, now_monotonic_ns, max_age_s) \
        if last is not None and now_monotonic_ns is not None else None
    return dict(
        label=label,
        content_fps=content_fps,
        reported_period_ns=parsed['period_ns'],
        reported_period_ms=round(parsed['period_ns'] / 1e6, 3),
        n_rows=parsed['counts']['rows'],
        n_zero_rows=parsed['counts']['zero_rows'],
        n_pending=parsed['counts']['pending_rows'],
        n_presented=parsed['counts']['presented_rows'],
        n_bridged_deltas=len(bridged),
        n_ready_equals_desired=parsed['counts']['ready_equals_desired'],
        interval_ms_hist={('%g' % (d / 1e6)): n for d, n in
                          sorted(_hist(deltas).items())},
        verdict=v['verdict'],
        pattern=v['pattern'],
        mults_content=v['mults_content'],
        mults_grid=v['mults_grid'],
        fit_fraction=round(v['fit_fraction'], 3),
        readiness=readiness_stats(fr['presented']),
        last_desired_ns=last,
        freshness=age,
        fresh=(age['fresh'] if age else None),
    )


def pts_deltas_ms(pts_ns):
    """Consecutive deltas of the player/bridge PTS series (ns as read).

    Source: metadata_readback.py window['pts'] (uint64 at +0x140), captured
    twice by the parent. Validity domain identical to SF columns: 0 or
    SENTINEL entries are dropped; see intervals() for the bridge rule.
    """
    pts = [p for p in pts_ns if _valid(p)]
    return [dict(delta_ms=(b - a) / 1e6, bridge=False)
            for a, b in zip(pts, pts[1:])]


def pts_verdict(deltas_ms, content_fps, tol=CONTENT_TOL):
    """Decode-cadence check on PTS: 1x flat vs n-frame repeats vs gaps.

    Unlike SF col1, PTS is the pre-scheduler intent: flat 1x PTS with a 3:2
    col1 pattern isolates the snap to the SF/vsync layer; repeated PTS points
    at the demux/decoder instead.
    """
    base_ms = 1e3 / content_fps
    mults, outliers = _fit_multiples([d * 1e6 for d in deltas_ms], base_ms * 1e6, tol)
    hist = _hist(mults)
    if not deltas_ms:
        return dict(verdict='insufficient', mults=None)
    if not outliers and all(m == 1 for m in mults):
        return dict(verdict='pts_flat_1x', mults=hist)
    if outliers or len(hist) > 1:
        return dict(verdict='pts_mixed', mults=hist, outliers_ms=[v / 1e6 for v in outliers])
    return dict(verdict='pts_repeat_%dx' % max(hist), mults=hist)


def main(argv=None):
    import argparse
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument('captures', nargs='+', help='saved --latency text files')
    ap.add_argument('--fps', type=float, required=True,
                    help='content frame rate of the clip (23.976/24/25/59.94)')
    ap.add_argument('--json', action='store_true', help='one JSON row per capture')
    args = ap.parse_args(argv)
    rows = []
    for path in args.captures:
        with open(path) as f:
            rows.append(summarize(path, f.read(), args.fps))
    if args.json:
        print(json.dumps(rows, indent=2))
    else:
        for r in rows:
            print('%s: %s | %s | hist=%s' % (r['label'], r['verdict'],
                                             r['pattern'], r['interval_ms_hist']))


if __name__ == '__main__':
    main()
