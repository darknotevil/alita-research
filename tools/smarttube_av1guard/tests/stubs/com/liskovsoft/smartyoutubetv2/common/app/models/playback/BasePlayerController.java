package com.liskovsoft.smartyoutubetv2.common.app.models.playback;
import android.content.Context;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
public abstract class BasePlayerController {
    public abstract PlaybackView getPlayer();
    public abstract Context getContext();
}
