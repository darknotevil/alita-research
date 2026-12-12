package com.mitv.voctest;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

// Shared client for the root far-field-mic daemon (mi_voc_daemon) on 127.0.0.1:PORT.
// Request forms:  "<gain> <secs> <mode>"  |  "REC <secs>" (saved settings)  |  "SAVE <gain> <mode>"
public class DaemonClient {
    public static final String HOST = "127.0.0.1";
    public static final int    PORT = 47119;
    public static final int    SR   = 16000; // daemon returns 16 kHz mono S16LE

    public static class Result {
        public int level = -1;
        public String text = "";
        public byte[] pcm = null;
        public String error = null;
    }

    // Send a request line; if expectPcm, also read the trailing PCM blob.
    public static Result request(String line, int timeoutMs, boolean expectPcm) {
        Result res = new Result();
        Socket sock = null;
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(HOST, PORT), 3000);
            sock.setSoTimeout(timeoutMs);
            OutputStream os = sock.getOutputStream();
            os.write((line + "\n").getBytes("UTF-8"));
            os.flush();
            InputStream is = sock.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            byte[] all = bos.toByteArray();

            if (!expectPcm) { res.text = new String(all, "UTF-8").trim(); return res; }

            int nl = 0, hdrEnd = -1;
            for (int i = 0; i < all.length; i++) {
                if (all[i] == '\n') { nl++; if (nl == 3) { hdrEnd = i + 1; break; } }
            }
            String hdr = new String(all, 0, hdrEnd < 0 ? all.length : hdrEnd, "UTF-8");
            int pcmLen = 0;
            for (String l : hdr.split("\n")) {
                if (l.startsWith("LEVEL ")) { try { res.level = Integer.parseInt(l.substring(6).trim()); } catch (Exception e) {} }
                else if (l.startsWith("TEXT ")) res.text = l.substring(5).trim();
                else if (l.startsWith("PCM ")) { try { pcmLen = Integer.parseInt(l.substring(4).trim()); } catch (Exception e) {} }
            }
            if (hdrEnd >= 0 && pcmLen > 0) {
                int take = Math.min(pcmLen, all.length - hdrEnd);
                res.pcm = new byte[take];
                System.arraycopy(all, hdrEnd, res.pcm, 0, take);
            }
        } catch (Exception e) {
            res.error = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (sock != null) try { sock.close(); } catch (Exception e) {}
        }
        return res;
    }
}
