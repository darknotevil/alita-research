package sr;
import java.lang.reflect.*;
public class Frz {
  public static void main(String[] a) {
    int code=0;
    try {
      String pass=a[0];
      boolean flag=a.length>1 && "1".equals(a[1]);
      Class<?> c=Class.forName("com.mediatek.twoworlds.tv.MtkTvAVMode");
      Object inst=c.getMethod("getInstance").invoke(null);
      Method set=c.getMethod("setFreeze", String.class, boolean.class);
      Object ret=set.invoke(inst, pass, flag);
      Method is=c.getMethod("isFreeze", String.class);
      Object now=is.invoke(inst, pass);
      System.out.println("FREEZE ret="+ret+" isFreeze="+now+" pass="+pass+" flag="+flag);
    } catch(Throwable t){ System.out.println("ERR:"+t); for(Throwable x=t.getCause();x!=null;x=x.getCause())System.out.println("CAUSE:"+x); code=2; }
    System.out.flush(); Runtime.getRuntime().halt(code);
  }
}
