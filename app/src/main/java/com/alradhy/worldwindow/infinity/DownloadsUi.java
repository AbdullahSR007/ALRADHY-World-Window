package com.alradhy.worldwindow.infinity;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.StatFs;
import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;

final class DownloadsUi {
    private final MainActivity host;
    private final LibraryStore library;
    private final ExperienceStore history;
    private final DownloadPlan plan;
    private final ExecutorService worker;

    DownloadsUi(MainActivity host,LibraryStore library,ExperienceStore history,ExecutorService worker){
        this.host=host;this.library=library;this.history=history;this.worker=worker;
        plan=new DownloadPlan(host);
    }

    void show(){
        worker.execute(()->{
            GalleryStore.Summary pictures=GalleryStore.summarize(host,library.scenes);
            List<Scene> places=new ArrayList<>(library.scenes);
            Map<String,Long> bytes=new HashMap<>();
            for(Scene place:places)bytes.put(place.id,place.isOffline()?new File(place.localMedia).length():0L);
            String internal=storage(host.getFilesDir()),media=storage(library.mediaDir());
            host.runOnUiThread(()->{if(!host.isDestroyed())showReady(pictures,places,bytes,internal,media);});
        });
    }

    private void showReady(GalleryStore.Summary pictures,List<Scene> places,Map<String,Long> bytes,String internal,String media){
        ActionPanel panel=new ActionPanel(host,host.tr("Downloads and storage","التنزيلات والتخزين"));
        panel.section(host.tr("Status","الحالة"));
        panel.body("Internal · "+internal+"\nOffline media · "+media+"\n"+pictures.packs+" ready packs · "+pictures.photos+" pictures");
        SharedPreferences videos=host.getSharedPreferences("infinity_downloads",Context.MODE_PRIVATE);
        SharedPreferences photos=host.getSharedPreferences("infinity_pictures",Context.MODE_PRIVATE);
        String progress=OfflineDownloadService.isSavingPictures()?photos.getString("status",""):videos.getString("status","");
        if(!progress.isEmpty())panel.body(progress);
        int complete=(int)bytes.values().stream().filter(size->size>0).count();
        panel.body(complete+" of "+places.size()+" destinations have saved media");
        panel.action(plan.paused()?"Resume queue":"Pause queue",()->{
            if(plan.paused())plan.resume();else plan.pause();
            show();
        });
        panel.action("Queue all destination media",()->queue(OfflineDownloadService.ALL,null));
        panel.action("Queue all picture packs",()->queue(OfflineDownloadService.PICTURES_ALL,null));
        panel.action("Refresh status",this::show);
        panel.action("Check library integrity",this::checkIntegrity);
        panel.action("Network, schedule and quality",this::settings);
        List<DownloadPlan.Job> jobs=plan.jobs();
        if(!jobs.isEmpty()){
            panel.section("Queue · "+jobs.size());
            for(DownloadPlan.Job item:jobs)panel.action(item.label(library),()->queueDetails(item));
        }
        panel.section("Free up space");
        places.stream().filter(scene->bytes.get(scene.id)>0&&history.viewedAt(scene.id)==0)
            .sorted((a,b)->Long.compare(bytes.get(b.id),bytes.get(a.id))).limit(4)
            .forEach(scene->panel.action("Never viewed · "+scene.title+" · "+library.human(bytes.get(scene.id)),
                ()->details(scene,pictures.count(scene),bytes.get(scene.id))));
        panel.section("Destinations");
        for(Scene place:places){
            long size=bytes.get(place.id);
            int count=pictures.count(place);
            panel.action(place.title+" · "+(size==0?"Media pending":library.human(size))+
                " · "+count+" photos",()->details(place,count,size));
        }
        panel.show();
    }

    private String storage(File path){
        StatFs stat=new StatFs(path.getAbsolutePath());
        long total=stat.getTotalBytes(),free=stat.getAvailableBytes();
        int used=total==0?0:(int)Math.max(0,Math.min(100,(total-free)*100/total));
        return used+"% used · "+library.human(free)+" free of "+library.human(total);
    }

    void queue(String action,Scene scene){
        plan.add(new DownloadPlan.Job(action,scene==null?"":scene.id));
        host.showInline(plan.paused()?"Added to paused queue":"Added to download queue");
    }

    private void details(Scene scene,int count,long size){
        ActionPanel panel=new ActionPanel(host,scene.title+" · Downloads");
        panel.body((size>0?library.human(size)+" saved":"No saved destination media")+"\n"+count+" saved pictures");
        if(size>0)panel.action("Remove saved media",()->host.download(scene));
        else panel.action("Queue / retry scene media",()->queue(OfflineDownloadService.ONE,scene));
        panel.action(count>0?"Find additional pictures":"Queue / retry pictures",()->queue(OfflineDownloadService.PICTURES_ONE,scene));
        if(count>0)panel.action("Manage saved pictures",()->host.removePictures(scene));
        panel.action("Back to Downloads",this::show);
        panel.show();
    }

    private void queueDetails(DownloadPlan.Job item){
        ActionPanel panel=new ActionPanel(host,item.label(library));
        panel.action("Move to top",()->{plan.moveFirst(item);show();});
        panel.action("Remove this queue entry",()->{plan.remove(item);show();});
        panel.action("Back to Downloads",this::show);
        panel.show();
    }

    private void settings(){
        ActionPanel panel=new ActionPanel(host,"Download settings");
        panel.action("Wi-Fi only · "+(plan.wifi()?"On":"Off"),()->{plan.togglePolicy("wifi");settings();});
        panel.action("Overnight 23:00–06:00 · "+(plan.overnight()?"On":"Off"),()->{plan.togglePolicy("overnight");settings();});
        panel.action("Bandwidth · "+(DownloadPlan.bandwidth(host)==0?"Unlimited":DownloadPlan.bandwidth(host)+" KiB/s"),this::bandwidth);
        panel.action("Preferred source resolution · "+DownloadPlan.resolution(host)+"p",this::resolution);
        panel.show();
    }

    private void bandwidth(){
        int[] options={0,256,512,1024,2048};
        ActionPanel panel=new ActionPanel(host,"Bandwidth limit");
        for(int rate:options)panel.action(rate==0?"Unlimited":rate+" KiB/s",()->{
            plan.prefs.edit().putInt("rate_kib",rate).apply();
            settings();
        });
        panel.show();
    }

    private void resolution(){
        ActionPanel panel=new ActionPanel(host,"Preferred source resolution");
        panel.body("Applies when discovering new media. Available source sizes vary by destination.");
        for(int value:new int[]{720,1080})panel.action(value+"p",()->{
            plan.prefs.edit().putInt("resolution",value).apply();
            settings();
        });
        panel.show();
    }

    private void checkIntegrity(){
        host.showInline("Checking saved media and picture indexes…");
        worker.execute(()->{
            List<DownloadPlan.Job> repairs=new ArrayList<>();
            for(Scene scene:library.scenes){
                if(Thread.currentThread().isInterrupted())return;
                if(!scene.localMedia.isEmpty()&&!scene.isOffline())
                    repairs.add(new DownloadPlan.Job(OfflineDownloadService.ONE,scene.id));
                if(new GalleryStore(host,scene).hasBrokenIndex())
                    repairs.add(new DownloadPlan.Job(OfflineDownloadService.PICTURES_ONE,scene.id));
            }
            host.runOnUiThread(()->{
                if(host.isDestroyed())return;
                if(repairs.isEmpty()){host.showInline("Saved media and picture indexes passed");return;}
                new AlertDialog.Builder(host).setTitle("Library integrity")
                    .setMessage(repairs.size()+" repair jobs can resume in the download queue.")
                    .setNegativeButton("Close",null).setPositiveButton("Queue repairs",(d,w)->{
                        plan.addAll(repairs);
                        host.showInline("Repair jobs added");
                    }).show();
            });
        });
    }
}
