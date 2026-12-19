package local.mitv.diagnostics;


/** Logcat projection: values only, reasons and foreign sample instants kept, numbers
 *  tidied, prose dropped, and every emitted line within the logd payload budget.
 *
 *  Compiled against the SDK android.jar, whose org.json is a compile-only stub. The
 *  pure checks always run; the projection checks run only when a real org.json is on
 *  the runtime classpath (see tests/run-tv-tests.sh ORG_JSON_JAR). */
public class LogLineTest {
    static int checks=0;
    static void yes(boolean value,String what){if(!value)throw new AssertionError(what);checks++;}
    static boolean realOrgJson(){
        try{new org.json.JSONObject().put("probe",1);return true;}
        catch(Throwable stub){return false;}
    }
    static org.json.JSONObject field(Object value,long sampled,String error) throws org.json.JSONException {
        org.json.JSONObject f=new org.json.JSONObject().put("valid",value!=null)
            .put("value",value==null?org.json.JSONObject.NULL:value).put("sampled_elapsed_ms",sampled).put("source","/procfixture");
        if(error!=null)f.put("error",error);
        return f;
    }
    static org.json.JSONObject fixture() throws Exception {
        org.json.JSONArray cores = new org.json.JSONArray();
        org.json.JSONArray freq = new org.json.JSONArray();
        for (int i=0; i<4; i++) {
            cores.put(new org.json.JSONObject().put("load_pct", 20.25+i));
            freq.put(1000000);
        }
        return new org.json.JSONObject().put("type","sample").put("schema",1)
            .put("sequence",1).put("sampled_elapsed_ms",1000).put("boot_id","test").put("collector_pid",42)
            .put("cpu_load_pct",field(57.7321,1000L,null)).put("ui_vsync_hz",field(120.0678,950L,null))
            .put("cpu_core_load_pct",field(cores,1000L,null)).put("cpu_freq_khz",field(freq,1000L,null))
            .put("cpu0_governor",field("interactive",1000L,null)).put("missing",field(null,1000L,"unavailable"))
            .put("collector_costs",new org.json.JSONObject()).put("notes",new String(new char[5200]).replace((char)0,'x'));
    }

    static void projectionChecks() throws Exception {
        org.json.JSONObject sample=fixture();
        String collectorLine=sample.toString();
        yes(LogLine.bytes(collectorLine)>5000,"collector fixture is the verbose 6 KB envelope");
        String line=LogLine.render(sample);
        int size=LogLine.bytes(line);
        yes(size<=LogLine.MAX_BYTES,"sample fits the logd payload budget ("+size+")");
        yes(size<2200,"prose is gone: "+size+" bytes instead of "+LogLine.bytes(collectorLine));
        org.json.JSONObject out=new org.json.JSONObject(line);
        for(String key:new String[]{"type","schema","sequence","sampled_elapsed_ms","boot_id","collector_pid"})
            yes(out.get(key).equals(sample.get(key)),"header key kept: "+key);
        yes(!line.contains("\"source\"")&&!line.contains("\"valid\"")&&!line.contains("collector_costs")&&!line.contains("\"notes\""),"envelope and prose are not sent");
        int fields=0;
        java.util.Iterator<String> keys=sample.keys();
        while(keys.hasNext())if(LogLine.isField(sample.get(keys.next())))fields++;
        yes(out.length()==sample.length()-2+(out.has("why")?1:0)+(out.has("t_")?1:0),"one key per field plus optional why and t_");
        // Valid values are inlined and tidied: fractions to 0.001, whole doubles as integers.
        yes(out.get("cpu_load_pct") instanceof Double&&out.getDouble("cpu_load_pct")==57.732,"load rounded to 0.001 ("+out.get("cpu_load_pct")+")");
        yes(out.get("ui_vsync_hz") instanceof Double&&out.getDouble("ui_vsync_hz")==120.068,"vsync rounded to 0.001");
        org.json.JSONArray freq=out.getJSONArray("cpu_freq_khz");
        boolean allLong=true;for(int i=0;i<freq.length();i++)allLong&=freq.get(i) instanceof Long||freq.get(i) instanceof Integer;
        yes(freq.length()==4&&allLong,"frequency array of integers");
        org.json.JSONArray cores=out.getJSONArray("cpu_core_load_pct");
        yes(cores.length()==4&&cores.getJSONObject(0).get("load_pct") instanceof Double,"nested core array tidied");
        yes(out.get("cpu0_governor").equals("interactive"),"string value kept");
        // Invalid values are null with the collector's reason, clipped, under why.
        int invalid=0;boolean reasonsOk=true;
        java.util.Iterator<String> it=out.keys();
        while(it.hasNext()){
            String key=it.next();Object v=out.get(key);
            if(v==org.json.JSONObject.NULL){
                invalid++;Object why=out.getJSONObject("why").opt(key);
                reasonsOk&=why instanceof String&&LogLine.bytes((String)why)<=LogLine.MAX_TEXT;
            }
        }
        yes(invalid>0&&reasonsOk,"every null carries a clipped reason ("+invalid+" invalid)");
        yes(!out.has("why")||out.getJSONObject("why").length()==invalid,"why holds invalid fields only");
        // A field sampled at another instant keeps it in t_; the others carry none.
        org.json.JSONObject aged=out.getJSONObject("t_");
        boolean agedOk=true;keys=sample.keys();
        while(keys.hasNext()){
            String key=keys.next();Object f=sample.get(key);
            if(!LogLine.isField(f)||!((org.json.JSONObject)f).optBoolean("valid",false))continue;
            long at=((org.json.JSONObject)f).getLong("sampled_elapsed_ms");
            agedOk&=at==sample.getLong("sampled_elapsed_ms")?!aged.has(key):aged.getLong(key)==at;
        }
        yes(aged.length()>0&&agedOk,"foreign sample instants are listed in t_ only");
        // Meta documents the vocabulary of a run: one source per field, inside budget.
        org.json.JSONObject meta=new org.json.JSONObject(LogLine.meta(sample,"0.1.6-alita",false));
        yes(meta.getString("type").equals("meta")&&meta.getString("app_version").equals("0.1.6-alita")&&!meta.getBoolean("hidden"),"meta header");
        yes(meta.getJSONObject("sources").length()==fields,"meta lists every field source");
        yes(LogLine.bytes(meta.toString())<=LogLine.MAX_BYTES,"meta fits the payload budget");
        yes(LogLine.bytes(LogLine.meta(sample,"0.1.6-alita",true))<=LogLine.MAX_BYTES,"hidden meta fits the payload budget");
        org.json.JSONObject verbose=new org.json.JSONObject();
        String longSource=new String(new char[300]).replace('\0','S');
        for(int i=0;i<80;i++)verbose.put("field_"+i,field(1,1000L,null).put("source",longSource+i));
        String dropped=LogLine.meta(verbose,"0.1.6-alita",false);
        org.json.JSONObject droppedOut=new org.json.JSONObject(dropped);
        yes(LogLine.bytes(dropped)<=LogLine.MAX_BYTES&&droppedOut.getBoolean("sources_dropped")&&!droppedOut.has("sources")&&droppedOut.getString("type").equals("meta"),"an oversized vocabulary leaves meta with a visible flag");
        String longStop=LogLine.stopped(3,9000L,new String(new char[500]).replace('\0','E'));
        yes(LogLine.bytes(longStop)<=170&&new org.json.JSONObject(longStop).getString("error").endsWith("…"),"a long stop reason is clipped");

        // Integer precision is never routed through a double.
        org.json.JSONObject pts=new org.json.JSONObject().put("video_pts_us",field(36000000001L,1000L,null));
        yes(new org.json.JSONObject(LogLine.render(pts)).getLong("video_pts_us")==36000000001L,"64-bit counters stay exact");
        // Nested cadence object: layer clipped, intervals rounded, whole numbers as integers.
        org.json.JSONObject cadence=new org.json.JSONObject().put("layer",new String(new char[200]).replace('\0','L'))
            .put("requested_ms",new org.json.JSONArray().put(33.3333333).put(50.0).put(16.6666667))
            .put("present_ms",new org.json.JSONArray()).put("requested_count",3).put("present_count",0);
        org.json.JSONObject withCadence=new org.json.JSONObject().put("sf_cadence",field(cadence,1000L,null));
        org.json.JSONObject cadenceOut=new org.json.JSONObject(LogLine.render(withCadence)).getJSONObject("sf_cadence");
        yes(LogLine.bytes(cadenceOut.getString("layer"))==LogLine.MAX_TEXT&&cadenceOut.getString("layer").endsWith("…"),"layer name clipped");
        org.json.JSONArray req=cadenceOut.getJSONArray("requested_ms");
        yes(req.get(0) instanceof Double&&req.getDouble(0)==33.333&&(req.get(1) instanceof Long||req.get(1) instanceof Integer)&&req.get(2) instanceof Double,"intervals tidied element by element");
        yes(cadenceOut.getJSONArray("present_ms").length()==0,"empty array kept empty");
        // Null value or no reason: still null; no empty why entries.
        org.json.JSONObject noReason=new org.json.JSONObject().put("a",field(null,1000L,null)).put("b",field(null,1000L,""));
        org.json.JSONObject noReasonOut=new org.json.JSONObject(LogLine.render(noReason));
        yes(noReasonOut.get("a")==org.json.JSONObject.NULL&&noReasonOut.get("b")==org.json.JSONObject.NULL&&!noReasonOut.has("why"),"nulls without a reason add no why block");
        org.json.JSONObject cOut=new org.json.JSONObject(LogLine.render(new org.json.JSONObject().put("c",field(org.json.JSONObject.NULL,1000L,"gone"))));
        yes(cOut.get("c")==org.json.JSONObject.NULL&&cOut.getJSONObject("why").getString("c").equals("gone"),"a present value of null is reported invalid with its reason");

        // Budget: reasons are dropped before any value; a record that still does not
        // fit becomes a visible marker, never a line logd would cut mid-JSON.
        org.json.JSONObject noisy=new org.json.JSONObject();
        for(int i=0;i<60;i++)noisy.put("invalid_field_"+i,field(null,1000L,new String(new char[5000]).replace('\0','E')));
        noisy.put("cpu_load_pct",field(12.3456,1000L,null)).put("sequence",7);
        String noisyLine=LogLine.render(noisy);
        org.json.JSONObject noisyOut=new org.json.JSONObject(noisyLine);
        yes(LogLine.bytes(noisyLine)<=LogLine.MAX_BYTES&&!noisyOut.has("why"),"oversized reasons are dropped to fit ("+LogLine.bytes(noisyLine)+")");
        boolean nulls=true;for(int i=0;i<60;i++)nulls&=noisyOut.get("invalid_field_"+i)==org.json.JSONObject.NULL;
        yes(nulls&&noisyOut.getDouble("cpu_load_pct")==12.346&&noisyOut.getLong("sequence")==7,"values survive without their reasons");
        org.json.JSONObject huge=new org.json.JSONObject();
        StringBuilder name=new StringBuilder();for(int i=0;i<30;i++)name.append('k');
        String text=new String(new char[80]).replace('\0','V');
        for(int i=0;i<300;i++)huge.put(name.toString()+i,field(text+i,1000L,null));
        huge.put("sequence",9).put("boot_id","fixture-boot");
        int unbudgeted=LogLine.bytes(LogLine.compact(huge).toString());
        String marker=LogLine.render(huge);
        org.json.JSONObject markerOut=new org.json.JSONObject(marker);
        yes(LogLine.bytes(markerOut.toString())<=LogLine.MAX_BYTES&&markerOut.getString("type").equals("overflow"),"unbudgetable record becomes an overflow marker");
        yes(unbudgeted>LogLine.MAX_BYTES&&markerOut.getLong("sequence")==9&&markerOut.getLong("unbudgeted_bytes")==unbudgeted,"marker keeps the header and the size of the record that could not be sent");
        yes(LogLine.bytes(LogLine.status(new org.json.JSONObject("{\"type\":\"status\",\"ready\":false,\"error\":\""+new String(new char[300]).replace('\0','x')+"\"}")))<=LogLine.MAX_BYTES,"status line is bounded");
        System.out.println("logcat projection checks executed against a real org.json ("+size+" bytes for the 6 KB fixture)");
    }
    public static void main(String[] args) throws Exception {
        yes(LogLine.TAG.equals("TvDiag"),"tag");
        yes(1+LogLine.TAG.length()+1+LogLine.MAX_BYTES+1<=4068,"budget covers priority, tag and terminators of the 4068-byte logd payload");
        yes(LogLine.clip("short").equals("short"),"short text untouched");
        String exact=new String(new char[LogLine.MAX_TEXT]).replace('\0','x');
        yes(LogLine.clip(exact).equals(exact),"text at the byte limit untouched");
        String longText=new String(new char[500]).replace('\0','x');
        yes(LogLine.bytes(LogLine.clip(longText))==LogLine.MAX_TEXT&&LogLine.clip(longText).endsWith("…"),"long ASCII text clipped to the byte limit with an ellipsis");
        String wide=new String(new char[100]).replace('\0','Я');
        yes(LogLine.bytes(LogLine.clip(wide))==79&&LogLine.clip(wide).length()==39,"two-byte text clipped by bytes, not characters");
        String triple=new String(new char[100]).replace('\0','\u70ed');
        yes(LogLine.bytes(LogLine.clip(triple))==78&&LogLine.clip(triple).length()==26,"three-byte text clipped by bytes, not characters");
        String pair=new String(new char[73]).replace('\0','a')+"\uD83D\uDE00\uD83D\uDE00tail";
        String clippedPair=LogLine.clip(pair);
        yes(LogLine.bytes(clippedPair)==LogLine.MAX_TEXT&&clippedPair.endsWith("\uD83D\uDE00…")&&clippedPair.length()==76,"clip keeps whole code points and stays within the byte limit");
        String edge=new String(new char[77]).replace('\0','a')+"\uD83D\uDE00";
        yes(LogLine.clip(edge).equals(new String(new char[77]).replace('\0','a')+"…"),"a pair that no longer fits is dropped whole");
        yes(LogLine.tidyDouble(57.7319587628866).equals(57.732),"fraction rounded to 0.001");
        yes(LogLine.tidyDouble(119.8800846).equals(119.88),"fractional hertz keep three decimals");
        yes(LogLine.tidyDouble(51.0).equals(51L)&&LogLine.tidyDouble(0.0004).equals(0L)&&LogLine.tidyDouble(-0.0).equals(0L),"whole doubles print as integers");
        yes(LogLine.tidyDouble(0.0015).equals(0.002)&&LogLine.tidyDouble(0.0035).equals(0.004),"ties at the third decimal round to even");
        yes(LogLine.tidyDouble(Double.NaN)==org.json.JSONObject.NULL&&LogLine.tidyDouble(Double.POSITIVE_INFINITY)==org.json.JSONObject.NULL,"non-finite numbers are null, never printed");
        yes(LogLine.stopped(41,9000L,null).equals("{\"type\":\"stopped\",\"last_sequence\":41,\"stopped_elapsed_ms\":9000}"),"stopped line without error");
        yes(LogLine.stopped(-1,9000L,"boom").equals("{\"type\":\"stopped\",\"last_sequence\":-1,\"stopped_elapsed_ms\":9000,\"error\":\"boom\"}"),"stopped line with error");
        if(realOrgJson())projectionChecks();
        else System.out.println("org.json on the runtime classpath is a compile-only stub; projection checks skipped here");
        System.out.println(checks+" logcat projection checks passed");
    }
}
