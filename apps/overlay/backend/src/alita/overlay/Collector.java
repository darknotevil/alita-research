package alita.overlay;

import android.os.Process;
import android.os.Debug;
import android.os.SystemClock;
import org.json.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/** Read-only M7642 collector. Diagnostic XC PERF ownership belongs to collector.sh. */
public final class Collector {
    private static volatile boolean stop;
    private static volatile long lastPing=SystemClock.elapsedRealtime(),lastProgress=lastPing;
    private static final String XC="/sys/kernel/debug/xc/xc_performance";
    private static long[] previousCpu;
    private static Map<Integer,long[]> previousCores;
    private static GameModeMonitor gameMonitor;
    private static GpuMonitor gpuMonitor;
    private static String gpuProbe;
    private static final GpuMonitor.JobTimes jobTimes=new GpuMonitor.JobTimes();
    private static final DmsTextProbe dmsProbe=new DmsTextProbe();
    private static long cadenceAttempt=-1;
    private static long cadenceBridgeRate=-1;
    private static JSONObject cadenceCached;
    private static Object config;private static Method configGet;
    private static String configFailure;
    private static String bridgeIdentity;private static long previousPts=-1;
    // Exact 16-byte identity guard reused from metadata_readback.py. Source:
    // libvsyncbridge.so SHA256 b5b67e9096f3441752bceba8ee064b3949bc9237ef1beb0b9b0bd054655c9fb0.
    private static final byte[] BRIDGE_GUARD=hex("2de9f041adf56c7d0446c4480e46002e");
    private static long priorCostWall=-1,priorCostProcess=-1;
    /** Profiling distinguishes collector work, blocking, and vendor background threads. */
    private static final class Costs {
        final long startWall=SystemClock.elapsedRealtimeNanos();
        final long startThread=Debug.threadCpuTimeNanos();
        final long startProcess=Process.getElapsedCpuTime();
        long markWall=startWall,markThread=startThread,markProcess=startProcess;
        final JSONObject stages=new JSONObject();
        void mark(String name)throws JSONException{
            long wall=SystemClock.elapsedRealtimeNanos(),thread=Debug.threadCpuTimeNanos(),process=Process.getElapsedCpuTime();
            JSONObject row=new JSONObject();
            row.put("wall_ms",Math.max(0,wall-markWall)/1e6);
            row.put("thread_cpu_ms",Math.max(0,thread-markThread)/1e6);
            row.put("process_cpu_ms",Math.max(0,process-markProcess));
            stages.put(name,row);markWall=wall;markThread=thread;markProcess=process;
        }
        JSONObject finish()throws JSONException{
            long wall=SystemClock.elapsedRealtimeNanos(),thread=Debug.threadCpuTimeNanos(),process=Process.getElapsedCpuTime();
            JSONObject out=new JSONObject();out.put("stages",stages);
            out.put("collect_wall_ms",Math.max(0,wall-startWall)/1e6);
            out.put("collect_thread_cpu_ms",Math.max(0,thread-startThread)/1e6);
            out.put("collect_process_cpu_ms",Math.max(0,process-startProcess));
            if(priorCostWall>=0 && wall>priorCostWall){
                double interval=(wall-priorCostWall)/1e6;
                long cpu=Math.max(0,process-priorCostProcess);
                out.put("interval_wall_ms",interval);out.put("interval_process_cpu_ms",cpu);
                out.put("process_cpu_pct_one_core",100.0*cpu/interval);
            }else out.put("process_cpu_pct_one_core",JSONObject.NULL);
            priorCostWall=wall;priorCostProcess=process;
            out.put("scope","collector PID only; process includes vendor background threads, excludes command child CPU; percentage is of one core");
            return out;
        }
    }
    private static String read(String path)throws IOException{
        try(InputStream in=new FileInputStream(path);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>262144)throw new IOException("read limit");out.write(b,0,n);}return out.toString("UTF-8");
        }
    }
    /** mstar_dvfs proc files have a single-reader guard shared with the vendor DVFS
     *  daemon; a brief collision surfaces as EACCES, so a short retry loop is applied
     *  to nodes the daemon also polls. Read-only; no state is changed. */
    private static String readRetry(String path)throws IOException,InterruptedException{
        IOException last=null;
        for(int attempt=0;attempt<5;attempt++){
            try{return read(path);}catch(IOException e){last=e;SystemClock.sleep(60);}
        }
        throw last;
    }
    private static String command(String...args)throws Exception{
        java.lang.Process p=new ProcessBuilder(args).redirectErrorStream(true).start();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        Thread reader=new Thread(()->{try(InputStream in=p.getInputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){synchronized(out){if(out.size()<262144)out.write(b,0,n);}}}catch(IOException ignored){}},"command-reader");
        reader.setDaemon(true);reader.start();
        try{
            if(!p.waitFor(2500,TimeUnit.MILLISECONDS))throw new IOException("command timeout");
            reader.join(500);if(reader.isAlive())throw new IOException("command output timeout");
            String result=out.toString("UTF-8");if(p.exitValue()!=0)throw new IOException("command exit "+p.exitValue());return result;
        }finally{p.destroy();}
    }
    private static JSONObject field(Object value,String source,long at,String error)throws JSONException{
        JSONObject out=new JSONObject();out.put("valid",value!=null);out.put("value",value==null?JSONObject.NULL:value);
        out.put("sampled_elapsed_ms",at);out.put("source",source);if(error!=null)out.put("error",error);return out;
    }
    private static void put(JSONObject sample,String key,Object value,String source,long at)throws JSONException{sample.put(key,field(value,source,at,value==null?"unavailable":null));}
    private static String shortError(Throwable e){return e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage());}
    /** SF timestamps describe buffer scheduling, independently of downstream FRC.
     * Poll only during advancing native video; cached fields keep their sample age. */
    private static void cadence(JSONObject sample,long now)throws JSONException{
        JSONObject source=sample.optJSONObject("video_source_millihz");
        String scope="SurfaceFlinger video-layer desired/actual present intervals; buffer scheduling, not final FRC or panel repetitions";
        if(source==null||!source.optBoolean("valid",false)){
            cadenceCached=null;
            cadenceBridgeRate=-1;
            sample.put("sf_cadence",field(null,scope,now,"no advancing native bridge PTS"));
            return;
        }
        long rate=source.optLong("value",-1);
        if(rate!=cadenceBridgeRate){cadenceCached=null;cadenceBridgeRate=rate;}
        if(cadenceAttempt>=0&&now-cadenceAttempt<2000){
            sample.put("sf_cadence",cadenceCached==null?field(null,scope,now,"waiting for next cadence poll"):cadenceCached);return;
        }
        cadenceAttempt=now;
        try{
            String listed=command("/system/bin/dumpsys","SurfaceFlinger","--list");
            ArrayList<String> candidates=new ArrayList<>();
            for(String line:listed.split("\n")){
                String name=line.trim();
                if(name.startsWith("SurfaceView")&&!name.contains("local.mitv.diagnostics")&&!candidates.contains(name))candidates.add(name);
            }
            if(candidates.isEmpty()||candidates.size()>3)throw new IOException("video layer absent or ambiguous ("+candidates.size()+")");
            JSONObject chosen=null;long chosenAt=now;int active=0;
            for(String name:candidates){
                if(stop)break;
                String latency=command("/system/bin/dumpsys","SurfaceFlinger","--latency",name);
                long mono=System.nanoTime(),elapsed=SystemClock.elapsedRealtime();
                CollectorMath.CadenceReading c=CollectorMath.cadence(latency,mono);
                if(!c.valid())continue;
                JSONObject v=new JSONObject();v.put("layer",name);
                v.put("requested_ms",new JSONArray(c.requestedMs));v.put("present_ms",new JSONArray(c.presentMs));
                v.put("requested_count",c.requestedCount);v.put("present_count",c.presentCount);
                chosen=v;chosenAt=elapsed-Math.max(0,(mono-c.newestPresentNs)/1000000);active++;
            }
            cadenceCached=field(active==1?chosen:null,scope,chosenAt,active==1?null:"no unique fresh video layer ("+active+")");
        }catch(Throwable e){cadenceCached=field(null,scope,SystemClock.elapsedRealtime(),shortError(e));}
        sample.put("sf_cadence",cadenceCached);
    }
    private static void memcInit(){
        try{Class<?> c=Class.forName("com.mediatek.twoworlds.tv.MtkTvConfig");config=c.getMethod("getInstance").invoke(null);configGet=c.getMethod("getConfigValue",String.class);}
        catch(Throwable e){configFailure=shortError(e);}
    }
    private static void memc(JSONObject sample,long now)throws JSONException{
        for(String part:new String[]{"switch","effect"}){
            Object value=null;String error=configFailure;
            if(config!=null)try{int n=((Number)configGet.invoke(config,"g_video__vid_mjc_"+part)).intValue();if(n<0)throw new IOException("vendor getter error "+n);value=n;}catch(Throwable e){error=shortError(e);}
            sample.put("memc_"+part,field(value,"MtkTvConfig current source/picture group",now,error));
        }
    }
    /** [{"id":N,"load_pct":x|null},...] ascending id; load_pct null is that core's N/A. */
    private static Object coresValue(SortedMap<Integer,Double> coreLoads)throws JSONException{
        JSONArray out=new JSONArray();
        for(Map.Entry<Integer,Double> e:coreLoads.entrySet()){
            JSONObject core=new JSONObject();core.put("id",e.getKey().intValue());
            core.put("load_pct",e.getValue()==null?JSONObject.NULL:e.getValue());
            out.put(core);
        }
        return out;
    }
    private static byte[] hex(String s){byte[] b=new byte[s.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);return b;}
    private static long u32(byte[] b,int at){return ((long)b[at]&255)|(((long)b[at+1]&255)<<8)|(((long)b[at+2]&255)<<16)|(((long)b[at+3]&255)<<24);}
    private static long u64(byte[] b,int at){return u32(b,at)|(u32(b,at+4)<<32);}
    private static final class Mapping{
        final long lo,hi;final String perms,path;final long offset;
        Mapping(String line){String[] x=CollectorMath.mapsParts(line);String[] span=x[0].split("-");lo=Long.parseLong(span[0],16);hi=Long.parseLong(span[1],16);perms=x[1];offset=Long.parseLong(x[2],16);path=x.length>5?x[5]:"";}
    }
    private static byte[] mappedRead(RandomAccessFile mem,List<Mapping> maps,long address,int count)throws IOException{
        boolean okay=false;for(Mapping m:maps)if(m.lo<=address&&address+count<=m.hi&&m.perms.startsWith("r")&&!m.path.contains("/dev/")){okay=true;break;}
        if(!okay||address<=0||address>0xffffffffL||count<1||count>4096)throw new IOException("untrusted user RAM range");
        byte[] raw=new byte[count];mem.seek(address);mem.readFully(raw);return raw;
    }
    private static void bridge(JSONObject sample,long now)throws JSONException{
        Object rate=null,ptsValue=null;String error=null;
        try{
            String id=command("/system/bin/pidof","mstar.hardware.mmdisp@1.0-service").trim();
            if(!id.matches("[0-9]+"))throw new IOException("nonunique mmdisp pid");
            List<Mapping> maps=new ArrayList<>();Mapping lib=null;
            for(String line:read("/proc/"+id+"/maps").split("\n")){Mapping m=new Mapping(line);maps.add(m);if(m.path.endsWith("/libvsyncbridge.so")&&m.offset==0)lib=m;}
            if(lib==null)throw new IOException("bridge library unmapped");
            String identity=id+":"+lib.lo;
            try(RandomAccessFile mem=new RandomAccessFile("/proc/"+id+"/mem","r")){
                if(!Arrays.equals(mappedRead(mem,maps,lib.lo+0x83e0,16),BRIDGE_GUARD))throw new IOException("bridge code identity differs");
                long window=u32(mappedRead(mem,maps,lib.lo+0x16054,16),0);
                if(window==0)throw new IOException("no main bridge window");
                long state=u32(mappedRead(mem,maps,window+0x7c,4),0);
                byte[] metadata=mappedRead(mem,maps,window+0x4a0,0x328);
                long pts=u64(metadata,320),fps=u32(metadata,340);
                if(!identity.equals(bridgeIdentity)){previousPts=-1;bridgeIdentity=identity;}
                if(state!=3||fps<=0||fps>240000){previousPts=-1;throw new IOException("bridge window inactive");}
                if(previousPts>=0&&pts>previousPts){rate=fps;ptsValue=pts;}else error="waiting for advancing active bridge PTS";
                previousPts=pts;
            }
        }catch(Throwable e){error=shortError(e);previousPts=-1;}
        sample.put("video_source_millihz",field(rate,"active mmdisp libvsyncbridge metadata; advancing PTS",now,error));
        sample.put("video_pts_us",field(ptsValue,"active mmdisp libvsyncbridge metadata",now,error));
    }
    private static JSONObject collect(long seq)throws Exception{
        Costs costs=new Costs();
        long now=SystemClock.elapsedRealtime();JSONObject sample=new JSONObject();sample.put("type","sample");sample.put("schema",1);sample.put("sequence",seq);sample.put("sampled_elapsed_ms",now);sample.put("boot_id",read("/proc/sys/kernel/random/boot_id").trim());sample.put("collector_pid",Process.myPid());costs.mark("header");
        try{
            CollectorMath.CpuSnapshot cpu=CollectorMath.cpuSnapshot(read("/proc/stat"));
            if(cpu.aggregate!=null){put(sample,"cpu_load_pct",CollectorMath.cpuDelta(previousCpu,cpu.aggregate),"/proc/stat delta excluding guest duplication",now);previousCpu=cpu.aggregate;}
            else sample.put("cpu_load_pct",field(null,"/proc/stat",now,"aggregate CPU row absent or malformed"));
            SortedMap<Integer,Double> coreLoads=CollectorMath.coreLoads(previousCores,cpu.cores);
            // This target has four physical cores; keep offline cells in place.
            if(!coreLoads.isEmpty())for(int i=0;i<4;i++)if(!coreLoads.containsKey(i))coreLoads.put(i,null);
            if(coreLoads.isEmpty())sample.put("cpu_core_load_pct",field(null,"/proc/stat",now,"no per-core rows"));
            else put(sample,"cpu_core_load_pct",coresValue(coreLoads),"/proc/stat per-core deltas; id from row suffix; no counters mixed across cores",now);
            previousCores=cpu.cores;
        }catch(Throwable e){
            sample.put("cpu_load_pct",field(null,"/proc/stat",now,shortError(e)));
            sample.put("cpu_core_load_pct",field(null,"/proc/stat",now,shortError(e)));
        }
        costs.mark("cpu");
        JSONArray freq=new JSONArray();for(int i=0;i<4;i++){try{freq.put(Long.parseLong(read("/sys/devices/system/cpu/cpufreq/policy"+i+"/scaling_cur_freq").trim()));}catch(Throwable ignored){freq.put(JSONObject.NULL);}}put(sample,"cpu_freq_khz",freq,"cpufreq policy0..3/scaling_cur_freq",now);
        String policy="/sys/devices/system/cpu/cpufreq/policy0/";
        for(String attr:new String[]{"scaling_governor","scaling_max_freq"}) {
            String key=attr.equals("scaling_governor")?"cpu0_governor":"cpu0_max_khz";
            try {
                String value=read(policy+attr).trim();
                put(sample,key,attr.equals("scaling_governor")?value:Long.valueOf(value),policy+attr,now);
            } catch(IOException | NumberFormatException | SecurityException e) {
                sample.put(key,field(null,policy+attr,now,shortError(e)));
            }
        }
        costs.mark("frequency");
        String pllPath="/sys/module/alita_gpu_probe/parameters/pll_mhz";
        Integer pll=null;
        try {
            if (new File(pllPath).canRead()) pll=GpuMonitor.pllMHz(read(pllPath));
        } catch (IOException | SecurityException ignored) {
            // The optional probe can be unloaded between access and read.
        }
        put(sample,"gpu_pll_mhz",pll,pllPath,now);
        try {
            long clock=Long.parseLong(read("/sys/module/mali_kbase/parameters/mali_gpu_clock").trim());
            put(sample,"gpu_freq_mhz",clock>0&&clock<=3000?clock:null,"Mali driver clock parameter (MHz), not independent PLL measurement",now);
        } catch(Throwable e) {sample.put("gpu_freq_mhz",field(null,"Mali driver clock parameter",now,shortError(e)));}
        try {
            long raw=Long.parseLong(read("/sys/module/mali_kbase/parameters/mali_gpu_utilization").trim());
            put(sample,"gpu_driver_load_raw",raw,"Mali raw utilization parameter; updater absent in verified stock module",now);
        } catch(Throwable e) {sample.put("gpu_driver_load_raw",field(null,"Mali raw utilization parameter",now,shortError(e)));}
        String pmPath="/sys/module/alita_metrics/parameters/pm_ticks";
        String ticks=null;
        try {
            if(new File(pmPath).canRead())ticks=read(pmPath);
        } catch(IOException | SecurityException ignored) {}
        Double jobPercent=jobTimes.sample(ticks);
        if(ticks!=null && gpuMonitor!=null){gpuMonitor.close();gpuMonitor=null;}
        if(ticks==null && gpuMonitor==null && gpuProbe!=null)gpuMonitor=new GpuMonitor(gpuProbe);
        JSONObject gpu=gpuMonitor==null?null:gpuMonitor.sample(now);
        long gpuAt=gpuMonitor==null?now:gpuMonitor.sampledAt();
        String gpuError=ticks!=null?"Mali PM selected":gpuMonitor==null?"GPU monitor unavailable":gpuMonitor.error();
        sample.put("gpu_active_cy_per_s",field(gpu==null?null:gpu.optDouble("gpu_active_cy_per_s"),"Arm libGPUCounters G52 GPU_ACTIVE / timestamped interval; cycles per second",gpuAt,gpu==null?gpuError:null));
        sample.put("gpu_active_cycles",field(gpu==null?null:gpu.optLong("gpu_active_cy"),"Arm libGPUCounters G52 GPU_ACTIVE interval counter",gpuAt,gpu==null?gpuError:null));
        sample.put("gpu_counter_interval_ns",field(gpu==null?null:gpu.optLong("interval_ns"),"Arm libGPUCounters sample timestamps",gpuAt,gpu==null?gpuError:null));
        Double gpuPercent=GpuMonitor.percent(gpu);
        if(ticks!=null) {
            put(sample,"gpu_load_pct",jobPercent,"Mali PM job busy time / (busy + idle)",now);
        } else sample.put("gpu_load_pct",field(gpuPercent,"Arm libGPUCounters; measured hardware-cycle denominator required",gpuAt,gpuPercent==null?(gpu==null?gpuError:gpu.optString("blocked_reason","No validated denominator")):null));
        costs.mark("gpu");

        try{JSONArray temps=new JSONArray();Matcher m=Pattern.compile("CPU_[0-9]+_temp:([0-9]+):").matcher(read("/proc/mstar_dvfs/temperature"));while(m.find())temps.put(Integer.parseInt(m.group(1)));put(sample,"cpu_temp_c",temps.length()>0?temps:null,"/proc/mstar_dvfs/temperature vendor readings",now);}catch(Throwable e){sample.put("cpu_temp_c",field(null,"/proc/mstar_dvfs/temperature",now,shortError(e)));}
        costs.mark("temperature");
        try{int[] volts=CollectorMath.voltages(readRetry("/proc/mstar_dvfs/voltage"));
            if(volts!=null){JSONArray arr=new JSONArray();for(int v:volts)arr.put(v);put(sample,"cpu_volt_mv",arr,"/proc/mstar_dvfs/voltage SAR ADC Det_*_avg (mV), DVFS rail feedback",now);}
            else sample.put("cpu_volt_mv",field(null,"/proc/mstar_dvfs/voltage",now,"no Det_*_avg rows"));
        }catch(Throwable e){sample.put("cpu_volt_mv",field(null,"/proc/mstar_dvfs/voltage",now,shortError(e)));}
        costs.mark("voltage");
        try{String mem=read("/proc/meminfo");put(sample,"ram_total_kb",CollectorMath.mem(mem,"MemTotal"),"/proc/meminfo",now);put(sample,"ram_available_kb",CollectorMath.mem(mem,"MemAvailable"),"/proc/meminfo",now);}catch(Throwable e){sample.put("ram_total_kb",field(null,"/proc/meminfo",now,shortError(e)));sample.put("ram_available_kb",field(null,"/proc/meminfo",now,shortError(e)));}
        costs.mark("memory");
        try{String xc=read(XC);Long ip=CollectorMath.interval(xc,"IP"),op=CollectorMath.interval(xc,"OP");put(sample,"xc_ip_period_ms",ip!=null&&ip>0?ip:null,"XC input IRQ interval, rounded milliseconds",now);put(sample,"xc_op_period_ms",op!=null&&op>0?op:null,"XC output IRQ interval, rounded milliseconds",now);}catch(Throwable e){sample.put("xc_ip_period_ms",field(null,XC,now,shortError(e)));sample.put("xc_op_period_ms",field(null,XC,now,shortError(e)));}
        costs.mark("xc");
        try{
            String sf=command("/system/bin/dumpsys","SurfaceFlinger","--dispsync");
            long afterDump=SystemClock.elapsedRealtime();
            CollectorMath.DispSyncReading vsync=CollectorMath.dispSync(sf);
            // ageMs lives in the dump's monotonic domain; anchoring it to elapsedRealtime
            // taken right after the dump is the only honest cross-clock mapping.
            if(vsync.valid())put(sample,"ui_vsync_hz",vsync.hz,"SurfaceFlinger --dispsync mPeriod; newest mResyncSamples timestamp ≤1 s old in the same dump, not app FPS",afterDump-vsync.ageMs);
            else sample.put("ui_vsync_hz",field(null,"SurfaceFlinger --dispsync",afterDump,vsync.error));
        }catch(Throwable e){sample.put("ui_vsync_hz",field(null,"SurfaceFlinger --dispsync",now,shortError(e)));}
        costs.mark("surfaceflinger");
        dmsProbe.poll(now,()->read("/proc/utopia_mdb/dms"));
        String dmsText=dmsProbe.text();
        String[] dmsKeys={"dms_input_millihz","dms_output_millihz","swfrc_enabled"};
        String[] dmsPatterns={"^InputFrmRate frame rate *: *([0-9]+)","^OutputFrmRate frame rate *: *([0-9]+)","^Is Enable DMS SW FRC *: *([01])"};
        for(int i=0;i<dmsKeys.length;i++){
            Long value=dmsProbe.suspended()?null:CollectorMath.value(dmsText,dmsPatterns[i]);
            sample.put(dmsKeys[i],field(value,"DMS FRC textual current window",dmsProbe.sampledAt(),dmsProbe.error()));
        }
        JSONObject probeState=new JSONObject();probeState.put("suspended",dmsProbe.suspended());probeState.put("reads",dmsProbe.readCount());
        probeState.put("interval_ms",2000);probeState.put("reason",dmsProbe.error()==null?JSONObject.NULL:dmsProbe.error());
        sample.put("dms_probe",probeState);
        costs.mark("dms");
        bridge(sample,now);costs.mark("bridge");
        cadence(sample,SystemClock.elapsedRealtime());costs.mark("cadence");
        memc(sample,now);costs.mark("memc");
        long at=SystemClock.elapsedRealtime();
        GameModeMonitor.Sample gm=gameMonitor==null?null:gameMonitor.sample(at);
        String gmError=gameMonitor==null?"no GM probe":gm==null?gameMonitor.reason():null;
        sample.put("pq_game_mode",field(gm==null?null:gm.value,"MI_DISP_HD0 Game Mode (9)",
                gm==null?at:gm.at,gmError));
        sample.put("collector_costs",costs.finish());
        sample.put("notes","MEMC is current PQ configuration; IP/OP are rounded IRQ periods; no optical frame proof");return sample;
    }
    public static void main(String[] args){
        if(Process.myUid()!=0){System.err.println("collector requires uid0");Runtime.getRuntime().halt(2);}
        Thread stdin=new Thread(()->{try(BufferedReader r=new BufferedReader(new InputStreamReader(System.in))){String s;while((s=r.readLine())!=null){if(s.equals("PING"))lastPing=SystemClock.elapsedRealtime();else if(s.equals("STOP")){stop=true;return;}}}catch(IOException ignored){}stop=true;},"collector-control");stdin.setDaemon(true);stdin.start();
        Thread watchdog=new Thread(()->{while(!stop){long now=SystemClock.elapsedRealtime();if(now-lastPing>15000||now-lastProgress>12000){System.err.println("collector watchdog expired");Runtime.getRuntime().halt(3);}SystemClock.sleep(500);}},"collector-watchdog");watchdog.setDaemon(true);watchdog.start();
        int result=0;
        try{
            if(args.length>=1)gpuProbe=args[0];
            if(args.length==2)gameMonitor=new GameModeMonitor(args[1]);
            memcInit();long seq=0;while(!stop){long start=SystemClock.elapsedRealtime();JSONObject sample=collect(++seq);if(stop)break;System.out.println(sample.toString());System.out.flush();lastProgress=SystemClock.elapsedRealtime();while(!stop&&SystemClock.elapsedRealtime()-start<1000)SystemClock.sleep(50);}}
        catch(Throwable e){System.err.println("collector failed: "+shortError(e));result=1;}
        finally{stop=true;if(gameMonitor!=null)gameMonitor.close();if(gpuMonitor!=null)gpuMonitor.close();System.out.flush();System.err.flush();}
        // Vendor JNI retains non-daemon threads. The supervising shell owns cleanup.
        Runtime.getRuntime().halt(result);
    }
}
