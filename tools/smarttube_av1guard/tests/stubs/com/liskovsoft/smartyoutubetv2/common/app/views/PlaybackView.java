package com.liskovsoft.smartyoutubetv2.common.app.views;
import java.util.List;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
public interface PlaybackView {
    List<FormatItem> getVideoFormats();
    FormatItem getVideoFormat();
}
