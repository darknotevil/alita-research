package av1guard;

import android.os.Build;
import android.util.Log;
import com.google.android.exoplayer2.ParserException;
import com.google.android.exoplayer2.util.ParsableByteArray;

/** Called while reading av1C, including MP4 initialization delivered over SABR. */
public final class Av1Guard {
    public static final int MAX_ROWS = 17;

    public static final class RowLimitException extends ParserException {
        public final int safeHeight;

        RowLimitException(String reason, int safeHeight) {
            super("AV1 superblock row limit: " + reason);
            this.safeHeight = safeHeight;
        }
    }

    /** No decoder/profile changes on other hardware; model spoofs do not affect this gate. */
    public static void check(ParsableByteArray bytes, int height) throws RowLimitException {
        if (!"m7642".equals(Build.HARDWARE)) return;
        int saved = bytes.getPosition(); // immediately after av1C atom's size/type
        int start = saved - 8;
        try {
            bytes.setPosition(start);
            int size = bytes.readInt();
            bytes.skipBytes(4);
            SequenceHeader seq = SequenceHeader.fromAv1C(bytes.data, saved, size - 8);
            int bound = seq == null ? height : Math.max(height, seq.maxHeight);
            int sb = seq == null ? 64 : seq.superblockSize;
            int rows = bound > 0 ? (bound - 1) / sb + 1 : 0;
            Log.i("Av1Guard", "AV1 init: height=" + height + " maxHeight="
                    + (seq == null ? "unknown" : seq.maxHeight) + " SB="
                    + (seq == null ? "unknown" : sb) + " rows=" + rows);
            if (bound <= 0 || rows > MAX_ROWS) {
                throw new RowLimitException("height=" + bound + " SB="
                        + (seq == null ? "unknown" : sb) + " rows=" + rows,
                        MAX_ROWS * sb);
            }
        } finally {
            bytes.setPosition(saved);
        }
    }
}
