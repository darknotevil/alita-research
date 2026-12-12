package pq;
import java.lang.reflect.*;
/** Generic MtkTvConfig CLI: pq <g_config_id> [intValue]  — read, or set then re-read. */
public class Main {
  public static void main(String[] args) {
    int code = 0;
    if (args.length < 1) { System.out.println("usage: pq <g_config_id> [intValue]"); Runtime.getRuntime().halt(1); }
    String id = args[0];
    try {
      Class<?> c = Class.forName("com.mediatek.twoworlds.tv.MtkTvConfig");
      Object cfg = c.getMethod("getInstance").invoke(null);
      Method get = c.getMethod("getConfigValue", String.class);
      System.out.println(id + " BEFORE=" + get.invoke(cfg, id));
      if (args.length >= 2) {
        int v = Integer.parseInt(args[1]);
        Method set = c.getMethod("setConfigValue", String.class, int.class);
        Object ret = set.invoke(cfg, id, v);
        System.out.println(id + " SET_RET=" + ret + " AFTER=" + get.invoke(cfg, id));
      }
    } catch (Throwable t) {
      System.out.println("ERR:" + t); code = 2;
      for (Throwable x = t.getCause(); x != null; x = x.getCause()) System.out.println("CAUSE:" + x);
    }
    System.out.flush();
    Runtime.getRuntime().halt(code);
  }
}
