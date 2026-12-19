package local.mitv.diagnostics;


/** Per-core overlay row presentation: fixed-width cells, N/A cells, and
 * row order CPU(+temp) -> per-core -> GPU -> RAM.
 *
 * Compiled against the SDK android.jar, whose org.json is a compile-only stub
 * that throws "Stub!" at runtime. The pure cell/row checks always run; the
 * end-to-end render checks run only when a real org.json implementation is on
 * the runtime classpath (see tests/run-tv-tests.sh ORG_JSON_JAR). */
public class CpuCoreRowTest {
    static int checks=0;
    static void yes(boolean value,String what){if(!value)throw new AssertionError(what);checks++;}
    static boolean realOrgJson(){
        try{new org.json.JSONObject().put("probe",1);return true;}
        catch(Throwable stub){return false;}
    }
    static org.json.JSONArray coresField(Object[][] idLoad) throws org.json.JSONException {
        org.json.JSONArray out=new org.json.JSONArray();
        for(Object[] e:idLoad){
            org.json.JSONObject c=new org.json.JSONObject().put("id",((Number)e[0]).intValue());
            if(e[1]==null)c.put("load_pct",org.json.JSONObject.NULL);
            else if(e[1] instanceof Number)c.put("load_pct",((Number)e[1]).doubleValue());
            else c.put("load_pct",e[1]);
            out.put(c);
        }
        return out;
    }
    static org.json.JSONObject field(org.json.JSONArray value,long sampled) throws org.json.JSONException {
        return new org.json.JSONObject().put("valid",true).put("value",value)
            .put("sampled_elapsed_ms",sampled).put("source","/proc/stat");
    }
    static org.json.JSONObject numField(double value,long sampled) throws org.json.JSONException {
        return new org.json.JSONObject().put("valid",true).put("value",value)
            .put("sampled_elapsed_ms",sampled).put("source","probe");
    }
    /** Видеотракт presentation: fresh vendor bridge metadata names the video path
     * (MStar) without claiming a measured FPS; unavailable/expired samples are N/A
     * with no bare fps; DMS numbers stay under their own label. */
    static void videoPathChecks() throws Exception {
        // fresh bridge sample + DMS: compact names the path, keeps DMS numeric
        org.json.JSONObject fresh=new org.json.JSONObject()
            .put("video_source_millihz",numField(60000,1000L))
            .put("dms_input_millihz",numField(60000,1000L))
            .put("dms_output_millihz",numField(120000,1000L));
        Telemetry t=new Telemetry(fresh,1000L);
        String[] compact=t.render(true,60f,1000L).split("\n",-1);
        yes(compact[0].equals("HWC N/A · Видеотракт MStar · DMS 60.000 → 120.000 fps"),"compact fresh bridge is MStar status, DMS stays numeric");
        String full=t.render(false,60f,1000L);
        yes(full.contains("Видеотракт MStar: активен\n"),"full fresh bridge says активен");
        yes(full.contains("Метаданные MStar: 60.000 fps\n"),"vendor rate lives under the explicit metadata label");
        yes(full.contains("Видео DMS: 60.000 → 120.000 fps\n"),"full DMS stays separately labeled");
        yes(full.indexOf("Видеотракт MStar")<full.indexOf("Метаданные MStar"),"trunk status precedes the metadata line");
        // absent bridge: no fps claim anywhere; DMS alone stays numeric and labeled
        Telemetry miss=new Telemetry(new org.json.JSONObject()
            .put("dms_input_millihz",numField(60000,1000L))
            .put("dms_output_millihz",numField(120000,1000L)),1000L);
        yes(miss.render(true,60f,1000L).split("\n",-1)[0].equals("HWC N/A · Видеотракт N/A · DMS 60.000 → 120.000 fps"),"compact absent bridge is N/A, DMS kept");
        String mf=miss.render(false,60f,1000L);
        yes(mf.contains("Видеотракт: N/A\n"),"full absent bridge is N/A");
        yes(mf.contains("Метаданные MStar: N/A\n"),"metadata N/A carries no bare fps");
        yes(!mf.contains("Видео (bridge)"),"old unlabeled bridge fps line is gone");
        // expired bridge sample through the shared freshness gate; DMS genuinely fresh
        // (8000 ms sample vs now 9000 ms) and asserted retained
        org.json.JSONObject expired=new org.json.JSONObject()
            .put("video_source_millihz",numField(60000,0L))
            .put("dms_input_millihz",numField(60000,8000L))
            .put("dms_output_millihz",numField(120000,8000L));
        Telemetry old=new Telemetry(expired,9000L);
        String[] oc=old.render(true,60f,9000L).split("\n",-1);
        yes(oc[0].equals("HWC N/A · Видеотракт N/A · DMS 60.000 → 120.000 fps"),"stale bridge is N/A in compact, fresh DMS retained");
        String of=old.render(false,60f,9000L);
        yes(of.contains("Видеотракт: N/A\n")&&of.contains("Метаданные MStar: N/A\n"),"stale bridge is N/A in full view");
        yes(of.contains("Видео DMS: 60.000 → 120.000 fps\n")&&!of.contains("Метаданные MStar: 60.000"),"stale metadata hides its number while DMS stays");
        // invalid bridge field: same N/A treatment, no leak of the numeric value
        org.json.JSONObject invalid=new org.json.JSONObject().put("video_source_millihz",
            new org.json.JSONObject().put("valid",false).put("value",60000).put("sampled_elapsed_ms",1000L));
        String inv=new Telemetry(invalid,1000L).render(false,60f,1000L);
        yes(inv.contains("Видеотракт: N/A\n")&&!inv.contains("60.000"),"invalid bridge field never shows its number");
        // fresh bridge without DMS: no DMS label in compact
        Telemetry bare=new Telemetry(new org.json.JSONObject().put("video_source_millihz",numField(60000,1000L)),1000L);
        yes(bare.render(true,60f,1000L).split("\n",-1)[0].equals("HWC N/A · Видеотракт MStar"),"compact without DMS omits the DMS label");
        System.out.println("video-path presentation checks executed against a real org.json");
    }
    static void renderChecks() throws Exception {
        // All other inputs absent -> their cells are N/A; only per-core values are set.
        org.json.JSONObject sample=new org.json.JSONObject()
            .put("cpu_core_load_pct",field(coresField(new Object[][]{
                {0,5.4},{1,3.0},{2,100.0},{3,null}}),1000L));
        Telemetry t=new Telemetry(sample,1000L);
        String[] compact=t.render(true,60f,1000L).split("\n",-1);
        yes(compact.length==7,"compact layout has seven rows");
        yes(compact[2].startsWith("CPU ")&&compact[2].endsWith(" · N/A"),"compact CPU row keeps the aggregate+temp position (temp N/A in this fixture)");
        yes(compact[3].equals("C0   5% C1   3% C2 100% C3  N/A"),"compact per-core row is the fixed-width cells");
        yes(compact[4].startsWith("GPU "),"GPU row follows per-core row");
        yes(compact[5].startsWith("RAM "),"RAM row precedes the SF cadence row");
        yes(compact[6].equals("SF N/A"),"absent sf_cadence is a compact N/A row");
        org.json.JSONObject clocks=new org.json.JSONObject();
        Telemetry gpuView=new Telemetry(clocks,1000L);
        yes(gpuView.gpuClock(1000L,true).equals("N/A"),"missing both clocks");
        clocks.put("gpu_freq_mhz",field(null,1000L).put("value",552));
        yes(gpuView.render(true,60f,1000L).contains("552 MHz DRV"),"legacy collector");
        clocks.put("gpu_pll_mhz",field(null,1000L).put("value",564));
        yes(gpuView.render(false,60f,1000L).contains("564 MHz PLL · 552 MHz DRV"),"show mismatch");
        yes(gpuView.gpuClock(1000L,true).equals("564 MHz PLL"),"compact PLL");
        clocks.put("gpu_freq_mhz",field(null,8000L).put("value",552));
        yes(gpuView.gpuClock(8000L,false).equals("552 MHz DRV"),"expired PLL");
        clocks.put("gpu_pll_mhz",field(null,8000L).put("value",552));
        yes(gpuView.gpuClock(8000L,false).equals("552 MHz PLL"),"equal fields");
        clocks.getJSONObject("gpu_pll_mhz").put("valid",false);
        yes(gpuView.gpuClock(8000L,true).equals("552 MHz DRV"),"unloaded probe");
        gpuView=new Telemetry(clocks,8000L);
        clocks.put("cpu0_governor",field(null,8000L).put("value","interactive"));
        clocks.put("cpu0_max_khz",field(null,8000L).put("value",1300000));
        yes(gpuView.render(false,60f,8000L).contains("Policy 0: interactive · max 1300 MHz"),"policy and cap");
        yes(!gpuView.render(true,60f,8000L).contains("Policy 0:"),"compact row count preserved");
        yes(gpuView.policy0(15000L).isEmpty(),"expired policy");
        // Voltage present -> mean of Det_*_avg appended to the CPU row.
        org.json.JSONArray mv=new org.json.JSONArray();for(int v:new int[]{1083,1083,1084,1082})mv.put(v);
        org.json.JSONObject withVolt=new org.json.JSONObject(sample.toString())
            .put("cpu_volt_mv",field(mv,1000L));
        String[] cv=new Telemetry(withVolt,1000L).render(true,60f,1000L).split("\n",-1);
        yes(cv[2].endsWith(" · 1.08 V"),"compact CPU row carries mean rail voltage");
        String[] fv=new Telemetry(withVolt,1000L).render(false,60f,1000L).split("\n",-1);
        boolean fullHasVolt=false;for(String line:fv)if(line.startsWith("CPU: ")&&line.endsWith(" · 1.08 V"))fullHasVolt=true;
        yes(fullHasVolt,"full CPU row carries mean rail voltage");
        String[] full=t.render(false,60f,1000L).split("\n",-1);
        int cpu=-1,cores=-1,gpu=-1,ram=-1;
        for(int i=0;i<full.length;i++){
            if(full[i].startsWith("CPU: "))cpu=i;
            else if(full[i].startsWith("Ядра: C0   5% C1   3% C2 100% C3  N/A"))cores=i;
            else if(full[i].startsWith("GPU: "))gpu=i;
            else if(full[i].startsWith("RAM "))ram=i;
        }
        yes(cpu>=0&&cores==cpu+1&&gpu==cores+1&&ram==gpu+1,"full layout order CPU -> Ядра -> GPU -> RAM");
        yes(full[ram+1].startsWith("SF cadence: N/A"),"absent sf_cadence is a full N/A line after RAM");
        yes(full[ram+2].contains("подача буферов")&&full[ram+2].contains("не повторы панели"),"full SF explanation line follows");
        // Field-level problems degrade to a visible N/A row, never to fabricated cells.
        org.json.JSONObject invalid=new org.json.JSONObject().put("cpu_core_load_pct",
            new org.json.JSONObject().put("valid",false).put("value",org.json.JSONObject.NULL).put("sampled_elapsed_ms",1000L));
        yes(new Telemetry(invalid,1000L).render(true,60f,1000L).split("\n",-1)[3].equals("N/A"),"invalid per-core field is an N/A row");
        org.json.JSONObject absent=new org.json.JSONObject();
        yes(new Telemetry(absent,1000L).render(true,60f,1000L).split("\n",-1)[3].equals("N/A"),"absent per-core field is an N/A row");
        org.json.JSONObject stale=new org.json.JSONObject().put("cpu_core_load_pct",field(coresField(new Object[][]{{0,1.0}}),0L));
        yes(new Telemetry(stale,9000L).render(true,60f,9000L).split("\n",-1)[3].equals("N/A"),"stale per-core field is an N/A row");
        // A gap in core ids stays honest: absent id3 is not renumbered into the row.
        org.json.JSONObject gap=new org.json.JSONObject().put("cpu_core_load_pct",field(coresField(new Object[][]{{0,1.0},{1,null},{3,9.0}}),1000L));
        yes(new Telemetry(gap,1000L).render(true,60f,1000L).split("\n",-1)[3].equals("C0   1% C1  N/A C3   9%"),"offline middle core keeps its id and shows N/A");
        // HWC vsync is approximate: ≈ with one decimal; N/A without the ≈ sign.
        org.json.JSONObject hwcField=new org.json.JSONObject().put("valid",true).put("value",119.9434)
            .put("sampled_elapsed_ms",1000L).put("source","dispsync");
        org.json.JSONObject hwcSample=new org.json.JSONObject().put("ui_vsync_hz",hwcField);
        yes(new Telemetry(hwcSample,1000L).render(true,60f,1000L).startsWith("HWC ≈ 119.9 Hz · "),"compact HWC shows ≈ with one decimal");
        yes(new Telemetry(hwcSample,1000L).render(false,60f,1000L).contains("UI VSync (HWC): ≈ 119.9 Hz\n"),"full HWC shows ≈ with one decimal");
        org.json.JSONObject hwcNa=new org.json.JSONObject().put("ui_vsync_hz",
            new org.json.JSONObject().put("valid",false).put("value",org.json.JSONObject.NULL).put("sampled_elapsed_ms",1000L));
        yes(new Telemetry(hwcNa,1000L).render(false,60f,1000L).contains("UI VSync (HWC): N/A\n"),"N/A HWC carries no approximation sign");
        System.out.println("render-order checks executed against a real org.json");
    }
    static org.json.JSONArray ms(Object... v) throws org.json.JSONException {
        org.json.JSONArray a=new org.json.JSONArray();
        for(Object x:v)a.put(x instanceof Number ? ((Number)x).doubleValue() : x);
        return a;
    }
    static org.json.JSONObject sfValue(Object req,Object pres,int reqCount,int presCount) throws org.json.JSONException {
        return new org.json.JSONObject().put("layer","SurfaceView").put("requested_ms",req)
            .put("present_ms",pres).put("requested_count",reqCount).put("present_count",presCount);
    }
    static org.json.JSONObject sfField(org.json.JSONObject value,long sampled) throws org.json.JSONException {
        return new org.json.JSONObject().put("valid",true).put("value",value)
            .put("sampled_elapsed_ms",sampled).put("source","dumpsys SurfaceFlinger");
    }
    /** SF cadence presentation: valid / missing / stale / malformed, all through
     * the shared field freshness gate; values one-decimal "/"-joined, ≤3 kept. */
    static void sfCadenceChecks() throws Exception {
        // valid: compact line is values only; layer and interval counts live in the full view.
        Telemetry t=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(33.3333,50.0,16.6667),ms(33.3333,50.0),3,2),1000L)),1000L);
        String[] compact=t.render(true,60f,1000L).split("\n",-1);
        yes(compact[compact.length-2].equals("SF req 33.3/50.0/16.7 ms")&&compact[compact.length-1].equals("pres 33.3/50.0 ms"),"compact SF cadence rows exact: req row with pres on the next row");
        String full=t.render(false,60f,1000L);
        yes(full.contains("SF cadence [SurfaceView]: req 33.3/50.0/16.7 ms\n pres 33.3/50.0 ms (интервалов: 3/2)\n"),"full SF cadence lines exact: req on the header line, pres indented below");
        yes(full.contains("SF — подача буферов; не повторы панели (не финальный FRC)."),"full SF explanation line exact");
        yes(full.indexOf("SF cadence")>full.indexOf("RAM (total"),"full SF block follows RAM");
        // missing field
        Telemetry miss=new Telemetry(new org.json.JSONObject(),1000L);
        yes(miss.render(true,60f,1000L).split("\n",-1)[compact.length-2].equals("SF N/A"),"missing sf_cadence compact N/A");
        yes(miss.render(false,60f,1000L).contains("SF cadence: N/A\n"),"missing sf_cadence full N/A");
        // stale: the shared freshness gate (6.5 s) applies to sf_cadence too
        Telemetry old=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(33.3),ms(33.3),1,1),0L)),9000L);
        yes(old.render(true,60f,9000L).split("\n",-1)[compact.length-2].equals("SF N/A"),"stale sf_cadence compact N/A");
        yes(old.render(false,60f,9000L).contains("SF cadence: N/A\n"),"stale sf_cadence full N/A");
        // malformed: gate-invalid, wrong value type, empty arrays, half-empty arrays
        Telemetry invalid=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            new org.json.JSONObject().put("valid",false).put("value",org.json.JSONObject.NULL).put("sampled_elapsed_ms",1000L)),1000L);
        yes(invalid.render(true,60f,1000L).split("\n",-1)[compact.length-2].equals("SF N/A"),"invalid sf_cadence compact N/A");
        Telemetry wrongType=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            new org.json.JSONObject().put("valid",true).put("value","oops").put("sampled_elapsed_ms",1000L)),1000L);
        yes(wrongType.render(true,60f,1000L).split("\n",-1)[compact.length-2].equals("SF N/A"),"non-object value compact N/A");
        Telemetry empty=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(),ms(),0,0),1000L)),1000L);
        yes(empty.render(true,60f,1000L).split("\n",-1)[compact.length-2].equals("SF N/A"),"empty arrays compact N/A");
        Telemetry half=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(33.3),ms(),1,0),1000L)),1000L);
        yes(half.render(true,60f,1000L).split("\n",-1)[compact.length-2].equals("SF req 33.3 ms"),"present side omitted when empty: single req row");
        // non-finite / non-positive entries are dropped, survivors keep their places
        Telemetry nonFinite=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms("NaN","Infinity",33.3),ms(50.0),3,1),1000L)),1000L);
        String[] nf=nonFinite.render(true,60f,1000L).split("\n",-1);
        yes(nf[nf.length-2].equals("SF req 33.3 ms")&&nf[nf.length-1].equals("pres 50.0 ms"),"non-finite entries dropped");
        Telemetry nonPositive=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(-4.0,0.0,50.0),ms(0.0,16.7),3,2),1000L)),1000L);
        String[] np=nonPositive.render(true,60f,1000L).split("\n",-1);
        yes(np[np.length-2].equals("SF req 50.0 ms")&&np[np.length-1].equals("pres 16.7 ms"),"non-positive entries dropped");
        // more than three intervals are capped at three
        Telemetry capped=new Telemetry(new org.json.JSONObject().put("sf_cadence",
            sfField(sfValue(ms(10.0,11.0,12.0,13.0),ms(20.0,21.0,22.0,23.0),4,4),1000L)),1000L);
        String[] cp=capped.render(true,60f,1000L).split("\n",-1);
        yes(cp[cp.length-2].equals("SF req 10.0/11.0/12.0 ms")&&cp[cp.length-1].equals("pres 20.0/21.0/22.0 ms"),"more than three intervals capped");
        System.out.println("SF cadence presentation checks executed against a real org.json");
    }
    public static void main(String[] args) throws Exception {
        // Fixed-width cells: value "%3.0f%%" (4 chars), N/A padded to 4 chars.
        yes(Telemetry.coresCell(0,5.4).equals("C0   5%"),"cell width for single digit");
        yes(Telemetry.coresCell(1,12.6).equals("C1  13%"),"cell width for two digits");
        yes(Telemetry.coresCell(2,100.0).equals("C2 100%"),"cell at 100 percent");
        yes(Telemetry.coresCell(3,null).equals("C3  N/A"),"N/A cell same width");
        yes(Telemetry.coresCell(0,Double.NaN).equals("C0  N/A"),"NaN cell is N/A");
        yes(Telemetry.coresCell(0,Double.POSITIVE_INFINITY).equals("C0  N/A"),"infinite cell is N/A");
        yes(Telemetry.coresCell(0,-4.0).equals("C0  N/A"),"negative cell is N/A");
        yes(Telemetry.coresCell(0,150.0).equals("C0 100%"),"out-of-range load capped for display");
        yes(Telemetry.coresCell(11,null).equals("C11  N/A"),"two-digit core id");
        yes(Telemetry.coresRow(new int[]{0,1,2,3},new Double[]{5.4,3.0,100.0,null}).equals("C0   5% C1   3% C2 100% C3  N/A"),"four-core row exact text");
        yes(Telemetry.coresRow(new int[]{0,1,3},new Double[]{24.6,null,23.6}).equals("C0  25% C1  N/A C3  24%"),"missing middle core keeps its id");
        yes(Telemetry.coresRow(new int[]{7},new Double[]{0.0}).equals("C7   0%"),"single core enumerated id, zero is a value");
        yes(Telemetry.coresRow(new int[]{},new Double[]{}).equals("N/A"),"empty row is N/A");
        yes(Telemetry.coresRow(null,null).equals("N/A"),"null arrays are N/A");
        yes(Telemetry.coresRow(new int[]{0},new Double[]{}).equals("N/A"),"length mismatch is N/A");
        yes(Telemetry.coresRow(new int[]{0,1},new Double[]{5.0,null}).equals("C0   5% C1  N/A"),"mixed row stays fixed width");
        // SF cadence interval list helpers (pure, always run).
        yes(Telemetry.msList(new double[]{33.3333,50.0}).equals("33.3/50.0"),"msList one decimal slash-joined");
        yes(Telemetry.msList(new double[]{}).equals(""),"msList empty is an empty string");
        yes(Telemetry.msIntervals(null).length==0,"msIntervals null array is empty");
        if(realOrgJson()){renderChecks();sfCadenceChecks();videoPathChecks();}
        else System.out.println("org.json on the runtime classpath is a compile-only stub; render-order checks skipped here");
        System.out.println(checks+" per-core presentation checks passed");
    }
}
