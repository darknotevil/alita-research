package sr;
import java.lang.reflect.*;
import java.io.*;
public class Cap {
  public static void main(String[] a) {
    int code=0;
    try {
      int w=Integer.parseInt(a[0]), h=Integer.parseInt(a[1]);
      int type=a.length>2?Integer.parseInt(a[2]):0;
      int layer=a.length>3?Integer.parseInt(a[3]):0;
      String out=a.length>4?a[4]:"/data/local/tmp/cap.png";
      Class<?> c=Class.forName("mitv.impl.mtkimpl.MtkScreenCapture");
      Object inst=c.getMethod("getInstance").invoke(null);
      Method cap=c.getMethod("captureCurrentScreen", int.class,int.class,int.class,int.class,boolean.class);
      Object bmp=cap.invoke(inst, w,h,type,layer,false);
      if (bmp==null){ System.out.println("CAP_NULL"); }
      else {
        Class<?> bm=Class.forName("android.graphics.Bitmap");
        Class<?> cf=Class.forName("android.graphics.Bitmap$CompressFormat");
        Object png=Enum.valueOf((Class)cf,"PNG");
        FileOutputStream fos=new FileOutputStream(out);
        Object ok=bm.getMethod("compress", cf, int.class, OutputStream.class).invoke(bmp, png, 100, fos);
        fos.close();
        Object W=bm.getMethod("getWidth").invoke(bmp), H=bm.getMethod("getHeight").invoke(bmp);
        System.out.println("CAP_OK w="+W+" h="+H+" compress="+ok+" -> "+out);
      }
    } catch(Throwable t){ System.out.println("ERR:"+t); for(Throwable x=t.getCause();x!=null;x=x.getCause())System.out.println("CAUSE:"+x); code=2; }
    System.out.flush(); Runtime.getRuntime().halt(code);
  }
}
