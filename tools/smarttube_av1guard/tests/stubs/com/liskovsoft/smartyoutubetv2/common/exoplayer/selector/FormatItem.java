package com.liskovsoft.smartyoutubetv2.common.exoplayer.selector;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
public interface FormatItem {
    String getFormatId();
    float getFrameRate();
    int getWidth();
    int getHeight();
    MediaTrack getTrack();
}
