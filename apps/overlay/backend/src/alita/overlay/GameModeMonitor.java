package alita.overlay;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.math.BigInteger;
import java.io.InputStreamReader;

/** Keep the vendor library out of the collector and never block sampling on a driver call. */
final class GameModeMonitor implements AutoCloseable {
    static final class Sample {
        final long at;
        final int value;
        Sample(long at, int value) { this.at=at; this.value=value; }
        boolean fresh(long now) { return at>0 && at<=now && now-at<=3000; }
    }

    static Sample parse(String line) {
        String[] parts=line.split(" ",-1);
        if (parts.length!=3 || !"PQGM".equals(parts[0]) ||
                !("0".equals(parts[2]) || "1".equals(parts[2]))) return null;
        try { return new Sample(Long.parseLong(parts[1]),Integer.parseInt(parts[2])); }
        catch (NumberFormatException ignored) { return null; }
    }

    private volatile Sample latest;
    private volatile String failure;
    String reason() {
        String error=failure;
        return error!=null ? error : latest==null ? "waiting for valid MI_DISP sample" : "stale MI_DISP sample";
    }
    private volatile Process child;
    private volatile boolean closed;
    private final Thread worker;

    GameModeMonitor(String path) {
        worker=new Thread(() -> run(path),"pq-game-monitor");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean verifiedLibrary() throws IOException, NoSuchAlgorithmException {
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try (FileInputStream in=new FileInputStream("/vendor/lib/libmi3.so")) {
            byte[] buf=new byte[16384];
            int n;
            while ((n=in.read(buf))!=-1) sha.update(buf,0,n);
        }
        return new BigInteger(1,sha.digest()).toString(16).equals(
                "ad623f4842bc522ef0a47b1a527c3e5312a0edc8d34210fd6425974a20f4f669");
    }

    private void run(String path) {
        try {
            if (closed) return;
            if (!verifiedLibrary()) { failure="unverified libmi3.so"; return; }
            Process p=new ProcessBuilder(path).redirectErrorStream(true).start();
            child=p;
            if (closed) return;
            try (BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream(),"UTF-8"))) {
                String line;
                while (!closed && (line=in.readLine())!=null) {
                    if (line.startsWith("PQGM ")) latest=parse(line);
                }
            }
            if (!closed) {
                try { failure="GM probe exit "+p.exitValue(); }
                catch (IllegalThreadStateException e) { failure="GM probe stream closed"; }
            }
        } catch (IOException | SecurityException | NoSuchAlgorithmException e) {
            failure="GM probe "+e.getClass().getSimpleName();
        } finally {
            latest=null;
            Process p=child;
            if (p!=null) p.destroyForcibly();
            child=null;
        }
    }

    Sample sample(long now) {
        Sample s=latest;
        return s!=null && s.fresh(now) ? s : null;
    }

    @Override public void close() {
        closed=true;
        Process p=child;
        if (p!=null) p.destroyForcibly();
        try { worker.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
