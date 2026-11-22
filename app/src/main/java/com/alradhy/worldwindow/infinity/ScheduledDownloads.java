package com.alradhy.worldwindow.infinity;

import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import androidx.annotation.NonNull;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.util.List;

/** WorkManager owns automatic starts and the foreground notification. */
public final class ScheduledDownloads extends Worker {
    private static final int NOTIFICATION=6402;
    public ScheduledDownloads(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}

    @NonNull @Override public Result doWork(){
        Context app=getApplicationContext();
        DownloadPlan plan=new DownloadPlan(app);
        OfflineDownloadService.notifications(app);
        boolean foreground=false;
        while(!isStopped()&&!plan.paused()){
            List<DownloadPlan.Job> jobs=plan.jobs();
            if(jobs.isEmpty())return Result.success();
            if(!plan.readyNow())return Result.retry();
            DownloadPlan.Job request=jobs.get(0);
            OfflineDownloadService.Lease lease=OfflineDownloadService.claim(request.action);
            if(lease==null)return Result.retry();
            try{
                if(!foreground){
                    setForegroundAsync(new ForegroundInfo(NOTIFICATION,
                        OfflineDownloadService.notification(app,"Preparing offline library…",0,0),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get();
                    foreground=true;
                }
                DownloadEngine engine=new DownloadEngine(app,request.action,
                    ()->isStopped()||lease.paused||plan.paused()||!plan.readyNow(),
                    (message,done,total,errors)->{
                        OfflineDownloadService.saveProgress(app,request.action,message,done,total,errors);
                        app.getSystemService(NotificationManager.class).notify(NOTIFICATION,
                            OfflineDownloadService.notification(app,message,done,total));
                    });
                if(engine.run(request.id.isEmpty()?null:request.id)){
                    plan.remove(request);
                }else{
                    if(plan.paused())return Result.success();
                    return Result.retry();
                }
            }catch(InterruptedException stopped){
                Thread.currentThread().interrupt();
                return Result.retry();
            }catch(Exception unavailable){
                OfflineDownloadService.saveProgress(app,request.action,"Download will be retried",0,0,1);
                return Result.retry();
            }finally{
                OfflineDownloadService.release(lease);
                app.getSharedPreferences(OfflineDownloadService.progressPreferences(request.action),Context.MODE_PRIVATE)
                    .edit().putBoolean("active",false).apply();
            }
        }
        return Result.success();
    }
}
