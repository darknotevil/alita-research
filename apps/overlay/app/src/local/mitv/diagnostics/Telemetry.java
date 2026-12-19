package local.mitv.diagnostics;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Locale;

/** Model/formatter for vendor telemetry. Missing or stale values stay visibly N/A. */
final class Telemetry {
    static final long FIELD_STALE_MS = 6500;
    final JSONObject json;
    final long receivedElapsed;
    Telemetry(JSONObject json, long receivedElapsed) { this.json = json; this.receivedElapsed = receivedElapsed; }
    JSONObject field(String key, long now) {
        JSONObject field = json.optJSONObject(key);
        if (field == null || !field.optBoolean("valid", false) || field.isNull("value")) return null;
        long sampled = field.optLong("sampled_elapsed_ms", -1);
        if (sampled < 0 || sampled > now + 1000 || now - sampled > FIELD_STALE_MS) return null;
        return field;
    }
    Double number(String key, long now) {
        JSONObject f = field(key, now);
        if (f == null) return null;
        double value = f.optDouble("value", Double.NaN);
        return Double.isNaN(value) || Double.isInfinite(value) ? null : value;
    }
    String policy0(long now) {
        JSONObject gov=field("cpu0_governor",now);
        Double limit=number("cpu0_max_khz",now);
        if(gov==null || limit==null || limit<=0) return "";
        return String.format(Locale.US,"Policy 0: %s · max %.0f MHz\n",gov.optString("value"),limit/1000);
    }
    String gpuClock(long now, boolean compact) {
        Double pll=number("gpu_pll_mhz",now), driver=number("gpu_freq_mhz",now);
        String fallback=driver==null ? "N/A" : String.format(Locale.US,"%.0f MHz DRV",driver);
        if(pll==null || pll<=0 || pll>3060 || pll%12!=0) return fallback;
        String primary=String.format(Locale.US,"%.0f MHz PLL",pll);
        return !compact && driver!=null && !driver.equals(pll) ? primary+" · "+fallback : primary;
    }
    String rate(String key, double divisor, long now) {
        Double n=number(key,now);return n==null ? "N/A" : String.format(Locale.US,"%.3f",n/divisor);
    }
    /** HWC UI vsync is a DispSync mPeriod reading, i.e. approximate: shown with
     * the ≈ sign and one decimal. A genuine N/A carries no approximation sign. */
    String hwc(long now) {
        Double n=number("ui_vsync_hz",now);
        return n==null ? "N/A" : String.format(Locale.US,"≈ %.1f Hz",n);
    }
    String interval(String key, long now) {
        Double n=number(key,now);
        return n==null || n<=0 ? "N/A" : String.format(Locale.US,"%.0f ms",n);
    }
    String arrayRange(String key, double divisor, String unit, long now) {
        JSONObject f=field(key,now); if(f==null)return "N/A";
        JSONArray a=f.optJSONArray("value"); if(a==null || a.length()==0)return "N/A";
        double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
        for(int i=0;i<a.length();i++) {
            double n=a.optDouble(i,Double.NaN)/divisor;
            if(!Double.isNaN(n) && !Double.isInfinite(n)){min=Math.min(min,n);max=Math.max(max,n);}
        }
        if(Double.isInfinite(min))return "N/A";
        if(max-min<0.005)return String.format(Locale.US,"%.2f %s",min,unit);
        return String.format(Locale.US,"%.2f–%.2f %s",min,max,unit);
    }
    String temperature(long now) {
        JSONObject f=field("cpu_temp_c",now);
        JSONArray a=f==null?null:f.optJSONArray("value");
        if(a==null)return "N/A";
        double max=Double.NEGATIVE_INFINITY;
        for(int i=0;i<a.length();i++){
            double n=a.optDouble(i,Double.NaN);
            if(!Double.isNaN(n)&&!Double.isInfinite(n))max=Math.max(max,n);
        }
        return Double.isInfinite(max)?"N/A":String.format(Locale.US,"%2.0f °C",max);
    }
    /** CPU DVFS rail feedback from /proc/mstar_dvfs/voltage (Det_*_avg, mV):
     *  mean across reported CPUs; this is the measured rail, not the requested table value. */
    String voltage(long now) {
        JSONObject f=field("cpu_volt_mv",now);
        JSONArray a=f==null?null:f.optJSONArray("value");
        if(a==null)return "N/A";
        double sum=0;int n=0;
        for(int i=0;i<a.length();i++){
            double v=a.optDouble(i,Double.NaN);
            if(!Double.isNaN(v)&&!Double.isInfinite(v)){sum+=v;n++;}
        }
        return n==0?"N/A":String.format(Locale.US,"%.2f V",sum/n/1000.0);
    }
    /** Per-core loads from [{"id":N,"load_pct":x|null},...]; each null or bad
     * number stays that core's N/A; unknown ids render as-is. */
    String cores(long now) {
        JSONObject f=field("cpu_core_load_pct",now);
        JSONArray a=f==null?null:f.optJSONArray("value");
        if(a==null||a.length()==0)return "N/A";
        int[] ids=new int[a.length()];Double[] loads=new Double[a.length()];int used=0;
        for(int i=0;i<a.length();i++){
            JSONObject c=a.optJSONObject(i);if(c==null)continue;
            Double load=c.isNull("load_pct")?null:Double.valueOf(c.optDouble("load_pct",Double.NaN));
            if(load!=null&&(load.isNaN()||load.isInfinite()))load=null;
            ids[used]=c.optInt("id",-1);loads[used]=load;used++;
        }
        return used==0?"N/A":coresRow(Arrays.copyOf(ids,used),Arrays.copyOf(loads,used));
    }
    /** Fixed-width cell: "C0   5%" or "C0  N/A"; both are 7 chars for id<10. */
    static String coresCell(int id,Double load){
        String value=load==null||load.isNaN()||load.isInfinite()||load<0
            ?" N/A":String.format(Locale.US,"%3.0f%%",Math.min(load,100.0));
        return "C"+id+" "+value;
    }
    /** Stable-width per-core row: "C0   5% C1   3% C2 100% C3  N/A". */
    static String coresRow(int[] ids,Double[] loads){
        if(ids==null||loads==null||ids.length==0||ids.length!=loads.length)return "N/A";
        StringBuilder out=new StringBuilder();
        for(int i=0;i<ids.length;i++){if(i>0)out.append(' ');out.append(coresCell(ids[i],loads[i]));}
        return out.toString();
    }
    String memc(long now) {
        Double effect=number("memc_effect",now);
        return Reading.memcState(effect==null?null:effect.longValue());
    }
    /** Vendor game-mode PQ flag, the existing-style numeric wrapper: exactly 1 is
     *  ON, exactly 0 is OFF; missing, stale or any other value (1.5, -0.5, …)
     *  stays GM N/A — no longValue() truncation of fractional readings. */
    String gm(long now) {
        Double g=number("pq_game_mode",now);
        return g==null ? "N/A" : g==1 ? "ON" : g==0 ? "OFF" : "N/A";
    }
    String swfrc(long now) {
        Double n=number("swfrc_enabled",now);
        return n==null ? "N/A" : n==0 ? "ВЫКЛ" : "ВКЛ";
    }
    /** SF buffer cadence per contract: the player's desiredPresentTime intervals
     * vs SurfaceFlinger's actual presentTime intervals (ms, ≤3 kept). Counts are
     * the backend-reported interval totals. This is buffer-submission cadence —
     * NOT a final FRC / panel-repeat proof. */
    static final class SfCadence {
        final String layer;final double[] requested,present;
        final int requestedCount,presentCount;
        SfCadence(String layer,double[] requested,double[] present,int requestedCount,int presentCount){
            this.layer=layer;this.requested=requested;this.present=present;
            this.requestedCount=requestedCount;this.presentCount=presentCount;
        }
    }
    /** Parses sf_cadence through the shared freshness gate; value must be an
     * object with at least one finite positive interval, else null (N/A). */
    SfCadence sfCadence(long now) {
        JSONObject f=field("sf_cadence",now);
        JSONObject v=f==null?null:f.optJSONObject("value");
        if(v==null)return null;
        double[] req=msIntervals(v.optJSONArray("requested_ms"));
        double[] pres=msIntervals(v.optJSONArray("present_ms"));
        if(req.length==0&&pres.length==0)return null;
        int rc=v.optInt("requested_count",-1),pc=v.optInt("present_count",-1);
        return new SfCadence(v.optString("layer",""),req,pres,rc<0?req.length:rc,pc<0?pres.length:pc);
    }
    /** Keeps at most 3 finite positive intervals, drops the rest. */
    static double[] msIntervals(JSONArray a) {
        if(a==null)return new double[0];
        double[] out=new double[Math.min(a.length(),3)];int used=0;
        for(int i=0;i<a.length()&&used<out.length;i++){
            double n=a.optDouble(i,Double.NaN);
            if(!Double.isNaN(n)&&!Double.isInfinite(n)&&n>0)out[used++]=n;
        }
        return Arrays.copyOf(out,used);
    }
    /** "33.3/50.0" — one decimal, "/"-separated. */
    static String msList(double[] v) {
        StringBuilder b=new StringBuilder();
        for(int i=0;i<v.length;i++){if(i>0)b.append('/');b.append(String.format(Locale.US,"%.1f",v[i]));}
        return b.toString();
    }
    /** Compact: "SF req 33.3/50.0 ms" with "pres 33.3/50.0 ms" on the next row
     * (single row when only one side has intervals), or "SF N/A". */
    String sfCompact(long now) {
        SfCadence c=sfCadence(now);
        if(c==null)return "SF N/A";
        StringBuilder b=new StringBuilder("SF");
        if(c.requested.length>0)b.append(" req ").append(msList(c.requested)).append(" ms");
        if(c.present.length>0){
            b.append(c.requested.length>0?'\n':' ');
            b.append("pres ").append(msList(c.present)).append(" ms");
        }
        return b.toString();
    }
    /** Full: header line carries req, pres continues on the next (indented) line
     * with the interval counts, then what it is (and is not). */
    String sfFull(long now) {
        SfCadence c=sfCadence(now);
        String layer=c!=null&&!c.layer.isEmpty()?" ["+c.layer+"]":"";
        StringBuilder data=new StringBuilder();
        if(c!=null){
            if(c.requested.length>0)data.append("req ").append(msList(c.requested)).append(" ms");
            if(c.present.length>0){
                if(data.length()>0)data.append('\n').append(' ');
                data.append("pres ").append(msList(c.present)).append(" ms");
            }
            data.append(" (интервалов: ").append(c.requestedCount).append('/').append(c.presentCount).append(')');
        }else data.append("N/A");
        return "SF cadence"+layer+": "+data+"\nSF — подача буферов; не повторы панели (не финальный FRC).";
    }
    String render(boolean compact, float apiHz, long now) {return render(compact,apiHz,now,null);}
    /** Moonlight latency arrives by its own broadcast, not from the collector; a
     *  snapshot older than its TTL (input on HDMI, sender gone) drops its line. */
    String render(boolean compact, float apiHz, long now, MoonLatency moon) {
        if(moon!=null&&!moon.fresh(now))moon=null;
        if(now-receivedElapsed>FIELD_STALE_MS) return "TV DIAGNOSTICS · данные устарели\nAPI: "+String.format(Locale.US,"%.1f Hz",apiHz)+" · остальные: N/A";
        String ui=hwc(now);
        String meta=rate("video_source_millihz",1000,now);
        String video=rate("dms_input_millihz",1000,now)+" → "+rate("dms_output_millihz",1000,now)+" fps";
        boolean dmsAvailable=number("dms_input_millihz",now)!=null || number("dms_output_millihz",now)!=null;
        // Fresh valid vendor bridge sample (mmdisp libvsyncbridge metadata): proves an
        // active MStar video path only — vendor FPS metadata, not a measured FPS and
        // not a proof of which decoder produced the frames.
        boolean bridgeActive=number("video_source_millihz",now)!=null;
        String mem=memc(now);
        Double cpu=number("cpu_load_pct",now),total=number("ram_total_kb",now),available=number("ram_available_kb",now);
        String cpuText=cpu==null ? "N/A" : String.format(Locale.US,"%3.0f%%",cpu);
        String ram=total==null || available==null || total<=0 ? "N/A" : String.format(Locale.US,"%.2f / %.2f GiB",(total-available)/1048576,total/1048576);
        String temp=temperature(now);
        String freq=arrayRange("cpu_freq_khz",1000000,"GHz",now);
        Double gpuLoad=number("gpu_load_pct",now),gpuRate=number("gpu_active_cy_per_s",now);
        String gpu=(gpuLoad!=null?String.format(Locale.US,"%3.0f%%",gpuLoad):gpuRate!=null?String.format(Locale.US,"%.2f Mcy/s",gpuRate/1e6):"N/A")+" @ "+gpuClock(now,compact);
        if(compact)return "HWC "+ui+" · "+(bridgeActive?"Видеотракт MStar":"Видеотракт N/A")+(dmsAvailable?" · DMS "+video:"")+"\nIP "+interval("xc_ip_period_ms",now)+" · OP "+interval("xc_op_period_ms",now)+" · MEMC "+mem+" · GM "+gm(now)+"\nCPU "+cpuText+" @ "+freq+" · "+temp+" · "+voltage(now)+"\n"+cores(now)+"\nGPU "+gpu+"\nRAM "+ram+"\n"+sfCompact(now)+(moon==null?"":"\n"+moon.compact());
        return "TV DIAGNOSTICS\n"+
            "UI VSync (HWC): "+ui+"\n"+
            String.format(Locale.US,"Android API: %.1f Hz\n",apiHz)+
            (bridgeActive?"Видеотракт MStar: активен\n":"Видеотракт: N/A\n")+
            "Метаданные MStar: "+(bridgeActive?meta+" fps":"N/A")+"\n"+
            (dmsAvailable?"Видео DMS: "+video+"\n":"")+
            "Вход XC (IP): "+interval("xc_ip_period_ms",now)+"\n"+
            "Выход XC (OP): "+interval("xc_op_period_ms",now)+"\n"+
            "MEMC "+mem+" (PQ) · GM "+gm(now)+"\n"+
            "SWFRC: "+swfrc(now)+"\n"+policy0(now)+
            "CPU: "+cpuText+" @ "+freq+" · "+temp+" · "+voltage(now)+"\n"+
            "Ядра: "+cores(now)+"\n"+
            "GPU: "+gpu+"\n"+
            "RAM (total − available): "+ram+"\n"+
            sfFull(now)+(moon==null?"":"\n"+moon.full());
    }
}
