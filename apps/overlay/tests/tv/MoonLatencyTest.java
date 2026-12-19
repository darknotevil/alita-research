package local.mitv.diagnostics;

/** Moonlight latency broadcast sanitation and its HUD/log projection.
 *
 *  Compiled against the SDK android.jar, whose org.json is a compile-only stub
 *  that throws "Stub!" at runtime. The parser, TTL and formatter checks always
 *  run; the Telemetry render-order and LogLine projection checks run only when
 *  a real org.json is on the runtime classpath (see tests/run-tv-tests.sh
 *  ORG_JSON_JAR). */
public class MoonLatencyTest {
    static int checks=0;
    static void yes(boolean value,String what){if(!value)throw new AssertionError(what);checks++;}
    static boolean realOrgJson(){
        try{new org.json.JSONObject().put("probe",1);return true;}
        catch(Throwable stub){return false;}
    }
    static final long T=5000L,N=120,DEC=1000,HAND=700,POST=10600,READY=12300,TOTAL=13300,P95=15100;
    /** All extras present, measured at t=5000, received at 5000. */
    static MoonLatency good(long t,long received){
        return MoonLatency.parse(Long.valueOf(t),Long.valueOf(N),Long.valueOf(DEC),Long.valueOf(HAND),
            Long.valueOf(POST),Long.valueOf(READY),Long.valueOf(TOTAL),Long.valueOf(P95),received);
    }
    /** One extra replaced by null (missing, or a non-numeric value on the device). */
    static MoonLatency without(int drop,long received){
        Long t=drop==0?null:Long.valueOf(T),n=drop==1?null:Long.valueOf(N),dec=drop==2?null:Long.valueOf(DEC),
            hand=drop==3?null:Long.valueOf(HAND),post=drop==4?null:Long.valueOf(POST),ready=drop==5?null:Long.valueOf(READY),
            total=drop==6?null:Long.valueOf(TOTAL),p95=drop==7?null:Long.valueOf(P95);
        return MoonLatency.parse(t,n,dec,hand,post,ready,total,p95,received);
    }
    static MoonLatency withTimes(long dec,long hand,long post,long ready,long total,long p95,long received){
        return MoonLatency.parse(Long.valueOf(T),Long.valueOf(N),Long.valueOf(dec),Long.valueOf(hand),
            Long.valueOf(post),Long.valueOf(ready),Long.valueOf(total),Long.valueOf(p95),received);
    }
    static MoonLatency withN(long n,long received){
        return MoonLatency.parse(Long.valueOf(T),Long.valueOf(n),Long.valueOf(DEC),Long.valueOf(HAND),
            Long.valueOf(POST),Long.valueOf(READY),Long.valueOf(TOTAL),Long.valueOf(P95),received);
    }
    static void parseChecks(){
        yes(MoonLatency.ACTION.equals("local.mitv.diagnostics.MOON_LATENCY"),"action matches the broadcast contract");
        // Unit-carrying sample keys: the ms instant, the count, and µs medians.
        yes(MoonLatency.KEY_T.equals("moon_t_ms")&&MoonLatency.KEY_N.equals("moon_n"),"instant and count keys carry their units");
        for(String k:new String[]{MoonLatency.KEY_DEC,MoonLatency.KEY_HAND,MoonLatency.KEY_POST,MoonLatency.KEY_READY,MoonLatency.KEY_TOTAL,MoonLatency.KEY_P95})
            yes(k.startsWith("moon_")&&k.endsWith("_us"),"time keys are µs-suffixed: "+k);
        // A valid sample is kept field for field, integers exact.
        MoonLatency m=good(T,T);
        yes(m!=null&&m.t==T&&m.n==N&&m.dec==DEC&&m.hand==HAND&&m.post==POST&&m.ready==READY&&m.total==TOTAL&&m.p95==P95&&m.receivedElapsed==T,
            "valid sample keeps every value as-is");
        // Every one of the eight extras is required.
        for(int i=0;i<8;i++)yes(without(i,T)==null,"missing extra "+i+" drops the sample");
        // Same device monotonic clock: no future tolerance at all.
        yes(good(T+1,T)==null,"any future instant is refused");
        // Delivered staleness: a broadcast may not arrive after its display TTL.
        yes(good(T-MoonLatency.TTL_MS,T)!=null,"exactly TTL old at reception is accepted");
        yes(good(T-MoonLatency.TTL_MS-1,T)==null,"older than TTL at reception is stale");
        // Frame count: at least one PTS-matched frame.
        yes(withN(1,T)!=null,"one frame is a value");
        yes(withN(0,T)==null,"zero frames refused");
        yes(withN(-1,T)==null,"negative count refused");
        yes(withN(MoonLatency.MAX_N+1,T)==null,"absurd count refused");
        // Sanity ranges of the times.
        yes(withTimes(-1,HAND,POST,READY,TOTAL,P95,T)==null,"negative stage refused");
        yes(withTimes(DEC,HAND,POST,READY,TOTAL,MoonLatency.MAX_TIME_US+1,T)==null,"absurd p95 refused");
        yes(withTimes(0,0,0,0,0,0,T)!=null,"zero is a value, not a defect");
        // Display TTL from the measurement instant t: three seconds, then gone.
        yes(m.fresh(T)&&m.fresh(T+MoonLatency.TTL_MS),"alive through the TTL after t");
        yes(!m.fresh(T+MoonLatency.TTL_MS+1),"expired 3 s after t");
        yes(!m.fresh(T-1),"clock before the measurement is not fresh");
        // Formatters: ready→render and the total each on their own line, мс on each;
        // the p95 breakdown line stays as it was.
        yes(m.compact().equals("ML ПО  готов→рендер 12.3 мс\nвсего 13.3 мс"),"compact rows exact, мс on each: "+m.compact().replace('\n','|'));
        String f=m.full();
        yes(f.startsWith("Moonlight (программный замер): готов→рендер 12.3 мс\n всего 13.3 мс"),"full header exact, всего on the following line");
        yes(f.contains("\n p95 15.1 ms · кадров 120 · декод 1.0 · выдача 0.7 · вывод 10.6 ms"),"full p95 breakdown exact and preserved");
    }
    static org.json.JSONObject field(Object value,long sampled) throws org.json.JSONException {
        return new org.json.JSONObject().put("valid",value!=null)
            .put("value",value==null?org.json.JSONObject.NULL:value)
            .put("sampled_elapsed_ms",sampled).put("source","/proc/stat");
    }
    /** The publishSample attachment, mirrored: plain values with unit keys on a copy. */
    static org.json.JSONObject withMoon(org.json.JSONObject sample,MoonLatency m) throws org.json.JSONException {
        return sample.put(MoonLatency.KEY_T,m.t).put(MoonLatency.KEY_N,m.n)
            .put(MoonLatency.KEY_DEC,m.dec).put(MoonLatency.KEY_HAND,m.hand).put(MoonLatency.KEY_POST,m.post)
            .put(MoonLatency.KEY_READY,m.ready).put(MoonLatency.KEY_TOTAL,m.total).put(MoonLatency.KEY_P95,m.p95);
    }
    /** The GM label from a rendered HUD: the text right after the "· GM " marker. */
    static String gmTail(org.json.JSONObject json,long now,boolean compact) throws org.json.JSONException {
        String rendered=new Telemetry(json,now).render(compact,60f,now,null);
        int i=rendered.indexOf("· GM ");
        return i<0?"(no GM)":rendered.substring(i+2).split("\n",-1)[0].trim();
    }
    static void renderChecks() throws Exception {
        long now=5000L;
        MoonLatency m=good(now,now);
        Telemetry none=new Telemetry(new org.json.JSONObject(),now);
        // Without a broadcast: no Moonlight row anywhere.
        yes(!none.render(true,60f,now,null).contains("Moonlight")&&!none.render(true,60f,now,null).contains("ML ПО"),"compact without moon has no row");
        yes(!none.render(false,60f,now,null).contains("Moonlight"),"full without moon has no row");
        // With a fresh snapshot: compact appends two rows after SF; full moves всего
        // onto the following line and keeps the p95 breakdown line.
        String[] compact=none.render(true,60f,now,m).split("\n",-1);
        yes(compact[compact.length-2].equals("ML ПО  готов→рендер 12.3 мс")&&compact[compact.length-1].equals("всего 13.3 мс"),"compact moon rows are last, всего on the following line");
        yes(compact.length==9,"compact layout grows by exactly two rows");
        String full=none.render(false,60f,now,m);
        yes(full.contains("Moonlight (программный замер): готов→рендер 12.3 мс\n всего 13.3 мс\n"),"full moon header present, всего on the following line");
        yes(full.contains("\n p95 15.1 ms · кадров 120 · декод 1.0 · выдача 0.7 · вывод 10.6 ms"),"full moon p95 breakdown preserved");
        yes(full.indexOf("Moonlight")>full.indexOf("SF cadence"),"full moon block follows SF");
        // Expired snapshot (3 s of silence since t, e.g. HDMI input): the line disappears.
        MoonLatency old=good(now-MoonLatency.TTL_MS-1,now-MoonLatency.TTL_MS-1);
        yes(!none.render(true,60f,now,old).contains("ML ПО"),"expired moon drops from compact");
        yes(!none.render(false,60f,now,old).contains("Moonlight"),"expired moon drops from full");

        // Game mode beside MEMC: the existing-style numeric field pq_game_mode, 1/0.
        org.json.JSONObject gmOn=new org.json.JSONObject().put("pq_game_mode",field(Integer.valueOf(1),now));
        org.json.JSONObject gmOff=new org.json.JSONObject().put("pq_game_mode",field(Integer.valueOf(0),now));
        org.json.JSONObject gmOther=new org.json.JSONObject().put("pq_game_mode",field(Integer.valueOf(7),now));
        org.json.JSONObject gmStale=new org.json.JSONObject().put("pq_game_mode",field(Integer.valueOf(1),now-Telemetry.FIELD_STALE_MS-1));
        org.json.JSONObject gmInvalid=new org.json.JSONObject().put("pq_game_mode",field(null,now));
        String gmRow=new Telemetry(gmOn,now).render(true,60f,now,null).split("\n",-1)[1];
        yes(gmRow.equals("IP N/A · OP N/A · MEMC N/A · GM ON"),"compact GM rides the MEMC row: "+gmRow);
        yes(new Telemetry(gmOn,now).render(false,60f,now,null).contains("MEMC N/A (PQ) · GM ON\n"),"full GM rides the MEMC row");
        yes(gmTail(gmOn,now,true).equals("GM ON")&&gmTail(gmOn,now,false).equals("GM ON"),"1 is GM ON in both views");
        yes(gmTail(gmOff,now,true).equals("GM OFF")&&gmTail(gmOff,now,false).equals("GM OFF"),"0 is GM OFF in both views");
        yes(gmTail(none.json,now,true).equals("GM N/A")&&gmTail(none.json,now,false).equals("GM N/A"),"missing field is GM N/A in both views");
        yes(gmTail(gmOther,now,true).equals("GM N/A")&&gmTail(gmOther,now,false).equals("GM N/A"),"value outside 0/1 is GM N/A");
        yes(gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(1.5),now)),now,true).equals("GM N/A")
            &&gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(1.5),now)),now,false).equals("GM N/A"),"1.5 is GM N/A, not truncated to ON");
        yes(gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(-0.5),now)),now,true).equals("GM N/A")
            &&gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(-0.5),now)),now,false).equals("GM N/A"),"-0.5 is GM N/A, not truncated to OFF");
        yes(gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(0.5),now)),now,true).equals("GM N/A"),"0.5 is GM N/A");
        yes(gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(1.0),now)),now,true).equals("GM ON")
            &&gmTail(new org.json.JSONObject().put("pq_game_mode",field(Double.valueOf(0.0),now)),now,true).equals("GM OFF"),"exact 1.0/0.0 still ON/OFF");
        yes(gmTail(gmStale,now,true).equals("GM N/A")&&gmTail(gmStale,now,false).equals("GM N/A"),"stale flag is GM N/A");
        yes(gmTail(gmInvalid,now,true).equals("GM N/A")&&gmTail(gmInvalid,now,false).equals("GM N/A"),"invalid flag is GM N/A");

        // LogLine projection: moon keys are plain values with units and pass through intact.
        org.json.JSONObject sample=withMoon(new org.json.JSONObject()
            .put("type","sample").put("schema",1).put("sequence",7).put("sampled_elapsed_ms",now)
            .put("boot_id","b").put("collector_pid",1)
            .put("cpu_load_pct",field(Double.valueOf(12.3456),now))
            .put("pq_game_mode",field(Integer.valueOf(1),now)),m);
        String line=LogLine.render(sample);
        org.json.JSONObject out=new org.json.JSONObject(line);
        yes(out.getLong("moon_ready_us")==READY&&out.getLong("moon_total_us")==TOTAL&&out.getLong("moon_p95_us")==P95,
            "µs medians project as exact integers");
        yes(out.getLong("moon_t_ms")==now&&out.getLong("moon_n")==N,"instant and count project as-is");
        yes(out.getDouble("cpu_load_pct")==12.346,"collector field projection unchanged");
        yes(out.getLong("pq_game_mode")==1,"game-mode flag projects into the log as its value");
        yes(LogLine.bytes(line)<=LogLine.MAX_BYTES,"sample with moon stays in the logd budget");
        // Moon keys are not collector fields: absent from meta sources, why and t_.
        org.json.JSONObject meta=new org.json.JSONObject(LogLine.meta(sample,"0.1.10-alita",false));
        yes(meta.getJSONObject("sources").length()==2&&meta.getJSONObject("sources").has("pq_game_mode")
            &&!meta.getJSONObject("sources").has(MoonLatency.KEY_READY),
            "meta lists collector sources only");
        yes(!out.has("why")&&!out.has("t_"),"moon keys add no why or t_ entries");
        System.out.println("HUD render and log projection checks executed against a real org.json");
    }
    public static void main(String[] args) throws Exception {
        parseChecks();
        if(realOrgJson())renderChecks();
        else System.out.println("org.json on the runtime classpath is a compile-only stub; render checks skipped here");
        System.out.println(checks+" moon latency checks passed");
    }
}
