package av1guard;

import android.util.Log;
import android.widget.Toast;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import java.util.List;

/** Handles only our typed exception, leaving normal SmartTube recovery alone. */
public final class Recovery {
    // 0 = unrelated error; 1 = restart engine with safe AV1; 2 = handled, stop.
    public static int onError(BasePlayerController controller, Throwable error) {
        Av1Guard.RowLimitException limit = null;
        for (int i = 0; error != null && i < 16; i++, error = error.getCause()) {
            if (error instanceof Av1Guard.RowLimitException) {
                limit = (Av1Guard.RowLimitException) error;
                break;
            }
        }
        if (limit == null) return 0;
        PlaybackView player = controller.getPlayer();
        if (player == null) return 2;
        List<FormatItem> formats = player.getVideoFormats();
        FormatItem best = null;
        if (formats != null) {
            for (FormatItem candidate : formats) {
                if (candidate == null || candidate.getTrack() == null
                        || !candidate.getTrack().isAV1Codec() || candidate.getHeight() <= 0
                        || candidate.getWidth() <= 0 || candidate.getHeight() > limit.safeHeight) continue;
                long pixels = (long) candidate.getWidth() * candidate.getHeight();
                long bestPixels = best == null ? -1 : (long) best.getWidth() * best.getHeight();
                if (pixels > bestPixels || (pixels == bestPixels
                        && candidate.getFrameRate() > best.getFrameRate())) best = candidate;
            }
        }
        FormatItem current = player.getVideoFormat();
        if (best == null || sameFormat(best, current)) {
            Log.w("Av1Guard", "No compatible AV1 alternative: " + limit.getMessage());
            Toast.makeText(controller.getContext(), "Нет совместимого AV1-варианта этого видео",
                    Toast.LENGTH_LONG).show();
            return 2; // Do not silently change codecs or loop client/engine retries.
        }
        PlayerData.instance(controller.getContext()).setTempVideoFormat(best);
        Log.i("Av1Guard", "AV1-only recovery: " + limit.getMessage()
                + " -> " + best.getFormatId() + " " + best.getWidth() + "x" + best.getHeight());
        Toast.makeText(controller.getContext(), "AV1: выбран совместимый вариант "
                + best.getWidth() + "×" + best.getHeight(), Toast.LENGTH_LONG).show();
        return 1;
    }

    private static boolean sameFormat(FormatItem a, FormatItem b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.getFormatId() != null && b.getFormatId() != null)
            return a.getFormatId().equals(b.getFormatId());
        // Local/unusual sources may have no ID. Do not restart indefinitely if
        // a reloaded safe-size representation still carries an unsafe sequence.
        return a.getWidth() == b.getWidth() && a.getHeight() == b.getHeight()
                && a.getFrameRate() == b.getFrameRate() && b.getTrack() != null
                && b.getTrack().isAV1Codec();
    }
}
