import av1guard.SequenceHeader;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class SequenceProbe {
    public static void main(String[] args) throws Exception {
        byte[] bytes = Files.readAllBytes(Paths.get(args[0]));
        SequenceHeader info = SequenceHeader.fromAv1C(bytes, 0, bytes.length);
        if (info == null) {
            System.out.println("UNKNOWN");
        } else {
            System.out.println(info.superblockSize + " " + info.maxWidth + " " + info.maxHeight
                    + " " + info.rowsForHeight(info.maxHeight));
        }
    }
}
