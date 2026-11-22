package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** SAF backup and library reports with no media transfers or storage migration. */
final class UserBackup {
    static final int MAX_BYTES=2*1024*1024;
    private static final Set<String> WORLD_SETTINGS=new HashSet<>(Arrays.asList(
        "seconds","fit","shuffle","mix","auto_pictures"));
    private static final Set<String> UI_SETTINGS=new HashSet<>(Arrays.asList(
        "language","scale","oled","auto_dim","overscan"));
    private static final Set<String> PLAN_SETTINGS=new HashSet<>(Arrays.asList(
        "wifi","overnight","rate_kib","resolution"));
    private static final Set<String> PERSONAL_SETTINGS=new HashSet<>(Arrays.asList(
        "recent","trips","sort","filter","ambient_style","ambient_hours","ambient_clock",
        "ambient_weather","ambient_density","ambient_night_pause","dream_wall"));
    private final Context app;

    UserBackup(Context context){app=context.getApplicationContext();}

    JSONObject exportData()throws JSONException{
        return new JSONObject().put("format","alradhy-infinity-backup").put("version",1)
            .put("world",copy(prefs("infinity_world_v1"),this::worldKey))
            .put("interface",copy(prefs(TvPresentation.PREFS),UI_SETTINGS::contains))
            .put("downloads",copy(prefs(DownloadPlan.PREFS),PLAN_SETTINGS::contains))
            .put("personal",copy(prefs(ExperienceStore.PREFS),this::personalKey));
    }

    int merge(JSONObject data)throws JSONException,IOException{
        if(!"alradhy-infinity-backup".equals(data.optString("format"))||data.optInt("version")!=1)
            throw new IOException("This is not an INFINITY version 1 backup");
        JSONObject source=data.optJSONObject("world");
        JSONObject custom=data.optJSONObject("personal");
        JSONArray importedPlaces=source==null?new JSONArray():safeArray(source.optString("places","[]"));
        JSONObject importedTrips=custom==null?new JSONObject():new JSONObject(custom.optString("trips","{}"));
        if(custom!=null)safeArray(custom.optString("recent","[]"));
        int added=0;
        if(source!=null){
            SharedPreferences world=prefs("infinity_world_v1");
            JSONArray old=safeArray(world.getString("places","[]"));
            JSONArray incoming=importedPlaces;
            Set<String> identities=new HashSet<>();
            for(int i=0;i<old.length();i++){
                JSONObject place=old.optJSONObject(i);
                if(place!=null)identities.add(place.optString("id"));
            }
            Set<String> newPlaces=new HashSet<>();
            for(int i=0;i<incoming.length()&&old.length()<500;i++){
                JSONObject place=incoming.optJSONObject(i);
                if(place==null)continue;
                String id=place.optString("id"),name=place.optString("title");
                if(!id.matches("UA?[0-9]{1,16}")||name.trim().isEmpty()||name.length()>200||!identities.add(id))continue;
                JSONObject clean=new JSONObject().put("id",id).put("title",name)
                    .put("arabic",shorten(place.optString("arabic"),200))
                    .put("category",Arrays.asList(WorldStore.PLACE_CATEGORIES).contains(place.optString("category"))?
                        place.optString("category"):"CITIES");
                old.put(clean);
                newPlaces.add(id);
                added++;
            }
            SharedPreferences.Editor edit=world.edit().putString("places",old.toString());
            applyValues(source,edit,key->!key.equals("places")&&worldKey(key)&&
                (!key.startsWith("info:")||newPlaces.contains(key.substring(5))||!world.contains(key))&&
                (!(key.startsWith("star:")||key.startsWith("photo:"))||source.optBoolean(key,false)));
            if(!edit.commit())throw new IOException("Could not write the world backup");
        }
        applySection(data.optJSONObject("interface"),prefs(TvPresentation.PREFS),UI_SETTINGS::contains);
        applySection(data.optJSONObject("downloads"),prefs(DownloadPlan.PREFS),PLAN_SETTINGS::contains);
        SharedPreferences personal=prefs(ExperienceStore.PREFS);
        if(custom!=null){
            SharedPreferences.Editor edit=personal.edit();
            applyValues(custom,edit,key->personalKey(key)&&!Arrays.asList("recent","trips").contains(key)&&
                (!key.startsWith("note:")&&!key.startsWith("visit:")||!personal.contains(key)));
            LinkedHashSet<String> recent=new LinkedHashSet<>(ExperienceStore.strings(personal.getString("recent","[]")));
            recent.addAll(ExperienceStore.strings(custom.optString("recent","[]")));
            List<String> ids=new ArrayList<>(recent);
            edit.putString("recent",new JSONArray(ids.subList(0,Math.min(30,ids.size()))).toString());
            JSONObject trips=new JSONObject(personal.getString("trips","{}"));
            JSONObject incoming=importedTrips;
            for(Iterator<String> keys=incoming.keys();keys.hasNext();){
                String name=keys.next();
                JSONArray items=incoming.optJSONArray(name);
                if(!trips.has(name)&&name.length()<=50&&items!=null)trips.put(name,items);
            }
            edit.putString("trips",trips.toString());
            if(!edit.commit())throw new IOException("Could not write personal settings");
        }
        return added;
    }

    private void applySection(JSONObject source,SharedPreferences settings,java.util.function.Predicate<String> allowed)throws IOException{
        if(source==null)return;
        SharedPreferences.Editor change=settings.edit();
        applyValues(source,change,allowed);
        if(!change.commit())throw new IOException("Could not write settings");
    }

    private void applyValues(JSONObject source,SharedPreferences.Editor change,java.util.function.Predicate<String> allowed){
        for(Iterator<String> keys=source.keys();keys.hasNext();){
            String key=keys.next();
            if(!allowed.test(key))continue;
            Object value=source.opt(key);
            Object sample=expectedType(key);
            if(sample instanceof Boolean&&value instanceof Boolean)change.putBoolean(key,(boolean)value);
            if(sample instanceof Integer&&value instanceof Number)change.putInt(key,((Number)value).intValue());
            if(sample instanceof Long&&value instanceof Number)change.putLong(key,((Number)value).longValue());
            if(sample instanceof String&&value instanceof String&&((String)value).length()<=160_000)
                change.putString(key,(String)value);
        }
    }

    private Object expectedType(String key){
        if(key.startsWith("viewed:"))return 0L;
        if(key.startsWith("star:")||key.startsWith("photo:")||Arrays.asList("fit","shuffle","auto_pictures",
            "oled","auto_dim","overscan","wifi","overnight","ambient_clock","ambient_weather","ambient_night_pause","dream_wall").contains(key))
            return false;
        if(Arrays.asList("language","scale","seconds","mix","rate_kib","resolution","ambient_hours").contains(key))return 0;
        return "";
    }

    private JSONObject copy(SharedPreferences settings,java.util.function.Predicate<String> allowed)throws JSONException{
        JSONObject result=new JSONObject();
        for(Map.Entry<String,?> entry:settings.getAll().entrySet())
            if(allowed.test(entry.getKey()))result.put(entry.getKey(),entry.getValue());
        return result;
    }

    private boolean worldKey(String key){
        return WORLD_SETTINGS.contains(key)||key.equals("places")||
            key.matches("(info|star):[A-Z]{1,2}[0-9]{1,16}")||
            key.matches("photo:[A-Z]{1,2}[0-9]{1,16}:[a-f0-9]{64}\\.img");
    }

    private boolean personalKey(String key){
        return PERSONAL_SETTINGS.contains(key)||key.matches("(note|visit|viewed):[A-Z]{1,2}[0-9]{1,16}");
    }

    private SharedPreferences prefs(String name){return app.getSharedPreferences(name,Context.MODE_PRIVATE);}
    private static JSONArray safeArray(String value)throws JSONException{return new JSONArray(value);}
    private static String shorten(String value,int limit){return value.substring(0,Math.min(value.length(),limit));}

    static JSONObject read(InputStream input)throws IOException,JSONException{
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        byte[] buffer=new byte[8192];
        int count;
        while((count=input.read(buffer))!=-1){
            if(output.size()+count>MAX_BYTES)throw new IOException("Backup is larger than 2 MiB");
            output.write(buffer,0,count);
        }
        return new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
    }

    void writeReport(OutputStream destination,LibraryStore library,boolean html)throws IOException{
        BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(destination,StandardCharsets.UTF_8));
        List<String> headers=Arrays.asList("ID","Destination","Arabic name","Country","Category","Media bytes",
            "Pictures","Credit","Licence","Photo credits and licences");
        if(html)writer.write("<!doctype html><html lang='en'><meta charset='utf-8'><meta name='viewport' content='width=device-width'>"+
            "<title>ALRADHY INFINITY library</title><style>body{font:16px system-ui;margin:2rem;color:#17333e}table{border-collapse:collapse}"+
            "th,td{padding:.55rem;border:1px solid #d2dce0;vertical-align:top}th{background:#17333e;color:white}td{white-space:pre-wrap}</style>"+
            "<h1>ALRADHY INFINITY library</h1><table>");
        row(writer,headers,html,true);
        for(Scene scene:library.scenes){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            GalleryStore gallery=new GalleryStore(app,scene);
            List<GalleryStore.Photo> photos=gallery.saved();
            List<String> credits=new ArrayList<>();
            for(GalleryStore.Photo photo:photos)
                credits.add(photo.title+" · "+photo.credit+" · "+photo.license+" · "+photo.page);
            row(writer,Arrays.asList(scene.id,scene.title,scene.arabic,scene.country,scene.category,
                String.valueOf(scene.isOffline()?new File(scene.localMedia).length():0),String.valueOf(photos.size()),
                scene.hasOfflinePicture()?scene.offlineCredit:scene.credit,scene.hasOfflinePicture()?scene.offlineLicense:scene.license,
                String.join("\n",credits)),html,false);
        }
        if(html)writer.write("</table></html>");
        writer.flush();
    }

    private void row(BufferedWriter writer,List<String> values,boolean html,boolean heading)throws IOException{
        if(html){
            writer.write("<tr>");
            String cell=heading?"th":"td";
            for(String value:values)writer.write("<"+cell+">"+TextUtils.htmlEncode(value)+"</"+cell+">");
            writer.write("</tr>\n");
        }else{
            List<String> escaped=new ArrayList<>();
            for(String value:values){
                if(!value.isEmpty()&&"=+-@\t\r".indexOf(value.charAt(0))>=0)value="'"+value;
                escaped.add("\""+value.replace("\"","\"\"")+"\"");
            }
            writer.write(String.join(",",escaped));
            writer.write("\r\n");
        }
    }
}
