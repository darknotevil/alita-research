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
        yes(GpuMonitor.pllMHz("552\n")==552);
        yes(GpuMonitor.pllMHz("3060")==3060);
        for(String bad:new String[]{"","bad","-12","0","553","3072","552 MHz"})
            yes(GpuMonitor.pllMHz(bad)==null);
        GpuMonitor.JobTimes pm=new GpuMonitor.JobTimes();
        yes(pm.sample("1000000000 4294967295 3")==null);
        yes(pm.sample("2024000000 999999 3000003\n")==25.0);
        yes(pm.sample("3048000000 999999 7000003")==0.0);
        yes(pm.sample("4072000000 4999999 7000003")==100.0);
        yes(pm.sample("5096000000 42 17")==null);
        yes(pm.sample("5096000001 43 18")==null);
        yes(pm.sample("15096000001 44 19")==null);
        for(String bad:new String[]{null,"","1 2 a","0 1 1","1 -1 4","2 1 4294967296","2 3"})
            yes(pm.sample(bad)==null);
        yes(pm.sample("78684638822068 1909075568 475907214")==null);
        double busy=pm.sample("78685678407651 1910330038 478713382");
        yes(busy>30 && busy<31);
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
