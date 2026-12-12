package alita.overlay;

/** A missing/empty vendor DMS endpoint is probed once per collector session. */
public final class DmsTextProbe {
    public interface Reader { String read() throws Exception; }
    private static final long INTERVAL_MS=2000;
    private boolean probed,suspended;
    private long sampledAt=-1,readCount;
    private String text="",error="not sampled";
    public void poll(long now,Reader reader) {
        if(suspended || (probed && now>=sampledAt && now-sampledAt<INTERVAL_MS))return;
        probed=true;sampledAt=now;readCount++;
        try{
            String result=reader.read();
            if(result==null || result.trim().isEmpty()){
                text="";suspended=true;
                error="DMS endpoint returned empty; further polling suspended until collector restart";
            }else{text=result;error=null;}
        }catch(Exception e){
            text="";suspended=true;
            error="DMS read failed; further polling suspended until collector restart: "+e.getClass().getSimpleName();
        }
    }
    public String text(){return text;}
    public String error(){return error;}
    public boolean suspended(){return suspended;}
    public long sampledAt(){return sampledAt;}
    public long readCount(){return readCount;}
}
