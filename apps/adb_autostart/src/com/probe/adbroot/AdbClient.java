package com.probe.adbroot;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Minimal, dependency-free adb protocol client (no-auth path). */
public final class AdbClient {
    static final int A_CNXN = 0x4e584e43, A_OPEN = 0x4e45504f, A_OKAY = 0x59414b4f,
                     A_CLSE = 0x45534c43, A_WRTE = 0x45545257, A_AUTH = 0x48545541;

    static final class Msg { int cmd, a0, a1; byte[] data; }

    private static void send(OutputStream o, int cmd, int a0, int a1, byte[] d) throws Exception {
        int len = d == null ? 0 : d.length;
        int crc = 0; if (d != null) for (byte b : d) crc += (b & 0xff);
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd); h.putInt(a0); h.putInt(a1); h.putInt(len); h.putInt(crc); h.putInt(cmd ^ 0xffffffff);
        o.write(h.array()); if (len > 0) o.write(d); o.flush();
    }

    private static void readFully(InputStream i, byte[] buf) throws Exception {
        int off = 0; while (off < buf.length) { int r = i.read(buf, off, buf.length - off);
            if (r < 0) throw new Exception("EOF"); off += r; }
    }

    private static Msg read(InputStream i) throws Exception {
        byte[] hb = new byte[24]; readFully(i, hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg(); m.cmd = h.getInt(); m.a0 = h.getInt(); m.a1 = h.getInt();
        int len = h.getInt(); h.getInt(); h.getInt();
        m.data = new byte[len]; if (len > 0) readFully(i, m.data);
        return m;
    }

    /** Connect to 127.0.0.1:port, run one shell command, return {status marker}\n{output}. */
    public static String shell(String host, int port, String cmd) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 4000);
            s.setSoTimeout(6000);
            InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream();

            send(out, A_CNXN, 0x01000001, 256 * 1024,
                 "host::features=shell_v2,cmd\0".getBytes(StandardCharsets.UTF_8));

            int remote = 0; boolean connected = false;
            for (int guard = 0; guard < 8; guard++) {
                Msg m = read(in);
                if (m.cmd == A_CNXN) { connected = true; break; }
                if (m.cmd == A_AUTH) return "RESULT=AUTH_REQUIRED (server demands RSA key; ro.adb.secure=1)\n";
            }
            if (!connected) return "RESULT=NO_CNXN\n";

            send(out, A_OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int guard = 0; guard < 2000; guard++) {
                Msg m;
                try { m = read(in); } catch (Exception te) { break; }
                if (m.cmd == A_OKAY) { remote = m.a0; }
                else if (m.cmd == A_WRTE) {
                    remote = m.a0;
                    sb.append(new String(m.data, StandardCharsets.UTF_8));
                    send(out, A_OKAY, 1, remote, null);
                } else if (m.cmd == A_CLSE) {
                    send(out, A_CLSE, 1, remote, null); break;
                }
            }
            return "RESULT=OK\n" + sb;
        } catch (Exception e) {
            return "RESULT=EXCEPTION " + e.getClass().getSimpleName() + ": " + e.getMessage() + "\n";
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignore) {}
        }
    }
}
