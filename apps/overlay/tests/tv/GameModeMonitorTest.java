package alita.overlay;

public final class GameModeMonitorTest {
    public static void main(String[] args) {
        for (String line : new String[]{"", "Init wrapper", "PQGM 100 -1", "PQGM 100 2",
                "PQGM 100 0.1", "PQGM 100 1 trailing", "PQGM ? 0"}) {
            if (GameModeMonitor.parse(line)!=null) throw new AssertionError(line);
        }
        for (int n=0; n<=1; n++) {
            GameModeMonitor.Sample s=GameModeMonitor.parse("PQGM 500 "+n);
            if (s==null || s.value!=n || s.at!=500 || !s.fresh(500) || !s.fresh(3500) ||
                    s.fresh(3501) || s.fresh(499)) throw new AssertionError(n);
        }
        System.out.println("GM parser and freshness checks passed");
    }
}
