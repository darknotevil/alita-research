package local.mitv.diagnostics;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Streaming ADB protocol client (spake2-free adb connect flow), no external dependency.
 * Fixed loopback endpoint, legacy shell stream, explicit WRTE acknowledgements.
 * AUTH is refused rather than silently accepting a new host key or changing adbd.
 */
final class LoopbackAdb implements Closeable {
    private static final int CNXN=0x4e584e43,OPEN=0x4e45504f,OKAY=0x59414b4f,
            CLSE=0x45534c43,WRTE=0x45545257,AUTH=0x48545541;
    private final Socket socket=new Socket();
    private final InputStream in;
    private final OutputStream out;
    private final Object writes=new Object(), acknowledgements=new Object();
    private final ByteArrayOutputStream partial=new ByteArrayOutputStream();
    private final java.util.ArrayDeque<String> lines=new java.util.ArrayDeque<>();
    private int remote;
    private volatile boolean closed,pending;
    private static final class Packet {int command,a0,a1;byte[] data;}

    LoopbackAdb(String command)throws IOException {this(command,5555);}
    // Package-private port injection exists only for a host fake-peer test. Production always uses5555.
    LoopbackAdb(String command,int port)throws IOException {
        try {
            socket.connect(new InetSocketAddress("127.0.0.1",port),4000);
            socket.setSoTimeout(10000);socket.setTcpNoDelay(true);
            in=socket.getInputStream();out=socket.getOutputStream();
            send(CNXN,0x01000000,4096,"host::\0".getBytes(StandardCharsets.UTF_8));
            Packet p=read();
            if(p.command==AUTH)throw new IOException("Local ADB requires authentication; existing no-auth connection unavailable");
            if(p.command!=CNXN)throw new IOException("ADB handshake failed");
            send(OPEN,1,0,("shell:"+command+"\0").getBytes(StandardCharsets.UTF_8));
            p=read();
            if(p.command==CLSE)throw new IOException("ADB refused collector shell");
            if(p.command!=OKAY || p.a1!=1)throw new IOException("ADB stream open failed");
            remote=p.a0;
        }catch(IOException e){try{socket.close();}catch(IOException ignored){}throw e;}
    }
    private static void fully(InputStream input,byte[] buf)throws IOException {
        int offset=0;while(offset<buf.length){int n=input.read(buf,offset,buf.length-offset);if(n<0)throw new EOFException();offset+=n;}
    }
    private Packet read()throws IOException {
        byte[] raw=new byte[24];fully(in,raw);
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        Packet p=new Packet();p.command=b.getInt();p.a0=b.getInt();p.a1=b.getInt();
        int count=b.getInt(),sum=b.getInt(),magic=b.getInt();
        if(count<0 || count>1024*1024 || magic!=(p.command^0xffffffff))throw new IOException("Invalid ADB packet");
        p.data=new byte[count];fully(in,p.data);
        // Legacy protocol must include checksums. ADB1.0.1 peers may send zero.
        int actual=0;for(byte value:p.data)actual+=value&255;
        if(sum!=0 && sum!=actual)throw new IOException("ADB checksum mismatch");
        return p;
    }
    private void send(int command,int a0,int a1,byte[] data)throws IOException {
        synchronized(writes){
            if(closed)throw new EOFException("ADB stream closed");
            int sum=0,count=data==null?0:data.length;if(data!=null)for(byte b:data)sum+=b&255;
            ByteBuffer h=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            h.putInt(command).putInt(a0).putInt(a1).putInt(count).putInt(sum).putInt(command^0xffffffff);
            out.write(h.array());if(count>0)out.write(data);out.flush();
        }
    }
    void command(String value)throws IOException {
        if(!"PING".equals(value) && !"STOP".equals(value))throw new IOException("Unsupported collector control");
        synchronized(acknowledgements){
            long until=System.currentTimeMillis()+3000;
            while(pending && !closed){long wait=until-System.currentTimeMillis();if(wait<=0)throw new IOException("ADB control acknowledgement timed out");try{acknowledgements.wait(wait);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException(e);}}
            if(closed)throw new EOFException();pending=true;
            try{send(WRTE,1,remote,(value+"\n").getBytes(StandardCharsets.UTF_8));}catch(IOException e){pending=false;throw e;}
        }
    }
    String readLine()throws IOException {
        while(lines.isEmpty() && !closed){
            Packet p=read();
            if(p.command==WRTE && p.a0==remote && p.a1==1){
                for(byte value:p.data){
                    if(value=='\n'){
                        String s=new String(partial.toByteArray(),StandardCharsets.UTF_8);partial.reset();
                        lines.add(s.endsWith("\r")?s.substring(0,s.length()-1):s);
                    }else{if(partial.size()>=65536)throw new IOException("Collector line too long");partial.write(value);}
                }
                send(OKAY,1,remote,null);
            }else if(p.command==OKAY && p.a0==remote && p.a1==1){
                synchronized(acknowledgements){pending=false;acknowledgements.notifyAll();}
            }else if(p.command==CLSE){
                try{send(CLSE,1,remote,null);}catch(IOException ignored){}
                close();
            }else if(p.command==AUTH)throw new IOException("Unexpected ADB authentication request");
        }
        return lines.poll();
    }
    public void close()throws IOException {
        closed=true;
        synchronized(acknowledgements){pending=false;acknowledgements.notifyAll();}
        socket.close();
    }
}
