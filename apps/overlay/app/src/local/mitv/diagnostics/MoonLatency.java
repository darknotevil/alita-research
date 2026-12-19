package local.mitv.diagnostics;

import java.util.Locale;

/** One Moonlight Debug latency broadcast, sanitized before it reaches the HUD or
 *  the log. The sender is an external, untrusted app that posts the
 *  MOON_LATENCY action once per second, addressed to this package, with long
 *  extras measured on PTS-matched frames: medians of the software decode
 *  pipeline in integer microseconds — dec (submit→dequeue), hand
 *  (dequeue→release), post (release→render), ready (dequeue→render), total
 *  (submit→render) and the total p95 — plus the measurement instant in
 *  elapsedRealtime milliseconds and the frame count behind the medians.
 *
 *  Display data only: nothing here feeds behavior, every value is range-checked,
 *  and a sample that is malformed or out of range is dropped whole. Both sides
 *  read the same monotonic elapsedRealtime, so an instant ahead of the receiver
 *  is bogus outright and an instant older than TTL_MS is stale. Freshness is
 *  counted from the measurement instant t, not from reception: three seconds
 *  without a new broadcast (HDMI input, sender gone) remove the display line.
 *
 *  No android.* or org.json import, so the parser and formatters run in the
 *  host tests. */
final class MoonLatency {
    /** Action of the once-per-second broadcast; the sender sets the package. */
    static final String ACTION="local.mitv.diagnostics.MOON_LATENCY";
    /** Display lifetime counted from the measurement instant t: one broadcast per
     *  second keeps the line, three seconds of silence remove it. */
    static final long TTL_MS=3000;
    /** Sanity ceiling for one median or the p95 (60 s in µs), and for the count. */
    static final long MAX_TIME_US=60000000L;
    static final long MAX_N=10000000L;
    /** TvDiag sample keys carry their units: the broadcast is µs plus one ms instant. */
    static final String KEY_T="moon_t_ms";
    static final String KEY_N="moon_n";
    static final String KEY_DEC="moon_dec_us";
    static final String KEY_HAND="moon_hand_us";
    static final String KEY_POST="moon_post_us";
    static final String KEY_READY="moon_ready_us";
    static final String KEY_TOTAL="moon_total_us";
    static final String KEY_P95="moon_p95_us";

    final long t;      // sender elapsedRealtime at the measurement, ms
    final long n;      // PTS-matched frames behind the medians, > 0
    final long dec;    // median submit→dequeue, µs
    final long hand;   // median dequeue→release, µs
    final long post;   // median release→render, µs
    final long ready;  // median dequeue→render, µs
    final long total;  // median submit→render, µs
    final long p95;    // total p95, µs
    /** Receiver elapsedRealtime at onReceive, for delivery-staleness checks only. */
    final long receivedElapsed;
    private MoonLatency(long t,long n,long dec,long hand,long post,long ready,long total,long p95,long receivedElapsed){
        this.t=t;this.n=n;this.dec=dec;this.hand=hand;this.post=post;this.ready=ready;this.total=total;this.p95=p95;
        this.receivedElapsed=receivedElapsed;
    }

    /** Accepts one broadcast: every extra must be a long, every value sane, the
     *  count positive, and the instant neither in the future nor delivered after
     *  its display TTL has already passed. Anything else returns null; the
     *  previous good sample stays until its own expiry. */
    static MoonLatency parse(Long t,Long n,Long dec,Long hand,Long post,Long ready,Long total,Long p95,long receivedElapsed){
        if(t==null||n==null||dec==null||hand==null||post==null||ready==null||total==null||p95==null)return null;
        if(t.longValue()<=0||n.longValue()<=0||n.longValue()>MAX_N)return null;
        // One device clock: ahead of the receiver is bogus, older than the TTL is stale.
        if(t.longValue()>receivedElapsed||receivedElapsed-t.longValue()>TTL_MS)return null;
        if(!(sane(dec)&&sane(hand)&&sane(post)&&sane(ready)&&sane(total)&&sane(p95)))return null;
        return new MoonLatency(t.longValue(),n.longValue(),dec.longValue(),hand.longValue(),post.longValue(),
            ready.longValue(),total.longValue(),p95.longValue(),receivedElapsed);
    }
    private static boolean sane(Long us){return us.longValue()>=0&&us.longValue()<=MAX_TIME_US;}

    /** True until TTL_MS after the measurement instant t; the render tick uses
     *  this to drop the line, so silence for 3 s removes it from the HUD. */
    boolean fresh(long now){
        long age=now-t;
        return age>=0&&age<=TTL_MS;
    }

    /** Compact HUD rows: the short software-metric label with ready→render,
     *  then the total on the following line; each line carries its мс units. */
    String compact(){
        return "ML ПО  готов→рендер "+ms(ready)+" мс\nвсего "+ms(total)+" мс";
    }
    /** Full view: the same two figures, всего moved onto the following line with
     *  мс on each, then the p95 breakdown, frame count and the stage medians. */
    String full(){
        return "Moonlight (программный замер): готов→рендер "+ms(ready)+" мс\n"+
            " всего "+ms(total)+" мс\n"+
            " p95 "+ms(p95)+" ms · кадров "+n+" · декод "+ms(dec)+" · выдача "+ms(hand)+" · вывод "+ms(post)+" ms";
    }
    /** µs to one-decimal ms for display. */
    static String ms(long us){return String.format(Locale.US,"%.1f",us/1000.0);}
}
