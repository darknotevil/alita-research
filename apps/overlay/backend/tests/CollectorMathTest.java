import alita.overlay.CollectorMath;
import alita.overlay.DmsTextProbe;

public final class CollectorMathTest {
    static void yes(boolean value,String what){if(!value)throw new AssertionError(what);}
    static String cadenceFixture(boolean pulldown,int n){
        StringBuilder s=new StringBuilder("16666666\n");long t=9000000000L;
        for(int i=0;i<n;i++){
            long shown=t+2000000L+(i%3-1)*100000L;
            s.append(t).append('\t').append(shown).append('\t').append(t).append('\n');
            t+=pulldown?(i%2==0?33333333L:50000000L):41666667L;
        }
        return s.toString();
    }
    public static void main(String[] args){
        long[] a=CollectorMath.cpu("cpu  10 5 5 80 10 2 3 0 999 999\ncpu0 1\n");
        yes(a[0]==115&&a[1]==25,"guest excluded, iowait idle");
        long[] b=CollectorMath.cpu("cpu 20 5 10 90 10 2 3 0\n");
        yes(Math.abs(CollectorMath.cpuDelta(a,b)-60)<0.00001,"delta 15/25");
        yes(CollectorMath.cpuDelta(null,b)==null,"warmup unavailable");
        yes(CollectorMath.cpuDelta(b,a)==null,"reset unavailable");
        yes(CollectorMath.cpuDelta(b,b)==null,"zero interval unavailable");
        yes(CollectorMath.interval("OP  IRQ  Interval Time  Total Cur: 8 ms\n","OP")==8,"OP parse");
        yes(CollectorMath.interval("OP1 IRQ  Interval Time  Total Cur: 42 ms\n","OP")==null,"OP1 not OP");
        yes(CollectorMath.mem("MemTotal: 3613344 kB\nMemAvailable: 2516760 kB\n","MemAvailable")==2516760,"available parse");
        yes(CollectorMath.mem("MemTotal: 3613344 kB\n","MemAvailable")==null,"absent unavailable");
        int[] volts=CollectorMath.voltages("Det_0_avg:1133:\nDet_0_min:1124:\nDet_0_max:1150:\nDet_1_avg:1083:\n");
        yes(volts!=null&&volts.length==2&&volts[0]==1133&&volts[1]==1083,"voltage avg rows parsed in CPU order, min/max ignored");
        yes(CollectorMath.voltages("Det_0_avg:1133\n")==null,"missing colon terminator is ignored");
        yes(CollectorMath.voltages("")==null,"empty voltage text unavailable");
        yes(CollectorMath.voltages(null)==null,"null voltage text unavailable");
        String[] maps=CollectorMath.mapsParts("f1230000-f1240000 r-xp 00000000 fe:00 42 /vendor/lib/libvsyncbridge.so");
        yes(maps.length==6&&maps[1].equals("r-xp")&&maps[5].equals("/vendor/lib/libvsyncbridge.so"),"maps whitespace split");
        String[] anonymous=CollectorMath.mapsParts("  f1230000-f1240000\trw-p\t00000000 00:00 0   ");
        yes(anonymous.length==5&&anonymous[4].equals("0"),"anonymous maps five columns");
        String[] spaced=CollectorMath.mapsParts("f1230000-f1240000 r--p 00000000 fe:00 42 /data/path with spaces (deleted)");
        yes(spaced[5].equals("/data/path with spaces (deleted)"),"pathname spaces retained");
        boolean rejected=false;try{CollectorMath.mapsParts("f1230000-f1240000 rw-p 0");}catch(IllegalArgumentException e){rejected=true;}
        yes(rejected,"short maps rejected");
        DmsTextProbe empty=new DmsTextProbe();final int[] calls={0};
        empty.poll(1000,()->{calls[0]++;return "  ";});
        empty.poll(5000,()->{calls[0]++;return "must not run";});
        yes(calls[0]==1&&empty.suspended()&&empty.readCount()==1,"empty vendor endpoint probed only once");
        yes(empty.sampledAt()==1000&&empty.error().contains("suspended"),"empty probe original timestamp and honest error retained");
        DmsTextProbe populated=new DmsTextProbe();
        populated.poll(1000,()->"InputFrmRate frame rate : 24000");
        populated.poll(1999,()->"must not run");
        yes(populated.readCount()==1&&populated.sampledAt()==1000,"cached nonempty timestamp retained");
        populated.poll(3000,()->"InputFrmRate frame rate : 25000");
        yes(populated.readCount()==2&&populated.text().contains("25000")&&populated.sampledAt()==3000,"nonempty rechecked after two seconds");
        DmsTextProbe failed=new DmsTextProbe();failed.poll(10,()->{throw new java.io.IOException("test");});
        failed.poll(10000,()->"must not run");
        yes(failed.suspended()&&failed.readCount()==1&&failed.error().contains("failed"),"failed probe not retried indefinitely");
        // dumpsys SurfaceFlinger --dispsync freshness: only mResyncSamples timestamps age-check.
        CollectorMath.DispSyncReading fresh=CollectorMath.dispSync(
            "present fences are used\nmPeriod: 8337270 ns (119.943 fps; skipCount=0)\nmPhase: -13900 ns\nmNumResyncSamples: 15 (max 32)\nmResyncSamples:\n"
            +"  2272246567870\n  2272254900620 (+8332750)\n  2272269000000\nmPresentFences [8]:\n  2272659000000  (100.0 ms ago)\ncurrent monotonic time: 2272669000000\n");
        yes(fresh.valid()&&Math.abs(fresh.hz-119.943)<0.01,"fresh dispsync yields mPeriod frequency");
        yes(fresh.ageMs==400,"age from last mResyncSamples timestamp, not the fresher present fence");
        CollectorMath.DispSyncReading nofences=CollectorMath.dispSync(
            "mPresentFences are not being collected\nmPeriod: 16666666 ns\nmResyncSamples:\n  5000000000000\n  5000050000000\ncurrent monotonic time: 5000060000000\n");
        yes(nofences.valid()&&nofences.ageMs==10&&Math.abs(nofences.hz-60.0)<0.001,"section ends at the first non-sample line");
        CollectorMath.DispSyncReading stale=CollectorMath.dispSync(
            "present fences are used\nmPeriod: 8337270 ns (119.943 fps)\nmResyncSamples:\n  2272246567870\n  2272363275703\nmPresentFences [8]:\n  2272363275703  (13609.053 ms ago)\ncurrent monotonic time: 2342189783686\n");
        yes(!stale.valid()&&stale.hz==null&&stale.ageMs==69827&&stale.error.contains("old"),"stale resync stream is N/A with honest age");
        CollectorMath.DispSyncReading contaminated=CollectorMath.dispSync(
            "present fences are used\nmPeriod: 8337270 ns (119.943 fps)\nmResyncSamples:\n  2252669000000\nmPresentFences [8]:\n  2272569000000  (100.0 ms ago)\ncurrent monotonic time: 2272669000000\n");
        yes(!contaminated.valid()&&contaminated.ageMs==20000,"fresh mPresentFences timestamps never validate stale mResyncSamples");
        CollectorMath.DispSyncReading future=CollectorMath.dispSync(
            "mPeriod: 8337270 ns\nmResyncSamples:\n  5000000000000\ncurrent monotonic time: 4999999999000\n");
        yes(!future.valid()&&future.hz==null&&future.error.contains("future"),"future resync timestamp is N/A");
        yes(CollectorMath.dispSync("mPeriod: 8337270 ns\nmResyncSamples:\n  1000000000\ncurrent monotonic time: 2000000000\n").valid(),"exactly one second old is still fresh");
        yes(!CollectorMath.dispSync("mPeriod: 8337270 ns\nmResyncSamples:\n  1000000000\ncurrent monotonic time: 2000000001\n").valid(),"beyond one second is stale");
        yes(!CollectorMath.dispSync("current monotonic time: 100\n").valid(),"mPeriod absent is N/A");
        yes(!CollectorMath.dispSync("mPeriod: 8337270 ns\ncurrent monotonic time: 100\n").valid(),"mResyncSamples section absent is N/A");
        yes(!CollectorMath.dispSync("mPeriod: 8337270 ns\nmResyncSamples:\nmPresentFences [8]:\ncurrent monotonic time: 100\n").valid(),"empty resync section is N/A");
        yes(!CollectorMath.dispSync("mPeriod: 8337270 ns\nmResyncSamples:\n  100\n").valid(),"current monotonic time absent is N/A");
        yes(!CollectorMath.dispSync("mPeriod: 0 ns\nmResyncSamples:\n  100\ncurrent monotonic time: 150\n").valid(),"nonpositive mPeriod is N/A");
        yes(!CollectorMath.dispSync(null).valid(),"null dump is N/A");
        String alternating=cadenceFixture(true,12),uniform=cadenceFixture(false,12);
        CollectorMath.CadenceReading c=CollectorMath.cadence(alternating,10000000000L);
        yes(c.valid()&&c.requestedCount==11&&c.presentCount==11,"12 unique completed frames produce 11 intervals");
        yes(c.requestedMs.length==2&&Math.abs(c.requestedMs[0]-100.0/3)<0.01&&Math.abs(c.requestedMs[1]-50)<0.01,"24-to-60 pulldown remains visible as 33/50ms");
        yes(c.presentMs.length==2&&Math.abs(c.presentMs[0]-100.0/3)<0.5&&Math.abs(c.presentMs[1]-50)<0.5,"present jitter retains two separated interval groups");
        CollectorMath.CadenceReading flat=CollectorMath.cadence(uniform,10000000000L);
        yes(flat.valid()&&flat.requestedMs.length==1&&Math.abs(flat.requestedMs[0]-1000.0/24)<0.01,"120Hz scheduling yields a single 41.667ms request group");
        yes(flat.presentMs.length==1,"small fence jitter does not manufacture another cadence");
        yes(CollectorMath.cadence(uniform+uniform,10000000000L).requestedCount==11,"repeated snapshots are deduplicated");
        yes(!CollectorMath.cadence(uniform,12500000000L).valid(),"still buffered but latest present over two seconds old is unavailable");
        yes(!CollectorMath.cadence(uniform,8000000000L).valid(),"future present timestamps cannot validate a layer");
        yes(!CollectorMath.cadence(cadenceFixture(false,7),10000000000L).valid(),"fewer than eight completed frames unavailable");
        yes(!CollectorMath.cadence("16666666\n0 0 0\n9223372036854775807 9223372036854775807 9223372036854775807\n",10000000000L).valid(),"empty/sentinel history unavailable");
        yes(CollectorMath.cadence(uniform+"0 0 0\n9223372036854775807 9223372036854775807 1\nbad 1 1\n99999999999999999999999 1 1\n",10000000000L).requestedCount==11,"sentinels and malformed lines cannot create frames");
        yes(!CollectorMath.cadence(null,10000000000L).valid(),"missing frame history unavailable");
        System.out.println("44 collector parser/counter/probe checks passed");
    }
}
