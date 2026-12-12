package alita.overlay;

import java.util.ArrayList;
import java.util.List;

/** Fixed native-probe schema and argument construction.
 * Original Arm library and MIT provenance: backend/gpu/PROVENANCE.md.
 * Sampling/validation/lifecycle belong to GpuMonitor; CLI remains standalone. */
public final class GpuCounters {
    public static final String SCHEMA = "mitv.gpu-probe/1";
    private GpuCounters() {}

    public static List<String> commandFor(String probePath, int samples, int intervalMs,
                                          Long assumedClockHz, String clockProvenance,
                                          int maxRuntimeMs) {
        List<String> argv = new ArrayList<String>();
        argv.add(probePath);
        argv.add("sample");
        argv.add("--samples");
        argv.add(String.valueOf(samples));
        argv.add("--interval-ms");
        argv.add(String.valueOf(intervalMs));
        argv.add("--max-runtime-ms");
        argv.add(String.valueOf(maxRuntimeMs));
        if (assumedClockHz != null) {
            argv.add("--clock-hz");
            argv.add(String.valueOf(assumedClockHz.longValue()));
            argv.add("--clock-provenance");
            argv.add(clockProvenance == null ? "" : clockProvenance);
        }
        return argv;
    }

}
