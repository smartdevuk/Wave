package uk.smartdev.wave;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Only the playing item needs an envelope. Don't download audio or scan a library to draw one. */
final class PlayerWaveform {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    // Waiting for the rest of a remote song must leave local analysis available.
    private static final ExecutorService remoteWorker=Executors.newSingleThreadExecutor();
    private static final LruCache<String,float[]> analysed=new LruCache<>(128);
    private final Handler main=new Handler(Looper.getMainLooper());
    private final WaveformBar bar;
    private final Context app;
    private volatile int generation;
    private Future<?> task;

    PlayerWaveform(Context context,WaveformBar bar){
        this.app=context.getApplicationContext();
        this.bar=bar;
    }
    void cancel(){
        generation++;
        if(task!=null)task.cancel(true);
        task=null;
        bar.setPeaks(null);
    }
    void bind(Sonos.Now now,PodPlayer player){
        cancel();
        final int token=generation,seconds=now.duration;
        String track=Sonos.first(now.trackUri,now.uri);
        PodcastStore.Episode episode=player==null?null:player.current;
        MusicCatalog.Entry remote=episode==null?MusicHistory.original(track):null;
        if(episode==null && remote==null && !MusicHistory.library(track))return;
        String source=now.uri;
        task=(remote==null?worker:remoteWorker).submit(()->{
            BooleanSupplier wanted=()->generation==token && !Thread.currentThread().isInterrupted();
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                float[] samples=remote!=null?remote(remote,track,seconds,wanted):
                        episode==null?music(track,seconds,wanted):episode(player,episode,source,seconds,wanted);
                if(samples!=null && wanted.getAsBoolean())main.post(()->{
                    if(generation==token)bar.setPeaks(samples);
                });
            }catch(IOException | RuntimeException unavailable){ /* Keep seeking independent of analysis. */ }
        });
    }
    private float[] remote(MusicCatalog.Entry song,String url,int seconds,BooleanSupplier wanted)throws IOException{
        String key=PodcastStore.digest(song.uri+"\n"+seconds);
        float[] cached=analysed.get(key);
        if(cached!=null)return cached;
        File file=PlexMusicService.cached(url);
        // Sonos can start before the file is complete. Only follow an existing
        // transfer, and leave the decorative wave in place until it finishes.
        if(file==null && wanted.getAsBoolean())
            file=PlexMusicService.awaitCached(url,TimeUnit.MINUTES.toMillis(5));
        if(file==null || !wanted.getAsBoolean())return null;
        return remember(key,AudioPeaks.read(app,Uri.fromFile(file),seconds,wanted),wanted);
    }
    private float[] music(String track,int seconds,BooleanSupplier wanted){
        float[] imported=WaveformIndex.find(app,track,seconds);
        if(imported!=null)return imported;
        String folder=WaveformSettings.folder(app);
        if(folder.isEmpty() || !wanted.getAsBoolean())return null;
        String key=PodcastStore.digest(folder+"\n"+track+"\n"+seconds);
        float[] cached=analysed.get(key);
        if(cached!=null)return cached;
        Uri file=WaveFolder.find(app,Uri.parse(folder),track,wanted);
        return remember(key,AudioPeaks.read(app,file,seconds,wanted),wanted);
    }
    private float[] episode(PodPlayer player,PodcastStore.Episode episode,String source,int seconds,
                            BooleanSupplier wanted)throws IOException{
        File download=PodcastStore.get(app).offline(episode);
        String key=PodcastStore.digest(episode.url+"\n"+seconds+"\n"+(download==null?source:download.lastModified()));
        float[] cached=analysed.get(key);
        if(cached!=null)return cached;
        FileDescriptor relay=player.relayDescriptor(source);
        if(relay!=null)return remember(key,AudioPeaks.read(relay,seconds,wanted),wanted);
        if(download==null)return null;
        return remember(key,AudioPeaks.read(app,Uri.fromFile(download),seconds,wanted),wanted);
    }
    private static float[] remember(String key,float[] values,BooleanSupplier wanted){
        if(values!=null && wanted.getAsBoolean())analysed.put(key,values);
        return values;
    }
    static void clearCache(){analysed.evictAll();}
}
