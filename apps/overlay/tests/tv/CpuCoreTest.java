import alita.overlay.CollectorMath;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SortedMap;

/** Per-core /proc/stat parsing and delta rules: one read, id from row suffix,
 * warmup/reset/missing/offline/reappear as N/A, no counters mixed across cores. */
public final class CpuCoreTest {
    static int checks=0;
    static void yes(boolean value,String what){if(!value)throw new AssertionError(what);checks++;}
    static void near(double value,double expected,String what){yes(Math.abs(value-expected)<1e-9,what+" ("+value+" != "+expected+")");}
    public static void main(String[] args){
        // One read carries the aggregate and every core; per-core guest/idle semantics match the aggregate.
        String t1="cpu  40 10 30 380 40 10 10 0 9 9\n"
                 +"cpu0 10 2 8 80 10 2 2 0 3 3\n"
                 +"cpu1 10 2 7 100 10 2 2 0 3 3\n"
                 +"cpu2 10 2 8 100 10 3 3 0 3 3\n"
                 +"cpu3 10 4 7 100 10 3 3 0 3 3\n"
                 +"intr 12345\nctxt 678\n";
        CollectorMath.CpuSnapshot s1=CollectorMath.cpuSnapshot(t1);
        yes(s1.aggregate!=null&&s1.aggregate[0]==520&&s1.aggregate[1]==100,"aggregate parsed from the same read");
        yes(s1.cores.size()==4,"four cores");
        yes(s1.cores.get(0)[0]==114&&s1.cores.get(0)[1]==24,"cpu0 guest excluded, idle+iowait excluded");
        yes(s1.cores.get(3)[0]==137&&s1.cores.get(3)[1]==27,"cpu3 totals");
        yes(s1.cores.firstKey()==0&&s1.cores.lastKey()==3,"cores keyed by row suffix, ascending");

        // Line order must not matter: ids come from the suffix, never from position.
        CollectorMath.CpuSnapshot shuffled=CollectorMath.cpuSnapshot(
            "cpu3 10 4 7 100 10 3 3 0 3 3\nintr 1\ncpu1 10 2 7 100 10 2 2 0 3 3\ncpu0 10 2 8 80 10 2 2 0 3 3\ncpu2 10 2 8 100 10 3 3 0 3 3\n");
        yes(shuffled.cores.get(0)[1]==24&&shuffled.cores.get(3)[1]==27,"reordered rows keep counters with their own id");

        // Next sample: cpu2 offline (row gone). Only ids present in both get deltas.
        String t2="cpu  90 10 50 780 90 20 20 0 9 9\n"
                 +"cpu0 30 4 18 180 20 4 4 0 3 3\n"
                 +"cpu1 30 4 17 200 20 4 4 0 3 3\n"
                 +"cpu3 30 6 17 200 20 4 4 0 3 3\n";
        CollectorMath.CpuSnapshot s2=CollectorMath.cpuSnapshot(t2);
        SortedMap<Integer,Double> loads=CollectorMath.coreLoads(s1.cores,s2.cores);
        yes(loads.size()==3&&!loads.containsKey(2),"offline core omitted, no stale substitution");
        near(loads.get(0),3600.0/146,"cpu0 delta over one second");
        near(loads.get(1),3600.0/146,"cpu1 delta");
        near(loads.get(3),3400.0/144,"cpu3 delta");

        // Reappear with counters reset while offline: warmup because the baseline
        // was dropped; keeping the old baseline would also be N/A (negative delta).
        String t3="cpu  120 10 60 1180 100 30 30 0 9 9\n"
                 +"cpu0 50 6 28 280 30 6 6 0 3 3\n"
                 +"cpu1 50 6 27 300 30 6 6 0 3 3\n"
                 +"cpu2 5 1 3 40 5 1 1 0 0 0\n"
                 +"cpu3 50 8 27 300 30 6 6 0 3 3\n";
        CollectorMath.CpuSnapshot s3=CollectorMath.cpuSnapshot(t3);
        yes(CollectorMath.coreLoads(s2.cores,s3.cores).get(2)==null,"reappeared core with dropped baseline is N/A (warmup)");
        yes(CollectorMath.coreLoads(s1.cores,s3.cores).get(2)==null,"reset counters (negative delta) are N/A");
        // And the sample after reappear is valid again over one normal second.
        CollectorMath.CpuSnapshot s4=CollectorMath.cpuSnapshot("cpu2 15 2 6 90 10 2 2 0 0 0\n");
        // s3 cpu2 busy 11/total 56 -> s4 busy 27/total 127: dBusy 16, dTotal 71.
        near(CollectorMath.coreLoads(s3.cores,s4.cores).get(2),1600.0/71,"reappeared core yields a valid delta next sample");

        // Reset of a continuously present core: decrease -> N/A, then recovers.
        CollectorMath.CpuSnapshot r1=CollectorMath.cpuSnapshot("cpu0 100 0 0 50 0 0 0 0\n");
        CollectorMath.CpuSnapshot r2=CollectorMath.cpuSnapshot("cpu0 10 0 0 10 0 0 0 0\n");
        CollectorMath.CpuSnapshot r3=CollectorMath.cpuSnapshot("cpu0 30 10 10 60 10 10 10 0\n");
        yes(CollectorMath.coreLoads(r1.cores,r2.cores).get(0)==null,"counter reset is N/A");
        // r2 busy 10/total 20 -> r3 busy 70/total 140: dBusy 60, dTotal 120.
        near(CollectorMath.coreLoads(r2.cores,r3.cores).get(0),50.0,"core valid again after reset baseline");

        // Warmup: no baseline at all, and no baseline for this specific id.
        SortedMap<Integer,Double> warm=CollectorMath.coreLoads(null,s1.cores);
        yes(warm.size()==4&&warm.get(0)==null&&warm.get(3)==null,"warmup leaves every core N/A");
        Map<Integer,long[]> only0=new LinkedHashMap<Integer,long[]>();only0.put(0,new long[]{100,50});
        Map<Integer,long[]> only1=new LinkedHashMap<Integer,long[]>();only1.put(1,new long[]{200,150});
        SortedMap<Integer,Double> idSwap=CollectorMath.coreLoads(only0,only1);
        yes(idSwap.containsKey(0)==false&&idSwap.get(1)==null,"an id with no baseline never borrows another id's counters");

        // No mixing across cores even when insertion order and values would tempt it.
        Map<Integer,long[]> mixedBefore=new LinkedHashMap<Integer,long[]>();
        mixedBefore.put(0,new long[]{100,50});mixedBefore.put(1,new long[]{300,150});
        Map<Integer,long[]> mixedAfter=new LinkedHashMap<Integer,long[]>();
        mixedAfter.put(1,new long[]{350,200});mixedAfter.put(0,new long[]{200,150});
        SortedMap<Integer,Double> mixed=CollectorMath.coreLoads(mixedBefore,mixedAfter);
        yes(mixed.firstKey()==0&&mixed.lastKey()==1,"result keyed ascending regardless of insertion order");
        near(mixed.get(0),100.0,"cpu0 keeps its own counters");
        near(mixed.get(1),100.0,"cpu1 keeps its own counters");

        // Malformed or hostile rows degrade to N/A for that core only.
        CollectorMath.CpuSnapshot bad=CollectorMath.cpuSnapshot(
            "cpu  1 1 1 1 1 1 1 1\ncpu0 5 5 5\ncpu1 -1 2 3 4\ncpu2 5 5 5 5 5\ncpuX 1 1 1 1\ncpu 9 9 9 9\n");
        yes(bad.aggregate!=null&&bad.aggregate[0]==8&&bad.aggregate[1]==6,"aggregate ignores malformed core rows");
        yes(bad.cores.size()==1&&bad.cores.containsKey(2)&&bad.cores.get(2)[0]==25&&bad.cores.get(2)[1]==15,"short/negative rows skipped, valid row kept");
        CollectorMath.CpuSnapshot noAggregate=CollectorMath.cpuSnapshot("cpu0 10 10 10 10 10 10 10 10\n");
        yes(noAggregate.aggregate==null,"absent aggregate row is null, not fabricated");
        yes(noAggregate.cores.size()==1&&noAggregate.cores.get(0)[0]==80&&noAggregate.cores.get(0)[1]==60,"cores still parsed when aggregate row is absent");
        yes(CollectorMath.cpuSnapshot("").cores.isEmpty()&&CollectorMath.cpuSnapshot("").aggregate==null,"empty /proc/stat read is all N/A");

        System.out.println(checks+" per-core /proc/stat parse and delta checks passed");
    }
}
