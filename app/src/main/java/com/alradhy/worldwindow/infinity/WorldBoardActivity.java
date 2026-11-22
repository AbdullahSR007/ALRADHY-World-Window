package com.alradhy.worldwindow.infinity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;

/** Full-screen native world map and favourite clock wall. */
public final class WorldBoardActivity extends Activity {
    private WorldBoard board;

    @Override protected void attachBaseContext(Context base){super.attachBaseContext(TvPresentation.localized(base));}

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean map=getIntent().getBooleanExtra("map",false);
        board=new WorldBoard(this,map,id->{
            setResult(RESULT_OK,new Intent().putExtra("scene_id",id));
            finish();
        });
        setContentView(board);
        board.requestFocus();
    }
}

final class WorldBoard extends View {
    private static final int GOLD=0xffdfb56f;
    private static final int PALE=0xffafc9cf;
    private static final int CREAM=0xfff5f4e8;
    private static final float LEFT=85,TOP=130,WIDE=1750,HIGH=735;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService data=Executors.newSingleThreadExecutor();
    private final WorldFacts facts;
    private final TvPresentation settings;
    private final boolean map;
    private final java.util.function.Consumer<String> open;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Typeface typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private final Map<String,String> temperatures=new HashMap<>();
    private List<Entry> entries=Collections.emptyList();
    private Path terrain;
    private Bitmap night;
    private int selected;
    private boolean ready;

    private static final class Entry {
        final Scene scene;
        final float x,y;
        Entry(Scene scene,WorldFacts.Point point){
            this.scene=scene;
            x=point==null?0:projectX(point.longitude);
            y=point==null?0:projectY(point.latitude);
        }
    }

    private final Runnable refresh=new Runnable(){
        @Override public void run(){
            if(map)night=nightMap(Instant.now());
            updateDescription();
            invalidate();
            ui.postDelayed(this,60_000-System.currentTimeMillis()%60_000);
        }
    };

    WorldBoard(Context context,boolean map,java.util.function.Consumer<String> open){
        super(context);
        this.map=map;
        this.open=open;
        facts=new WorldFacts(context);
        settings=new TvPresentation(context);
        setFocusable(true);
        setFocusableInTouchMode(true);
        data.execute(this::load);
    }

    private void load(){
        LibraryStore library=LibraryStore.shared(getContext());
        WorldStore world=new WorldStore(getContext());
        List<Entry> found=new ArrayList<>();
        for(Scene scene:library.scenes){
            if(Thread.currentThread().isInterrupted())return;
            if(map){
                WorldFacts.Point position=facts.point(scene);
                if(position!=null)found.add(new Entry(scene,position));
            }else if(world.favourite(scene)&&!scene.category.equals("SPACE")&&found.size()<8){
                found.add(new Entry(scene,null));
            }
        }
        Path land=map?loadTerrain():null;
        ui.post(()->{
            entries=found;
            terrain=land;
            ready=true;
            ui.removeCallbacks(refresh);
            refresh.run();
        });
        if(!map)for(Entry entry:found){
            if(Thread.currentThread().isInterrupted())return;
            WorldFacts.Weather weather=facts.weather(entry.scene,true);
            if(weather!=null)ui.post(()->{
                temperatures.put(entry.scene.id,weather.summary());
                invalidate();
            });
        }
    }

    private Path loadTerrain(){
        Path land=new Path();
        try(InputStream input=getResources().openRawResource(R.raw.world_land);
            ByteArrayOutputStream output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];
            int n;
            while((n=input.read(buffer))!=-1)output.write(buffer,0,n);
            JSONArray rings=new JSONArray(output.toString(StandardCharsets.UTF_8.name()));
            for(int i=0;i<rings.length();i++){
                JSONArray ring=rings.getJSONArray(i);
                land.moveTo(projectX(ring.getDouble(0)),projectY(ring.getDouble(1)));
                for(int pair=2;pair+1<ring.length();pair+=2)
                    land.lineTo(projectX(ring.getDouble(pair)),projectY(ring.getDouble(pair+1)));
                land.close();
            }
        }catch(Exception unavailable){/* Dots and grid can still be used. */}
        return land;
    }

    private static float projectX(double lon){return LEFT+(float)((lon+180)/360)*WIDE;}
    private static float projectY(double lat){return TOP+(float)((90-lat)/180)*HIGH;}

    static boolean sunlit(double latitude,double longitude,Instant now){
        return new SolarPosition(now).sunlit(latitude,longitude);
    }

    private static final class SolarPosition {
        final double angleAtGreenwich,sinDeclination,cosDeclination;
        SolarPosition(Instant now){
            ZonedDateTime utc=now.atZone(ZoneOffset.UTC);
            double clock=utc.getHour()+utc.getMinute()/60.0+utc.getSecond()/3600.0;
            double shift=2*Math.PI*(utc.getDayOfYear()-1+(clock-12)/24)/365;
            double declination=.006918-.399912*Math.cos(shift)+.070257*Math.sin(shift)
                -.006758*Math.cos(2*shift)+.000907*Math.sin(2*shift)
                -.002697*Math.cos(3*shift)+.00148*Math.sin(3*shift);
            double equation=229.18*(.000075+.001868*Math.cos(shift)-.032077*Math.sin(shift)
                -.014615*Math.cos(2*shift)-.040849*Math.sin(2*shift));
            angleAtGreenwich=(clock*60+equation)/4-180;
            sinDeclination=Math.sin(declination);
            cosDeclination=Math.cos(declination);
        }

        boolean sunlit(double latitude,double longitude){
            double lat=Math.toRadians(latitude);
            return Math.sin(lat)*sinDeclination+
                Math.cos(lat)*cosDeclination*Math.cos(Math.toRadians(angleAtGreenwich+longitude))>0;
        }
    }

    private Bitmap nightMap(Instant now){
        final int width=180,height=90;
        int[] pixels=new int[width*height];
        SolarPosition sun=new SolarPosition(now);
        for(int y=0;y<height;y++){
            double latitude=89-y*2;
            boolean previous=sun.sunlit(latitude,-181);
            for(int x=0;x<width;x++){
                boolean lit=sun.sunlit(latitude,-179+x*2);
                pixels[y*width+x]=lit!=previous?0x90dfb56f:lit?0x00000000:0xa5071227;
                previous=lit;
            }
        }
        return Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888);
    }

    @Override protected void onDraw(Canvas canvas){
        canvas.drawColor(settings.oled()?Color.BLACK:0xff071820);
        canvas.save();
        canvas.scale(getWidth()/1920f,getHeight()/1080f);
        label(canvas,map?settings.choose("WORLD MAP","خريطة العالم"):settings.choose("WORLD CLOCKS","ساعات العالم"),85,87,45,GOLD);
        Instant now=Instant.now();
        label(canvas,"Riyadh "+facts.riyadhTime(now),1500,82,28,CREAM);
        if(map)drawMap(canvas,now);else drawClocks(canvas,now);
        if(!ready)label(canvas,settings.choose("Loading your library…","جارٍ تحميل المكتبة…"),85,985,28,PALE);
        else if(entries.isEmpty())label(canvas,map?"Save place information to add coordinates to your map.":
            "Favourite a destination to add its clock.",85,985,28,PALE);
        canvas.restore();
    }

    private void drawMap(Canvas canvas,Instant now){
        paint.setColor(0xff102f43);
        canvas.drawRect(LEFT,TOP,LEFT+WIDE,TOP+HIGH,paint);
        paint.setColor(0xff234959);
        for(int lon=-150;lon<=150;lon+=30)canvas.drawLine(projectX(lon),TOP,projectX(lon),TOP+HIGH,paint);
        for(int lat=-60;lat<=60;lat+=30)canvas.drawLine(LEFT,projectY(lat),LEFT+WIDE,projectY(lat),paint);
        if(terrain!=null){paint.setColor(0xff4b716f);canvas.drawPath(terrain,paint);}
        if(night!=null){
            paint.setColor(Color.WHITE);
            canvas.drawBitmap(night,null,new RectF(LEFT,TOP,LEFT+WIDE,TOP+HIGH),paint);
        }
        for(int i=0;i<entries.size();i++){
            Entry entry=entries.get(i);
            paint.setColor(i==selected?GOLD:CREAM);
            canvas.drawCircle(entry.x,entry.y,i==selected?11:4.5f,paint);
        }
        if(!entries.isEmpty()){
            Entry entry=entries.get(selected);
            paint.setColor(GOLD);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2);
            canvas.drawCircle(entry.x,entry.y,18,paint);paint.setStyle(Paint.Style.FILL);
            label(canvas,title(entry.scene)+"   "+facts.localTime(entry.scene,now)+"   "+facts.offset(entry.scene,now),85,943,34,CREAM);
            label(canvas,"D-pad moves the marker · OK opens the destination",85,995,22,PALE);
        }
        label(canvas,"Made with Natural Earth",1465,995,22,PALE);
    }

    private void drawClocks(Canvas canvas,Instant now){
        for(int i=0;i<entries.size();i++){
            Entry entry=entries.get(i);
            int x=85+(i%4)*442,y=160+(i/4)*392;
            WorldFacts.Point point=facts.point(entry.scene);
            boolean day=point!=null&&sunlit(point.latitude,point.longitude,now);
            paint.setColor(day?0xff224a50:0xff12263b);
            canvas.drawRoundRect(x,y,x+417,y+350,24,24,paint);
            if(i==selected&&open!=null){
                paint.setColor(GOLD);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(4);
                canvas.drawRoundRect(x,y,x+417,y+350,24,24,paint);
                paint.setStyle(Paint.Style.FILL);
            }
            label(canvas,title(entry.scene),x+25,y+61,27,CREAM);
            label(canvas,facts.localTime(entry.scene,now),x+24,y+155,66,GOLD);
            label(canvas,point==null?"":day?"Daylight":"Night",x+25,y+211,24,PALE);
            label(canvas,temperatures.getOrDefault(entry.scene.id,"Weather unavailable"),x+25,y+249,19,PALE);
            label(canvas,facts.offset(entry.scene,now),x+25,y+293,17,PALE);
        }
    }

    private String title(Scene scene){
        return settings.rtl()&&!scene.arabic.isEmpty()?scene.arabic:scene.title;
    }

    private void label(Canvas canvas,String value,float x,float y,int size,int color){
        paint.setColor(color);paint.setTextSize(size);
        paint.setTypeface(typeface);
        canvas.drawText(value,x,y,paint);
    }

    private void updateDescription(){
        if(entries.isEmpty())return;
        Scene scene=entries.get(selected).scene;
        setContentDescription(title(scene)+" "+facts.localTime(scene,Instant.now()));
    }

    @Override public boolean onKeyDown(int key,KeyEvent event){
        if(entries.isEmpty())return super.onKeyDown(key,event);
        if((key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER)&&open!=null){
            open.accept(entries.get(selected).scene.id);
            return true;
        }
        int dx=key==KeyEvent.KEYCODE_DPAD_LEFT?-1:key==KeyEvent.KEYCODE_DPAD_RIGHT?1:0;
        int dy=key==KeyEvent.KEYCODE_DPAD_UP?-1:key==KeyEvent.KEYCODE_DPAD_DOWN?1:0;
        if(dx==0&&dy==0)return super.onKeyDown(key,event);
        if(!map)selected=Math.max(0,Math.min(entries.size()-1,selected+dx+4*dy));
        else{
            Entry current=entries.get(selected);
            float best=Float.MAX_VALUE;
            int nearest=selected;
            for(int i=0;i<entries.size();i++){
                Entry entry=entries.get(i);
                float x=entry.x-current.x,y=entry.y-current.y;
                float direction=x*dx+y*dy;
                if(direction<=0)continue;
                float side=Math.abs(x*dy-y*dx);
                float distance=direction+side*2.4f;
                if(distance<best){best=distance;nearest=i;}
            }
            selected=nearest;
        }
        updateDescription();
        invalidate();
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_UP&&!entries.isEmpty()){
            float x=event.getX()*1920/getWidth(),y=event.getY()*1080/getHeight();
            int nearest=-1;
            if(map){
                float distance=44f;
                for(int i=0;i<entries.size();i++){
                    Entry item=entries.get(i);
                    float d=(float)Math.hypot(item.x-x,item.y-y);
                    if(d<distance){nearest=i;distance=d;}
                }
            }else if(x>=85&&x<1835&&y>=160&&y<940){
                nearest=(int)((y-160)/392)*4+(int)((x-85)/442);
            }
            if(nearest>=0&&nearest<entries.size()){
                if(nearest==selected&&open!=null)open.accept(entries.get(selected).scene.id);
                else selected=nearest;
                updateDescription();
                invalidate();
            }
        }
        return true;
    }

    @Override protected void onDetachedFromWindow(){
        data.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }
}
