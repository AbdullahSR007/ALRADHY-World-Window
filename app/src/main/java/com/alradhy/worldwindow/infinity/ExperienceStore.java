package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.*;

/** Personal viewing history, notes and collections. Legacy library storage is unchanged. */
final class ExperienceStore {
    static final String PREFS="infinity_experience_v1";
    private static final Object LOCK=new Object();
    final SharedPreferences prefs;

    ExperienceStore(Context context){prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);}

    List<String> recent(){return strings(prefs.getString("recent","[]"));}

    void recordView(String id){
        synchronized(LOCK){
            LinkedHashSet<String> ordered=new LinkedHashSet<>();
            ordered.add(id);
            ordered.addAll(recent());
            List<String> ids=new ArrayList<>(ordered);
            prefs.edit().putString("recent",new JSONArray(ids.subList(0,Math.min(30,ids.size()))).toString())
                .putLong("viewed:"+id,System.currentTimeMillis()).apply();
        }
    }

    long viewedAt(String id){return prefs.getLong("viewed:"+id,0);}

    String note(String id){return prefs.getString("note:"+id,"");}
    String visit(String id){return prefs.getString("visit:"+id,"");}

    void setNote(String id,String note,String visit){
        if(note.length()>4000)throw new IllegalArgumentException("Notes can contain up to 4,000 characters");
        if(!Arrays.asList("","want","visited").contains(visit))throw new IllegalArgumentException("Unknown visit state");
        prefs.edit().putString("note:"+id,note).putString("visit:"+id,visit).apply();
    }

    Set<String> visited(){
        Set<String> ids=new HashSet<>();
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet())
            if(entry.getKey().startsWith("visit:")&&"visited".equals(entry.getValue()))ids.add(entry.getKey().substring(6));
        return ids;
    }

    Map<String,List<String>> trips(){
        Map<String,List<String>> trips=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try{
            JSONObject stored=new JSONObject(prefs.getString("trips","{}"));
            for(Iterator<String> keys=stored.keys();keys.hasNext();){
                String name=keys.next();
                trips.put(name,strings(stored.getJSONArray(name).toString()));
            }
        }catch(JSONException ignored){}
        return trips;
    }

    void setTrip(String name,Collection<String> scenes){
        name=name.trim();
        if(name.isEmpty()||name.length()>50)throw new IllegalArgumentException("Trip names must have 1–50 characters");
        synchronized(LOCK){
            Map<String,List<String>> trips=trips();
            trips.put(name,new ArrayList<>(new LinkedHashSet<>(scenes)));
            JSONObject result=new JSONObject();
            try{
                for(Map.Entry<String,List<String>> trip:trips.entrySet())
                    result.put(trip.getKey(),new JSONArray(trip.getValue()));
            }catch(JSONException unexpected){throw new IllegalStateException(unexpected);}
            prefs.edit().putString("trips",result.toString()).apply();
        }
    }

    static List<String> strings(String value){
        List<String> result=new ArrayList<>();
        try{
            JSONArray array=new JSONArray(value);
            for(int i=0;i<array.length();i++){
                String entry=array.optString(i);
                if(!entry.isEmpty())result.add(entry);
            }
        }catch(JSONException ignored){}
        return result;
    }
}
