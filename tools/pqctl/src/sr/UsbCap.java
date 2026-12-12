package sr;
import java.lang.reflect.*;
import java.io.File;
public class UsbCap {
  public static void main(String[] a) {
    int code=0;
    try {
      String path=a[0];
      int mode=a.length>1?Integer.parseInt(a[1]):2;
      Class<?> types=Class.forName("com.mediatek.twoworlds.factory.common.MtkTvFApiDisplayTypes$EnumCaptureType");
      Object[] vals=(Object[])types.getMethod("values").invoke(null);
      Object e=vals[mode];
      Class<?> w=Class.forName("com.mediatek.twoworlds.factory.clientwrapper.MtkTvFApiDisplayWrapper");
      Object inst=w.getMethod("getInstance").invoke(null);
      Method m=w.getMethod("captureScreenToUsb", String.class, types);
      Object ret=m.invoke(inst, path, e);
      File f=new File(path);
      System.out.println("USBCAP ret="+ret+" mode="+mode+" file_exists="+f.exists()+" len="+(f.exists()?f.length():-1)+" -> "+path);
    } catch(Throwable t){ System.out.println("ERR:"+t); for(Throwable x=t.getCause();x!=null;x=x.getCause())System.out.println("CAUSE:"+x); code=2; }
    System.out.flush(); Runtime.getRuntime().halt(code);
  }
}
