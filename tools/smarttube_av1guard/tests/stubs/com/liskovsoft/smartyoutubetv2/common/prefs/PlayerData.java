package com.liskovsoft.smartyoutubetv2.common.prefs;
import android.content.Context;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
public class PlayerData {
    private static final PlayerData DATA = new PlayerData();
    public FormatItem selected;
    public static PlayerData instance(Context context) { return DATA; }
    public void setTempVideoFormat(FormatItem format) { selected = format; }
}
