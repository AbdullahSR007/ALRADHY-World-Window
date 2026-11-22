package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Keeps a private copy when the Android document picker grants only temporary read access. */
final class AmbientMusic {
    static final String LOCAL="private-ambient-track";
    private static final long MAX_BYTES=64L*1024*1024;

    private AmbientMusic(){}

    static synchronized void copyFrom(Context context,Uri uri)throws IOException{
        AtomicFile track=track(context);
        try(InputStream input=context.getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException("Missing music stream");
            FileOutputStream output=track.startWrite();
            try{
                byte[] buffer=new byte[65536];
                long total=0;
                for(int read;(read=input.read(buffer))!=-1;){
                    total+=read;
                    if(total>MAX_BYTES||Thread.currentThread().isInterrupted())
                        throw new IOException("Music exceeds the local import limit or was interrupted");
                    output.write(buffer,0,read);
                }
                if(total==0)throw new IOException("Empty music stream");
                track.finishWrite(output);
            }catch(IOException | RuntimeException failure){
                track.failWrite(output);
                throw failure;
            }
        }
    }

    static FileInputStream open(Context context)throws IOException{return track(context).openRead();}

    private static AtomicFile track(Context context){return new AtomicFile(new File(context.getFilesDir(),LOCAL));}
}
