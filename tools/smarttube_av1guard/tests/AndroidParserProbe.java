import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Run with app_process and the patched APK on CLASSPATH. Does not instantiate a
 * codec, open a Surface, start an Activity or modify application preferences.
 */
public final class AndroidParserProbe {
    public static void main(String[] args) throws Exception {
        byte[] bytes = Files.readAllBytes(Paths.get(args[0]));
        Class<?> parsable = Class.forName("com.google.android.exoplayer2.util.ParsableByteArray");
        Object buffer = parsable.getConstructor(byte[].class).newInstance((Object)bytes);
        Class<?> dataClass = Class.forName("com.google.android.exoplayer2.extractor.mp4.AtomParsers$StsdData");
        Constructor<?> constructor = dataClass.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        Object data = constructor.newInstance(1);
        Class<?> atoms = Class.forName("com.google.android.exoplayer2.extractor.mp4.AtomParsers");
        Method parse = null;
        for (Method method : atoms.getDeclaredMethods()) {
            if (method.getName().equals("parseVideoSampleEntry")) parse=method;
        }
        if (parse == null) throw new AssertionError("Missing actual parser method");
        parse.setAccessible(true);
        String actual = "PASS";
        try {
            parse.invoke(null,buffer,0x61763031,0,bytes.length,1,0,null,data,0);
        } catch (InvocationTargetException wrapped) {
            Throwable error = wrapped.getCause();
            if (!error.getClass().getName().equals("av1guard.Av1Guard$RowLimitException"))
                throw wrapped;
            actual = "BLOCK";
            System.out.println(error.getMessage());
        }
        if (!actual.equals(args[1])) throw new AssertionError("Expected "+args[1]+", got "+actual);
        System.out.println("VERIFIED actual patched AtomParsers: "+args[0]+" -> "+actual);
    }
}
