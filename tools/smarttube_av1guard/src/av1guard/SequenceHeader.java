package av1guard;

/** Reads the sequence prefix needed to decide the M7642 superblock-row limit.
 * Pure Java 8; no Android dependencies. Syntax: AV1 spec sections 5.5 and 5.5.3.
 */
public final class SequenceHeader {
    public final int superblockSize;
    public final int maxWidth;
    public final int maxHeight;

    private SequenceHeader(int sb, int width, int height) {
        superblockSize = sb;
        maxWidth = width;
        maxHeight = height;
    }

    public int rowsForHeight(int height) {
        if (height <= 0) throw new IllegalArgumentException("Missing frame height");
        return (height - 1) / superblockSize + 1;
    }

    /** Parse AV1CodecConfigurationRecord, not the surrounding MP4 box header.
     * Returns null for missing, malformed, unsupported or contradictory headers.
     */
    public static SequenceHeader fromAv1C(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 4 || offset > data.length - length) return null;
        if ((data[offset] & 255) != 0x81) return null; // marker=1, version=1
        final int end = offset + length;
        int pos = offset + 4;
        SequenceHeader found = null;
        try {
            while (pos < end) {
                int header = data[pos++] & 255;
                if ((header & 0x81) != 0) return null; // forbidden/reserved bits
                int type = (header >> 3) & 15;
                if ((header & 4) != 0) {
                    if (pos >= end || (data[pos++] & 7) != 0) return null;
                }
                long size = end - pos;
                if ((header & 2) != 0) {
                    size = 0;
                    boolean complete = false;
                    for (int n = 0; n < 8; n++) {
                        if (pos >= end) return null;
                        int next = data[pos++] & 255;
                        size |= (long) (next & 127) << (n * 7);
                        if ((next & 128) == 0) { complete = true; break; }
                    }
                    if (!complete) return null;
                }
                if (size > end - pos) return null;
                if (type == 1) {
                    SequenceHeader seq = parseSequence(data, pos, (int) size);
                    if (found != null && (seq.superblockSize != found.superblockSize
                            || seq.maxWidth != found.maxWidth || seq.maxHeight != found.maxHeight)) return null;
                    found = seq;
                }
                pos += (int) size;
            }
            return found;
        } catch (IllegalArgumentException truncated) {
            return null;
        }
    }

    private static SequenceHeader parseSequence(byte[] data, int offset, int length) {
        Bits b = new Bits(data, offset, length);
        int profile = b.read(3);
        boolean still = b.read(1) != 0;
        boolean reduced = b.read(1) != 0;
        if (profile > 2 || (reduced && !still)) throw new IllegalArgumentException("Invalid sequence");
        if (reduced) {
            b.skip(5);
        } else {
            boolean decoderModel = false;
            int bufferDelayBits = 0;
            if (b.read(1) != 0) { // timing_info_present_flag
                b.skip(32); // num_units_in_display_tick
                b.skip(32); // time_scale
                if (b.read(1) != 0) b.uvlc(); // equal_picture_interval
                decoderModel = b.read(1) != 0;
                if (decoderModel) {
                    bufferDelayBits = b.read(5) + 1;
                    b.skip(32 + 5 + 5);
                }
            }
            boolean displayDelay = b.read(1) != 0;
            int operatingPoints = b.read(5) + 1;
            for (int i = 0; i < operatingPoints; i++) {
                b.skip(12);
                if (b.read(5) > 7) b.skip(1);
                if (decoderModel && b.read(1) != 0) b.skip(bufferDelayBits * 2 + 1);
                if (displayDelay && b.read(1) != 0) b.skip(4);
            }
        }
        int widthBits = b.read(4) + 1;
        int heightBits = b.read(4) + 1;
        int width = b.read(widthBits) + 1;
        int height = b.read(heightBits) + 1;
        if (!reduced && b.read(1) != 0) b.skip(4 + 3);
        int sb = b.read(1) == 0 ? 64 : 128;
        return new SequenceHeader(sb, width, height);
    }

    private static final class Bits {
        private final byte[] data;
        private final int start;
        private final int length;
        private int position;

        Bits(byte[] data, int offset, int size) {
            this.data = data;
            start = offset;
            length = size * 8;
        }

        int read(int count) {
            if (count < 0 || count > 31 || position > length - count)
                throw new IllegalArgumentException("Truncated sequence");
            int value = 0;
            for (int i = 0; i < count; i++, position++)
                value = (value << 1) | ((data[start + (position >> 3)] >> (7 - (position & 7))) & 1);
            return value;
        }

        void skip(int count) {
            if (count < 0 || position > length - count)
                throw new IllegalArgumentException("Truncated sequence");
            position += count;
        }

        void uvlc() {
            int leadingZeros = 0;
            while (read(1) == 0) {
                if (++leadingZeros == 32) return; // AV1 uvlc maximum sentinel
            }
            skip(leadingZeros);
        }
    }
}
