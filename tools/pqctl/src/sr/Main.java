package sr;
import java.lang.reflect.*;
public class Main {
  public static void main(String[] args) {
    String id = "g_video__vid_super_resolution";
    int code = 0;
    try {
      Class<?> c = Class.forName("com.mediatek.twoworlds.tv.MtkTvConfig");
      Object cfg = c.getMethod("getInstance").invoke(null);
      Method get = c.getMethod("getConfigValue", String.class);
      System.out.println("SR_BEFORE=" + get.invoke(cfg, id));
      if (args.length >= 1) {
        int v = Integer.parseInt(args[0]);
        Method set = c.getMethod("setConfigValue", String.class, int.class);
        Object ret = set.invoke(cfg, id, v);
        System.out.println("SR_SET_RET=" + ret + " SR_AFTER=" + get.invoke(cfg, id));
      }
    } catch (Throwable t) {
      System.out.println("ERR:" + t); code = 2;
      for (Throwable x = t.getCause(); x != null; x = x.getCause()) System.out.println("CAUSE:" + x);
    }
    System.out.flush();
    Runtime.getRuntime().halt(code);   // force VM termination (tvapi keeps non-daemon threads)
  }
}
