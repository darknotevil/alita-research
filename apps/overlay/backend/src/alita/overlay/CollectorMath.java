package alita.overlay;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.regex.*;

/** Pure parsers: readouts are never substituted for another timing domain. */
public final class CollectorMath {
    private CollectorMath() {}
    private static boolean whitespace(char c) {
        return c==' ' || c=='\t' || c=='\r' || c=='\n' || c=='\f';
    }
    /** The sixth column is a pathname and may contain spaces. No regex per maps row. */
    public static String[] mapsParts(String line) {
        int length=line.length(),at=0;
        String[] parts=new String[6];
        for(int column=0;column<5;column++){
            while(at<length&&whitespace(line.charAt(at)))at++;
            int start=at;
            while(at<length&&!whitespace(line.charAt(at)))at++;
            if(start==at)throw new IllegalArgumentException("short maps row");
            parts[column]=line.substring(start,at);
        }
        while(at<length&&whitespace(line.charAt(at)))at++;
        if(at==length){String[] anonymous=new String[5];System.arraycopy(parts,0,anonymous,0,5);return anonymous;}
        while(length>at&&whitespace(line.charAt(length-1)))length--;
        parts[5]=line.substring(at,length);
        return parts;
    }
    public static long[] cpu(String text) {
        Matcher m=Pattern.compile("(?m)^cpu +(.+)$").matcher(text);
        if(!m.find())throw new IllegalArgumentException("aggregate CPU row absent");
        return busyTotal(m.group(1));
    }
    /** Aggregate and per-core busy/total pairs from one /proc/stat read. */
    public static final class CpuSnapshot {
        /** "cpu" row as {total,busy}; null when the row is absent or malformed. */
        public final long[] aggregate;
        /** cpuN -> {total,busy}, ascending id; only well-formed rows. */
        public final SortedMap<Integer,long[]> cores;
        CpuSnapshot(long[] aggregate,SortedMap<Integer,long[]> cores){this.aggregate=aggregate;this.cores=cores;}
    }
    /** One /proc/stat read serves the aggregate and every core. Core identity is
     * the row-suffix number, never the line order, so rows cannot swap counters. */
    public static CpuSnapshot cpuSnapshot(String text) {
        long[] aggregate=null;
        Matcher aggregateRow=Pattern.compile("(?m)^cpu +(.+)$").matcher(text);
        if(aggregateRow.find()){
            try{aggregate=busyTotal(aggregateRow.group(1));}catch(RuntimeException ignored){}
        }
        SortedMap<Integer,long[]> cores=new TreeMap<>();
        Matcher coreRow=Pattern.compile("(?m)^cpu([0-9]+) +(.+)$").matcher(text);
        while(coreRow.find()){
            try{cores.put(Integer.valueOf(Integer.parseInt(coreRow.group(1))),busyTotal(coreRow.group(2)));}
            catch(RuntimeException ignored){} // short or negative row: that core stays N/A, others unaffected
        }
        return new CpuSnapshot(aggregate,cores);
    }
    /** {total,busy} of one CPU counter row. guest/guest_nice are already
     * contained in user/nice; first eight columns only; idle includes iowait. */
    private static long[] busyTotal(String counters) {
        String[] parts=counters.trim().split(" +");
        if(parts.length<4)throw new IllegalArgumentException("short CPU row");
        long total=0,idle=0;
        for(int i=0;i<Math.min(parts.length,8);i++){
            long n=Long.parseLong(parts[i]);if(n<0)throw new IllegalArgumentException("negative counter");
            total+=n;if(i==3||i==4)idle+=n;
        }
        return new long[]{total,total-idle};
    }
    /** Per-core busy percent keyed by core id, ascending. null means N/A: warmup
     * (no baseline for this id), counter reset, or impossible delta. A core
     * absent from `before` never inherits counters from another id or an older
     * sample, so offline/reappear and resets cannot mix counter periods. */
    public static SortedMap<Integer,Double> coreLoads(Map<Integer,long[]> before,Map<Integer,long[]> after) {
        SortedMap<Integer,Double> out=new TreeMap<>();
        if(after!=null)for(Map.Entry<Integer,long[]> e:after.entrySet()){
            long[] previous=before==null?null:before.get(e.getKey());
            out.put(e.getKey(),cpuDelta(previous,e.getValue()));
        }
        return out;
    }
    public static Double cpuDelta(long[] before,long[] after) {
        if(before==null)return null;
        long total=after[0]-before[0],busy=after[1]-before[1];
        if(total<=0||busy<0||busy>total)return null;
        return 100.0*busy/total;
    }
    public static Long value(String text,String pattern) {
        Matcher m=Pattern.compile(pattern,Pattern.MULTILINE).matcher(text);
        return m.find()?Long.parseLong(m.group(1)):null;
    }
    public static Long mem(String text,String name) {
        return value(text,"^"+Pattern.quote(name)+": +([0-9]+) kB$");
    }
    /** /proc/mstar_dvfs/voltage SAR ADC rows: "Det_3_avg:1133:" (mV).
     *  Returns per-CPU averages in ascending CPU order; min/max rows and any
     *  malformed line are ignored; null when no complete avg row exists. */
    public static int[] voltages(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("Det_([0-9]+)_avg:([0-9]+):").matcher(text);
        java.util.SortedMap<Integer,Integer> byId = new java.util.TreeMap<>();
        while (m.find()) {
            try { byId.put(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))); }
            catch (NumberFormatException ignored) {}
        }
        if (byId.isEmpty()) return null;
        int[] out = new int[byId.size()]; int i = 0;
        for (Integer v : byId.values()) out[i++] = v;
        return out;
    }
    public static Long interval(String text,String domain) {
        return value(text,"^"+domain+" +IRQ +Interval Time +Total Cur: +([0-9]+) ms$");
    }
    /** Buffer submission/presentation timing, not final-FRC frame identity. */
    public static final class CadenceReading {
        public final double[] requestedMs,presentMs;
        public final int requestedCount,presentCount;
        public final long newestPresentNs;
        public final String error;
        CadenceReading(double[] requested,double[] present,int rc,int pc,long newest,String error){
            requestedMs=requested;presentMs=present;requestedCount=rc;presentCount=pc;newestPresentNs=newest;this.error=error;
        }
        public boolean valid(){return error==null;}
    }
    private static CadenceReading noCadence(String why){return new CadenceReading(new double[0],new double[0],0,0,0,why);}
    private static double[] deltas(TreeSet<Long> points){
        ArrayList<Double> out=new ArrayList<>();Long before=null;
        for(long point:points){
            if(before!=null){long d=point-before;if(d>0&&d<=1000000000L)out.add(d/1e6);}
            before=point;
        }
        double[] a=new double[out.size()];for(int i=0;i<a.length;i++)a[i]=out.get(i);return a;
    }
    /** One-ms histogram seeds; adjacent jitter bins are merged around the
     * strongest seed. Return up to three frequent interval groups, never
     * interpret those groups as measured panel repeats. */
    private static double[] modes(double[] values){
        boolean[] used=new boolean[values.length];ArrayList<Double> result=new ArrayList<>();
        for(int pass=0;pass<3;pass++){
            TreeMap<Long,Integer> bins=new TreeMap<>();
            for(int i=0;i<values.length;i++)if(!used[i]){
                long bin=Math.round(values[i]);bins.put(bin,bins.containsKey(bin)?bins.get(bin)+1:1);
            }
            long best=0;int most=0;
            for(Map.Entry<Long,Integer> e:bins.entrySet())if(e.getValue()>most){best=e.getKey();most=e.getValue();}
            if(most==0)break;
            ArrayList<Double> group=new ArrayList<>();
            for(int i=0;i<values.length;i++)if(!used[i]&&Math.abs(values[i]-best)<=2.0){used[i]=true;group.add(values[i]);}
            if(group.size()<Math.max(2,(values.length+9)/10))break;
            java.util.Collections.sort(group);int n=group.size();
            result.add(n%2==1?group.get(n/2):(group.get(n/2-1)+group.get(n/2))/2);
        }
        double[] out=new double[result.size()];for(int i=0;i<out.length;i++)out[i]=result.get(i);Arrays.sort(out);return out;
    }
    /** Parse Android FrameTracker's desired / actual / ready columns. Clock is
     * MONOTONIC (System.nanoTime), never elapsedRealtime across deep sleep. */
    public static CadenceReading cadence(String latency,long nowNs){
        if(latency==null||nowNs<=0)return noCadence("latency or clock unavailable");
        TreeSet<Long> requested=new TreeSet<>(),present=new TreeSet<>();HashSet<String> rows=new HashSet<>();
        for(String line:latency.split("\n")){
            String s=line.trim();if(s.isEmpty())continue;String[] p=s.split("\\s+");if(p.length!=3)continue;
            try{
                long want=Long.parseLong(p[0]),shown=Long.parseLong(p[1]),ready=Long.parseLong(p[2]);
                if(want<=0||shown<=0||ready<=0||want==Long.MAX_VALUE||shown==Long.MAX_VALUE||ready==Long.MAX_VALUE)continue;
                if(shown>nowNs||shown<nowNs-5000000000L||want>nowNs||want<nowNs-5000000000L)continue;
                if(!rows.add(want+":"+shown+":"+ready))continue;
                requested.add(want);present.add(shown);
            }catch(NumberFormatException ignored){}
        }
        if(rows.size()<8||present.isEmpty())return noCadence("fewer than eight fresh completed frames");
        long newest=present.last();if(nowNs-newest>2000000000L)return noCadence("latest present older than two seconds");
        double[] req=deltas(requested),pres=deltas(present);
        if(req.length<7||pres.length<7)return noCadence("insufficient distinct frame intervals");
        double[] rm=modes(req),pm=modes(pres);
        if(rm.length==0||pm.length==0)return noCadence("no dominant intervals");
        return new CadenceReading(rm,pm,req.length,pres.length,newest,null);
    }
    /** One `dumpsys SurfaceFlinger --dispsync` freshness verdict. hz is non-null
     * only when mPeriod is positive and the newest mResyncSamples timestamp is
     * 0..1 s behind the dump's own "current monotonic time". ageMs is that
     * difference, measured inside the dump (monotonic domain); the caller
     * anchors it to elapsedRealtime read right after the dump instead of
     * comparing the two clocks. Timestamps under mPresentFences are never
     * sampled: fences can stay fresh while the resync stream is stale, so the
     * section stops before mPresentFences. */
    public static final class DispSyncReading {
        public final Double hz;public final Long ageMs;public final String error;
        DispSyncReading(Double hz,Long ageMs,String error){this.hz=hz;this.ageMs=ageMs;this.error=error;}
        public boolean valid(){return error==null;}
    }
    public static DispSyncReading dispSync(String text) {
        if(text==null||text.isEmpty())return new DispSyncReading(null,null,"dispsync output empty");
        Long periodNs=value(text,"^mPeriod: +([0-9]+) ns");
        if(periodNs==null)return new DispSyncReading(null,null,"mPeriod absent");
        if(periodNs<=0)return new DispSyncReading(null,null,"nonpositive mPeriod");
        Matcher section=Pattern.compile("^mResyncSamples:",Pattern.MULTILINE).matcher(text);
        if(!section.find())return new DispSyncReading(null,null,"mResyncSamples section absent");
        Long lastResync=null;
        for(String line:text.substring(section.end()).split("\n",-1)){
            String trimmed=line.trim();
            if(trimmed.isEmpty())continue;
            if(!Character.isDigit(trimmed.charAt(0)))break; // mPresentFences/current monotonic time end the samples
            Matcher ts=Pattern.compile("^([0-9]+)").matcher(trimmed);
            if(ts.find())lastResync=Long.parseLong(ts.group(1));
        }
        if(lastResync==null)return new DispSyncReading(null,null,"no mResyncSamples timestamps");
        Long current=value(text,"^current monotonic time: +([0-9]+)");
        if(current==null)return new DispSyncReading(null,null,"current monotonic time absent");
        long ageNs=current-lastResync;
        if(ageNs<0)return new DispSyncReading(null,null,"resync sample in the future");
        long ageMs=Math.round(ageNs/1e6);
        if(ageNs>1000000000L)return new DispSyncReading(null,ageMs,"resync sample "+ageMs+" ms old");
        return new DispSyncReading(1e9/periodNs,ageMs,null);
    }
}
