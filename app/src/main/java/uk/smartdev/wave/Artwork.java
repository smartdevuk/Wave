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

/** Speaker and podcast images live in memory. Optional album lookups have a separate cache. */
final class Artwork {
    static final String ONLINE="onlineAlbumArt";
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
        Album(String url,String artist,String title,String uri,int dp){
            this.url=url;this.artist=artist;this.title=title;this.uri=uri;this.dp=dp;
        }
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
            if(album!=null && v.getContext()==activity && (all || (v.getDrawable()==null && !tickets.containsKey(v))))
                bind(v,album.url,null,album.dp,album);
        }
    }

    /** A failed or missing episode cover can use its show's artwork instead. */
    static void load(ImageView view,String url,String fallbackUrl,int sizeDp) {
        albums.remove(view);
        bind(view,url,fallbackUrl,sizeDp,null);
    }
    private static void bind(ImageView view,String url,String fallbackUrl,int sizeDp,Album album) {
        Request previous=tickets.remove(view);
        if (previous!=null) previous.cancel(view);
        String first=clean(url), other=clean(fallbackUrl);
        if (first.isEmpty()) first=other;
        if (first.equals(other)) other="";
        Bitmap cached=first.isEmpty()?null:cache.get(first);
        if (cached!=null) { view.setImageBitmap(cached); return; }
        view.setImageDrawable(null);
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

    // The screens use scrollable layouts, including rows well below the fold.
    // Subscribe only after layout and only while the row intersects the screen.
    private static final class Request implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener {
        final WeakReference<ImageView> target;
        final int pixels;
        final Rect bounds=new Rect();
        final Album album;
        PopularAlbums.Cover reference;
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
                job=new Job(url);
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
            if(b==null){
                if(!alternatives.isEmpty()){
                    url=alternatives.remove();
                    resume(v);return;
                }
                if(album!=null && v.getContext() instanceof MainActivity){
                    MainActivity a=(MainActivity)v.getContext();
                    if(!checkedIndex){lookup(a.getApplicationContext(),a.musicIndex());return;}
                    if(!artist.isEmpty() && !title.isEmpty() && a.house.prefs.getBoolean(ONLINE,false)){
                        if(visible(v))search(v,a.house.prefs);
                        else resume(v);
                        return;
                    }
                }
            }
            cancel(v);
            if (b!=null) v.setImageBitmap(b);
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
                main.post(()->{
                    ImageView view=target.get();
                    if(view==null || tickets.get(view)!=this)return;
                    checkedIndex=true;resolving=false;
                    artist=credit;title=release;reference=candidateCover;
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
                java.util.function.BooleanSupplier allowed=()->wanted && prefs.getBoolean(ONLINE,false);
                Bitmap result=cover==null?CoverLookup.find(app,artist,title,allowed):
                        CoverLookup.thumbnail(app,cover,allowed);
                main.post(()->{
                    ImageView view=target.get();
                    if(view==null || tickets.get(view)!=this)return;
                    resolving=false;
                    if(!wanted || !visible(view))return; // Pre-draw will resume if this row reappears.
                    if(result==null && cover!=null && prefs.getBoolean(ONLINE,false)){
                        reference=null;
                        search(view,prefs);
                        return;
                    }
                    cancel(view);
                    if(result!=null && prefs.getBoolean(ONLINE,false)){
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
            if (job.requests.isEmpty()) jobs.remove(job.url);
            else { active++; pool.execute(job); }
        }
    }

    private static final class Job implements Runnable {
        final String url;
        final List<Request> requests=new ArrayList<>();
        volatile int size=128;
        Job(String url) { this.url=url; }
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
            h.setRequestProperty("User-Agent","Wave/2.5 (Android podcast and Sonos player)");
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
