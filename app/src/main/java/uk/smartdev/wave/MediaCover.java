package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Small media-session images. The session owner checks its playback token on delivery. */
final class MediaCover {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final int EDGE=256;
    private final Context app;
    private final Consumer<Bitmap> ready;
    private final PlexConfig config;

    private MediaCover(Context context,PlexConfig config,Consumer<Bitmap> ready){
        this.app=context.getApplicationContext();this.config=config;this.ready=ready;
    }

    static void load(Context context,String url,Consumer<Bitmap> ready){
        load(context,url,null,ready);
    }

    static void load(Context context,String episode,String show,Consumer<Bitmap> ready){
        MediaCover cover=new MediaCover(context,null,ready);
        cover.fetch(episode,false,show==null || show.isEmpty() || show.equals(episode)?
                null:()->cover.fetch(show,false,null));
    }

    static void speaker(Context context,String url,Consumer<Bitmap> ready){
        MediaCover cover=new MediaCover(context,null,ready);
        cover.fetch(url,true,null);
    }

    static void music(Context context,String url,String artist,String album,String trackUri,Consumer<Bitmap> ready){
        SharedPreferences prefs=context.getSharedPreferences("wave",Context.MODE_PRIVATE);
        PlexConfig config=PlexConfig.enabled(prefs)?PlexConfig.saved(prefs):null;
        MusicCatalog.Entry item=MusicHistory.original(trackUri);
        String uri=item==null?trackUri:item.uri;
        if(PlexCatalog.remoteUri(uri) && (config==null || !config.remote ||
                !uri.startsWith("wave-plex:"+config.key+"/")))return;
        MediaCover cover=new MediaCover(context,config,ready);
        String first=item==null?url:Sonos.first(item.art,url);
        cover.fetch(first,true,()->cover.fallback(first,uri,item==null?artist:Sonos.first(item.artist,artist),
                item==null?album:Sonos.first(item.album,album)));
    }

    private boolean current(){
        if(config==null)return true;
        SharedPreferences prefs=app.getSharedPreferences("wave",Context.MODE_PRIVATE);
        return PlexConfig.enabled(prefs) && config.sameConnection(PlexConfig.saved(prefs));
    }

    private boolean accepts(String url,boolean music){
        if(url==null || url.isEmpty() || url.length()>16384)return false;
        if(url.startsWith(PlexConfig.ART))return music && config!=null && url.startsWith(PlexConfig.ART+config.key+"/");
        try{
            URI uri=new URI(url);
            if(uri.getHost()==null || uri.getRawUserInfo()!=null ||
                    !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))return false;
            // Podcast metadata must never direct the media service to a speaker.
            if(!music && Sonos.privateIp(uri.getHost()))return false;
            return !url.toLowerCase(Locale.ROOT).contains("x-plex-token");
        }catch(URISyntaxException malformed){return false;}
    }

    private void fetch(String url,boolean music,Runnable missing){
        if(!current())return;
        if(!accepts(url,music)){
            if(missing!=null)missing.run();
            return;
        }
        Artwork.forMedia(url,config,image->worker.execute(()->{
            if(!deliver(image) && missing!=null)main.post(missing);
        }));
    }

    // Exact local tags only. Do not send song details or file paths to a
    // search provider just because the speaker advanced in the background.
    private void fallback(String original,String uri,String artist,String album){
        worker.execute(()->{
            LibraryIndex index=LibraryIndex.forMedia(config);
            MusicCatalog.Entry track=index==null?null:index.trackFor(uri);
            String credit=Sonos.first(track==null?null:track.artist,artist);
            String title=Sonos.first(track==null?null:track.album,album);
            List<String> options=index==null?Collections.emptyList():index.artFor(credit,title,track);
            ArrayDeque<String> alternatives=new ArrayDeque<>();
            for(String url:options)if(!url.equals(original))alternatives.add(url);
            main.post(()->tryNext(alternatives,credit,title));
        });
    }

    private void tryNext(ArrayDeque<String> alternatives,String artist,String album){
        if(!alternatives.isEmpty()){
            fetch(alternatives.remove(),true,()->tryNext(alternatives,artist,album));
            return;
        }
        if(artist.isEmpty() || album.isEmpty())return;
        worker.execute(()->{
            try{
                PopularAlbums.Cover match=PopularAlbums.read(app).cover(album,artist);
                if(deliver(Artwork.bundled(app,match)))return;
            }catch(IOException unavailable){ /* Try a cover the player already found. */ }
            if(Artwork.onlineEnabled(app.getSharedPreferences("wave",Context.MODE_PRIVATE)))
                deliver(Artwork.cachedAlbum(artist,album));
        });
    }

    private boolean deliver(Bitmap image){
        if(image==null || image.isRecycled() || Artwork.blank(image))return false;
        int w=image.getWidth(),h=image.getHeight(),size=Math.max(w,h);
        Bitmap small=size<=EDGE?image:Bitmap.createScaledBitmap(image,
                Math.max(1,w*EDGE/size),Math.max(1,h*EDGE/size),true);
        main.post(()->{if(current())ready.accept(small);});
        return true;
    }
}
