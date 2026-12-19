package local.mitv.diagnostics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/** Logcat projection of a collector sample: values only, one line, bounded size.
 *
 *  logd cuts an entry at LOGGER_ENTRY_MAX_PAYLOAD (4068 bytes including the priority
 *  byte and the tag). The collector's self-describing envelope — valid/value/
 *  sampled_elapsed_ms/source around every field, plus collector_costs — is about
 *  four fifths prose: a 6 KB sample carries roughly 0.5 KB of measurements. This
 *  class keeps the keys and the values, drops the prose and never emits more than
 *  MAX_BYTES.
 *
 *  Line vocabulary, tag TvDiag:
 *   sample   header, then field:value or field:null, optional t_:{field:ms} for
 *            fields sampled at another instant, optional why:{field:reason}
 *   meta     header, app_version, hidden, sources:{field:source}; once per run
 *   stopped  last_sequence, stopped_elapsed_ms, optional error
 *   status   ready, error (collector not ready)
 *
 *  No android.* import, so the projection runs in the host tests. */
final class LogLine {
    static final String TAG="TvDiag";
    /** 4068 minus the priority byte, "TvDiag\0" and the terminating NUL, with margin. */
    static final int MAX_BYTES=4000;
    /** Prose carries no measurement; long reasons and layer names are clipped to this
     *  many UTF-8 bytes, ellipsis included. */
    static final int MAX_TEXT=80;
    private static final String[] HEADER={"schema","sequence","sampled_elapsed_ms","boot_id","collector_pid"};
    private LogLine(){ }

    static boolean isField(Object value){
        return value instanceof JSONObject&&((JSONObject)value).has("valid")&&((JSONObject)value).has("value");
    }
    static int bytes(String text){return text.getBytes(StandardCharsets.UTF_8).length;}

    /** Envelope-free copy. A valid value is inlined under its own key; an invalid one
     *  becomes null with its reason under "why". collector_costs and notes are not
     *  measurements and are dropped. */
    static JSONObject compact(JSONObject sample) throws JSONException{
        long at=sample.optLong("sampled_elapsed_ms",-1);
        JSONObject out=new JSONObject(),aged=new JSONObject(),why=new JSONObject();
        Iterator<String> keys=sample.keys();
        while(keys.hasNext()){
            String key=keys.next();Object value=sample.get(key);
            if("collector_costs".equals(key)||"notes".equals(key))continue;
            if(!isField(value)){out.put(key,tidy(value));continue;}
            JSONObject field=(JSONObject)value;
            if(field.optBoolean("valid",false)&&!field.isNull("value")){
                out.put(key,tidy(field.get("value")));
                long sampled=field.optLong("sampled_elapsed_ms",at);
                if(sampled!=at)aged.put(key,sampled);
            }else{
                out.put(key,JSONObject.NULL);
                Object error=field.opt("error");
                if(error!=null&&error!=JSONObject.NULL&&!String.valueOf(error).isEmpty())why.put(key,clip(String.valueOf(error)));
            }
        }
        if(aged.length()>0)out.put("t_",aged);
        if(why.length()>0)out.put("why",why);
        return out;
    }

    /** The logcat line for one sample: values and reasons, then values alone if the
     *  budget is exceeded, and finally a visible marker instead of a record that logd
     *  would cut mid-JSON. */
    static String render(JSONObject sample) throws JSONException{
        JSONObject line=compact(sample);
        String text=line.toString();
        int complete=bytes(text);
        if(complete<=MAX_BYTES)return text;
        line.remove("why");
        text=line.toString();
        if(bytes(text)<=MAX_BYTES)return text;
        JSONObject marker=new JSONObject().put("type","overflow");
        for(String key:HEADER)if(sample.has(key))marker.put(key,sample.get(key));
        return marker.put("unbudgeted_bytes",complete).toString();
    }

    /** field -> source text: the vocabulary of a run, sent once and whenever it changes. */
    static JSONObject sources(JSONObject sample) throws JSONException{
        JSONObject out=new JSONObject();
        Iterator<String> keys=sample.keys();
        while(keys.hasNext()){
            String key=keys.next();Object value=sample.get(key);
            if(!isField(value))continue;
            Object source=((JSONObject)value).opt("source");
            if(source instanceof String)out.put(key,(String)source);
        }
        return out;
    }
    static String meta(JSONObject sample,String appVersion,boolean hidden) throws JSONException{
        JSONObject out=new JSONObject().put("type","meta");
        for(String key:HEADER)if(sample.has(key))out.put(key,sample.get(key));
        out.put("app_version",appVersion).put("hidden",hidden);
        JSONObject sources=sources(sample);
        String text=out.put("sources",sources).toString();
        if(bytes(text)<=MAX_BYTES)return text;
        out.remove("sources");
        return out.put("sources_dropped",true).toString();
    }
    static String stopped(long lastSequence,long stoppedElapsed,String error){
        String line="{\"type\":\"stopped\",\"last_sequence\":"+lastSequence+",\"stopped_elapsed_ms\":"+stoppedElapsed;
        return error==null?line+"}":line+",\"error\":"+JSONObject.quote(clip(error))+"}";
    }
    static String status(JSONObject status){
        Object error=status.opt("error");
        String reason=error==null||error==JSONObject.NULL?null:clip(String.valueOf(error));
        return "{\"type\":\"status\",\"ready\":"+status.optBoolean("ready",false)+",\"error\":"+JSONObject.quote(reason)+"}";
    }

    /** Integers keep their precision; fractions are rounded to 0.001 and printed as
     *  integers when whole. Text is clipped. Containers are tidied element by element;
     *  null stays null. */
    static Object tidy(Object value) throws JSONException{
        if(value==null||value==JSONObject.NULL)return JSONObject.NULL;
        if(value instanceof Double||value instanceof Float)return tidyDouble(((Number)value).doubleValue());
        if(value instanceof Number||value instanceof Boolean)return value;
        if(value instanceof String)return clip((String)value);
        if(value instanceof JSONObject){
            JSONObject in=(JSONObject)value,out=new JSONObject();
            Iterator<String> keys=in.keys();
            while(keys.hasNext()){String key=keys.next();out.put(key,tidy(in.get(key)));}
            return out;
        }
        if(value instanceof JSONArray){
            JSONArray in=(JSONArray)value,out=new JSONArray();
            for(int i=0;i<in.length();i++)out.put(tidy(in.get(i)));
            return out;
        }
        return clip(String.valueOf(value));
    }
    static Object tidyDouble(double value){
        if(Double.isNaN(value)||Double.isInfinite(value))return JSONObject.NULL;
        double rounded=Math.rint(value*1000.0)/1000.0;
        if(rounded==Math.rint(rounded)&&Math.abs(rounded)<1e15)return Long.valueOf((long)rounded);
        return Double.valueOf(rounded);
    }
    /** Longest prefix that fits MAX_TEXT bytes together with the ellipsis. Whole code
     *  points only, so a surrogate pair is never cut; unpaired surrogates pass through. */
    static String clip(String text){
        if(bytes(text)<=MAX_TEXT)return text;
        int end=0,used=0;
        while(end<text.length()){
            int point=text.codePointAt(end),width=point<0x80?1:point<0x800?2:point<0x10000?3:4;
            if(used+width>MAX_TEXT-3)break;
            used+=width;end+=Character.charCount(point);
        }
        return text.substring(0,end)+"…";
    }
}
