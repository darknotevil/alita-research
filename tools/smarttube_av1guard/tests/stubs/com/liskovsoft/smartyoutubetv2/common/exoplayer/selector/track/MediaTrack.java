package com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track;
public class MediaTrack {
    private final boolean av1;
    public MediaTrack(boolean av1) { this.av1 = av1; }
    public boolean isAV1Codec() { return av1; }
}
