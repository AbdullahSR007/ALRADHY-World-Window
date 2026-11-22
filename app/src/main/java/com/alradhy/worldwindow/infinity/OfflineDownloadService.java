package com.alradhy.worldwindow.infinity;

import android.app.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import android.util.Log;
import android.util.AtomicFile;

/**
 * A foreground, resumable queue. App switching does not interrupt an active download.
 * The .part file is only renamed after a full HTTP transfer; interrupted transfers resume.
 */
public final class OfflineDownloadService extends Service {
    public static final String ALL="com.alradhy.infinity.DOWNLOAD_ALL";
    public static final String ONE="com.alradhy.infinity.DOWNLOAD_ONE";
    public static final String PICTURES_ALL="com.alradhy.infinity.PICTURES_ALL";
    public static final String PICTURES_ONE="com.alradhy.infinity.PICTURES_ONE";
    public static final String PAUSE="com.alradhy.infinity.PAUSE";
    public static final String RESUME="com.alradhy.infinity.RESUME";
    public static final String EXTRA_ID="scene_id";
    static final String CHANNEL="infinity_offline_v1";
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    static final class Lease {
        final String action;
        volatile boolean paused;
        Lease(String action){this.action=action;}
    }
    private static volatile Lease active;
    static synchronized Lease claim(String action){
        if(active!=null)return null;
        active=new Lease(action);
        return active;
    }
    static synchronized void release(Lease lease){if(active==lease)active=null;}
    static boolean isRunning(){return active!=null;}
    static boolean pictureAction(String action){return PICTURES_ALL.equals(action)||PICTURES_ONE.equals(action);}
    static boolean isSavingPictures(){
        Lease lease=active;
        return lease!=null&&pictureAction(lease.action);
    }
    static void pauseActive(){
        Lease lease=active;
        if(lease!=null)lease.paused=true;
    }
    static String progressPreferences(String action){return pictureAction(action)?"infinity_pictures":"infinity_downloads";}
    private Lease lease;
    private boolean destroyed;
    private int latestStartId;


    @Override public void onCreate(){
        super.onCreate();
        notifications(this);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        latestStartId=startId;
        SharedPreferences queue=getSharedPreferences("infinity_queue",MODE_PRIVATE);
        String action=intent!=null?intent.getAction():RESUME;
        String requestId=intent!=null?intent.getStringExtra(EXTRA_ID):null;
        if(RESUME.equals(action)){
            action=queue.getString("action",ALL);
            requestId=queue.getString("id",null);
        }
        if(PAUSE.equals(action)){
            pauseActive();
            if(lease==null)stopSelf(startId);
            return START_NOT_STICKY;
        }
        if(isRunning()){
            if(lease==null){stopSelf(startId);return START_NOT_STICKY;}
            return START_REDELIVER_INTENT;
        }
        if(!ALL.equals(action)&&!ONE.equals(action)&&!PICTURES_ALL.equals(action)&&!PICTURES_ONE.equals(action)){
            stopSelf(startId);return START_NOT_STICKY;
        }
        final Lease job=claim(action);
        if(job==null){stopSelf(startId);return START_NOT_STICKY;}
        lease=job;
        queue.edit().putString("action",action).putString("id",requestId).putBoolean("pending",true).commit();
        String preparing=pictureAction(action)?"Preparing offline pictures…":"Preparing offline library…";
        startForeground(6401,notification(this,preparing,0,0));
        notice(this,job.action,preparing,0,0,0);
        final String requested=(ONE.equals(action)||PICTURES_ONE.equals(action))?requestId:null;
        worker.execute(()->{
            boolean success=false;
            try{
                DownloadEngine engine=new DownloadEngine(this,job.action,()->job.paused,
                    (status,count,max,errors)->notice(this,job.action,status,count,max,errors));
                success=engine.run(requested);
            }finally{
                queue.edit().putBoolean("pending",!success).commit();
                main.post(()->{
                    release(job);
                    lease=null;
                    getSharedPreferences(progressPreferences(job.action),MODE_PRIVATE).edit().putBoolean("active",false).apply();
                    if(!destroyed){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(latestStartId);}
                });
            }
        });
        return START_REDELIVER_INTENT;
    }
    static void notifications(Context context){
        context.getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"INFINITY offline library",NotificationManager.IMPORTANCE_LOW));
    }

    static Notification notification(Context context,String message,int count,int max){
        Intent open=new Intent(context,MainActivity.class);
        PendingIntent pi=PendingIntent.getActivity(context,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=new Notification.Builder(context,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ALRADHY INFINITY • Offline library")
            .setContentText(message).setContentIntent(pi).setOngoing(count<max)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS);
        if(max>0)b.setProgress(max,count,false);
        else b.setProgress(0,0,true);
        return b.build();
    }
    static void saveProgress(Context context,String action,String status,int count,int max,int failures){
        context.getSharedPreferences(progressPreferences(action),MODE_PRIVATE).edit()
            .putString("status",status).putInt("done",count)
            .putInt("total",max).putInt("errors",failures)
            .putBoolean("active",isRunning()).apply();
    }
    private static void notice(Context context,String action,String status,int count,int max,int failures){
        saveProgress(context,action,status,count,max,failures);
        context.getSystemService(NotificationManager.class).notify(6401,notification(context,status,count,max));
    }
    @Override public void onDestroy(){
        destroyed=true;
        if(lease!=null)lease.paused=true;
        worker.shutdownNow();
        super.onDestroy();
    }
    @Override public android.os.IBinder onBind(Intent intent){return null;}
}
