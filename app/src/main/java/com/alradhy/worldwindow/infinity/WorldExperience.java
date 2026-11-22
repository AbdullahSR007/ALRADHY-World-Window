package com.alradhy.worldwindow.infinity;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.view.Choreographer;
import android.view.FrameMetrics;
import android.view.Window;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

final class WorldExperience {
    static final int VOICE=410,MAP=411,BACKUP=412,IMPORT=413,HTML=414,CSV=415,DIAGNOSTICS=416,MUSIC=417;
    private final MainActivity host;
    private final LibraryStore library;
    private final WorldStore world;
    private final CinematicView home;
    private final ExperienceStore personal;
    private final WorldFacts facts;
    private final UserBackup files;
    private final ExecutorService worker=Executors.newFixedThreadPool(2);
    final DownloadsUi downloads;
    private CompanionServer companion;
    private final ExecutorService liveExecutor=Executors.newSingleThreadExecutor();
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private Future<?> liveRequest;
    private Runnable pendingWeather;
    private final Map<String,Long> weatherAttempts=new HashMap<>();
    private final long[] frameTimes=new long[40];
    private int frameIndex;
    private String diagnostics="";
    private final Window.OnFrameMetricsAvailableListener frames=(window,metrics,dropped)->{
        long elapsed=metrics.getMetric(FrameMetrics.TOTAL_DURATION);
        if(elapsed>0)frameTimes[frameIndex++%frameTimes.length]=elapsed;
    };

    WorldExperience(MainActivity host,LibraryStore library,WorldStore world,CinematicView home){
        this.host=host;this.library=library;this.world=world;this.home=home;
        personal=new ExperienceStore(host);
        facts=new WorldFacts(host);
        files=new UserBackup(host);
        downloads=new DownloadsUi(host,library,personal,worker);
        host.getWindow().addOnFrameMetricsAvailableListener(frames,new android.os.Handler(host.getMainLooper()));
        home.setVisited(personal.visited());
    }

    void opened(Scene scene){personal.recordView(scene.id);}

    void selectionChanged(Scene scene){
        if(pendingWeather!=null)main.removeCallbacks(pendingWeather);
        if(scene==null||scene.category.equals("SPACE")||!home.isConnected())return;
        pendingWeather=()->{
            if(home.selected()!=scene||host.isDestroyed())return;
            long now=SystemClock.uptimeMillis();
            Long last=weatherAttempts.get(scene.id);
            if(last!=null&&now-last<60_000)return;
            weatherAttempts.put(scene.id,now);
            if(liveRequest!=null)liveRequest.cancel(true);
            liveRequest=liveExecutor.submit(()->{
                WorldFacts.Weather forecast=facts.weather(scene,true);
                if(forecast!=null)reply(()->{
                    if(home.selected()==scene)home.refreshScene();
                });
            });
        };
        main.postDelayed(pendingWeather,500);
    }

    void addOptions(ActionPanel panel,Scene scene){
        panel.section(host.tr("Discover","اكتشف"));
        panel.action(host.tr("Sort and filter","الفرز والتصفية"),this::filters);
        panel.action(host.tr("Recently viewed","شوهد مؤخرًا"),this::recent);
        panel.action(host.tr("Surprise me","فاجئني"),this::surprise);
        panel.action(host.tr("World map","خريطة العالم"),()->openBoard(true));
        panel.action(host.tr("World clock wall","ساعات العالم"),()->openBoard(false));
        if(scene!=null){
            panel.action(host.tr("Weather, prayer times and local time","الطقس والصلاة والوقت المحلي"),()->today(scene));
            panel.action(host.tr("My World notes","ملاحظات عالمي"),()->notes(scene));
        }
        panel.action(host.tr("Trip collections","رحلاتي"),this::trips);
        panel.action(host.tr("Ambient playlists and overlays","قوائم العرض الهادئ"),this::ambient);
        panel.section(host.tr("Data and support","البيانات والدعم"));
        panel.action(host.tr("Backup and library reports","النسخ الاحتياطي وتقارير المكتبة"),this::portability);
        panel.action(host.tr("Phone companion","التحكم من الجوال"),this::companion);
        panel.action(host.tr("Diagnostics","التشخيص"),this::sampleDiagnostics);
        panel.action(host.tr("Licences and credits","التراخيص والمصادر"),this::licences);
    }

    void voice(){
        Intent speech=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,new TvPresentation(host).rtl()?"ar-SA":"en")
            .putExtra(RecognizerIntent.EXTRA_PROMPT,host.tr("Say a destination","اذكر اسم وجهة"));
        try{host.startActivityForResult(speech,VOICE);}
        catch(android.content.ActivityNotFoundException unavailable){host.showInline("Voice input is unavailable on this device. Text search is available.");}
    }

    private void filters(){
        ActionPanel panel=new ActionPanel(host,host.tr("Sort and filter","الفرز والتصفية"));
        panel.section(host.tr("Order","الترتيب"));
        for(LibrarySearch.Sort option:LibrarySearch.Sort.values()){
            String label=sortName(option);
            panel.action(label+(option==sort()?"   ✓":""),()->{
                personal.prefs.edit().putString("sort",option.name()).apply();
                showFilter(filter());
            });
        }
        panel.section(host.tr("Filter the current category","تصفية التصنيف الحالي"));
        for(LibrarySearch.Filter option:LibrarySearch.Filter.values())
            panel.action(filterName(option)+(option==filter()?"   ✓":""),()->{
                personal.prefs.edit().putString("filter",option.name()).apply();
                showFilter(option);
            });
        panel.show();
    }

    private LibrarySearch.Sort sort(){
        try{return LibrarySearch.Sort.valueOf(personal.prefs.getString("sort","CATALOG"));}
        catch(IllegalArgumentException ignored){return LibrarySearch.Sort.CATALOG;}
    }

    private LibrarySearch.Filter filter(){
        try{return LibrarySearch.Filter.valueOf(personal.prefs.getString("filter","ALL"));}
        catch(IllegalArgumentException ignored){return LibrarySearch.Filter.ALL;}
    }

    private String filterName(LibrarySearch.Filter option){
        switch(option){
            case OFFLINE:return host.tr("Offline-ready","جاهزة دون اتصال");
            case PICTURES:return host.tr("Has picture packs","تحتوي صورًا");
            case FAVOURITES:return host.tr("Favourites","المفضلة");
            case RECENT:return host.tr("Recently viewed","شوهد مؤخرًا");
            case DAYLIGHT:return host.tr("Daylight now","النهار الآن");
            case NIGHT:return host.tr("Night now","الليل الآن");
            case VISITED:return host.tr("Visited","تمت زيارتها");
            default:return host.tr("All destinations","كل الوجهات");
        }
    }

    private String sortName(LibrarySearch.Sort option){
        switch(option){
            case NAME:return host.tr("A–Z","أبجدي");
            case REGION:return host.tr("By region","حسب المنطقة");
            case RECENT:return host.tr("Most recently viewed","الأحدث مشاهدة");
            default:return host.tr("Catalog order","ترتيب الكتالوج");
        }
    }

    private void showFilter(LibrarySearch.Filter option){
        String category=home.selectedCategory();
        GalleryStore.Summary pictures=home.pictureSummary();
        worker.execute(()->{
            List<Scene> visible=LibrarySearch.select(library.category(category),world,personal,pictures,option,sort());
            reply(()->home.showCollection(visible,filterName(option)));
        });
    }

    private void recent(){
        ActionPanel panel=new ActionPanel(host,host.tr("Recently viewed","شوهد مؤخرًا"));
        List<Scene> viewed=new ArrayList<>();
        for(String id:personal.recent()){
            Scene scene=library.byId(id);
            if(scene!=null)viewed.add(scene);
        }
        if(viewed.isEmpty())panel.body("Open a destination to start your viewing history.");
        else{
            panel.action("Continue watching · "+viewed.get(0).title,()->host.resumePlayer(viewed.get(0)));
            panel.action("Show recently viewed on home",()->home.showCollection(viewed,filterName(LibrarySearch.Filter.RECENT)));
            for(Scene scene:viewed)panel.action(scene.title,()->select(scene));
        }
        panel.show();
    }

    private void surprise(){
        List<Scene> places=new ArrayList<>(library.scenes);
        List<String> recent=personal.recent();
        List<Scene> fresh=new ArrayList<>();
        for(Scene scene:places)if(!recent.contains(scene.id))fresh.add(scene);
        List<Scene> choices=fresh.isEmpty()?places:fresh;
        if(!choices.isEmpty())select(choices.get(new Random().nextInt(choices.size())));
    }

    private void select(Scene scene){
        home.restoreSelection("ALL",scene.id);
        home.focusSelection();
        host.sceneChanged(scene);
    }

    private void openBoard(boolean map){
        host.startActivityForResult(new Intent(host,WorldBoardActivity.class).putExtra("map",map),MAP);
    }

    private void today(Scene scene){
        host.showInline("Loading local information…");
        worker.execute(()->{
            Instant now=Instant.now();
            String time=facts.localTime(scene,now),offset=facts.offset(scene,now);
            WorldFacts.Weather weather=facts.weather(scene,true);
            String prayers=facts.prayers(scene);
            String story=facts.anniversary(scene);
            reply(()->{
                ActionPanel panel=new ActionPanel(host,scene.title);
                panel.section("Local time");
                panel.body(time+" · "+offset+"\n"+world.daylight(scene));
                panel.section("Weather");
                panel.body(weather==null?"No weather observation is saved for this location.":
                    weather.summary()+"\nObservation "+weather.observed+" · Open-Meteo");
                if(!prayers.isEmpty()){panel.section("Prayer times");panel.body(prayers);}
                panel.section("On this day");
                panel.body(story.isEmpty()?"No matching place-specific event was available today.":story);
                panel.show();
            });
        });
    }

    private void notes(Scene scene){
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        int margin=Math.round(20*host.getResources().getDisplayMetrics().density);
        form.setPadding(margin,0,margin,margin);
        EditText note=new EditText(host);
        note.setHint("Memories and plans");
        note.setMaxLines(4);
        note.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4000)});
        note.setText(personal.note(scene.id));
        form.addView(note);
        Spinner status=new Spinner(host);
        String[] codes={"","want","visited"};
        status.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,
            new String[]{"Unset","Want to visit","Visited"}));
        status.setSelection(Math.max(0,Arrays.asList(codes).indexOf(personal.visit(scene.id))));
        form.addView(status);
        int countries=visitedCountryCount();
        new AlertDialog.Builder(host).setTitle(scene.title+" · My World")
            .setMessage(countries+" countries recorded as visited").setView(form)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Save",(dialog,button)->{
                personal.setNote(scene.id,note.getText().toString(),codes[status.getSelectedItemPosition()]);
                home.setVisited(personal.visited());
                host.showInline("My World note saved");
            }).show();
    }

    private int visitedCountryCount(){
        Set<String> countries=new HashSet<>();
        for(String id:personal.visited()){
            Scene scene=library.byId(id);
            if(scene!=null&&!scene.country.isEmpty())countries.add(LibrarySearch.normalize(scene.country));
        }
        return countries.size();
    }

    private void trips(){
        ActionPanel panel=new ActionPanel(host,"Trip collections");
        panel.body(visitedCountryCount()+" countries visited");
        panel.action("Create a trip",()->askTripName());
        for(Map.Entry<String,List<String>> trip:personal.trips().entrySet()){
            String title=trip.getKey();
            panel.action(title+" · "+trip.getValue().size()+" destinations",()->trip(title,trip.getValue()));
        }
        panel.show();
    }

    private void askTripName(){
        EditText name=new EditText(host);
        name.setSingleLine(true);
        name.setHint("Japan 2027");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(50)});
        new AlertDialog.Builder(host).setTitle("Name your trip").setView(name).setNegativeButton("Cancel",null)
            .setPositiveButton("Choose destinations",(d,w)->{
                String title=name.getText().toString().trim();
                if(title.isEmpty()){host.showInline("Enter a collection name");return;}
                editTrip(title,personal.trips().getOrDefault(title,Collections.emptyList()));
            }).show();
    }

    private void editTrip(String title,List<String> saved){
        List<Scene> places=new ArrayList<>(library.scenes);
        places.sort(Comparator.comparing(scene->scene.title,String.CASE_INSENSITIVE_ORDER));
        String[] names=new String[places.size()];
        boolean[] checked=new boolean[places.size()];
        for(int i=0;i<places.size();i++){
            names[i]=places.get(i).title;
            checked[i]=saved.contains(places.get(i).id);
        }
        new AlertDialog.Builder(host).setTitle(title).setMultiChoiceItems(names,checked,(d,which,selected)->checked[which]=selected)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{
                List<String> ids=new ArrayList<>();
                for(int i=0;i<checked.length;i++)if(checked[i])ids.add(places.get(i).id);
                personal.setTrip(title,ids);
                trip(title,ids);
            }).show();
    }

    private void trip(String title,List<String> saved){
        ActionPanel panel=new ActionPanel(host,title);
        panel.action("Edit destinations",()->editTrip(title,saved));
        if(!saved.isEmpty())panel.action("Play this collection",()->launchPlaylist(title,saved));
        for(String id:saved){
            Scene scene=library.byId(id);
            if(scene!=null)panel.action(scene.title,()->select(scene));
        }
        panel.show();
    }

    private void launchPlaylist(String title,List<String> ids){
        host.startActivity(new Intent(host,AmbientActivity.class).putExtra("playlist_title",title)
            .putStringArrayListExtra("playlist_ids",new ArrayList<>(ids)));
    }

    private void ambient(){
        ActionPanel panel=new ActionPanel(host,host.tr("Ambient playlists and overlays","قوائم العرض الهادئ"));
        panel.action("All saved places",()->host.ambient(null,0));
        panel.action("Favourite photos · Best of",()->{
            List<String> ids=new ArrayList<>(world.favouritePhotoIds());
            host.startActivity(new Intent(host,AmbientActivity.class).putExtra("playlist_title","Best of")
                .putStringArrayListExtra("playlist_ids",new ArrayList<>(ids)).putExtra("photo_favourites",true));
        });
        panel.action("Places in daylight",()->{
            List<String> ids=new ArrayList<>();
            for(Scene scene:library.scenes)if(world.daylight(scene).startsWith("Daylight"))ids.add(scene.id);
            launchPlaylist("Places in daylight",ids);
        });
        for(String category:WorldStore.PLACE_CATEGORIES){
            panel.action(category,()->{
                List<String> ids=new ArrayList<>();
                for(Scene scene:library.category(category))ids.add(scene.id);
                launchPlaylist(category,ids);
            });
        }
        panel.action("By region",this::ambientRegions);
        panel.action("Trip collections",this::trips);
        panel.action("Transitions, overlays and music",this::ambientSettings);
        panel.show();
    }

    private void ambientRegions(){
        Map<String,List<String>> regions=new TreeMap<>();
        for(Scene scene:library.scenes)if(!scene.category.equals("SPACE"))
            regions.computeIfAbsent(LibrarySearch.region(scene,world),key->new ArrayList<>()).add(scene.id);
        ActionPanel panel=new ActionPanel(host,"Ambient by region");
        for(Map.Entry<String,List<String>> region:regions.entrySet())
            panel.action(region.getKey(),()->launchPlaylist(region.getKey(),region.getValue()));
        panel.show();
    }

    private void ambientSettings(){
        ActionPanel panel=new ActionPanel(host,"Ambient settings");
        for(String style:new String[]{"pan","fade","still"})panel.action("Transition · "+style,()->{
            personal.prefs.edit().putString("ambient_style",style).apply();
            ambientSettings();
        });
        for(String density:new String[]{"none","minimal","full"})panel.action("Information · "+density,()->{
            personal.prefs.edit().putString("ambient_density",density).apply();
            ambientSettings();
        });
        toggle(panel,"Clock overlay","ambient_clock",true);
        toggle(panel,"Weather overlay","ambient_weather",false);
        toggle(panel,"Pause overnight","ambient_night_pause",false);
        toggle(panel,"Use clock wall as INFINITY screensaver","dream_wall",false);
        for(int hours:new int[]{0,1,2,4})panel.action(hours==0?"Never auto-pause":"Pause after "+hours+"h",()->{
            personal.prefs.edit().putInt("ambient_hours",hours).apply();
            ambientSettings();
        });
        panel.action("Choose local music",()->pick("audio/*",MUSIC));
        if(personal.prefs.contains("ambient_music"))panel.action("Remove music from Ambient",()->{
            personal.prefs.edit().remove("ambient_music").apply();
            ambientSettings();
        });
        panel.action("Android TV screensaver settings",()->{
            try{host.startActivity(new Intent(Settings.ACTION_DREAM_SETTINGS));}
            catch(android.content.ActivityNotFoundException unavailable){
                try{host.startActivity(new Intent("com.google.android.tv.settings.ambient").setPackage("com.android.tv.settings"));}
                catch(android.content.ActivityNotFoundException unsupported){
                    host.showInline("This TV has no screensaver settings shortcut");
                }
            }
        });
        panel.show();
    }

    private void toggle(ActionPanel panel,String title,String key,boolean defaultValue){
        boolean active=personal.prefs.getBoolean(key,defaultValue);
        panel.action(title+" · "+(active?"On":"Off"),()->{
            personal.prefs.edit().putBoolean(key,!active).apply();
            ambientSettings();
        });
    }

    private void portability(){
        ActionPanel panel=new ActionPanel(host,"Backup and reports");
        panel.body("Backups include favourites, custom places, notes, trips and settings. Media stays on this TV.");
        panel.action("Export library backup",()->create("application/json","ALRADHY-INFINITY-backup.json",BACKUP));
        panel.action("Import and merge a backup",()->pick("application/json",IMPORT));
        panel.action("Export HTML library report",()->create("text/html","ALRADHY-INFINITY-library.html",HTML));
        panel.action("Export CSV library report",()->create("text/csv","ALRADHY-INFINITY-library.csv",CSV));
        panel.show();
    }

    private void create(String mime,String name,int request){
        launchPicker(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE,name),request);
    }

    private void pick(String mime,int request){
        launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime),request);
    }

    private void launchPicker(Intent intent,int request){
        try{host.startActivityForResult(intent,request);}
        catch(android.content.ActivityNotFoundException unavailable){
            host.showInline("A system file picker is unavailable on this TV");
        }
    }

    boolean result(int request,int result,Intent data){
        if(request<VOICE||request>MUSIC)return false;
        if(result!=Activity.RESULT_OK||data==null)return true;
        if(request==VOICE){
            List<String> speech=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if(speech!=null&&!speech.isEmpty())host.showSearch(speech.get(0));
        }else if(request==MAP){
            Scene scene=library.byId(data.getStringExtra("scene_id"));
            if(scene!=null)select(scene);
        }else{
            Uri uri=data.getData();
            if(uri!=null)document(request,uri,data.getFlags());
        }
        return true;
    }

    private void document(int request,Uri uri,int flags){
        if(request==MUSIC){
            try{
                host.getContentResolver().takePersistableUriPermission(uri,flags&Intent.FLAG_GRANT_READ_URI_PERMISSION);
                personal.prefs.edit().putString("ambient_music",uri.toString()).apply();
                host.showInline("Local music selected");
            }catch(SecurityException denied){
                worker.execute(()->{
                    try{
                        AmbientMusic.copyFrom(host,uri);
                        personal.prefs.edit().putString("ambient_music",AmbientMusic.LOCAL).apply();
                        reply(()->host.showInline("Local music selected"));
                    }catch(IOException | SecurityException unavailable){
                        reply(()->host.showInline("Could not save the selected music"));
                    }
                });
            }
            return;
        }
        worker.execute(()->{
            try{
                if(request==IMPORT){
                    try(InputStream input=host.getContentResolver().openInputStream(uri)){
                        if(input==null)throw new IOException("Cannot read backup");
                        JSONObject imported=UserBackup.read(input);
                        reply(()->confirmImport(imported));
                    }
                    return;
                }
                try(OutputStream output=host.getContentResolver().openOutputStream(uri,"wt")){
                    if(output==null)throw new IOException("Cannot write document");
                    if(request==BACKUP)output.write(files.exportData().toString(2).getBytes(StandardCharsets.UTF_8));
                    if(request==HTML||request==CSV)files.writeReport(output,library,request==HTML);
                    if(request==DIAGNOSTICS)output.write(diagnostics.getBytes(StandardCharsets.UTF_8));
                }
                reply(()->host.showInline("Document saved"));
            }catch(Exception error){reply(()->host.showInline("Document operation failed: "+error.getMessage()));}
        });
    }

    private void confirmImport(JSONObject imported){
        new AlertDialog.Builder(host).setTitle("Merge INFINITY backup")
            .setMessage("Merge favourites, customs, notes and trips and apply the imported preferences?")
            .setNegativeButton("Cancel",null).setPositiveButton("Merge",(dialog,button)->worker.execute(()->{
                try{
                    int scenes=files.merge(imported);
                    List<Scene> custom=world.custom();
                    reply(()->{
                        for(Scene scene:custom)if(library.byId(scene.id)==null)library.scenes.add(scene);
                        host.showInline("Backup merged · "+scenes+" new places");
                        host.recreate();
                    });
                }catch(Exception error){reply(()->host.showInline("Backup could not be merged: "+error.getMessage()));}
            })).show();
    }

    private void sampleDiagnostics(){
        Choreographer choreographer=Choreographer.getInstance();
        choreographer.postFrameCallback(new Choreographer.FrameCallback(){
            private long first;
            private int count;
            @Override public void doFrame(long time){
                if(host.isDestroyed()||host.isFinishing())return;
                if(first==0)first=time;
                if(time-first<950_000_000L){count++;choreographer.postFrameCallback(this);}
                else showDiagnostics(count*1_000_000_000.0/(time-first));
            }
        });
    }

    private void showDiagnostics(double displayFps){
        String version="",fingerprint="";
        try{
            PackageInfo pkg=host.getPackageManager().getPackageInfo(host.getPackageName(),PackageManager.GET_SIGNATURES);
            version=pkg.versionName+" ("+pkg.versionCode+")";
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(pkg.signatures[0].toByteArray());
            StringBuilder value=new StringBuilder();
            for(byte b:hash)value.append(String.format(Locale.ROOT,"%02x",b&255));
            fingerprint=value.toString();
        }catch(Exception ignored){}
        int frames=0;
        long nanos=0;
        for(long duration:frameTimes)if(duration>0){frames++;nanos+=duration;}
        String latency=frames==0?"No recent app frames":String.format(Locale.ROOT,"%.1f ms mean (%d app frames)",
            nanos/(frames*1_000_000.0),frames);
        diagnostics="ALRADHY INFINITY "+version+"\nCert SHA-256 "+fingerprint+
            String.format(Locale.ROOT,"\nDisplay callback rate %.1f fps\n",displayFps)+latency+
            "\nSaved media free "+library.human(library.mediaDir().getUsableSpace())+
            "\nPoster cache "+library.human(home.posterCacheBytes())+
            "\nDownloads "+host.getSharedPreferences("infinity_downloads",0).getString("status","No status saved")+
            "\nPictures "+host.getSharedPreferences("infinity_pictures",0).getString("status","No status saved")+
            "\nNetwork "+(home.isConnected()?"online":"offline");
        ActionPanel panel=new ActionPanel(host,"INFINITY diagnostics");
        panel.body(diagnostics);
        panel.action("Save diagnostics file",()->create("text/plain","ALRADHY-INFINITY-diagnostics.txt",DIAGNOSTICS));
        panel.show();
    }

    private void licences(){
        ActionPanel panel=new ActionPanel(host,"Licences and credits");
        panel.body("Wikipedia articles · CC BY-SA. Photos and videos retain source-specific licences and credits.\n"+
            "Weather and sun times · Open-Meteo CC BY 4.0. Prayer times · AlAdhan.\n"+
            "NASA content · NASA media usage guidelines.\nWorld land geometry · Natural Earth public domain.");
        for(Scene scene:library.scenes)panel.action(scene.title,()->credits(scene));
        panel.show();
    }

    private void credits(Scene scene){
        worker.execute(()->{
            List<GalleryStore.Photo> photos=new GalleryStore(host,scene).saved();
            reply(()->{
                ActionPanel panel=new ActionPanel(host,scene.title+" · Credits");
                panel.body(scene.credit+"\n"+scene.license+"\n"+scene.sourceUrl);
                if(scene.hasOfflinePicture())panel.body(scene.offlineCredit+"\n"+scene.offlineLicense);
                for(GalleryStore.Photo photo:photos)
                    panel.body(photo.title+"\n"+photo.provider+" · "+photo.credit+"\n"+photo.license+"\n"+photo.page);
                panel.show();
            });
        });
    }

    private void companion(){
        if(companion==null)companion=new CompanionServer(host,library,scene->downloads.queue(OfflineDownloadService.ONE,scene),
            query->host.searchPlace("CITIES",query));
        ActionPanel panel=new ActionPanel(host,"Phone companion");
        if(companion.running()){
            panel.body("On your local network\n"+companion.address()+"\nPIN "+companion.pin());
            panel.action("Stop phone companion",()->{companion.close();companion();});
        }else{
            panel.body("Pair a phone on the same local network to search the library or queue media.");
            panel.action("Start phone companion",()->{
                try{companion.start();companion();}
                catch(IOException error){host.showInline(error.getMessage());}
            });
        }
        panel.show();
    }

    private void reply(Runnable operation){host.runOnUiThread(()->{if(!host.isDestroyed()&&!host.isFinishing())operation.run();});}

    void close(){
        if(companion!=null)companion.close();
        main.removeCallbacksAndMessages(null);
        liveExecutor.shutdownNow();
        host.getWindow().removeOnFrameMetricsAvailableListener(frames);
        worker.shutdownNow();
    }
}
