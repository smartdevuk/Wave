package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Room;

/**
 * Only remote library tracks use this foreground service. Plex grants and part
 * paths stay here on the phone. Sonos gets ordinary seekable HTTP audio items.
 */
public final class PlexMusicService extends Service {
    private static final String CHANNEL="wave-remote-music",STOP="wave.plex.stop";
    private static final int ID=68;
    private static final Object START=new Object();
    private static volatile PlexMusicService active;
    private volatile Session session;
    private final Handler main=new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private long started;

    static final class Session implements Closeable {
        final PlexConfig config;
        final String phone;
        final PlexRelay relay;
        final PlexBuffer buffer;
        private final Map<String,Entry> songs=new ConcurrentHashMap<>();
        private final Map<String,String> following=new ConcurrentHashMap<>();
        private volatile String current="",tail="";
        private volatile boolean closed;

        Session(PlexConfig config,String phone,File dir)throws IOException{
            this.config=config;this.phone=phone;
            PlexCatalog catalog=new PlexCatalog(config);
            buffer=new PlexBuffer(dir,(id,sink)->{
                try{catalog.stream(id,sink);}
                catch(PlexHttp.ReplyError invalid){throw new PlexBuffer.Permanent(invalid.getMessage());}
                catch(IOException offline){
                    if(config.needsSignIn())throw new PlexBuffer.Permanent(config.detail());
                    throw offline;
                }
            });
            try{relay=PlexRelay.streaming(phone,this::serve);}
            catch(IOException|RuntimeException bad){buffer.close();throw bad;}
        }

        // Resolve only registered queue items. No upstream URL comes from the speaker.
        private PlexRelay.Reader serve(String id)throws IOException{
            Entry song=songs.get(id);
            if(song==null)throw new IOException("Music unavailable.");
            PlexRelay.Reader reader=buffer.open(id,song.duration);
            current=id;
            warm();
            return reader;
        }
        void warm(){
            String first=following.get(current);
            buffer.prefetch(first==null?Collections.emptyList():Arrays.asList(first,following.get(first)));
        }
        Entry original(String url){return songs.get(relay.identify(url));}

        List<Entry> prepare(Room room,List<Entry> tracks,boolean append)throws IOException{
            if(closed || tracks.isEmpty())throw new IOException("Choose some music first.");
            String key="wave-plex:"+config.key+"/";
            for(Entry e:tracks)if(!PlexCatalog.remoteUri(e.uri) || !e.uri.startsWith(key))
                throw new IOException("This track belongs to a different music library.");
            // Prime the opening audio before changing the speaker source.
            // Unknown-length songs need the whole file for Sonos byte ranges.
            String first=tracks.get(0).uri;
            if(!append)buffer.prepare(first,tracks.get(0).duration);
            List<Entry> result=new ArrayList<>(tracks.size());
            String last=append?tail:"";
            for(Entry e:tracks){
                if(closed || Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                String ext=e.uri.substring(e.uri.lastIndexOf('.')+1);
                String url=relay.add(e.uri,ext,room.ip);
                songs.put(e.uri,e);
                if(!last.isEmpty() && !last.equals(e.uri))following.put(last,e.uri);
                last=e.uri;
                String metadata=MusicHistory.metadata("1",e.title,e.artist,e.album,url)
                        .replace("protocolInfo='x-file-cifs:*:*:*'","protocolInfo='http-get:*:"+PlexRelay.mime(ext)+":*'");
                result.add(new Entry("1",e.title,e.artist,e.album,"",url,"track",false,e.duration,e.track,metadata,e.genre,e.year));
            }
            tail=last;following.remove(last);
            if(!append)current=first;
            if(current.isEmpty())buffer.prefetch(Collections.singletonList(first));
            else warm();
            return result;
        }
        @Override public void close(){
            closed=true;config.stop();relay.close();buffer.close();songs.clear();following.clear();
        }
    }

    static Entry original(String relayUrl){
        PlexMusicService service=active;
        Session s=service==null?null:service.session;
        return s==null?null:s.original(relayUrl);
    }
    static File cached(String relayUrl){
        PlexMusicService service=active;
        Session s=service==null?null:service.session;
        return s==null?null:s.buffer.cached(s.relay.identify(relayUrl));
    }
    static File awaitCached(String relayUrl,long timeoutMillis)throws IOException{
        PlexMusicService service=active;
        Session s=service==null?null:service.session;
        return s==null?null:s.buffer.awaitCached(s.relay.identify(relayUrl),timeoutMillis);
    }

    // Called from the music worker, never the UI or the Sonos command queue.
    static List<Entry> prepare(Context c,PlexConfig library,Room room,List<Entry> order,boolean append)throws IOException{
        if(library==null || !library.remote)throw new IOException("Open the matching Plex library first.");
        String phone=House.local(c);
        if(phone.isEmpty())throw new IOException("Connect to the Wi-Fi used by your Sonos speakers.");
        PlexMusicService ready;
        synchronized(START){
            if(active==null){
                try{c.startForegroundService(new Intent(c,PlexMusicService.class));}
                catch(RuntimeException denied){throw new IOException("Keep SoYes open while starting remote music.");}
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
                while(active==null){
                    long remaining=deadline-System.nanoTime();
                    if(remaining<=0)throw new IOException("Android couldn’t start the music relay.");
                    try{TimeUnit.NANOSECONDS.timedWait(START,remaining);}
                    catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new InterruptedIOException();}
                }
            }
            ready=active;
        }
        Session s=ready.open(library.key,phone);
        List<Entry> items=s.prepare(room,order,append);
        if(active!=ready || s!=ready.session || !phone.equals(House.local(c)))
            throw new IOException("The connection changed. Choose the music again.");
        return items;
    }

    private synchronized Session open(String key,String phone)throws IOException{
        if(active!=this)throw new IOException("Music relay stopped.");
        if(session!=null && session.config.key.equals(key) && phone.equals(session.phone))return session;
        SharedPreferences prefs=getSharedPreferences("wave",MODE_PRIVATE);
        PlexConfig library=PlexConfig.enabled(prefs)?PlexConfig.saved(prefs):null;
        if(library==null || !library.remote || !library.key.equals(key))throw new IOException("Music library changed.");
        if(session!=null){session.close();session=null;}
        File parent=new File(getCacheDir(),"remote-music");
        clearOld(parent);
        session=new Session(library,phone,new File(parent,UUID.randomUUID().toString()));
        return session;
    }
    // Also clear abandoned buffers after Android terminated an earlier process.
    private static void clearOld(File parent){
        File[] children=parent.listFiles();
        if(children!=null)for(File dir:children){
            if(!dir.getName().matches("[a-f0-9-]{36}"))continue;
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)f.delete();
            dir.delete();
        }
    }
    static void end(Context c){
        PlexMusicService live=active;
        if(live!=null)live.finish();
    }
    private final Runnable monitor=new Runnable(){
        @Override public void run(){
            if(active!=PlexMusicService.this)return;
            Session s=session;
            if(s==null?SystemClock.elapsedRealtime()-started>90000:s.relay.idleMillis()>TimeUnit.MINUTES.toMillis(s.songs.isEmpty()?2:35)){
                finish();return;
            }
            // Keep trying to fill only the look-ahead window during a reboot.
            if(s!=null && s.relay.idleMillis()<TimeUnit.MINUTES.toMillis(10))s.warm();
            if(cpu!=null && !cpu.isHeld())cpu.acquire(TimeUnit.MINUTES.toMillis(40));
            main.postDelayed(this,30000);
        }
    };

    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        NotificationChannel channel=new NotificationChannel(CHANNEL,"Remote Plex music",NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null || STOP.equals(intent.getAction())){finish();return START_NOT_STICKY;}
        if(active==this)return START_NOT_STICKY;
        int options=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open=PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class)
                .putExtra("music",true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),options);
        PendingIntent stop=PendingIntent.getService(this,ID,new Intent(this,PlexMusicService.class).setAction(STOP),options);
        Notification n=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_wave)
                .setContentTitle("Remote Plex music").setContentText("Keep this phone on the same Wi-Fi as Sonos")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).addAction(android.R.drawable.ic_menu_close_clear_cancel,"End relay",stop).build();
        try{
            startForeground(ID,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            cpu=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SoYes:RemoteMusic");
            cpu.setReferenceCounted(false);
            WifiManager manager=getApplicationContext().getSystemService(WifiManager.class);
            if(manager!=null){wifi=manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"SoYes:Music");wifi.acquire();}
        }catch(RuntimeException unavailable){finish();return START_NOT_STICKY;}
        started=SystemClock.elapsedRealtime();
        synchronized(START){active=this;START.notifyAll();}
        main.post(monitor);
        return START_NOT_STICKY;
    }
    private synchronized void release(){
        synchronized(START){if(active==this)active=null;}
        main.removeCallbacks(monitor);
        if(session!=null){session.close();session=null;}
        if(cpu!=null && cpu.isHeld())cpu.release();
        if(wifi!=null && wifi.isHeld())wifi.release();
    }
    private void finish(){release();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    @Override public void onDestroy(){release();super.onDestroy();}
}
