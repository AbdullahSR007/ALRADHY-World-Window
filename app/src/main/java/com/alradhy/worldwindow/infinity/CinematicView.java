package com.alradhy.worldwindow.infinity;

import android.animation.ValueAnimator;
import android.content.Context;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;
import android.content.SharedPreferences;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.graphics.*;
import android.view.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * TV-first, 1920x1080 reference canvas. No WebView, no giant scrolling page.
 * Remote DPAD, select/back, mouse hover/click, wheel and swipe all work natively.
 */
public final class CinematicView extends View {
    public interface Actions {
        void play(Scene scene);
        void tools(Scene scene, GalleryStore.Photo photo);
        void addPlace();
        void search();
        void back();
        void download(Scene scene);
        void downloadAllOrPause();
        void downloadPictures(Scene scene);
        void removePictures(Scene scene);
        void ambient(Scene scene,int start);
        default void projector() {}
        void categoryChanged(List<Scene> visible);
        void sceneChanged(Scene scene);
    }
    private static final int BG=Color.rgb(5,18,26);
    private static final int GOLD=Color.rgb(223,181,111);
    private static final int CREAM=Color.rgb(245,244,232);
    private static final int PALE=Color.rgb(178,201,205);
    private static final int PANEL=Color.rgb(13,36,45);
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final LibraryStore library;
    private final PosterLoader posters;
    private final Actions actions;
    private final ArrayList<Scene> visible=new ArrayList<>();
    private static final int HEADER=0,STRIP=1,BUTTONS=2,HERO=3,INFO=4,OFFLINE=5;
    private static final int HEADER_ID=10,HERO_ID=30,ACTION_ID=40,CARD_ID=100,PHOTO_ID=10000,FOOTER_ID=50;
    private static final String[] HEADER_AR={
        "الكل","المدن","الطبيعة","المحيطات","الفضاء","عالمي","العرض الهادئ","إضافة مكان","الخيارات","الغرفة الغامرة"};
    private static final String[] ACTION_AR={"استكشاف","الصور","إدارة النسخة المحفوظة","التنزيلات"};
    private static final String[] GALLERY_AR={"العودة إلى الوجهات","عرض الصور","إدارة الصور","تنزيل الصور"};
    private int categoryIndex=0,index=0,focus=STRIP,buttonIndex=0;
    // Fit the authored content span to a 24-pixel margin on either side at 1080p.
    static final float CONTENT_SCALE_X=1872f/1656f;
    private static final float CONTENT_START=220f;
    private static final float SCREEN_MARGIN=24f;
    private float insetX,insetY,layoutScale=1f;
    private final TvPresentation presentation;
    private int language,textScale;
    private boolean rtl,nightTheme,autoDim,dimmed;
    private boolean connected=true,offlineOnly;
    private String notice="",collectionTitle="";
    private Set<String> visited=Collections.emptySet();
    private final Runnable clearNotice=()->{notice="";invalidate();};
    private final LruCache<String,StaticLayout> arabicLayouts=new LruCache<>(160);
    private final Map<Integer,Drawable> icons=new HashMap<>();
    private Bitmap backdrop,heroTile,priorHero;
    private String heroSceneId="";
    private ValueAnimator heroFade,cardFocus;
    private float fadeFraction=1f,cardScale=1.06f;
    private int stripSlot;
    private float stripOffset;
    private ValueAnimator stripSlide;
    private final List<HitRegion> regions=new ArrayList<>();
    private final ExploreByTouchHelper accessibility;
    private boolean accessibilityDirty=true;

    private static final class HitRegion {
        final int id,area,position;
        final RectF bounds;
        final String title;
        HitRegion(int id,int area,int position,float x,float y,float width,float height,String title){
            this.id=id;
            this.area=area;
            this.position=position;
            this.bounds=new RectF(x,y,x+width,y+height);
            this.title=title;
        }
    }
    private int photoIndex;
    private GalleryStore pictureStore;
    private List<GalleryStore.Photo> photos=Collections.emptyList();
    /** Category chips and the three header actions. */
    private int headerIndex=0;
    private static final int AMBIENT_CHIP=6, ADD_CHIP=7, TOOLS_CHIP=8, PROJECTOR_CHIP=9;
    private static final int CHIP_X=700, CHIP_STEP=117, CHIP_W=110;
    private volatile GalleryStore.Summary pictures=GalleryStore.Summary.EMPTY;
    private float downX,downY;
    private boolean suppressPointerClick;
    private final Typeface heading=Typeface.create("sans-serif-light",Typeface.NORMAL);
    private final Typeface medium=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private final DateTimeFormatter timeFormat=DateTimeFormatter.ofPattern("HH:mm",Locale.US);

    private static final LinearGradient HERO_EMPTY=gradient(220,150,1300,730,0xff122d39,0xff255c6a,0xff0a2731);
    private static final LinearGradient HERO_BOTTOM=gradient(222,400,222,730,0x00101b24,0xe908171f);
    private static final LinearGradient HERO_LEFT=gradient(222,157,700,157,0x7704121a,0x00000000);
    private static final LinearGradient CARD_EMPTY=gradient(0,0,308,205,0xff255264,0xff102e3d);
    private static final LinearGradient CARD_BOTTOM=gradient(0,80,0,205,0x00101920,0xee081821);
    private static LinearGradient gradient(float x,float y,float endX,float endY,int...colors){
        return new LinearGradient(x,y,endX,endY,colors,null,Shader.TileMode.CLAMP);
    }
    private final Matrix imageMatrix=new Matrix();
    private final LruCache<Bitmap,BitmapShader> shaders=new LruCache<>(8);
    private final LruCache<String,String> fitted=new LruCache<>(256);
    private final TextPaint textPaint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap background,panelTexture;
    private final Rect panelBounds=new Rect(1360,157,1876,715);
    private final WorldStore world;
    private final WorldFacts worldFacts;
    private final ExecutorService models=Executors.newSingleThreadExecutor();
    private final ExecutorService packs=Executors.newSingleThreadExecutor();
    private int modelRequest,pictureRequest;
    private boolean closed,reloadPicturesPending,pictureOpening;
    private volatile boolean active;
    private boolean awaitingSelection;
    private String pictureSceneId;
    private String footer="",videoProgress="",pictureProgress="";
    private boolean downloading,savingPictures,unfinished,videoInterrupted,pictureInterrupted;
    private float videoFraction,pictureFraction;
    private final Map<String,MediaStatus> mediaStates=new LinkedHashMap<>();
    private SceneDetails details;
    private String positionLabel="";
    private final Runnable posterReady=()->post(()->{if(active)invalidate();});
    private final Runnable minuteTick=new Runnable(){
        @Override public void run(){
            updateDimming();
            refreshScene();
            scheduleMinute();
        }
    };

    private static final class MediaStatus {
        final boolean offline,photo;
        final int light;
        final String label;
        MediaStatus(WorldStore world,Scene scene){
            String daylight=scene.category.equals("SPACE")?"":world.daylight(scene);
            light=daylight.startsWith("Daylight")?1:daylight.startsWith("Night")?-1:0;
            offline=scene.isOffline();
            photo=offline&&scene.localMedia.endsWith("-offline-photo.img");
            label=scene.downloading?"DOWNLOADING":offline?(photo?"OFFLINE PICTURE":"OFFLINE READY"):
                scene.resolving?"DISCOVERING":scene.hasSource()?"ONLINE READY":
                !scene.error.isEmpty()?"RETRY AVAILABLE":"AWAITING DISCOVERY";
        }
    }

    private static final class SceneDetails {
        final Scene scene;
        final String description,zone,sunAr,sunEn,clock,riyadh,weather;
        final boolean favourite;
        final int weatherCode;
        SceneDetails(WorldStore world,WorldFacts facts,Scene scene,DateTimeFormatter format){
            this.scene=scene;
            org.json.JSONObject info=world.info(scene);
            description=world.description(scene,info);
            zone=world.zone(scene,info);
            sunAr=world.daylightArabic(scene,info);
            sunEn=scene.category.equals("SPACE")?"Space imagery":world.daylight(scene,info);
            favourite=world.favourite(scene);
            String value;
            try{value=ZonedDateTime.now(ZoneId.of(zone)).format(format);}
            catch(java.time.DateTimeException invalidZone){value="--:--";}
            clock=value;
            riyadh=scene.category.equals("SPACE")?"":facts.offset(scene,Instant.now());
            WorldFacts.Weather forecast=facts.weather(scene,false);
            weather=forecast==null?"":forecast.summary();
            weatherCode=forecast==null?-1:forecast.code;
        }
    }

    void resumeUpdates(){
        active=true;
        updateDimming();
        refreshScene();
        refreshPictures();
        scheduleMinute();
    }
    void pauseUpdates(){
        active=false;
        removeCallbacks(minuteTick);
    }
    private void scheduleMinute(){
        removeCallbacks(minuteTick);
        if(active)postDelayed(minuteTick,60_000-System.currentTimeMillis()%60_000);
    }

    void refreshScene(){
        if(!active||closed)return;
        removeCallbacks(updateScene);
        post(updateScene);
    }

    private final Runnable updateScene=this::updateSceneSnapshot;
    private void updateSceneSnapshot(){
        if(!active||closed)return;
        final int request=++modelRequest;
        final List<Scene> page=firstToResolve();
        final Scene selected=selected();
        models.execute(()->{
            Map<String,MediaStatus> statuses=new HashMap<>();
            for(Scene item:page)statuses.put(item.id,new MediaStatus(world,item));
            SceneDetails snapshot=selected==null?null:new SceneDetails(world,worldFacts,selected,timeFormat);
            post(()->{
                if(closed||!active||request!=modelRequest||selected!=selected())return;
                if(mediaStates.size()>200)mediaStates.clear();
                mediaStates.putAll(statuses);
                details=snapshot;
                awaitingSelection=false;
                invalidate();
            });
        });
    }

    void setProgress(SharedPreferences video,SharedPreferences picture){
        downloading=OfflineDownloadService.isRunning();
        savingPictures=OfflineDownloadService.isSavingPictures();
        videoProgress=video.getString("status","");
        pictureProgress=WorldStore.pictureStatus(picture.getString("status",""));
        videoInterrupted=video.getBoolean("active",false);
        pictureInterrupted=picture.getBoolean("active",false);
        unfinished=videoInterrupted||video.getInt("errors",0)>0||
            videoProgress.startsWith("Paused")||videoProgress.startsWith("Storage low");
        videoFraction=fraction(video);
        pictureFraction=fraction(picture);
        invalidate();
    }

    private float fraction(SharedPreferences prefs){
        int total=prefs.getInt("total",0);
        return total>0?(float)prefs.getInt("done",0)/total:0;
    }

    public CinematicView(Context c,LibraryStore store,Actions listener){
        super(c);library=store;actions=listener;posters=new PosterLoader(store);world=new WorldStore(c);
        worldFacts=new WorldFacts(c);
        presentation=new TvPresentation(c);
        applyPresentation();
        for(int icon:new int[]{R.drawable.tv_play,R.drawable.tv_picture,R.drawable.tv_save,
            R.drawable.tv_remove,R.drawable.tv_pause,R.drawable.tv_back,R.drawable.tv_sun,R.drawable.tv_cloud,R.drawable.tv_rain,R.drawable.tv_night}){
            icons.put(icon,c.getDrawable(icon).mutate());
        }
        visible.addAll(store.scenes);
        accessibility=new ExploreByTouchHelper(this){
            @Override protected int getVirtualViewAt(float x,float y){
                HitRegion hit=hitAt(x,y);
                return hit==null?INVALID_ID:hit.id;
            }
            @Override protected void getVisibleVirtualViews(List<Integer> ids){
                for(HitRegion hit:regions)ids.add(hit.id);
            }
            @Override protected void onPopulateNodeForVirtualView(int id,AccessibilityNodeInfoCompat node){
                HitRegion hit=region(id);
                if(hit==null){
                    node.setContentDescription("Unavailable");
                    node.setBoundsInParent(new Rect(0,0,1,1));
                    node.setVisibleToUser(false);
                    return;
                }
                node.setContentDescription(hit.title);
                float left=screenX(hit.bounds.left), right=screenX(hit.bounds.right);
                node.setBoundsInParent(new Rect(Math.round(Math.min(left,right)),
                    Math.round((insetY+hit.bounds.top*layoutScale)*getHeight()/1080),
                    Math.round(Math.max(left,right)),
                    Math.round((insetY+hit.bounds.bottom*layoutScale)*getHeight()/1080)));
                node.setClassName(hit.area==INFO?"android.widget.TextView":"android.widget.Button");
                node.setSelected(isFocused(hit));
                node.setClickable(hit.area!=INFO);
                if(hit.area!=INFO)node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK);
            }
            @Override protected boolean onPerformActionForVirtualView(int id,int action,android.os.Bundle args){
                HitRegion hit=region(id);
                if(hit==null||hit.area==INFO||action!=AccessibilityNodeInfoCompat.ACTION_CLICK)return false;
                focusRegion(hit);
                activate();
                return true;
            }
        };
        ViewCompat.setAccessibilityDelegate(this,accessibility);
        setFocusable(true);setFocusableInTouchMode(true);
    }
    void applyPresentation(){
        language=presentation.language();
        textScale=presentation.scale();
        rtl=presentation.rtl();
        nightTheme=presentation.oled();
        autoDim=presentation.autoDim();
        insetX=presentation.overscan()?48:0;
        insetY=presentation.overscan()?27:0;
        layoutScale=presentation.overscan()?.95f:1f;
        fitted.evictAll();
        arabicLayouts.evictAll();
        accessibilityDirty=true;
        updateDimming();
        invalidate();
    }

    private void updateDimming(){
        dimmed=autoDim&&(LocalTime.now().getHour()>=20||LocalTime.now().getHour()<6);
    }

    void setConnected(boolean value){
        if(connected==value)return;
        connected=value;
        if(connected&&!offlineOnly&&focus==OFFLINE)focus=HERO;
        accessibilityDirty=true;
        invalidate();
    }

    void showNotice(String value){
        notice=value;
        removeCallbacks(clearNotice);
        postDelayed(clearNotice,6500);
        invalidate();
    }

    private boolean showOfflineShortcut(){return !connected||offlineOnly;}

    void toggleOffline(){
        Scene scene=selected();
        offlineOnly=!offlineOnly;
        restoreSelection(selectedCategory(),scene==null?"":scene.id);
        setFocusArea(selected()==null?HEADER:STRIP);
    }

    private String choose(String en,String ar){
        if(language==TvPresentation.ARABIC)return ar;
        if(language==TvPresentation.BILINGUAL&&!en.equals(ar))return en+" / "+ar;
        return en;
    }

    private String sceneTitle(Scene scene){
        return rtl&&!scene.arabic.isEmpty()?scene.arabic:scene.title;
    }

    private String categoryLabel(String category){
        String english=category.length()>1?category.charAt(0)+category.substring(1).toLowerCase(Locale.ROOT):category;
        return choose(english,WorldStore.categoryName(category));
    }

    public Scene selected(){return visible.isEmpty()?null:visible.get(Math.max(0,Math.min(index,visible.size()-1)));}
    String selectedCategory(){return SceneCatalog.CATEGORIES[categoryIndex];}
    void setSummary(GalleryStore.Summary summary,String status){
        pictures=summary;
        footer=status;
        accessibilityDirty=true;
        invalidate();
    }
    private void selectionUpdated(){
        positionLabel=String.format(Locale.US,"%02d  /  %02d",index+1,visible.size());
        stripSlot=index%5;
        accessibilityDirty=true;
        awaitingSelection=active;
        refreshScene();
        if(!active)invalidate();
    }
    void restoreSelection(String category,String sceneId){
        int savedCategory=Arrays.asList(SceneCatalog.CATEGORIES).indexOf(category);
        if(savedCategory<0)return;
        showCategory(savedCategory);
        for(int i=0;i<visible.size();i++){
            if(visible.get(i).id.equals(sceneId)){
                index=i;
                break;
            }
        }
        selectionUpdated();
    }
    void showCollection(List<Scene> scenes,String title){
        Scene last=selected();
        closePictures();
        finishStripSlide();
        visible.clear();
        visible.addAll(scenes);
        collectionTitle=title;
        index=last==null?0:Math.max(0,visible.indexOf(last));
        setFocusArea(visible.isEmpty()?HEADER:STRIP);
        selectionUpdated();
        actions.categoryChanged(firstToResolve());
    }

    void setVisited(Set<String> ids){
        visited=ids;
        invalidate();
    }

    GalleryStore.Summary pictureSummary(){return pictures;}
    int posterCacheBytes(){return posters.cacheBytes();}
    boolean isConnected(){return connected;}

    public List<Scene> firstToResolve(){
        ArrayList<Scene> result=new ArrayList<>();
        int start=(index/5)*5;
        for(int i=start;i<Math.min(start+5,visible.size());i++)result.add(visible.get(i));
        return result;
    }
    public void selectCategory(int i){
        showCategory(Math.max(0,Math.min(SceneCatalog.CATEGORIES.length-1,i)));
        selectionUpdated();actions.categoryChanged(firstToResolve());
        Scene s=selected();if(s!=null)actions.sceneChanged(s);
    }
    private void showCategory(int category){
        collectionTitle="";
        closePictures();
        categoryIndex=category;
        headerIndex=category;
        visible.clear();
        for(Scene scene:library.category(SceneCatalog.CATEGORIES[categoryIndex])){
            if(!offlineOnly||scene.isOffline())visible.add(scene);
        }
        index=0;
        finishStripSlide();
    }
    private void move(int d){
        int size=pictureStore==null?visible.size():photos.size();
        if(size==0)return;
        int current=pictureStore==null?index:photoIndex;
        setCard(Math.floorMod(current+d,size),true);
    }
    private void setCard(int target,boolean animate){
        int previous=pictureStore==null?index:photoIndex;
        if(previous==target)return;
        stripSlot=target%5;
        if(animate&&previous/5!=target/5)animateStrip(target>previous?1:-1);
        if(pictureStore!=null){
            photoIndex=target;
            animateFocus();
            accessibilityDirty=true;
            invalidate();
            return;
        }
        index=target;
        animateFocus();
        selectionUpdated();
        actions.categoryChanged(firstToResolve());
        Scene scene=selected();
        if(scene!=null)actions.sceneChanged(scene);
    }
    private void animateStrip(int direction){
        finishStripSlide();
        stripSlide=ValueAnimator.ofFloat(direction*84f,0f);
        stripSlide.setDuration(150);
        stripSlide.setInterpolator(new android.view.animation.DecelerateInterpolator());
        stripSlide.addUpdateListener(animator->{
            stripOffset=(float)animator.getAnimatedValue();
            invalidate();
        });
        stripSlide.start();
    }
    private void finishStripSlide(){
        if(stripSlide!=null){stripSlide.cancel();stripSlide=null;}
        stripOffset=0;
    }
    private void showPictures(Scene scene){
        pictureStore=new GalleryStore(getContext(),scene);
        pictureSceneId=scene.id;
        photoIndex=0;
        pictureOpening=true;
        stripSlot=0;
        accessibilityDirty=true;
        refreshPictures();
        invalidate();
    }
    boolean closePictures(){
        if(pictureStore==null)return false;
        pictureStore=null;
        pictureSceneId=null;
        pictureOpening=false;
        pictureRequest++;
        photos=Collections.emptyList();
        focus=STRIP;
        stripSlot=index%5;
        finishStripSlide();
        accessibilityDirty=true;
        invalidate();
        return true;
    }
    void packChanged(String id){
        if(Objects.equals(id,pictureSceneId))refreshPictures();
    }
    void refreshPictures(){
        if(pictureStore==null||closed)return;
        if(reloadPicturesPending)return;
        reloadPicturesPending=true;
        post(reloadPictures);
    }
    private final Runnable reloadPictures=()->{
        reloadPicturesPending=false;
        GalleryStore store=pictureStore;
        if(store==null||closed)return;
        int request=++pictureRequest;
        packs.execute(()->{
            List<GalleryStore.Photo> saved=store.saved();
            post(()->{
                if(closed||pictureStore!=store||pictureRequest!=request)return;
                photos=saved;
                accessibilityDirty=true;
                photoIndex=Math.max(0,Math.min(photoIndex,photos.size()-1));
                if(pictureOpening){
                    pictureOpening=false;
                    focus=photos.isEmpty()?BUTTONS:STRIP;
                    buttonIndex=photos.isEmpty()?2:1;
                }
                invalidate();
            });
        });
    };
    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        if(width==0||height==0)return;
        background=Bitmap.createBitmap(Math.min(width,960),Math.min(height,540),Bitmap.Config.RGB_565);
        Canvas canvas=new Canvas(background);
        canvas.scale(background.getWidth()/1920f,background.getHeight()/1080f);
        paintBackground(canvas);
        if(panelTexture==null){
            panelTexture=Bitmap.createBitmap(516,558,Bitmap.Config.ARGB_8888);
            Canvas panel=new Canvas(panelTexture);
            rounded(panel,0,0,516,558,26,0xdd102b35);
            outline(panel,0,0,516,558,26,0x6669979b,1.8f);
            for(int i=0;i<4;i++)rounded(panel,44,273+65*i,429,57,14,i==3?0xffa87b42:0xff254a58);
        }
    }
    private final Rect backgroundBounds=new Rect(0,0,1920,1080);
    @Override protected void onDraw(Canvas raw){
        super.onDraw(raw);
        float sx=getWidth()/1920f,sy=getHeight()/1080f;
        raw.save();
        raw.scale(sx,sy);
        regions.clear();
        Bitmap layer=backdrop==null?background:backdrop;
        if(layer!=null&&!nightTheme){
            p.setColor(Color.WHITE);
            p.setShader(null);
            raw.drawBitmap(layer,null,backgroundBounds,p);
        }else raw.drawColor(nightTheme?Color.BLACK:0xff06131c);
        raw.translate(insetX,insetY);
        raw.scale(layoutScale,layoutScale);
        if(rtl){raw.translate(1920,0);raw.scale(-1,1);}
        raw.translate(SCREEN_MARGIN-CONTENT_START*CONTENT_SCALE_X,0);
        raw.scale(CONTENT_SCALE_X,1);
        drawHeader(raw);
        Scene s=selected();
        if(s!=null){
            if(pictureStore!=null){drawPictureHero(raw,s);drawPictureControls(raw,s);}
            else {drawHero(raw,s);drawDetails(raw,s);}
        }
        if(s==null)label(raw,!collectionTitle.isEmpty()?choose("No destinations match this selection","لا توجد وجهات مطابقة لهذا الاختيار"):offlineOnly?
            choose("No saved destinations in this category","لا توجد وجهات محفوظة في هذا التصنيف"):
            choose("Add a place or favourite a destination to build My World","أضف مكانًا أو وجهة مفضلة لبناء عالمي"),
            240,450,28,CREAM,medium,false);
        if(showOfflineShortcut())drawOfflineShortcut(raw,s!=null);
        if(pictureStore!=null)drawPictureStrip(raw);
        else drawStrip(raw);
        drawFooter(raw);
        raw.restore();
        if(dimmed)raw.drawColor(0x38000000);
        if(accessibilityDirty){
            accessibilityDirty=false;
            accessibility.invalidateRoot();
        }
    }
    private void paintBackground(Canvas c){
        p.setShader(new LinearGradient(0,0,1900,1080,new int[]{0xff06111a,0xff0a2733,0xff09121b},null,Shader.TileMode.CLAMP));
        c.drawRect(0,0,1920,1080,p);p.setShader(null);
        p.setColor(0x2230afc3);
        for(int i=0;i<17;i++)c.drawCircle(1800-i*43,105+i*51,120+i*13,p);
        Random random=new Random(75);
        for(int i=0;i<95;i++){
            p.setColor((i%4==0)?0x44ffe8c5:0x228abec5);
            c.drawCircle(130+random.nextInt(1760),random.nextInt(1080),1+random.nextInt(3),p);
        }
    }
    private void drawHeader(Canvas c){
        int titleX=rtl?232:318;
        label(c,"ALRADHY",titleX,64,31*100f/textScale,GOLD,medium,false);
        label(c,rtl?"نافذة العالم":"WORLD WINDOW",titleX,112,44*100f/textScale,CREAM,heading,false);


        for(int i=0;i<=PROJECTOR_CHIP;i++){
            int x=CHIP_X+i*CHIP_STEP;
            boolean ambientChip=i==AMBIENT_CHIP || i==PROJECTOR_CHIP;
            boolean current=i<SceneCatalog.CATEGORIES.length && i==categoryIndex;
            boolean focused=focus==HEADER && headerIndex==i;
            rounded(c,x,57,CHIP_W,57,16,ambientChip?0x66a87b42:current?0x668db3af:0x55203843);
            if(focused)outline(c,x-3,54,CHIP_W+6,63,18,GOLD,3.5f);
            else if(current)outline(c,x,57,CHIP_W,57,16,GOLD,2);
            String title=i==AMBIENT_CHIP?"AMBIENT":i==ADD_CHIP?"+ PLACE":i==TOOLS_CHIP?"OPTIONS":
                i==PROJECTOR_CHIP?"PROJECTOR":SceneCatalog.CATEGORIES[i];
            int colour=current||ambientChip?CREAM:PALE;
            if(language==TvPresentation.BILINGUAL){
                label(c,fit(title,16,115),x+CHIP_W/2f,80,16,colour,medium,true);
                label(c,fit(HEADER_AR[i],16,115),x+CHIP_W/2f,106,16,colour,medium,true);
            }else label(c,fit(rtl?HEADER_AR[i]:title,19,115),x+CHIP_W/2f,94,19,colour,medium,true);
            hit(HEADER_ID+i,HEADER,i,x,57,CHIP_W,57,title+" / "+HEADER_AR[i]);
        }
        rounded(c,224,132,1650,1,0,0x66789598);
    }
    private void drawHero(Canvas c,Scene s){
        MediaStatus media=mediaStates.get(s.id);
        Bitmap bitmap=posters.peek(s,media!=null&&media.offline,1120,560,true,posterReady);
        if(bitmap!=null)updateHero(bitmap,s.id);
        if(heroTile!=null){
            if(priorHero!=null&&fadeFraction<1f)tile(c,priorHero,222,157,1118,558);
            tile(c,heroTile,222,157,1118,558,Math.round(fadeFraction*255));
        }else {
            p.setShader(HERO_EMPTY);
            c.drawRoundRect(222,157,1340,715,25,25,p);p.setShader(null);
            drawGlobe(c,840,410);
            p.setShader(HERO_BOTTOM);
            c.drawRoundRect(222,157,1340,715,25,25,p);
            p.setShader(HERO_LEFT);
            c.drawRoundRect(222,157,1340,715,25,25,p);
            p.setShader(null);
        }
        boolean offline=media!=null&&media.offline;
        pill(c,255,194,offline?choose("OFFLINE COLLECTION","المجموعة المحفوظة"):
            s.mime.startsWith("video/")?choose("CINEMATIC FOOTAGE","مشاهد سينمائية"):choose("WORLD GALLERY","معرض العالم"),
            offline?0xff408e81:0xaa162e3b);
        String title=fit(sceneTitle(s),76,950);
        label(c,title,269,567,Math.min(76,title.length()>20?62:76),CREAM,heading,false);
        if(language==TvPresentation.BILINGUAL)label(c,fit(s.arabic,37,950),274,628,37,0xffe9c891,medium,false);
        label(c,categoryLabel(s.category),275,676,25,0xffd5e5e5,heading,false);
        outline(c,222,157,1118,558,25,focus==HERO?GOLD:0x44d2a66b,focus==HERO?4f:1.8f);
        hit(HERO_ID,HERO,0,222,157,1118,558,s.title+" / "+s.arabic+" · Explore / استكشاف");
    }
    private void drawGlobe(Canvas c,float cx,float cy){
        p.setColor(0x1148b4ca);c.drawCircle(cx,cy,240,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);p.setColor(0x6676d2c9);
        c.drawCircle(cx,cy,207,p);c.drawOval(cx-98,cy-207,cx+98,cy+207,p);
        c.drawOval(cx-205,cy-90,cx+205,cy+90,p);
        c.drawLine(cx-207,cy,cx+207,cy,p);
        p.setStyle(Paint.Style.FILL);
    }
    private void drawPictureHero(Canvas c,Scene scene){
        rounded(c,222,157,1118,558,25,0xff06151e);
        if(photos.isEmpty()){
            label(c,fit(scene.title,58,950),269,433,58,CREAM,heading,false);
            label(c,"Save pictures to view them here, even offline",271,487,25,PALE,medium,false);
        }else{
            GalleryStore.Photo photo=photos.get(photoIndex);
            Bitmap bitmap=posters.peekPicture(pictureStore.file(photo),1120,560,posterReady);
            if(bitmap!=null){
                float scale=Math.min(1118f*CONTENT_SCALE_X/bitmap.getWidth(),465f/bitmap.getHeight());
                float wide=bitmap.getWidth()*scale/CONTENT_SCALE_X, high=bitmap.getHeight()*scale;
                image(c,bitmap,222+(1118-wide)/2,157+(465-high)/2,wide,high,4);
            }
            label(c,fit(details!=null&&details.scene==scene?details.description:"",26,1000),253,653,26,CREAM,heading,false);
            String credit=photo.credit.isEmpty()?photo.provider:photo.credit+" • "+photo.provider;
            label(c,fit(credit+" • "+photo.license,18,1035),253,686,18,PALE,medium,false);
        }
        outline(c,222,157,1118,558,25,focus==HERO?GOLD:0x44d2a66b,focus==HERO?4f:1.8f);
        if(!photos.isEmpty())hit(HERO_ID,HERO,0,222,157,1118,558,scene.title+" · Slideshow / عرض الصور");
    }
    private void drawPictureControls(Canvas c,Scene scene){
        drawPanelTexture(c);
        label(c,choose("PICTURES","الصور"),1402,215,27,GOLD,medium,false);
        label(c,fit(sceneTitle(scene),42,430),1402,313,42,CREAM,heading,false);
        label(c,photos.isEmpty()?"لم تُحفظ صور بعد":photos.size()+" صورة محفوظة • جاهزة للعرض",1404,371,23,PALE,medium,false);
        boolean running=savingPictures;
        action(c,0,1404,430,"←    BACK TO DESTINATIONS",false);
        action(c,1,1404,495,"▶    SLIDESHOW • ALL PLACES",false);
        action(c,2,1404,560,photos.isEmpty()?"↓    حفظ الصور":"▧    إدارة الصور المحفوظة",false);
        action(c,3,1404,625,running?"Ⅱ    PAUSE PICTURE DOWNLOADS":"⇩    DOWNLOAD ALL PICTURES",true);
        label(c,pictures.packs+" ready packs  •  "+pictures.photos+" photos  •  "+library.human(pictures.bytes),
            1408,703,18,0xffb9ccd0,medium,false);
    }
    private void drawPictureStrip(Canvas c){
        label(c,choose("OFFLINE PICTURES","الصور المحفوظة"),229,759,26,GOLD,medium,false);
        if(photos.isEmpty())return;
        label(c,"OK  FULL SCREEN     "+(photoIndex+1)+" / "+photos.size()+"     ◀  ▶",1865,757,21,PALE,medium,false,true);
        int start=photoIndex/5*5;
        c.save();
        c.clipRect(221,780,1865,1002);
        for(int i=0;i<5 && start+i<photos.size();i++){
            int j=start+i;
            GalleryStore.Photo photo=photos.get(j);
            int x=228+i*328+Math.round(stripOffset);
            rounded(c,x,789,308,205,15,0xff183744);
            Bitmap bitmap=posters.peekPicture(pictureStore.file(photo),320,213,posterReady);
            if(bitmap!=null)image(c,bitmap,x,789,308,205,15);
            if(j==photoIndex)outline(c,x-3,786,314,211,17,GOLD,focus==STRIP?4.3f:2.5f);
            hit(PHOTO_ID+j,STRIP,j,x,789,308,205,"Photo "+(j+1)+" / صورة "+(j+1));
        }
        c.restore();
    }
    private void drawDetails(Canvas c,Scene s){
        drawPanelTexture(c);
        SceneDetails data=details!=null&&details.scene==s?details:null;
        MediaStatus media=mediaStates.get(s.id);
        boolean offline=media!=null&&media.offline;
        label(c,data!=null&&data.favourite?choose("MY WORLD","عالمي"):choose("DESTINATION","الوجهة"),1401,207,21,GOLD,medium,false);
        label(c,positionLabel,1815,207,22,PALE,medium,true);
        if(data!=null){
            label(c,fit(language==TvPresentation.ENGLISH?data.sunEn:data.sunAr,19,430),
                1402,260,19,0xff9bb7bd,medium,false);
            label(c,fit(data.riyadh,18,430),1402,285,18,PALE,medium,false);
            if(data.weatherCode>=0){
                int icon=data.weatherCode==0?R.drawable.tv_sun:data.weatherCode>=51?R.drawable.tv_rain:R.drawable.tv_cloud;
                drawIcon(c,icon,1402,291,22,GOLD);
                label(c,fit(data.weather,17,389),1432,309,17,PALE,medium,false);
            }
        }
        label(c,fit(sceneTitle(s),52,436),1402,344,52,CREAM,heading,false);
        label(c,data==null?"--:--":data.clock,1404,414,48,GOLD,medium,false);
        if(data!=null)label(c,fit(choose("LOCAL TIME","الوقت المحلي")+" • "+data.zone.replace('_',' '),20,265),1560,410,20,PALE,medium,false);
        action(c,0,1404,430,"▶    EXPLORE NOW",false);
        int saved=pictures.count(s);
        action(c,1,1404,495,saved>0?"▧    PICTURES  •  "+saved+" SAVED":"▧    PICTURES",false);
        action(c,2,1404,560,offline?"×    REMOVE OFFLINE COPY":"↓    SAVE THIS SCENE",false);
        action(c,3,1404,625,savingPictures?"Ⅱ    PAUSE PICTURE DOWNLOADS":
            downloading?"Ⅱ    PAUSE DOWNLOADS":
            unfinished?"⇩    RESUME DOWNLOADS":"⇩    DOWNLOAD ALL",true);
        label(c,media==null?"":media.label,1408,703,18,offline?0xff91e0c4:0xffb9ccd0,medium,false);
    }
    private void drawPanelTexture(Canvas canvas){
        if(panelTexture==null)return;
        p.setColor(Color.WHITE);
        p.setShader(null);
        canvas.drawBitmap(panelTexture,null,panelBounds,p);
    }

    private void action(Canvas c,int n,int x,int y,String name,boolean warm){
        if(focus==BUTTONS&&buttonIndex==n)outline(c,x-3,y-3,435,63,15,GOLD,4);
        int separator=name.indexOf("    ");
        String copy=separator<0?name:name.substring(separator+4);
        String arabic=pictureStore==null?ACTION_AR[n]:GALLERY_AR[n];
        if(copy.contains("PAUSE"))arabic="إيقاف مؤقت";
        else if(copy.contains("RESUME"))arabic="استئناف التنزيلات";
        else if(copy.contains("DOWNLOAD ALL"))arabic=pictureStore==null?"تنزيل المجموعة":"تنزيل كل الصور";
        int icon=n==0?R.drawable.tv_play:n==1?R.drawable.tv_picture:R.drawable.tv_save;
        if(name.startsWith("←"))icon=R.drawable.tv_back;
        else if(name.startsWith("×"))icon=R.drawable.tv_remove;
        else if(name.startsWith("Ⅱ"))icon=R.drawable.tv_pause;
        else if(name.startsWith("▶"))icon=R.drawable.tv_play;
        int color=warm?0xff0c1a1f:CREAM;
        drawIcon(c,icon,x+17,y+16,25,color);
        if(language==TvPresentation.BILINGUAL&&!copy.equals(arabic)){
            label(c,fit(copy,16,365),x+54,y+23,16,color,medium,false);
            label(c,fit(arabic,16,365),x+54,y+48,16,color,medium,false);
        }else label(c,fit(rtl?arabic:copy,23,365),x+54,y+37,23,color,medium,false);
        hit(ACTION_ID+n,BUTTONS,n,x,y,429,57,choose(copy,arabic));
    }

    private void drawIcon(Canvas canvas,int id,int x,int y,int size,int color){
        Drawable icon=icons.get(id);
        icon.setTint(color);
        icon.setBounds(x,y,x+size,y+size);
        if(rtl&&id!=R.drawable.tv_back){
            canvas.save();
            canvas.scale(-1,1,x+size/2f,0);
            icon.draw(canvas);
            canvas.restore();
        }else icon.draw(canvas);
    }

    private void drawOfflineShortcut(Canvas canvas,boolean hasScene){
        int x=hasScene?945:235,y=hasScene?194:495;
        String title=offlineOnly?choose("SHOW ALL","عرض الكل"):choose("OFFLINE · SHOW SAVED","غير متصل · المحفوظة");
        rounded(canvas,x,y,365,46,14,0xff203d46);
        if(focus==OFFLINE)outline(canvas,x-2,y-2,369,50,15,GOLD,4f);
        label(canvas,fit(title,19,340),x+182,y+29,19,CREAM,medium,true);
        hit(60,OFFLINE,0,x,y,365,46,title);
    }

    private void animateFocus(){
        if(cardFocus!=null)cardFocus.cancel();
        cardFocus=ValueAnimator.ofFloat(1f,1.06f);
        cardFocus.setDuration(140);
        cardFocus.addUpdateListener(animation->{
            cardScale=(float)animation.getAnimatedValue();
            invalidate();
        });
        cardFocus.start();
    }

    private void updateHero(Bitmap next,String id){
        if(heroTile==next)return;
        if(heroFade!=null)heroFade.cancel();
        priorHero=heroSceneId.equals(id)?null:heroTile;
        heroSceneId=id;
        heroTile=next;
        if(!nightTheme)buildBackdrop(next);
        if(priorHero==null){fadeFraction=1f;return;}
        heroFade=ValueAnimator.ofFloat(0f,1f);
        heroFade.setDuration(150);
        heroFade.addUpdateListener(animation->{
            fadeFraction=(float)animation.getAnimatedValue();
            if(fadeFraction>=1f)priorHero=null;
            invalidate();
        });
        heroFade.start();
    }

    private void buildBackdrop(Bitmap photo){
        int sample=photo.getPixel(photo.getWidth()*2/3,photo.getHeight()/3);
        int accent=Color.rgb((Color.red(sample)+22)/3,(Color.green(sample)+55)/3,(Color.blue(sample)+63)/3);
        Bitmap texture=Bitmap.createBitmap(240,135,Bitmap.Config.RGB_565);
        Canvas canvas=new Canvas(texture);
        Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setShader(new RadialGradient(157,49,190,accent,0xff07131c,Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,240,135,paint);
        paint.setShader(null);
        Bitmap small=Bitmap.createScaledBitmap(photo,15,8,true);
        paint.setAlpha(35);
        canvas.drawBitmap(small,null,new Rect(0,0,240,135),paint);
        if(small!=photo)small.recycle();
        backdrop=texture;
    }
    private void drawStrip(Canvas c){
        label(c,collectionTitle.isEmpty()?choose("EXPLORE THE COLLECTION","استكشف المجموعة"):fit(collectionTitle,26,1120),
            229,759,26,GOLD,medium,false);
        int page=index/5;
        if(!visible.isEmpty())label(c,choose("PAGE","صفحة")+" "+(page+1)+" / "+((visible.size()+4)/5),1865,757,20,PALE,medium,false,true);
        int start=page*5;
        c.save();
        c.clipRect(221,780,1865,1002);
        for(int i=0;i<5;i++){
            int j=start+i;if(j>=visible.size())break;
            Scene s=visible.get(j);
            int x=228+i*328+Math.round(stripOffset),y=789;
            MediaStatus media=mediaStates.get(s.id);
            boolean offline=media!=null&&media.offline;
            Bitmap bmp=posters.peek(s,offline,320,213,true,posterReady);
            boolean focused=j==index&&focus==STRIP;
            c.save();
            if(focused){
                c.scale(cardScale,cardScale,x+154,891.5f);
                rounded(c,x+1,y+5,308,205,16,0x7000060b);
            }
            if(bmp!=null)tile(c,bmp,x,y,308,205);
            else{
                cardShade(c,CARD_EMPTY,x,y);
                p.setStyle(Paint.Style.STROKE);p.setColor(0x447ed4d8);p.setStrokeWidth(2);
                c.drawCircle(x+154,y+80,46,p);p.setStyle(Paint.Style.FILL);
                cardShade(c,CARD_BOTTOM,x,y);
            }
            label(c,fit(sceneTitle(s),29,280),x+16,y+165,29,CREAM,medium,false);
            label(c,media!=null&&media.photo?"● PHOTO SAVED":offline?"● SAVED":s.mime.startsWith("video/")?"▶ VIDEO":"◇ "+s.category,
                x+17,y+188,15,offline?0xff8edac5:GOLD,medium,false);
            if(visited.contains(s.id)){
                rounded(c,x+11,y+10,104,31,10,0xe6256057);
                label(c,rtl?"تمت الزيارة":"VISITED",x+63,y+33,16,CREAM,medium,true);
            }
            if(media!=null&&media.light!=0){
                int lightX=x+(visited.contains(s.id)?118:11);
                rounded(c,lightX,y+10,33,31,11,0xdd142e3b);
                drawIcon(c,media.light>0?R.drawable.tv_sun:R.drawable.tv_night,lightX+6,y+15,20,GOLD);
            }
            int pack=pictures.count(s);
            if(pack>0){
                String badge="▧ "+pack;
                p.setTypeface(medium);p.setTextSize(16);
                float bw=p.measureText(badge)+22;
                rounded(c,x+308-bw-10,y+10,bw,30,14,0xdd2f7a6c);
                label(c,badge,x+308-bw-10+11,y+31,16,CREAM,medium,false);
            }
            if(j==index)outline(c,x-3,y-3,314,211,17,
                focus==STRIP?GOLD:0xffa5bebb,focus==STRIP?4.3f:2.5f);
            c.restore();
            float grow=focused?cardScale:1f;
            float width=308*grow,height=205*grow;
            hit(CARD_ID+j,STRIP,j,x+(308-width)/2,y+(205-height)/2,width,height,choose(s.title,s.arabic));
        }
        c.restore();
    }
    private void cardShade(Canvas c,Shader shade,int x,int y){
        c.save();
        c.translate(x,y);
        p.setShader(shade);
        c.drawRoundRect(0,0,308,205,15,15,p);
        p.setShader(null);
        c.restore();
    }
    private void drawFooter(Canvas c){
        rounded(c,227,1015,1640,2,0,0x665c878a);
        label(c,fit(footer,19,905),230,1052,19,PALE,medium,false);
        if(!footer.isEmpty())hit(FOOTER_ID,INFO,0,230,1024,800,33,footer);
        boolean pictureStatus=savingPictures||pictureStore!=null&&!downloading;
        String progress=pictureStatus?pictureProgress:videoProgress;
        if(downloading){
            float fraction=pictureStatus?pictureFraction:videoFraction;
            if(fraction>0)rounded(c,227,1015,1640f*fraction,3,0,GOLD);
        }else if(pictureStatus?pictureInterrupted:videoInterrupted){
            progress="Download interrupted • resume when ready";
        }
        String status=notice.isEmpty()?progress:notice;
        if(!status.isEmpty()){
            rounded(c,1150,1022,716,42,15,0xee17343f);
            label(c,fit(status,19,670),1844,1050,19,GOLD,medium,false,true);
        }
    }
    private String fit(String value,int size,int width){
        String key=size+":"+width+":"+value;
        String result=fitted.get(key);
        if(result==null){
            textPaint.setTypeface(medium);
            textPaint.setTextSize(scaled(size));
            result=TextUtils.ellipsize(value,textPaint,width,TextUtils.TruncateAt.END).toString();
            fitted.put(key,result);
        }
        return result;
    }
    private void pill(Canvas c,int x,int y,String t,int color){
        p.setTypeface(medium);p.setTextSize(scaled(19));
        int w=(int)p.measureText(t)+37;
        rounded(c,x,y,w,43,18,color);
        label(c,t,x+18,y+28,19,CREAM,medium,false);
    }
    private void rect(Canvas c,float x,float y,float w,float h,int color,float radius){
        p.setColor(color);p.setShader(null);
        if(radius>0)c.drawRoundRect(x,y,x+w,y+h,radius,radius,p);
        else c.drawRect(x,y,x+w,y+h,p);
    }
    private void rounded(Canvas c,float x,float y,float w,float h,float radius,int color){rect(c,x,y,w,h,color,radius);}
    private void outline(Canvas c,float x,float y,float w,float h,float radius,int color,float thick){
        p.setShader(null);p.setColor(color);p.setStrokeWidth(thick);p.setStyle(Paint.Style.STROKE);
        c.drawRoundRect(x,y,x+w,y+h,radius,radius,p);p.setStyle(Paint.Style.FILL);
    }
    private float scaled(float size){return Math.max(size>=22?24:20,size)*textScale/100f;}

    private void label(Canvas canvas,String text,float x,float baseline,float size,int color,Typeface font,boolean center){
        styledText(canvas,text,x,baseline,size,color,font,center?Paint.Align.CENTER:Paint.Align.LEFT);
    }

    private void label(Canvas canvas,String text,float x,float baseline,float size,int color,Typeface font,boolean center,boolean alignRight){
        styledText(canvas,text,x,baseline,size,color,font,Paint.Align.RIGHT);
    }

    private void styledText(Canvas canvas,String text,float x,float baseline,float size,int color,Typeface font,Paint.Align align){
        if(text.isEmpty())return;
        size=scaled(size);
        Paint.Align physical=align==Paint.Align.CENTER?align:rtl?
            (align==Paint.Align.LEFT?Paint.Align.RIGHT:Paint.Align.LEFT):align;
        canvas.save();
        canvas.scale((rtl?-1:1)/CONTENT_SCALE_X,1,x,0);
        if(hasArabic(text)){
            String key=size+":"+color+":"+font.hashCode()+":"+text;
            StaticLayout layout=arabicLayouts.get(key);
            if(layout==null){
                TextPaint paint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(color);
                paint.setTypeface(font);
                paint.setTextSize(size);
                int width=Math.max(1,(int)Math.ceil(Layout.getDesiredWidth(text,paint))+2);
                layout=StaticLayout.Builder.obtain(text,0,text.length(),paint,width)
                    .setIncludePad(false).setMaxLines(1)
                    .setTextDirection(rtl?TextDirectionHeuristics.FIRSTSTRONG_RTL:TextDirectionHeuristics.FIRSTSTRONG_LTR)
                    .build();
                arabicLayouts.put(key,layout);
            }
            float start=x-(physical==Paint.Align.RIGHT?layout.getWidth():
                physical==Paint.Align.CENTER?layout.getWidth()/2f:0);
            canvas.save();
            canvas.translate(start,baseline-layout.getLineBaseline(0));
            layout.draw(canvas);
            canvas.restore();
        }else{
            p.setShader(null);
            p.setColor(color);
            p.setTypeface(font);
            p.setTextSize(size);
            p.setTextAlign(physical);
            canvas.drawText(text,x,baseline,p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        canvas.restore();
    }

    private boolean hasArabic(String text){
        for(int i=0;i<text.length();i++)if(text.charAt(i)>=0x0600&&text.charAt(i)<=0x06ff)return true;
        return false;
    }

    private final RectF tileBounds=new RectF();
    private void tile(Canvas canvas,Bitmap bitmap,int x,int y,int width,int height){
        tile(canvas,bitmap,x,y,width,height,255);
    }

    private void tile(Canvas canvas,Bitmap bitmap,int x,int y,int width,int height,int alpha){
        tileBounds.set(x,y,x+width,y+height);
        p.setColor(Color.WHITE);
        p.setAlpha(alpha);
        p.setShader(null);
        if(rtl){canvas.save();canvas.scale(-1,1,x+width/2f,0);}
        canvas.drawBitmap(bitmap,null,tileBounds,p);
        if(rtl)canvas.restore();
        p.setAlpha(255);
    }
    private void image(Canvas canvas,Bitmap bitmap,float x,float y,float width,float height,float radius){
        BitmapShader shader=shaders.get(bitmap);
        if(shader==null){
            shader=new BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
            shaders.put(bitmap,shader);
        }
        float scale=Math.max(width*CONTENT_SCALE_X/bitmap.getWidth(),height/bitmap.getHeight());
        float horizontal=scale/CONTENT_SCALE_X;
        imageMatrix.setScale(horizontal,scale);
        imageMatrix.postTranslate(x+(width-bitmap.getWidth()*horizontal)/2,y+(height-bitmap.getHeight()*scale)/2);
        shader.setLocalMatrix(imageMatrix);
        p.setColor(Color.WHITE);
        p.setShader(shader);
        if(rtl){canvas.save();canvas.scale(-1,1,x+width/2f,0);}
        canvas.drawRoundRect(x,y,x+width,y+height,radius,radius,p);
        if(rtl)canvas.restore();
        p.setShader(null);
    }
    private void hit(int id,int area,int position,float x,float y,float width,float height,String title){
        HitRegion region=new HitRegion(id,area,position,x,y,width,height,title);
        if(area!=STRIP||region.bounds.intersect(221,780,1865,1002))regions.add(region);
    }

    private float screenX(float coordinate){
        float position=SCREEN_MARGIN+(coordinate-CONTENT_START)*CONTENT_SCALE_X;
        if(rtl)position=1920-position;
        return (insetX+position*layoutScale)*getWidth()/1920;
    }

    private HitRegion hitAt(float x,float y){
        if(getWidth()==0||getHeight()==0)return null;
        float localX=(x*1920/getWidth()-insetX)/layoutScale;
        float localY=(y*1080/getHeight()-insetY)/layoutScale;
        if(rtl)localX=1920-localX;
        localX=CONTENT_START+(localX-SCREEN_MARGIN)/CONTENT_SCALE_X;
        for(HitRegion region:regions)if(region.bounds.contains(localX,localY))return region;
        return null;
    }

    private HitRegion region(int id){
        for(HitRegion hit:regions)if(hit.id==id)return hit;
        return null;
    }

    private boolean isFocused(HitRegion hit){
        if(focus!=hit.area)return false;
        if(focus==HEADER)return headerIndex==hit.position;
        if(focus==BUTTONS)return buttonIndex==hit.position;
        if(focus==STRIP)return (pictureStore==null?index:photoIndex)==hit.position;
        return focus==HERO||focus==OFFLINE;
    }

    private void focusRegion(HitRegion region){
        if(isFocused(region)||region.area==INFO)return;
        if(region.area==HEADER)headerIndex=region.position;
        else if(region.area==BUTTONS)buttonIndex=region.position;
        else if(region.area==STRIP)setCard(region.position,false);
        setFocusArea(region.area);
    }

    private void setFocusArea(int area){
        if(focus!=STRIP&&area==STRIP)animateFocus();
        focus=area;
        accessibilityDirty=true;
        if(!awaitingSelection)invalidate();
    }

    private int headerNearest(int x){
        return Math.max(0,Math.min(PROJECTOR_CHIP,Math.round((x-CHIP_X-CHIP_W/2f)/CHIP_STEP)));
    }

    private void focusHeader(int x){
        headerIndex=headerNearest(x);
        setFocusArea(HEADER);
    }

    void focusSelection(){setFocusArea(STRIP);}

    boolean backToHeader(){
        if(focus==HEADER)return false;
        headerIndex=categoryIndex;
        setFocusArea(HEADER);
        return true;
    }

    private void spatial(int key,int repeat){
        if(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT){
            int step=key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1;
            if(rtl)step=-step;
            if(focus==HEADER){
                headerIndex=Math.floorMod(headerIndex+step,PROJECTOR_CHIP+1);
                setFocusArea(HEADER);
            }else if(focus==STRIP)move(repeat>=5?step*5:step);
            else if(focus==HERO&&step>0)setFocusArea(BUTTONS);
            else if(focus==BUTTONS&&step<0&&selected()!=null)setFocusArea(HERO);
            return;
        }
        if(key==KeyEvent.KEYCODE_DPAD_UP){
            if(focus==HEADER)return;
            if(focus==OFFLINE){focusHeader(1120);return;}
            if(focus==HERO&&showOfflineShortcut()){setFocusArea(OFFLINE);return;}
            if(selected()==null){
                if(showOfflineShortcut())setFocusArea(OFFLINE);
                else focusHeader(CHIP_X+categoryIndex*CHIP_STEP+CHIP_W/2);
                return;
            }
            if(focus==HERO){focusHeader(780);return;}
            if(focus==BUTTONS){
                if(buttonIndex==0)focusHeader(1600);
                else {buttonIndex--;setFocusArea(BUTTONS);}
                return;
            }
            if(stripSlot>=4||pictureStore!=null&&photos.isEmpty()){
                buttonIndex=3;
                setFocusArea(BUTTONS);
            }else setFocusArea(HERO);
            return;
        }
        if(focus==OFFLINE){setFocusArea(selected()==null?STRIP:HERO);return;}
        if(focus==HEADER&&selected()==null&&showOfflineShortcut()){setFocusArea(OFFLINE);return;}
        if(focus==HEADER&&selected()!=null){
            if(CHIP_X+CHIP_STEP*headerIndex>1340){
                buttonIndex=0;
                setFocusArea(BUTTONS);
            }else setFocusArea(HERO);
        }else if(focus==BUTTONS&&buttonIndex<3){
            buttonIndex++;
            setFocusArea(BUTTONS);
        }else setFocusArea(STRIP);
    }

    @Override public boolean onKeyDown(int key,KeyEvent event){
        if(key>=KeyEvent.KEYCODE_1&&key<=KeyEvent.KEYCODE_6){
            selectCategory(key-KeyEvent.KEYCODE_1);
            setFocusArea(STRIP);
            return true;
        }
        switch(key){
            case KeyEvent.KEYCODE_MENU:openOptions();return true;
            case KeyEvent.KEYCODE_SEARCH:actions.search();return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
                setFocusArea(STRIP);move(-5);return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                setFocusArea(STRIP);move(5);return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                spatial(key,event.getRepeatCount());return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if(event.getRepeatCount()==0)activate();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if(pictureStore!=null)move(1);
                else if(selected()!=null)actions.play(selected());
                return true;
            default:return super.onKeyDown(key,event);
        }
    }

    private void openOptions(){
        actions.tools(selected(),pictureStore!=null&&!photos.isEmpty()?photos.get(photoIndex):null);
    }

    private void activate(){
        if(focus==OFFLINE){toggleOffline();return;}
        if(focus==HEADER){
            if(headerIndex==AMBIENT_CHIP){actions.ambient(null,0);return;}
            if(headerIndex==ADD_CHIP){actions.addPlace();return;}
            if(headerIndex==TOOLS_CHIP){openOptions();return;}
            if(headerIndex==PROJECTOR_CHIP){actions.projector();return;}
            selectCategory(headerIndex);
            setFocusArea(STRIP);
            return;
        }
        Scene scene=selected();
        if(scene==null)return;
        boolean primary=focus==STRIP||focus==HERO;
        if(pictureStore!=null){
            if(primary){if(!photos.isEmpty())actions.ambient(scene,photoIndex);}
            else if(buttonIndex==0)closePictures();
            else if(buttonIndex==1)actions.ambient(null,0);
            else if(buttonIndex==2){
                if(photos.isEmpty())actions.downloadPictures(scene);
                else actions.removePictures(scene);
            }else if(buttonIndex==3)actions.downloadPictures(null);
            return;
        }
        if(primary||buttonIndex==0)actions.play(scene);
        else if(buttonIndex==1)showPictures(scene);
        else if(buttonIndex==2)actions.download(scene);
        else actions.downloadAllOrPause();
    }

    @Override public boolean dispatchHoverEvent(MotionEvent event){
        return accessibility.dispatchHoverEvent(event)||super.dispatchHoverEvent(event);
    }

    @Override public boolean onHoverEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_HOVER_MOVE||event.getActionMasked()==MotionEvent.ACTION_HOVER_ENTER){
            HitRegion hit=hitAt(event.getX(),event.getY());
            if(hit!=null)focusRegion(hit);
            return true;
        }
        return super.onHoverEvent(event);
    }

    @Override public PointerIcon onResolvePointerIcon(MotionEvent event,int pointerIndex){
        HitRegion hit=hitAt(event.getX(pointerIndex),event.getY(pointerIndex));
        if(hit!=null&&hit.area!=INFO)return PointerIcon.getSystemIcon(getContext(),PointerIcon.TYPE_HAND);
        return super.onResolvePointerIcon(event,pointerIndex);
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN){
            int buttons=event.getButtonState();
            suppressPointerClick=event.isFromSource(InputDevice.SOURCE_MOUSE)&&
                (buttons&(MotionEvent.BUTTON_SECONDARY|MotionEvent.BUTTON_BACK))!=0;
            downX=event.getX();
            downY=event.getY();
            return true;
        }
        if(event.getActionMasked()==MotionEvent.ACTION_UP){
            if(suppressPointerClick){suppressPointerClick=false;return true;}
            if(Math.abs(event.getX()-downX)>75*getWidth()/1920f){
                setFocusArea(STRIP);
                int step=event.getX()<downX?1:-1;
                move(rtl?-step:step);
                return true;
            }
            if(Math.abs(event.getY()-downY)>75*getHeight()/1080f)return true;
            HitRegion hit=hitAt(event.getX(),event.getY());
            if(hit!=null&&hit.area!=INFO){
                boolean selected=isFocused(hit);
                focusRegion(hit);
                if(hit.area!=STRIP||selected||event.isFromSource(InputDevice.SOURCE_MOUSE))activate();
                performClick();
            }
        }
        return true;
    }

    @Override public boolean performClick(){super.performClick();return true;}

    @Override public boolean onGenericMotionEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_BUTTON_PRESS){
            if(event.getActionButton()==MotionEvent.BUTTON_SECONDARY){
                HitRegion target=hitAt(event.getX(),event.getY());
                if(target!=null&&target.area==STRIP)focusRegion(target);
                openOptions();
                return true;
            }
            if(event.getActionButton()==MotionEvent.BUTTON_BACK){actions.back();return true;}
        }
        if(event.getActionMasked()==MotionEvent.ACTION_SCROLL){
            float horizontal=event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            float vertical=event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float delta=horizontal==0?vertical:horizontal;
            if(delta==0)return true;
            int direction=horizontal!=0?(horizontal>0?1:-1):(vertical>0?-1:1);
            if(rtl&&horizontal!=0)direction=-direction;
            HitRegion target=hitAt(event.getX(),event.getY());
            if(horizontal==0&&target!=null&&target.area==HEADER){
                int chip=Math.floorMod(headerIndex+direction,SceneCatalog.CATEGORIES.length);
                selectCategory(chip);
                setFocusArea(HEADER);
            }else if(horizontal==0&&target!=null&&target.area==BUTTONS){
                buttonIndex=Math.max(0,Math.min(3,buttonIndex+direction));
                setFocusArea(BUTTONS);
            }else{
                setFocusArea(STRIP);
                move(direction);
            }
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    void close(){
        pauseUpdates();
        finishStripSlide();
        if(heroFade!=null)heroFade.cancel();
        if(cardFocus!=null)cardFocus.cancel();
        removeCallbacks(clearNotice);
        closed=true;
        removeCallbacks(updateScene);
        removeCallbacks(reloadPictures);
        models.shutdownNow();
        packs.shutdownNow();
        posters.shutdown();
        shaders.evictAll();
    }
}
