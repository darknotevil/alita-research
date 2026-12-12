import android.media.MediaCodecList;
import android.media.MediaFormat;

public class PickTest {
    static void p(String mime, int w, int h) {
        MediaFormat f = MediaFormat.createVideoFormat(mime, w, h);
        String dec = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f);
        System.out.println(mime + " " + w + "x" + h + " -> " + dec);
    }
    public static void main(String[] a) {
        p("video/av01", 3840, 2160);
        p("video/av01", 1920, 1080);
        p("video/x-vnd.on2.vp9", 3840, 2160);
        p("video/hevc", 3840, 2160);
        p("video/dolby-vision", 3840, 2160);
        p("video/avc", 3840, 2160);
    }
}
