import av1guard.Av1Guard;
import av1guard.Recovery;
import android.content.Context;
import android.os.Build;
import com.google.android.exoplayer2.util.ParsableByteArray;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

public final class GuardHarness {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Item implements FormatItem {
        final String id;
        final int w,h;
        final boolean av1;
        Item(String id,int w,int h,boolean av1) { this.id=id;this.w=w;this.h=h;this.av1=av1; }
        public String getFormatId() { return id; }
        public float getFrameRate() { return 24; }
        public int getWidth() { return w; }
        public int getHeight() { return h; }
        public MediaTrack getTrack() { return new MediaTrack(av1); }
    }

    private static final class Controller extends BasePlayerController implements PlaybackView {
        List<FormatItem> formats;
        FormatItem current;
        public PlaybackView getPlayer() { return this; }
        public Context getContext() { return null; }
        public List<FormatItem> getVideoFormats() { return formats; }
        public FormatItem getVideoFormat() { return current; }
    }

    public static void main(String[] args) throws Exception {
        byte[] config = Files.readAllBytes(Paths.get(args[0]));
        byte[] atom = new byte[config.length+8];
        int n = atom.length;
        atom[0]=(byte)(n>>24);atom[1]=(byte)(n>>16);atom[2]=(byte)(n>>8);atom[3]=(byte)n;
        atom[4]='a';atom[5]='v';atom[6]='1';atom[7]='C';
        System.arraycopy(config,0,atom,8,config.length);
        ParsableByteArray buffer = new ParsableByteArray(atom);
        buffer.setPosition(8);
        Av1Guard.RowLimitException blocked = null;
        try { Av1Guard.check(buffer,2160); }
        catch (Av1Guard.RowLimitException expected) { blocked=expected; }
        require(blocked != null && blocked.safeHeight==1088,"4K SB64 must reject with safe AV1 height");
        require(buffer.getPosition()==8,"Parser cursor must be restored on rejection");

        byte[] goodConfig = Files.readAllBytes(Paths.get(args[1]));
        byte[] goodAtom = new byte[goodConfig.length+8];
        int goodSize=goodAtom.length;
        goodAtom[0]=(byte)(goodSize>>24);goodAtom[1]=(byte)(goodSize>>16);
        goodAtom[2]=(byte)(goodSize>>8);goodAtom[3]=(byte)goodSize;
        System.arraycopy(goodConfig,0,goodAtom,8,goodConfig.length);
        ParsableByteArray goodBuffer=new ParsableByteArray(goodAtom);
        goodBuffer.setPosition(8);
        Av1Guard.check(goodBuffer,2160);
        require(goodBuffer.getPosition()==8,"4K SB128 must pass without moving parser cursor");

        ParsableByteArray unknown=new ParsableByteArray(new byte[]{0,0,0,12,97,118,49,67,(byte)129,0,0,0});
        unknown.setPosition(8);
        Av1Guard.check(unknown,1080);
        try {
            Av1Guard.check(unknown,2160);
            throw new AssertionError("Unknown 4K sequence must not be treated as safe SB128");
        } catch (Av1Guard.RowLimitException expected) {
            require(expected.safeHeight==1088,"Unknown must have a conservative per-stream limit");
        }

        Build.HARDWARE="other";
        Av1Guard.check(buffer,2160);
        require(buffer.getPosition()==8,"Other hardware is untouched");
        Build.HARDWARE="m7642";

        Controller c = new Controller();
        Item fourK=new Item("401",3840,2160,true), hd=new Item("399",1920,1080,true);
        c.current=fourK;
        c.formats=Arrays.asList(fourK,new Item("400",2560,1440,true),hd,
                              new Item("398",1280,720,true),new Item("313",3840,2160,false));
        require(Recovery.onError(c,new java.io.IOException(blocked))==1,"Wrapped guard must recover");
        require(PlayerData.instance(null).selected==hd,"Must keep AV1 and choose highest safe resolution");
        c.current=hd;
        require(Recovery.onError(c,blocked)==2,"Repeated same-format errors must stop, not loop");
        c.current=fourK;
        c.formats=Arrays.asList(new Item("313",3840,2160,false));
        require(Recovery.onError(c,blocked)==2,"No safe AV1 must not select VP9/H264");
        c.current=new Item(null,1920,1080,true);
        c.formats=Arrays.asList(new Item(null,1920,1080,true));
        require(Recovery.onError(c,blocked)==2,"Missing format IDs must not create a restart loop");
        require(Recovery.onError(c,new java.io.IOException("network"))==0,"Unrelated recovery unchanged");
        System.out.println("PASS: SB64 rejection, SB128 4K retention, unknown headers, cursor, hardware scope, AV1-only recovery, retry bound");
    }
}
