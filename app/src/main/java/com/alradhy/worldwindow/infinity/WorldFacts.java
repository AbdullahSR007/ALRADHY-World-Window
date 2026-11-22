package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BooleanSupplier;

final class WorldFacts {
    private static final ZoneId RIYADH=ZoneId.of("Asia/Riyadh");
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm",Locale.ROOT);
    private static final DateTimeFormatter SERVICE_DATE=DateTimeFormatter.ofPattern("dd-MM-uuuu",Locale.ROOT);
    private final WorldStore world;
    private final SharedPreferences cache;
    private final BooleanSupplier cancelled=()->Thread.currentThread().isInterrupted();

    static final class Point {
        final double latitude,longitude;
        Point(double latitude,double longitude){this.latitude=latitude;this.longitude=longitude;}
    }
    static final class Weather {
        final double degrees,wind;
        final int code;
        final String observed;
        Weather(JSONObject json){
            degrees=json.optDouble("temperature_2m");
            wind=json.optDouble("wind_speed_10m");
            code=json.optInt("weather_code",-1);
            observed=json.optString("time");
        }
        String summary(){
            String condition=code==0?"Clear":code<=3?"Cloud":code<=48?"Fog":code<=67?"Rain":
                code<=77?"Snow":code<=86?"Showers":"Thunderstorm";
            return String.format(Locale.ROOT,"%s · %.0f°C · %.0f km/h wind",condition,degrees,wind);
        }
    }

    WorldFacts(Context context){
        world=new WorldStore(context);
        cache=context.getSharedPreferences("infinity_live_data_v1",Context.MODE_PRIVATE);
    }

    Point point(Scene scene){
        if(scene.category.equals("SPACE"))return null;
        JSONArray coordinates=world.info(scene).optJSONArray("coordinates");
        JSONObject first=coordinates==null?null:coordinates.optJSONObject(0);
        if(first==null)return null;
        double lat=first.optDouble("lat"),lon=first.optDouble("lon");
        if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180)return null;
        return new Point(lat,lon);
    }

    ZoneId zone(Scene scene){
        try{return ZoneId.of(world.zone(scene));}catch(DateTimeException unavailable){return null;}
    }

    String localTime(Scene scene,Instant now){
        ZoneId zone=zone(scene);
        return zone==null?"—":now.atZone(zone).format(CLOCK);
    }

    String riyadhTime(Instant now){return now.atZone(RIYADH).format(CLOCK);}

    String offset(Scene scene,Instant now){
        ZoneId zone=zone(scene);
        if(zone==null)return "Riyadh "+riyadhTime(now);
        return offsetLabel(zone,now)+" · Riyadh now "+riyadhTime(now);
    }

    static String offsetLabel(ZoneId zone,Instant now){
        int minutes=(zone.getRules().getOffset(now).getTotalSeconds()-
            RIYADH.getRules().getOffset(now).getTotalSeconds())/60;
        if(minutes==0)return "Same time as Riyadh";
        int magnitude=Math.abs(minutes);
        return (minutes>0?"+":"−")+(magnitude/60)+"h"+(magnitude%60==0?"":" "+magnitude%60+"m")+" from Riyadh";
    }

    Weather weather(Scene scene,boolean refresh){
        String key="weather:"+scene.id;
        JSONObject value=read(key);
        Point point=point(scene);
        if(refresh&&point!=null&&stale(value,3600_000L)){
            try{
                String url="https://api.open-meteo.com/v1/forecast?latitude="+point.latitude+"&longitude="+point.longitude+
                    "&current=temperature_2m,weather_code,wind_speed_10m&timezone=auto";
                JSONObject current=MediaResolver.readMetadata(url,cancelled).getJSONObject("current");
                current.put("cachedAt",System.currentTimeMillis());
                cache.edit().putString(key,current.toString()).apply();
                value=current;
            }catch(Exception offline){/* Retain the last observation. */}
        }
        if(value==null)return null;
        Weather weather=new Weather(value);
        return Double.isFinite(weather.degrees)&&Double.isFinite(weather.wind)&&weather.code>=0?weather:null;
    }

    String prayers(Scene scene){
        Point point=point(scene);
        ZoneId zone=zone(scene);
        if(point==null||zone==null)return "";
        String date=LocalDate.now(zone).format(SERVICE_DATE);
        String key="prayer:"+scene.id+":"+date;
        JSONObject value=read(key);
        int method=zone.getId().equals("Asia/Riyadh")?4:zone.getId().equals("Asia/Dubai")?16:
            zone.getId().equals("Africa/Cairo")?5:3;
        if(value==null){
            try{
                String url="https://api.aladhan.com/v1/timings/"+date+"?latitude="+point.latitude+
                    "&longitude="+point.longitude+"&method="+method+"&timezonestring="+android.net.Uri.encode(zone.getId());
                value=MediaResolver.readMetadata(url,cancelled).getJSONObject("data").getJSONObject("timings");
                cache.edit().putString(key,value.toString()).apply();
            }catch(Exception offline){return "";}
        }
        return "Fajr "+value.optString("Fajr")+"   Dhuhr "+value.optString("Dhuhr")+"   Asr "+value.optString("Asr")+
            "\nMaghrib "+value.optString("Maghrib")+"   Isha "+value.optString("Isha")+"\nAlAdhan calculation method "+method;
    }

    String anniversary(Scene scene){
        ZoneId zone=zone(scene);
        LocalDate day=zone==null?LocalDate.now():LocalDate.now(zone);
        String key="events:"+day;
        JSONObject value=read(key);
        if(value==null){
            try{
                String route=String.format(Locale.ROOT,"%02d/%02d",day.getMonthValue(),day.getDayOfMonth());
                value=MediaResolver.readMetadata("https://en.wikipedia.org/api/rest_v1/feed/onthisday/events/"+route,cancelled);
                cache.edit().putString(key,value.toString()).apply();
            }catch(Exception offline){return "";}
        }
        JSONArray events=value.optJSONArray("events");
        if(events==null)return "";
        String title=LibrarySearch.normalize(scene.title),country=LibrarySearch.normalize(scene.country);
        for(int i=0;i<events.length();i++){
            JSONObject event=events.optJSONObject(i);
            if(event==null)continue;
            String sentence=event.optString("text"),text=LibrarySearch.normalize(sentence);
            if(text.contains(title)||!country.isEmpty()&&text.contains(country))
                return event.optInt("year")+" · "+sentence+"\nWikipedia · CC BY-SA";
        }
        return "";
    }

    private JSONObject read(String key){
        try{return new JSONObject(cache.getString(key,""));}catch(Exception invalid){return null;}
    }

    private boolean stale(JSONObject value,long limit){
        if(value==null)return true;
        long age=System.currentTimeMillis()-value.optLong("cachedAt");
        return age<0||age>=limit;
    }
}
