package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.*;
import android.util.AtomicFile;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Transfer implementation shared by interactive and WorkManager downloads. */
final class DownloadEngine extends ContextWrapper {
    interface Progress {void changed(String status,int finished,int total,int failures);}
    private final String action;
    private final boolean pictures;
    private final LibraryStore library;
    private final MediaResolver resolver;
    private final BooleanSupplier stop;
    private final Progress progress;
    private PowerManager.WakeLock wake;
    private volatile int finished,total,failures;

    DownloadEngine(Context context,String action,BooleanSupplier stop,Progress progress){
        super(context.getApplicationContext());
        this.action=action;
        this.stop=stop;
        this.progress=progress;
        pictures=OfflineDownloadService.pictureAction(action);
        library=LibraryStore.shared(this);
        resolver=new MediaResolver(library);
    }

    private boolean cancelled(){return stop.getAsBoolean()||Thread.currentThread().isInterrupted();}
    private void notice(String status,int count,int max){progress.changed(status,count,max,failures);}

    boolean run(String requested){
        try{
            PowerManager manager=(PowerManager)getSystemService(POWER_SERVICE);
            wake=manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"INFINITY:OfflineQueue");
            wake.acquire(6*60*60*1000L);
            List<Scene> jobs=new ArrayList<>();
            if(requested!=null){Scene one=library.byId(requested);if(one!=null)jobs.add(one);}
            else jobs.addAll(library.scenes);
            total=jobs.size();
            if(pictures)processPictures(jobs);
            else processMedia(jobs);
        }catch(StorageFullException | GalleryStore.StorageFullException error){
            notice("Storage low • free space, then resume",finished,total);
        }catch(Exception error){
            notice("Stopped: "+error.getMessage(),finished,total);
        }finally{
            if(wake!=null&&wake.isHeld())wake.release();
        }
        return !cancelled()&&finished==total&&failures==0;
    }

    private void processMedia(List<Scene> jobs)throws Exception{
        Map<Scene,SaveResult> retry=new LinkedHashMap<>();
        int processed=0;
        for(Scene s:jobs){
            if(cancelled())break;
            processed++;
            if(s.isOffline()){finished++;continue;}
            SaveResult result=saveScene(s,"Checking "+processed+"/"+total+" • ");
            if(result==SaveResult.SAVED){
                finished++;
            }else if(!cancelled()){
                retry.put(s,result);
            }
            if(!cancelled())notice("Saved "+finished+" / "+total+" • "+retry.size()+" to retry",finished,total);
        }
        if(!retry.isEmpty() && !cancelled()){
            notice("Preparing to retry "+retry.size()+" destinations",finished,total);
            for(int i=0;i<20 && !cancelled();i++)Thread.sleep(250);
            for(Map.Entry<Scene,SaveResult> entry:retry.entrySet()){
                if(cancelled())break;
                Scene s=entry.getKey();
                boolean saved=entry.getValue()==SaveResult.RETRY
                    && saveScene(s,"Retrying • ")==SaveResult.SAVED;
                if(saved || (!cancelled() && saveFallback(s)))finished++;
                else if(!cancelled())failures++;
                if(!cancelled())notice("Ready "+finished+"/"+total+" • "+failures+" unavailable",finished,total);
            }
        }
        if(cancelled())notice("Paused • completed files are saved",finished,total);
        else {
            long photos=jobs.stream().filter(Scene::hasOfflinePicture).count();
            notice(finished+"/"+total+" ready • "+photos+" as pictures • "+failures+" unavailable",finished,total);
        }
        library.save();
    }

    void processPictures(List<Scene> scenes)throws GalleryStore.StorageFullException{
        List<Scene> retry=new ArrayList<>();
        boolean automatic=new WorldStore(this).prefs.getBoolean("auto_pictures",false);
        for(int i=0;i<scenes.size()&&!cancelled();i++){
            Scene scene=scenes.get(i);
            GalleryStore gallery=new GalleryStore(this,scene);
            int position=i+1;
            try{
                List<GalleryStore.Photo> photos=gallery.saved();
                if(photos.isEmpty() || (automatic||OfflineDownloadService.PICTURES_ONE.equals(action))&&photos.size()<GalleryStore.TARGET){
                    notice("Pictures "+position+"/"+total+" • "+scene.title,finished,total);
                    photos=gallery.download(scene,this::cancelled,(message,items)->{
                        if(!cancelled())notice(position+"/"+total+" • "+scene.title+" • "+
                            items.size()+"/"+GalleryStore.TARGET+" pictures",finished,total);
                    });
                }
                if(!photos.isEmpty())finished++;
                if(!cancelled()&&(photos.isEmpty()||automatic&&photos.size()<GalleryStore.TARGET))retry.add(scene);
            }catch(GalleryStore.StorageFullException error){
                throw error;
            }catch(IOException error){
                boolean ready=!gallery.saved().isEmpty();
                if(ready)finished++;
                if(!cancelled()&&(!ready||automatic))retry.add(scene);
                Log.w("InfinityDownload",scene.id+": picture pack incomplete",error);
            }
        }
        // One bounded second pass only visits incomplete packs; verified photos stay in place.
        for(Scene scene:retry){
            if(cancelled())break;
            GalleryStore gallery=new GalleryStore(this,scene);
            boolean wasReady=!gallery.saved().isEmpty();
            try{
                notice("البحث عن صور إضافية • "+scene.title,finished,total);
                List<GalleryStore.Photo> photos=gallery.download(scene,this::cancelled,(message,items)->{
                    if(!cancelled())notice("Retry • "+scene.title+" • "+items.size()+"/20 pictures",finished,total);
                });
                if(!photos.isEmpty()){if(!wasReady)finished++;}else if(!cancelled())failures++;
            }catch(GalleryStore.StorageFullException error){throw error;}
            catch(IOException error){
                if(!gallery.saved().isEmpty()){if(!wasReady)finished++;}
                else if(!cancelled())failures++;
            }
        }
        notice(cancelled()?"Pictures paused • saved photos kept":
            "Pictures • "+finished+"/"+total+" حزم جاهزة • "+failures+" بلا صور",finished,total);
    }
    private enum SaveResult { SAVED, RETRY, UNAVAILABLE }

    private boolean saveFallback(Scene scene)throws StorageFullException{
        if(scene.isOffline())return true;
        scene.downloading=true;
        notice("Finding an offline picture • "+scene.title,finished,total);
        try{
            File parent=library.mediaDir();
            if(parent.getUsableSpace()<80L*1024*1024)throw new StorageFullException();
            GalleryStore.OfflinePicture picture=new GalleryStore(this,scene).fallback(scene,this::cancelled);
            if(picture==null || cancelled())return false;
            File path=new File(parent,scene.id+"-offline-photo.img");
            AtomicFile file=new AtomicFile(path);
            FileOutputStream out=file.startWrite();
            try{out.write(picture.bytes);file.finishWrite(out);}
            catch(IOException error){file.failWrite(out);throw error;}
            if(path.length()!=picture.bytes.length)throw new IOException("Picture save incomplete");
            scene.bytes=scene.total=path.length();
            scene.offlineCredit=picture.credit;
            scene.offlineLicense=picture.license;
            scene.localMedia=path.getAbsolutePath();
            scene.error="";
            return true;
        }catch(StorageFullException error){
            throw error;
        }catch(IOException error){
            Log.w("InfinityDownload",scene.id+": could not save fallback picture");
            return false;
        }finally{
            scene.downloading=false;
            library.save();
        }
    }

    private SaveResult saveScene(Scene scene,String progress)throws StorageFullException{
        if(scene.isOffline())return SaveResult.SAVED;
        scene.downloading=true;
        notice(progress+scene.title,finished,total);
        try{
            if(!resolver.resolve(scene,this::cancelled))throw new IOException(scene.error);
            if(cancelled())return SaveResult.RETRY;
            String ext=extension(scene);
            File target=new File(library.mediaDir(),scene.id+ext);
            File partial=new File(library.mediaDir(),scene.id+ext+".part");
            if(!download(scene.mediaUrl,partial,target,scene))return SaveResult.RETRY;
            if(!target.isFile() || target.length()!=scene.total)
                throw new IOException("Download did not finalize a complete file");
            scene.localMedia=target.getAbsolutePath();
            scene.error="";
            return SaveResult.SAVED;
        }catch(StorageFullException error){
            throw error;
        }catch(StaleMediaException error){
            resolver.invalidateSource(scene);
            scene.error="Media link expired; source needs a refresh";
            return SaveResult.RETRY;
        }catch(PermanentMediaException error){
            scene.error=error.getMessage();
            Log.w("InfinityDownload",scene.id+": "+scene.error);
            return SaveResult.UNAVAILABLE;
        }catch(Exception error){
            if(!cancelled()){
                scene.error="Download failed: "+error.getMessage();
                Log.w("InfinityDownload",scene.id+": "+scene.error);
            }
            return SaveResult.RETRY;
        }finally{
            scene.downloading=false;
            library.save();
        }
    }

    private static final class StaleMediaException extends IOException {
        StaleMediaException(int status){super("HTTP "+status);}
    }
    private static final class PermanentMediaException extends IOException {
        PermanentMediaException(String message){super(message);}
    }
    private static final class StorageFullException extends IOException {}

    private String extension(Scene s){
        if(s.mime.contains("webm"))return ".webm";
        if(s.mime.contains("ogg"))return ".ogv";
        if(s.mime.startsWith("video/"))return ".mp4";
        if(s.mime.contains("png"))return ".png";
        if(s.mime.contains("webp"))return ".webp";
        return ".jpg";
    }
    private boolean download(String link,File partial,File completed,Scene scene)throws Exception{
        if(!link.startsWith("https://"))throw new IOException("HTTPS required");
        // Resume only when the server can identify the same representation.
        File origin=new File(partial.getAbsolutePath()+".source");
        String validator=null;
        if(partial.isFile() && partial.length()>0){
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(
                    new FileInputStream(origin),java.nio.charset.StandardCharsets.UTF_8))){
                if(link.equals(reader.readLine()))validator=strongEtag(reader.readLine());
            }catch(IOException ignored){/* legacy/unidentified partial: reset safely */}
        }
        boolean resetRange=false;
        while(!cancelled()){
            HttpURLConnection conn=null;
            try{
                long offset=partial.exists()?partial.length():0L;
                if(validator==null)offset=0;
                conn=(HttpURLConnection)new URL(link).openConnection();
                conn.setConnectTimeout(8000);conn.setReadTimeout(9000);
                conn.setRequestProperty("User-Agent","ALRADHY-Infinity/1.0 (personal TV offline client)");
                conn.setRequestProperty("Accept-Encoding","identity");
                if(offset>0){
                    conn.setRequestProperty("Range","bytes="+offset+"-");
                    conn.setRequestProperty("If-Range",validator);
                }
                int code=conn.getResponseCode();
                if(code==416 && offset>0){
                    if(!partial.delete())throw new IOException("Cannot reset rejected range");
                    validator=null;
                    resetRange=true;
                    continue;
                }
                if(code==403 || code==404 || code==410)throw new StaleMediaException(code);
                if(code>=400 && code<500 && code!=408 && code!=429)
                    throw new PermanentMediaException("Source returned HTTP "+code);
                if(code!=200 && code!=206)throw new IOException("HTTP "+code);
                String encoding=conn.getContentEncoding();
                if(encoding!=null && !"identity".equalsIgnoreCase(encoding))
                    throw new PermanentMediaException("Unexpected media content encoding");
                // HTTP 206 must start exactly where our local .part ends.
                // Otherwise an apparently successful download could be corrupt.
                long responseLength=conn.getContentLengthLong();
                String responseTag=strongEtag(conn.getHeaderField("ETag"));
                long expected=code==206
                    ? finalRangeSize(conn.getHeaderField("Content-Range"),offset,responseLength)
                    : responseLength;
                if(code==206 && (expected<0 || offset==0 || !validator.equals(responseTag))){
                    if(offset==0 || resetRange)throw new PermanentMediaException("Invalid media byte range");
                    if(partial.exists() && !partial.delete())throw new IOException("Cannot reset invalid range");
                    validator=null;
                    resetRange=true;
                    continue;
                }
                String contentType=conn.getContentType();
                if(contentType!=null){
                    String type=contentType.toLowerCase(java.util.Locale.ROOT);
                    if(type.startsWith("text/")||type.contains("json")||type.contains("xml"))
                        throw new PermanentMediaException("Unexpected media response type: "+type);
                }
                boolean append=offset>0 && code==206;
                if(!append)offset=0;
                if(expected<=0)throw new PermanentMediaException("Unknown or empty media length");
                long remaining=expected-offset;
                if(remaining>0){
                    StatFs stat=new StatFs(library.mediaDir().getAbsolutePath());
                    if(stat.getAvailableBytes()-80L*1024*1024<remaining)
                        throw new StorageFullException();
                }
                scene.total=expected;
                scene.bytes=offset;
                notice((offset>0?"Resuming • ":"Downloading • ")+scene.title,finished,total);
                try(InputStream in=new BufferedInputStream(conn.getInputStream(),65536);
                    RandomAccessFile out=new RandomAccessFile(partial,"rw")){
                    if(!append){
                        out.setLength(0);
                        out.getFD().sync();
                        validator=null;
                        try(FileOutputStream metadata=new FileOutputStream(origin)){
                            if(responseTag!=null){
                                metadata.write((link+"\n"+responseTag).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            }
                            metadata.getFD().sync();
                        }
                        validator=responseTag;
                    }
                    out.seek(offset);
                    byte[] buf=new byte[131072];int n;long done=offset,last=SystemClock.elapsedRealtime();
                    long started=last,measured=offset;
                    int cap=DownloadPlan.bandwidth(this);
                    long windowStart=last,windowBytes=offset;
                    while(!cancelled() && (n=in.read(buf))!=-1){
                        if(cancelled())break;
                        if(n>expected-done)throw new IOException("Media exceeds declared size");
                        out.write(buf,0,n);done+=n;scene.bytes=done;
                        long now=SystemClock.elapsedRealtime();
                        long windowMillis=now-windowStart;
                        if(windowMillis>=20_000 && done<expected){
                            if(transferTooSlow(done-windowBytes,windowMillis))
                                throw new SocketTimeoutException("Source too slow; partial file kept");
                            windowStart=now;
                            windowBytes=done;
                        }
                        if(cap>0){
                            long allowance=(done-offset)*1000L/(cap*1024L);
                            long wait=allowance-(now-started);
                            if(wait>0){
                                try{Thread.sleep(Math.min(wait,1500));}
                                catch(InterruptedException interrupted){Thread.currentThread().interrupt();return false;}
                            }
                        }
                        if(now-last>1400){
                            long rate=(done-measured)*1000/Math.max(1,now-last);
                            last=now;
                            measured=done;
                            String eta=rate>0?" · "+Math.max(1,(expected-done)/rate)+" s left":"";
                            notice(library.human(done)+" / "+library.human(expected)+" · "+
                                library.human(rate)+"/s"+eta+" • "+scene.title,finished,total);
                        }
                    }
                    if(cancelled())return false;
                    out.getFD().sync();
                    if(done<=0)throw new EOFException("Empty media response");
                    if(expected>0 && done!=expected)throw new EOFException("Incomplete "+done+"/"+expected);
                }
                java.nio.file.Files.move(partial.toPath(),completed.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                origin.delete();
                return true;
            }finally{if(conn!=null)conn.disconnect();}
        }
        return false;
    }
    static boolean transferTooSlow(long bytes,long elapsedMillis){
        return elapsedMillis>=20_000 && bytes*1000.0/elapsedMillis<16*1024;
    }
    private static String strongEtag(String value){
        return value!=null && value.length()>=2 && value.startsWith("\"") &&
            value.endsWith("\"") && value.indexOf('"',1)==value.length()-1 ? value : null;
    }

    /** This client requests the entire remaining tail, with a known total size. */
    private static long finalRangeSize(String header,long start,long bodyLength){
        if(header==null || !header.startsWith("bytes "))return -1;
        int dash=header.indexOf('-',6);
        int slash=header.indexOf('/',dash+1);
        if(dash<7 || slash<=dash+1)return -1;
        try{
            long first=Long.parseLong(header.substring(6,dash));
            long last=Long.parseLong(header.substring(dash+1,slash));
            long size=Long.parseLong(header.substring(slash+1).trim());
            if(first!=start || last<first || size<=last || last!=size-1)return -1;
            return bodyLength<0 || bodyLength==size-first ? size : -1;
        }catch(NumberFormatException e){return -1;}
    }

}
