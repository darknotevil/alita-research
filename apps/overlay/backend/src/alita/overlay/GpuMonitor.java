package alita.overlay;

import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.util.concurrent.TimeUnit;

/** Background bounded batches; never blocks the collector's sampling thread.
 * Child also uses PDEATHSIG to release the reader if the collector is killed. */
final class GpuMonitor implements AutoCloseable {
    // M7642 ctrl1 holds an unsigned eight-bit ratio. Zero is unavailable.
    static Integer pllMHz(String raw) {
        try {
            int mhz = Integer.parseInt(raw.trim());
            return mhz > 0 && mhz <= 255 * 12 && mhz % 12 == 0 ? mhz : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Monotonic ns and cumulative unsigned 32-bit Mali job times in 256 ns ticks. */
    static final class JobTimes {
        private long time, busy, idle;
        Double sample(String line) {
            if(line==null){time=0;return null;}
            String[] parts=line.trim().split("\\s+");
            if(parts.length!=3){time=0;return null;}
            long t,b,i;
            try {
                t=Long.parseLong(parts[0]);
                b=Long.parseLong(parts[1]);
                i=Long.parseLong(parts[2]);
            } catch(NumberFormatException e){time=0;return null;}
            if(t<=0||b<0||b>0xffffffffL||i<0||i>0xffffffffL){time=0;return null;}
            long dt=t-time, db=(b-busy)&0xffffffffL, di=(i-idle)&0xffffffffL;
            boolean first=time==0;
            time=t;busy=b;idle=i;
            // Reject discontinuities and counters which do not cover the sample window.
            long ticks=db+di;
            if(first||dt<100000000L||dt>5000000000L||ticks==0||
               Math.abs(ticks*256L-dt)>dt/20)return null;
            return 100.0*db/ticks;
        }
    }

    private volatile boolean closed;
    private volatile java.lang.Process child;
    private volatile JSONObject latest;
    private volatile long sampledAt;
    private volatile String error="waiting for GPU hardware counter sample";
    private final String path;
    private final Thread worker;
    GpuMonitor(String path) {
        this.path=path;
        worker=new Thread(this::run,"gpu-hwcnt-monitor");worker.setDaemon(true);worker.start();
    }
    static JSONObject usableSample(String line)throws Exception {
        JSONObject o=new JSONObject(line);
        if(!GpuCounters.SCHEMA.equals(o.optString("schema"))||!"sample".equals(o.optString("type")))return null;
        long begin=o.optLong("t_begin_ns",-1),end=o.optLong("t_end_ns",-1),interval=o.optLong("interval_ns",-1);
        double rate=o.optDouble("gpu_active_cy_per_s",Double.NaN);
        // First dump may cover only a few microseconds; wait for a real interval.
        if(!o.optBoolean("interval_valid")||o.optBoolean("flag_error")||o.optBoolean("flag_stretched")||begin<0||end<=begin||end-begin!=interval||interval<100000000L||interval>5000000000L
            ||Double.isNaN(rate)||Double.isInfinite(rate)||rate<0||rate>2e9)return null;
        return o;
    }
    static Double percent(JSONObject o) {
        if(o==null||!o.optBoolean("denominator_validated")||!"gpu_cycle_hw_counter".equals(o.optString("denominator")))return null;
        double p=o.optDouble("gpu_active_pct",Double.NaN);
        return !Double.isNaN(p)&&!Double.isInfinite(p)&&p>=0&&p<=100?p:null;
    }
    /** Retry only after explicit clean resource teardown; schema errors fail closed. */
    static boolean retryable(int exit,boolean readerAlive,boolean resourcesReleased,int failures){
        return exit!=0&&!readerAlive&&resourcesReleased&&failures<3;
    }
    private void run() {
        try {
            if(!new File(path).canExecute())throw new IOException("GPU probe missing or not executable");
            int failures=0;
            while(!closed) {
                java.lang.Process p=new ProcessBuilder(GpuCounters.commandFor(path,30,1000,null,null,35000)).redirectErrorStream(true).start();
                child=p;
                if(closed){p.destroy();break;}
                final boolean[] summaryOk={false};
                final boolean[] resourcesReleased={false};
                Thread reader=new Thread(()->{
                    try(BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream(),"UTF-8"))) {
                        String line;
                        while(!closed&&(line=in.readLine())!=null) {
                            if(line.length()>65536)throw new IOException("GPU output line too long");
                            if(!line.startsWith("{"))continue;
                            JSONObject o=new JSONObject(line);
                            if(!GpuCounters.SCHEMA.equals(o.optString("schema")))continue;
                            String type=o.optString("type");
                            if("sample".equals(type)) {
                                JSONObject valid=usableSample(line);
                                if(valid!=null){latest=valid;sampledAt=SystemClock.elapsedRealtime();error=null;}
                            }else if("error".equals(type)||"sample_error".equals(type))error=o.optString("error","GPU probe error");
                            else if("summary".equals(type)) {
                                resourcesReleased[0]=!o.optBoolean("fd_leak_detected",true)&&o.optBoolean("sampler_destroyed",false);
                                summaryOk[0]="completed".equals(o.optString("stop_reason"))&&resourcesReleased[0];
                            }
                        }
                    }catch(Exception e){error=e.toString();p.destroy();}
                },"gpu-hwcnt-output");
                reader.setDaemon(true);reader.start();
                if(!p.waitFor(40000,TimeUnit.MILLISECONDS)) {
                    p.destroy();if(!p.waitFor(1000,TimeUnit.MILLISECONDS))p.destroyForcibly();
                    throw new IOException("GPU probe deadline exceeded");
                }
                reader.join(1000);child=null;
                if(closed)break;
                if(reader.isAlive()||p.exitValue()!=0||!summaryOk[0]) {
                    latest=null;
                    failures++;
                    if(!retryable(p.exitValue(),reader.isAlive(),resourcesReleased[0],failures))throw new IOException(error==null?"GPU probe did not complete cleanly":error);
                    error="GPU batch interrupted; retry "+failures+"/2";
                    long until=SystemClock.elapsedRealtime()+(1000L<<failures);
                    while(!closed&&SystemClock.elapsedRealtime()<until)Thread.sleep(100);
                }else failures=0;
            }
        }catch(Exception e){error=e.toString();latest=null;}
        finally{java.lang.Process p=child;if(p!=null)p.destroy();child=null;}
    }
    JSONObject sample(long now){return latest!=null&&now-sampledAt<=6500?latest:null;}
    long sampledAt(){return sampledAt;}
    String error(){return error==null?"waiting for fresh GPU sample":error;}
    @Override public void close(){closed=true;java.lang.Process p=child;if(p!=null)p.destroy();try{worker.join(1500);}catch(InterruptedException e){Thread.currentThread().interrupt();}p=child;if(p!=null)p.destroyForcibly();}
}
