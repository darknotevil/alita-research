package com.google.android.exoplayer2.util;
public class ParsableByteArray {
    public byte[] data;
    private int pos;
    public ParsableByteArray(byte[] bytes) { data = bytes; }
    public int getPosition() { return pos; }
    public void setPosition(int value) { pos = value; }
    public void skipBytes(int count) { pos += count; }
    public int readInt() { return ((data[pos++] & 255) << 24) | ((data[pos++] & 255) << 16)
            | ((data[pos++] & 255) << 8) | (data[pos++] & 255); }
}
