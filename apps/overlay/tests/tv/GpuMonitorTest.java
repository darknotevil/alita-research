package alita.overlay;

import org.json.JSONObject;

/** Counter validity and denominator regressions; no GPU device needed. */
public final class GpuMonitorTest {
    private static int checks;
    private static void yes(boolean value){if(!value)throw new AssertionError("GPU check "+checks);checks++;}
    private static JSONObject sample()throws Exception {
        return new JSONObject().put("schema",GpuCounters.SCHEMA).put("type","sample")
            .put("interval_valid",true).put("t_begin_ns",1000000000L).put("t_end_ns",2000000000L)
            .put("interval_ns",1000000000L).put("gpu_active_cy_per_s",10000000);
    }
    public static void main(String[] args)throws Exception {
        JSONObject o=sample();yes(GpuMonitor.usableSample(o.toString())!=null);
        yes(GpuMonitor.percent(o)==null);
        o.put("gpu_active_pct",25).put("denominator_validated",false).put("denominator","operator_clock");
        yes(GpuMonitor.percent(o)==null);
        o.put("denominator_validated",true);yes(GpuMonitor.percent(o)==null);
        o.put("denominator","gpu_cycle_hw_counter");yes(GpuMonitor.percent(o)==25);
        o.put("gpu_active_pct",101);yes(GpuMonitor.percent(o)==null);
        o.put("gpu_active_pct",-1);yes(GpuMonitor.percent(o)==null);
        o=sample().put("flag_error",true);yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("interval_ns",999999999L);yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("t_end_ns",1000000001L).put("interval_ns",1);yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("gpu_active_cy_per_s",-1);yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("schema","other");yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("type","error");yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("flag_stretched",true);yes(GpuMonitor.usableSample(o.toString())==null);
        o=sample().put("t_end_ns",9000000000L).put("interval_ns",8000000000L);yes(GpuMonitor.usableSample(o.toString())==null);
        yes(GpuMonitor.retryable(5,false,true,1));
        yes(GpuMonitor.retryable(4,false,true,2));
        yes(!GpuMonitor.retryable(5,false,true,3));
        yes(!GpuMonitor.retryable(5,true,true,1));
        yes(!GpuMonitor.retryable(5,false,false,1));
        System.out.println(checks+" GPU interval/denominator checks passed");
    }
}
