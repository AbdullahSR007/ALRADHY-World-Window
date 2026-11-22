package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import androidx.work.*;
import java.time.LocalTime;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;

final class DownloadPlan {
    static final String PREFS="infinity_download_plan_v1";
    private static final String WORK="infinity_download_queue";
    private static final Object LOCK=new Object();
    private final Context app;
    final SharedPreferences prefs;

    static final class Job {
        final String action,id;
        Job(String action,String id){
            if(!Arrays.asList(OfflineDownloadService.ONE,OfflineDownloadService.ALL,
                OfflineDownloadService.PICTURES_ONE,OfflineDownloadService.PICTURES_ALL).contains(action))
                throw new IllegalArgumentException("Unknown download action");
            this.action=action;
            this.id=id;
        }
        String key(){return action+"|"+id;}
        String label(LibraryStore store){
            Scene scene=store.byId(id);
            String kind=OfflineDownloadService.pictureAction(action)?"Pictures":"Media";
            return kind+" · "+(id.isEmpty()?"All destinations":scene==null?id:scene.title);
        }
    }

    DownloadPlan(Context context){
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }
    List<Job> jobs(){
        List<Job> jobs=new ArrayList<>();
        for(String line:ExperienceStore.strings(prefs.getString("jobs","[]"))){
            int split=line.indexOf('|');
            if(split<1)continue;
            try{jobs.add(new Job(line.substring(0,split),line.substring(split+1)));}
            catch(IllegalArgumentException ignored){}
        }
        return jobs;
    }

    void add(Job job){addAll(Collections.singletonList(job));}

    void addAll(Collection<Job> items){
        synchronized(LOCK){
            List<Job> jobs=jobs();
            Set<String> identities=new HashSet<>();
            for(Job existing:jobs)identities.add(existing.key());
            for(Job item:items)if(identities.add(item.key()))jobs.add(item);
            save(jobs);
        }
        schedule(ExistingWorkPolicy.APPEND_OR_REPLACE);
    }

    void moveFirst(Job job){
        synchronized(LOCK){
            List<Job> jobs=jobs();
            if(jobs.removeIf(other->other.key().equals(job.key()))){
                jobs.add(0,job);
                save(jobs);
            }
        }
    }

    void remove(Job job){
        synchronized(LOCK){
            List<Job> jobs=jobs();
            if(jobs.removeIf(other->other.key().equals(job.key())))save(jobs);
        }
    }

    private void save(List<Job> jobs){
        JSONArray keys=new JSONArray();
        for(Job job:jobs)keys.put(job.key());
        prefs.edit().putString("jobs",keys.toString()).commit();
    }

    boolean paused(){return prefs.getBoolean("paused",false);}
    boolean wifi(){return prefs.getBoolean("wifi",false);}
    boolean overnight(){return prefs.getBoolean("overnight",false);}

    void pause(){
        prefs.edit().putBoolean("paused",true).apply();
        OfflineDownloadService.pauseActive();
    }

    void resume(){
        prefs.edit().putBoolean("paused",false).apply();
        schedule();
    }

    void togglePolicy(String name){
        if(!name.equals("wifi")&&!name.equals("overnight"))throw new IllegalArgumentException("Unknown policy");
        prefs.edit().putBoolean(name,!prefs.getBoolean(name,false)).apply();
        if(!readyNow())OfflineDownloadService.pauseActive();
        if(!OfflineDownloadService.isRunning())schedule(ExistingWorkPolicy.REPLACE);
    }

    boolean readyNow(){
        if(overnight()&&!overnightAt(LocalTime.now()))return false;
        if(!wifi())return true;
        ConnectivityManager manager=app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities network=manager==null?null:manager.getNetworkCapabilities(manager.getActiveNetwork());
        return network!=null&&network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    static boolean overnightAt(LocalTime now){return now.getHour()>=23||now.getHour()<6;}

    static int bandwidth(Context context){
        return Math.max(0,new DownloadPlan(context).prefs.getInt("rate_kib",0));
    }

    static int resolution(Context context){
        return new DownloadPlan(context).prefs.getInt("resolution",1080)==720?720:1080;
    }

    void schedule(){schedule(ExistingWorkPolicy.KEEP);}

    private void schedule(ExistingWorkPolicy policy){
        if(paused()||jobs().isEmpty())return;
        Constraints constraints=new Constraints.Builder()
            .setRequiredNetworkType(wifi()?NetworkType.UNMETERED:NetworkType.CONNECTED)
            .setRequiresCharging(overnight()).build();
        OneTimeWorkRequest.Builder work=new OneTimeWorkRequest.Builder(ScheduledDownloads.class)
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS);
        LocalTime now=LocalTime.now();
        if(overnight()&&!overnightAt(now))
            work.setInitialDelay(Duration.between(now,LocalTime.of(23,0)).toMillis(),TimeUnit.MILLISECONDS);
        WorkManager.getInstance(app).enqueueUniqueWork(WORK,policy,work.build());
    }
}
