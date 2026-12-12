package fapi;
import java.lang.reflect.*;
/** Factory display HIDL CLI: fapi <attrType> [value] — getPictureParam / setPictureParam via MtkTvFApiDisplayWrapper. */
public class Main {
  public static void main(String[] args) {
    int code = 0;
    if (args.length < 1) { System.out.println("usage: fapi <attrType> [value]"); Runtime.getRuntime().halt(1); }
    try {
      Class<?> c = Class.forName("com.mediatek.twoworlds.factory.clientwrapper.MtkTvFApiDisplayWrapper");
      Object w = c.getMethod("getInstance").invoke(null);
      int attr = Integer.parseInt(args[0]);
      try { Method g = c.getMethod("getPictureParam", int.class); System.out.println("attr " + attr + " GET=" + g.invoke(w, attr)); }
      catch (NoSuchMethodException e) { System.out.println("no getPictureParam"); }
      if (args.length >= 2) {
        Method s = c.getMethod("setPictureParam", int.class, int.class);
        System.out.println("attr " + attr + " SET(" + args[1] + ")=" + s.invoke(w, attr, Integer.parseInt(args[1])));
        try { Method g = c.getMethod("getPictureParam", int.class); System.out.println("attr " + attr + " AFTER=" + g.invoke(w, attr)); } catch (NoSuchMethodException e) {}
      }
    } catch (Throwable t) { System.out.println("ERR:" + t); code = 2; for (Throwable x = t.getCause(); x != null; x = x.getCause()) System.out.println("CAUSE:" + x); }
    System.out.flush(); Runtime.getRuntime().halt(code);
  }
}
