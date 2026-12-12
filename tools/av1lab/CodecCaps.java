import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.VideoCapabilities;
import android.media.MediaCodecList;

public class CodecCaps {
    public static void main(String[] args) {
        String[] mimes = {"video/av01", "video/hevc", "video/x-vnd.on2.vp9",
                          "video/dolby-vision", "video/avc"};
        MediaCodecList list = new MediaCodecList(MediaCodecList.ALL_CODECS);
        for (MediaCodecInfo info : list.getCodecInfos()) {
            if (info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                boolean want = false;
                for (String m : mimes) if (m.equalsIgnoreCase(type)) want = true;
                if (!want) continue;
                StringBuilder sb = new StringBuilder();
                sb.append(info.getName()).append(" | ").append(type);
                try {
                    CodecCapabilities caps = info.getCapabilitiesForType(type);
                    VideoCapabilities v = caps.getVideoCapabilities();
                    if (v != null) {
                        sb.append(" | W=").append(v.getSupportedWidths())
                          .append(" H=").append(v.getSupportedHeights())
                          .append(" | 3840x2160=").append(v.isSizeSupported(3840, 2160))
                          .append(" | 1920x1080=").append(v.isSizeSupported(1920, 1080));
                    }
                    if (caps.profileLevels != null) {
                        sb.append(" | profiles=").append(caps.profileLevels.length);
                    }
                } catch (Exception e) {
                    sb.append(" | ERR ").append(e);
                }
                System.out.println(sb.toString());
            }
        }
    }
}
