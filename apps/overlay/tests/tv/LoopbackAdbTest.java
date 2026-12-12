package local.mitv.diagnostics;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/** Host fake-peer tests: packet fragmentation, duplex control, refusal of AUTH. */
public class LoopbackAdbTest {
 static final int CNXN=0x4e584e43,OPEN=0x4e45504f,OKAY=0x59414b4f,WRTE=0x45545257,CLSE=0x45534c43,AUTH=0x48545541;
 static class Packet {int command,a0,a1;byte[] data;}
 static void full(InputStream i,byte[] b)throws IOException{int p=0;while(p<b.length){int n=i.read(b,p,b.length-p);if(n<0)throw new EOFException();p+=n;}}
 static Packet read(InputStream i)throws IOException{byte[] h=new byte[24];full(i,h);ByteBuffer b=ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);Packet p=new Packet();p.command=b.getInt();p.a0=b.getInt();p.a1=b.getInt();int n=b.getInt();b.getInt();b.getInt();p.data=new byte[n];full(i,p.data);return p;}
 static void send(OutputStream out,int c,int a0,int a1,byte[] data)throws IOException{int sum=0;for(byte b:data)sum+=b&255;ByteBuffer h=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);h.putInt(c).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(c^0xffffffff);out.write(h.array());out.write(data);out.flush();}
 static void assertTrue(boolean value)throws Exception{if(!value)throw new Exception("Assertion failed");}
 public static void main(String[] args)throws Exception{
  final AtomicReference<Throwable> error=new AtomicReference<>();
  try(final ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
   Thread peer=new Thread(()->{try(Socket s=server.accept()){
    InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
    assertTrue(read(in).command==CNXN);send(out,CNXN,0x01000000,4096,"device::\0".getBytes(StandardCharsets.UTF_8));
    Packet open=read(in);assertTrue(open.command==OPEN);send(out,OKAY,42,1,new byte[0]);
    byte[] data="{\"type\":\"sample\",\"value\":\"ТВ\"}\r\n".getBytes(StandardCharsets.UTF_8);
    // Deliberately split a multibyte character across ADB packets.
    int split=data.length-6;
    send(out,WRTE,42,1,java.util.Arrays.copyOfRange(data,0,split));assertTrue(read(in).command==OKAY);
    send(out,WRTE,42,1,java.util.Arrays.copyOfRange(data,split,data.length));assertTrue(read(in).command==OKAY);
    Packet ping=read(in);assertTrue(ping.command==WRTE && new String(ping.data,StandardCharsets.UTF_8).equals("PING\n"));send(out,OKAY,42,1,new byte[0]);
    Packet stop=read(in);assertTrue(stop.command==WRTE && new String(stop.data,StandardCharsets.UTF_8).equals("STOP\n"));send(out,OKAY,42,1,new byte[0]);send(out,CLSE,42,1,new byte[0]);assertTrue(read(in).command==CLSE);
   }catch(Throwable e){error.set(e);}});peer.start();
   final LoopbackAdb client=new LoopbackAdb("fixed command",server.getLocalPort());
   assertTrue(client.readLine().equals("{\"type\":\"sample\",\"value\":\"ТВ\"}"));
   Thread controls=new Thread(()->{try{client.command("PING");client.command("STOP");}catch(Throwable e){error.set(e);}});controls.start();
   assertTrue(client.readLine()==null);controls.join(5000);peer.join(5000);assertTrue(!controls.isAlive()&&!peer.isAlive());client.close();
  }
  if(error.get()!=null)throw new Exception(error.get());
  try(final ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
   Thread peer=new Thread(()->{try(Socket s=server.accept()){read(s.getInputStream());send(s.getOutputStream(),AUTH,1,0,new byte[20]);}catch(Throwable e){error.set(e);}});peer.start();
   boolean refused=false;try{new LoopbackAdb("fixed command",server.getLocalPort());}catch(IOException e){refused=e.getMessage().contains("authentication");}assertTrue(refused);peer.join(5000);
  }
  if(error.get()!=null)throw new Exception(error.get());
  System.out.println("Loopback ADB duplex/UTF8/close/AUTH tests passed");
 }
}
