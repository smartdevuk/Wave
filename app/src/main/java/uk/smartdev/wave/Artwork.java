package uk.smartdev.wave;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewTreeObserver;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Speaker and podcast images live in memory. Optional album lookups have a separate cache. */
final class Artwork {
    static final String ONLINE="onlineAlbumArt";
    // An explicit choice, including a previous opt-out, always wins on upgrade.
    static boolean onlineEnabled(SharedPreferences prefs){return prefs.getBoolean(ONLINE,true);}
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final int WORKERS=2, MAX_BYTES=6*1024*1024;
    private static final ExecutorService pool=Executors.newFixedThreadPool(WORKERS);
    // A throttled online search must never hold up a speaker thumbnail or a local query.
    private static final ExecutorService local=Executors.newSingleThreadExecutor();
    private static final ExecutorService online=Executors.newSingleThreadExecutor();
    private static final ExecutorService chart=Executors.newSingleThreadExecutor();
    private static final Map<ImageView,Album> albums=new WeakHashMap<>();
    // All subscribers and job scheduling live on the UI thread. Only the actual
    // network and sampled decode run on the worker threads.
    private static final Map<ImageView,Request> tickets=new WeakHashMap<>();
    private static final Map<String,Job> jobs=new HashMap<>();
    private static final ArrayDeque<Job> waiting=new ArrayDeque<>();
    private static int active;
    private static final LruCache<String,Long> failures=new LruCache<>(128);
    private static final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(12*1024*1024) {
        @Override protected int sizeOf(String key,Bitmap b) { return b.getAllocationByteCount(); }
    };

    static void load(ImageView view,String url) { load(view,url,null,0); }

    private static final class Album {
        final String url,artist,title,uri;
        final int dp;
        PopularAlbums.Cover pick;
        boolean usingPick;
        Album(String url,String artist,String title,String uri,int dp){
            this.url=url;this.artist=artist;this.title=title;this.uri=uri;this.dp=dp;
        }
    }

    static void pick(ImageView view,MusicCatalog.Entry item,PopularAlbums.Cover ref){
        Album album=new Album(item.art,item.artist,item.title,"",0);
        album.pick=ref;
        albums.put(view,album);
        bind(view,item.art,null,0,album);
    }
    static Bitmap bundled(Context app,PopularAlbums.Cover cover){
        if(cover==null)return null;
        Bitmap hit=cache.get(cover.file());
        if(hit!=null)return hit;
        try(InputStream in=app.getAssets().open(cover.file())){
            Bitmap b=BitmapFactory.decodeStream(in);
            if(b!=null)cache.put(cover.file(),b);
            return b;
        }catch(IOException missing){return null;}
    }
    // Show chart art while Sonos responds, even if a stale speaker URL takes
    // several seconds to time out. Never replace a real cover that arrived first.
    private static void preview(ImageView v,Album album){
        Context app=v.getContext().getApplicationContext();
        WeakReference<ImageView> ref=new WeakReference<>(v);
        local.execute(()->{
            Bitmap art=bundled(app,album.pick);
            if(art!=null)main.post(()->{
                ImageView view=ref.get();
                if(view!=null && albums.get(view)==album && view.getDrawable()==null){
                    album.usingPick=true;
                    view.setImageBitmap(art);
                }
            });
        });
    }

    static void music(ImageView view,MusicCatalog.Entry item,int dp) {
        if("album".equals(item.kind))music(view,item.art,item.artist,item.title,"",dp);
        else if("track".equals(item.kind) && MusicHistory.library(item.uri))
            music(view,item.art,item.artist,item.album,item.uri,dp);
        else load(view,item.art,null,dp);
    }

    static void queue(ImageView view,Sonos.Item item,int dp) {
        if(MusicHistory.library(item.uri))music(view,item.art,"","",item.uri,dp);
        else load(view,item.art,null,dp);
    }

    static void music(ImageView view,String url,String artist,String title,String uri,int dp){
        Album album=new Album(url,artist,title,uri,dp);
        albums.put(view,album);
        bind(view,url,null,dp,album);
    }

    // Retry blanks when the index catches up. A setting change also drops online images.
    static void refresh(MainActivity activity,boolean all) {
        for(ImageView v:new ArrayList<>(albums.keySet())){
            Album album=albums.get(v);
            if(album!=null && v.getContext()==activity && (all || ((v.getDrawable()==null || album.usingPick) && !tickets.containsKey(v))))
                bind(v,album.url,null,album.dp,album);
        }
    }

    // Missing images from this outage should not have to wait out the
    // negative cache. Keep working covers and other libraries untouched.
    static void reconnected(MainActivity activity,PlexConfig config) {
        String prefix=PlexConfig.ART+config.key+"/";
        for(String url:failures.snapshot().keySet())if(url.startsWith(prefix))failures.remove(url);
        refresh(activity,false);
    }

    /** A failed or missing episode cover can use its show's artwork instead. */
    static void load(ImageView view,String url,String fallbackUrl,int sizeDp) {
        albums.remove(view);
        bind(view,url,fallbackUrl,sizeDp,null);
    }
    // A successfully decoded tracking pixel or transparent placeholder is not a cover.
    private static boolean blankPick(Album album,Bitmap bitmap){
        if(album==null || album.pick==null || bitmap==null)return false;
        return blank(bitmap);
    }
    static boolean blank(Bitmap bitmap){
        if(Math.min(bitmap.getWidth(),bitmap.getHeight())<=2)return true;
        if(!bitmap.hasAlpha())return false;
        for(int y=1;y<10;y++)for(int x=1;x<10;x++)
            if((bitmap.getPixel(bitmap.getWidth()*x/10,bitmap.getHeight()*y/10)>>>24)>0)return false;
        return true;
    }
    private static void bind(ImageView view,String url,String fallbackUrl,int sizeDp,Album album) {
        Request previous=tickets.remove(view);
        if (previous!=null) previous.cancel(view);
        String first=clean(url), other=clean(fallbackUrl);
        if (first.isEmpty()) first=other;
        if (first.equals(other)) other="";
        Bitmap cached=first.isEmpty()?null:cache.get(first);
        if(album!=null)album.usingPick=false;
        if (cached!=null && !blankPick(album,cached)) { view.setImageBitmap(cached); return; }
        view.setImageDrawable(null);
        if(album!=null && album.pick!=null)preview(view,album);
        if (first.isEmpty() && album==null) return;
        Request r=new Request(view,first,other,sizeDp,album);
        tickets.put(view,r);
        view.addOnAttachStateChangeListener(r);
        if (view.isAttachedToWindow()) {
            r.onViewAttachedToWindow(view);
            view.invalidate();
        }
    }

    private static String clean(String url) {
        return url==null || url.length()>16384 ? "" : url.trim();
    }

    // A media session has no visible View, but should share image requests,
    // validation and the memory cache with the library and podcast screens.
    static void forMedia(String url,PlexConfig config,Consumer<Bitmap> done){
        Bitmap hit=cache.get(url);
        if(hit!=null){done.accept(hit);return;}
        Long retry=failures.get(url);
        if(retry!=null && retry>SystemClock.elapsedRealtime()){done.accept(null);return;}
        Job job=jobs.get(url);
        if(job==null){
            job=new Job(url,config);
            jobs.put(url,job);
            waiting.addFirst(job);
        }
        job.size=Math.max(job.size,256);
        job.media.add(done);
        drain();
    }

    static Bitmap cachedAlbum(String artist,String title){
        return cache.get("album\n"+artist+"\n"+title);
    }

    // The screens use scrollable layouts, including rows well below the fold.
    // Subscribe only after layout and only while the row intersects the screen.
    private static final class Request implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener {
        final WeakReference<ImageView> target;
        final int pixels;
        final Rect bounds=new Rect();
        final Album album;
        PopularAlbums.Cover reference;
        Bitmap packaged;
        final ArrayDeque<String> alternatives=new ArrayDeque<>();
        String url,artist,title;
        Job job;
        boolean watching,resolving,checkedIndex;
        volatile boolean wanted;
        Request(ImageView view,String url,String fallback,int dp,Album album) {
            target=new WeakReference<>(view);
            this.url=url;
            this.album=album;
            if(!fallback.isEmpty())alternatives.add(fallback);
            pixels=Math.round(dp*view.getResources().getDisplayMetrics().density);
        }
        @Override public void onViewAttachedToWindow(View v) {
            if (!watching && job==null) {
                watching=true;
                v.getViewTreeObserver().addOnPreDrawListener(this);
            }
        }
        void unwatch(View v) {
            if (!watching) return;
            watching=false;
            ViewTreeObserver tree=v.getViewTreeObserver();
            if (tree.isAlive()) tree.removeOnPreDrawListener(this);
        }
        @Override public void onViewDetachedFromWindow(View v) {
            wanted=false;
            unwatch(v);
            if (job!=null) { job.requests.remove(this); job=null; }
        }
        void cancel(ImageView v) {
            onViewDetachedFromWindow(v);
            v.removeOnAttachStateChangeListener(this);
            tickets.remove(v);
        }
        boolean visible(ImageView v) {
            return v.isAttachedToWindow() && v.getWindowVisibility()==View.VISIBLE &&
                    v.isShown() && v.getGlobalVisibleRect(bounds) && !bounds.isEmpty();
        }
        @Override public boolean onPreDraw() {
            ImageView v=target.get();
            wanted=v!=null && watching && visible(v);
            if (wanted && !resolving) {
                unwatch(v);
                fetch(v);
            }
            return true;
        }
        void fetch(ImageView v) {
            if(url.isEmpty()){finish(v,null);return;}
            Bitmap found=cache.get(url);
            if (found!=null) { finish(v,found); return; }
            Long retry=failures.get(url);
            if (retry!=null && retry>SystemClock.elapsedRealtime()) { finish(v,null); return; }
            job=jobs.get(url);
            if (job==null) {
                job=new Job(url,v.getContext() instanceof MainActivity?((MainActivity)v.getContext()).activePlex():null);
                jobs.put(url,job);
                waiting.add(job);
            }
            int size=pixels>0?pixels:Math.max(v.getWidth(),v.getHeight());
            job.size=Math.max(job.size,Math.min(850,size));
            job.requests.add(this);
            drain();
        }
        void finish(ImageView v,Bitmap b) {
            job=null;
            if (v==null || tickets.get(v)!=this) return;
            if(blankPick(album,b))b=null;
            if(b==null){
                if(!alternatives.isEmpty()){
                    url=alternatives.remove();
                    resume(v);return;
                }
                if(album!=null && v.getContext() instanceof MainActivity){
                    MainActivity a=(MainActivity)v.getContext();
                    if(!checkedIndex){lookup(a.getApplicationContext(),a.musicIndex());return;}
                    if(packaged!=null){
                        cancel(v);
                        album.usingPick=true;
                        v.setImageBitmap(packaged);
                        return;
                    }
                    if(!artist.isEmpty() && !title.isEmpty() && onlineEnabled(a.house.prefs)){
                        if(visible(v))search(v,a.house.prefs);
                        else resume(v);
                        return;
                    }
                }
            }
            cancel(v);
            if (b!=null) {
                if(album!=null)album.usingPick=false;
                v.setImageBitmap(b);
            }
        }
        void resume(ImageView v){
            if(visible(v))fetch(v);
            else if(v.isAttachedToWindow())onViewAttachedToWindow(v);
        }
        // Resolve a queue URI inside the local database. Never send it to a search provider.
        void lookup(Context app,LibraryIndex index){
            resolving=true;
            local.execute(()->{
                MusicCatalog.Entry song=index==null?null:index.trackFor(album.uri);
                List<String> options=index==null?Collections.emptyList():
                        index.artFor(album.artist,album.title,song);
                String credit=song==null?album.artist:Sonos.first(song.artist,album.artist);
                String release=song==null?album.title:Sonos.first(song.album,album.title);
                PopularAlbums.Cover match=null;
                try {
                    if(!credit.isEmpty() && !release.isEmpty())
                        match=PopularAlbums.read(app).cover(release,credit);
                }catch(IOException ignored){ /* The general cover search is independent of the chart. */ }
                PopularAlbums.Cover candidateCover=match;
                Bitmap localCover=bundled(app,candidateCover);
                main.post(()->{
                    ImageView view=target.get();
                    if(view==null || tickets.get(view)!=this)return;
                    checkedIndex=true;resolving=false;
                    artist=credit;title=release;reference=candidateCover;packaged=localCover;
                    for(String option:options){
                        String candidate=clean(option);
                        if(!candidate.isEmpty() && !candidate.equals(url))alternatives.add(candidate);
                    }
                    url="";
                    unwatch(view);
                    finish(view,null);
                });
            });
        }
        void search(ImageView v,SharedPreferences prefs){
            PopularAlbums.Cover cover=reference;
            String key=cover!=null?cover.thumbnail:"album\n"+artist+"\n"+title;
            Bitmap hit=cache.get(key);
            if(hit!=null){finish(v,hit);return;}
            Context app=v.getContext().getApplicationContext();
            resolving=true;wanted=true;
            onViewAttachedToWindow(v); // Keep tracking visibility while queued for the online service.
            (cover==null?online:chart).execute(()->{
                java.util.function.BooleanSupplier allowed=()->wanted && onlineEnabled(prefs);
                Bitmap result=cover==null?CoverLookup.find(app,artist,title,allowed):
                        CoverLookup.thumbnail(app,cover,allowed);
                main.post(()->{
                    ImageView view=target.get();
                    if(view==null || tickets.get(view)!=this)return;
                    resolving=false;
                    if(!wanted || !visible(view))return; // Pre-draw will resume if this row reappears.
                    if(result==null && cover!=null && onlineEnabled(prefs)){
                        reference=null;
                        search(view,prefs);
                        return;
                    }
                    cancel(view);
                    if(result!=null && onlineEnabled(prefs)){
                        cache.put(key,result);
                        view.setImageBitmap(result);
                    }
                });
            });
        }
    }

    private static void drain() {
        while (active<WORKERS && !waiting.isEmpty()) {
            Job job=waiting.remove();
            // A fling may have carried the row past the viewport while queued.
            Iterator<Request> it=job.requests.iterator();
            while (it.hasNext()) {
                Request r=it.next();
                ImageView v=r.target.get();
                if (v==null || !r.visible(v)) {
                    it.remove();
                    r.job=null;
                    if (v!=null && v.isAttachedToWindow()) r.onViewAttachedToWindow(v);
                }
            }
            if (job.requests.isEmpty() && job.media.isEmpty()) jobs.remove(job.url);
            else { active++; pool.execute(job); }
        }
    }

    private static final class Job implements Runnable {
        final String url;
        final List<Request> requests=new ArrayList<>();
        final List<Consumer<Bitmap>> media=new ArrayList<>();
        volatile int size=128;
        final PlexConfig config;
        Job(String url,PlexConfig config) { this.url=url; this.config=config; }
        @Override public void run() {
            Bitmap b=null;
            try { b=read(this); }
            catch (Exception ignored) { /* Use the fallback or the existing icon. */ }
            Bitmap result=b;
            main.post(()->{
                active--;
                jobs.remove(url);
                if (result!=null) { cache.put(url,result); failures.remove(url); }
                else failures.put(url,SystemClock.elapsedRealtime()+60000L);
                for (Request r:new ArrayList<>(requests)) r.finish(r.target.get(),result);
                for(Consumer<Bitmap> subscriber:media)subscriber.accept(result);
                drain();
            });
        }
    }

    // Decode from the backing array to avoid making a second large byte copy.
    private static final class Bytes extends ByteArrayOutputStream {
        Bytes(int capacity) { super(capacity); }
        Bitmap decode(int target) {
            BitmapFactory.Options opt=new BitmapFactory.Options();
            opt.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(buf,0,count,opt);
            int edge=Math.max(opt.outWidth,opt.outHeight);
            if (Math.min(opt.outWidth,opt.outHeight)<=0 || edge>20000) return null;
            opt.inJustDecodeBounds=false;
            int step=1;
            while (edge/step>850 || edge/(step*2)>=target) step*=2;
            opt.inSampleSize=step;
            return BitmapFactory.decodeByteArray(buf,0,count,opt);
        }
    }

    private static Bitmap read(Job job) throws IOException {
        if(job.url.startsWith(PlexConfig.ART)){
            if(job.config==null)return null;
            byte[] data=job.config.image(job.url);
            Bytes bytes=new Bytes(data.length);
            bytes.write(data);
            return bytes.decode(job.size);
        }
        URL url=new URL(job.url);
        for (int redirects=0;redirects<5;redirects++) {
            String host=url.getHost();
            if (url.getUserInfo()!=null || host.isEmpty() ||
                    !("https".equals(url.getProtocol()) || "http".equals(url.getProtocol()))) return null;
            boolean speaker=Sonos.privateIp(host) && url.getPort()==1400;
            if (!speaker) {
                if (url.getPort()!=-1 && url.getPort()!=url.getDefaultPort()) return null;
                for (InetAddress ip : InetAddress.getAllByName(host))
                    if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isSiteLocalAddress()
                            || ip.isMulticastAddress() || ip.isLinkLocalAddress() ||
                            ip instanceof Inet6Address && (ip.getAddress()[0]&0xfe)==0xfc) return null;
            } else if (redirects>0 || !url.getPath().startsWith("/getaa") && !url.getPath().startsWith("/img/")) return null;
            HttpURLConnection h=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);
            h.setConnectTimeout(4500); h.setReadTimeout(6500);
            h.setInstanceFollowRedirects(false); h.setUseCaches(false);
            h.setRequestProperty("User-Agent","SoYes/3.1.0 (Android podcast and Sonos player)");
            h.setRequestProperty("Accept","image/*");
            try {
                int response=h.getResponseCode();
                if (response>=300 && response<400 && h.getHeaderField("Location")!=null) {
                    url=new URL(url,h.getHeaderField("Location")); continue;
                }
                long length=h.getContentLengthLong();
                if (response!=200 || length>MAX_BYTES) return null;
                try (InputStream input=h.getInputStream()) {
                    Bytes bytes=new Bytes(length>0?(int)length:16384);
                    byte[] chunk=new byte[16384];
                    for(int n;(n=input.read(chunk))!=-1;){
                        if(bytes.size()+n>MAX_BYTES) return null;
                        bytes.write(chunk,0,n);
                    }
                    return bytes.decode(job.size);
                }
            } finally { h.disconnect(); }
        }
        return null;
    }
}
