package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.*;
import android.widget.Toast;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Now;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.MusicControls.*;

/** One controller for playback initiated in SoYes. Releasing it leaves Sonos playing. */
public final class MusicWatch extends Service {
    static final int ID=67;
    static final String CHANNEL="wave-sonos-player";
    private static final String BEGIN="music.watch";
    private static volatile int latest=(int)SystemClock.elapsedRealtime();
    private static volatile MusicWatch live;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile Session session;

    static void start(Context c,Room r){start(c,r,"");}
    static void start(Context c,Room r,String source){
        if(r==null || !r.id.equals(r.coordinator) || !Sonos.privateIp(r.ip) || tv(source))return;
        // Keep private favourite URLs out of intents and media metadata.
        String key=source.isEmpty() || source.startsWith("x-rincon-queue:")?"":PodcastStore.digest(source);
        Intent request=new Intent(c,MusicWatch.class).setAction(BEGIN).putExtra("token",++latest)
                .putExtra("id",r.id).putExtra("ip",r.ip).putExtra("room",r.name).putExtra("source",key);
        try{c.startForegroundService(request);}
        catch(RuntimeException denied){
            end(c);
            Toast.makeText(c,"Music is playing. Open SoYes for room controls.",Toast.LENGTH_SHORT).show();
        }
    }
    static void end(Context context){
        ++latest;
        if(live!=null)live.finishSession();
        else try{context.stopService(new Intent(context,MusicWatch.class));}
        catch(RuntimeException ignored){}
    }
    static void endRoom(Room room){
        MusicWatch watch=live;
        Session current=watch==null?null:watch.session;
        if(current!=null && current.active() && current.room.id.equals(room.id))watch.finishSession();
    }
    static boolean refresh(Room room){
        MusicWatch watch=live;
        Session current=watch==null?null:watch.session;
        if(current==null || !current.active() || room==null || !current.room.id.equals(room.id) ||
                !current.room.ip.equals(room.ip))return false;
        current.again(100);return true;
    }
    static boolean fromPlayer(Intent intent){
        MusicWatch watch=live;
        Session s=watch==null?null:watch.session;
        return s!=null && s.active() && intent.getBooleanExtra("sonos",false)
                && intent.getIntExtra("token",-1)==s.token && s.room.id.equals(intent.getStringExtra("room"));
    }
    private static boolean tv(String source){
        return source.startsWith("x-sonos-htastream:") || source.startsWith("x-rincon-stream:");
    }
    @Override public IBinder onBind(Intent request){return null;}
    @Override public void onCreate(){
        super.onCreate();
        NotificationChannel channel=new NotificationChannel(CHANNEL,"Sonos player",NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        int token=intent==null?-1:intent.getIntExtra("token",-1);
        if(intent==null || token!=latest){
            if(session==null)stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if(!BEGIN.equals(intent.getAction())){
            Session s=session;
            if(s!=null && s.token==token){
                if(HIDE.equals(intent.getAction()))finishSession();
                else s.command(intent.getAction(),-1);
            }else if(s==null)stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        String id=intent.getStringExtra("id"),ip=intent.getStringExtra("ip");
        if(id==null || !Sonos.privateIp(ip)){finishSession();return START_NOT_STICKY;}
        Room room=new Room(id,intent.getStringExtra("room"),ip,id);
        Session old=session;
        if(old!=null)old.controls.close();
        main.removeCallbacksAndMessages(null);
        Session next=new Session(token,room,intent.getStringExtra("source"));
        if(old!=null && old.history==next.history && old.room.id.equals(id))next.counter=old.counter;
        live=this; session=next;
        try{
            startForeground(ID,next.controls.notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            next.again(250);
        }catch(RuntimeException denied){finishSession();}
        return START_NOT_STICKY;
    }
    private void release(){
        Session old=session;session=null;
        if(live==this)live=null;
        if(old!=null)old.controls.close();
        main.removeCallbacksAndMessages(null);
        stopForeground(STOP_FOREGROUND_REMOVE);
    }
    private void finishSession(){release();stopSelf();}
    @Override public void onDestroy(){
        release();worker.shutdownNow();super.onDestroy();
    }

    private final class Session implements Runnable {
        final int token;
        final Room room;
        final String source,queue;
        final MusicControls controls;
        final MusicHistory history=MusicHistory.get(MusicWatch.this);
        final long started=SystemClock.elapsedRealtime();
        MusicHistory.Counter counter=new MusicHistory.Counter();
        long lastResponse=started,lastAdvance=started,lastVolume=-20000;
        int lastPosition=-1;
        String lastTrack="",matched="";
        boolean polling,immediate,writing;
        int pending;
        Now shown;
        String shownTrack="";

        Session(int token,Room room,String source){
            this.token=token;this.room=room;this.source=source==null?"":source;
            queue="x-rincon-queue:"+room.id+"#0";
            controls=new MusicControls(MusicWatch.this,room,token,this::command);
        }
        boolean active(){return session==this && latest==token;}
        void again(long delay){
            if(!active())return;
            main.removeCallbacks(this);
            if(polling){immediate=true;return;}
            main.postDelayed(this,delay);
        }
        @Override public void run(){
            if(!active() || polling)return;
            polling=true;
            worker.execute(()->{
                if(!active())return;
                long delay;
                try{delay=poll();}
                catch(IOException | RuntimeException problem){
                    counter.sample(null,0);
                    delay=SystemClock.elapsedRealtime()-lastResponse>=90000?-1:9000;
                }
                long wait=delay;
                main.post(()->{
                    if(!active())return;
                    polling=false;
                    if(wait<0)finishSession();
                    else{again(immediate?100:wait);immediate=false;}
                });
            });
        }

        // All network commands are serialised with polling. A previous card,
        // an old group coordinator or a TV takeover must never receive a write.
        private boolean owns(String uri){
            if(!active())return false;
            if(!matched.isEmpty() && matched.equals(PodcastStore.digest(uri)))return true;
            main.post(()->{if(active())finishSession();});
            return false;
        }
        private boolean checkSource()throws IOException{
            return active() && !House.local(MusicWatch.this).isEmpty() && owns(Sonos.currentUri(room.ip));
        }
        void command(String action,long millis){
            if(!active() || shown==null || action==null)return;
            if(UP.equals(action) || DOWN.equals(action)){
                AudioManager audio=getSystemService(AudioManager.class);
                if(audio!=null && audio.getMode()!=AudioManager.MODE_NORMAL)return;
                pending=Math.max(-10,Math.min(10,pending+(UP.equals(action)?2:-2)));
                if(!writing)volume();
                return;
            }
            if((NEXT.equals(action) || PREV.equals(action)) && !controls.canSkip())return;
            if(SEEK.equals(action) && (!controls.canSeek() || millis<0))return;
            int seconds=(int)Math.max(0,Math.min(millis/1000L,shown.duration-1L));
            String track=shownTrack;
            boolean station=radio(shown);
            worker.execute(()->{
                if(!active())return;
                try{
                    String ip=room.ip;
                    if(SEEK.equals(action)){
                        if(House.local(MusicWatch.this).isEmpty())return;
                        Now current=Sonos.now(ip);
                        if(!owns(current.uri) || !current.trackUri.equals(track))return;
                        Sonos.seek(ip,seconds);
                    }else{
                        if(!checkSource())return;
                        switch(action){
                            case PLAY:Sonos.resume(ip);break;
                            case PAUSE:if(station)Sonos.stop(ip);else Sonos.pause(ip);break;
                            case PREV:Sonos.previous(ip);break;
                            case NEXT:Sonos.next(ip);break;
                            case STOP:Sonos.stop(ip);break;
                            default:return;
                        }
                    }
                    main.post(()->{
                        if(!active())return;
                        if(STOP.equals(action))finishSession();else again(120);
                    });
                }catch(IOException | RuntimeException problem){
                    main.post(()->{if(active()){feedback("Couldn’t change playback in "+room.name);again(400);}});
                }
            });
        }
        void feedback(String message){Toast.makeText(MusicWatch.this,message,Toast.LENGTH_SHORT).show();}
        void volume(){
            int delta=pending;pending=0;
            if(!active() || delta==0)return;
            writing=true;
            worker.execute(()->{
                int level=-1;
                try{
                    if(checkSource()){
                        try{level=Sonos.adjustGroup(room.ip,delta);}
                        catch(IOException failure){
                            // A timeout might already have applied the volume.
                            String reason=failure.getMessage();
                            if(reason==null || !reason.contains("SetRelativeGroupVolume failed (HTTP 500"))throw failure;
                            int next=Math.max(0,Math.min(100,Sonos.groupVolume(room.ip)+delta));
                            if(checkSource()){Sonos.groupVolume(room.ip,next);level=next;}
                        }
                    }
                }catch(IOException | RuntimeException ignored){}
                int result=level;
                main.post(()->{
                    if(!active())return;
                    writing=false;
                    if(result<0){pending=0;feedback("Couldn’t adjust "+room.name);return;}
                    controls.level(result);
                    House house=House.get(MusicWatch.this);
                    if(room.id.equals(house.selected)){
                        house.levels.put(house.size(room.id)>1?House.GROUP:room.id,result);
                        house.postUpdate();
                    }
                    StreamControls.roomFeedback(MusicWatch.this,room,result);
                    if(pending!=0)volume();
                });
            });
        }
        private boolean radio(Now n){
            return n.uri.startsWith("x-rincon-mp3radio:") || n.uri.startsWith("x-sonosapi-stream:") ||
                    n.uri.startsWith("x-sonosapi-radio:");
        }
        private long poll()throws IOException{
            if(House.local(MusicWatch.this).isEmpty())throw new IOException();
            long revision=history.version();
            Now n=Sonos.now(room.ip);
            if(!active() || tv(n.uri) || tv(n.trackUri))return -1;
            long now=SystemClock.elapsedRealtime();
            lastResponse=now;
            String key=PodcastStore.digest(n.uri);
            boolean queued=queue.equalsIgnoreCase(n.uri);
            if(matched.isEmpty()){
                if(n.uri.isEmpty() || !(source.isEmpty()?queued:source.equals(key)))
                    return now-started<8000?1000:-1;
                matched=key;
            }else if(!matched.equals(key))return -1;
            boolean station=radio(n);
            boolean stopped="STOPPED".equals(n.state) || "NO_MEDIA_PRESENT".equals(n.state);
            if(stopped && !station){
                counter.sample(null,now);
                if(now-lastAdvance>=18000)return -1;
            }
            String track=n.trackUri;
            Entry remote=MusicHistory.original(track);
            if(remote!=null){
                n.trackUri=remote.uri;n.title=remote.title;n.artist=remote.artist;n.album=remote.album;n.art=remote.art;
                if(n.duration<=0)n.duration=remote.duration;
            }
            boolean playing="PLAYING".equals(n.state);
            if(playing && (n.position!=lastPosition || !n.trackUri.equals(lastTrack) || n.duration<=0)){
                lastAdvance=now;lastTrack=n.trackUri;lastPosition=n.position;
            }
            if(now-lastAdvance>=(playing?105000:1800000))return -1;
            int level=-1;
            if(now-lastVolume>12000){
                lastVolume=now;
                try{level=Sonos.groupVolume(room.ip);}catch(IOException ignored){}
            }
            int actual=level;
            main.post(()->{
                if(!active())return;
                shown=n;shownTrack=track;
                controls.show(n,queued,station,actual,now);
            });
            if(queued && history.enabled() && history.current()){
                if(counter.sample(n,now)){
                    Entry e=remote==null?metadata(n):remote;
                    if(e!=null && active())history.record(e,System.currentTimeMillis(),revision);
                }
            }else counter=new MusicHistory.Counter();
            if("TRANSITIONING".equals(n.state))return 900;
            if(stopped && !station)return 3000;
            if(!playing)return 8500;
            return Math.min(5000,counter.delay(n));
        }
        private Entry metadata(Now n){
            if(n.track>0){
                try{
                    MusicCatalog.Page page=MusicCatalog.browse(room.ip,"Q:0",n.track-1,1);
                    if(!page.items.isEmpty()){
                        Entry found=page.items.get(0);
                        if(found.uri.equals(n.trackUri) && !found.folder && !found.title.equals("Untitled"))return found;
                    }
                }catch(IOException ignored){}
            }
            if(n.title.isEmpty())return null;
            return new Entry(MusicHistory.trackId(n.trackUri),n.title,n.artist,n.album,
                    n.art,n.trackUri,"track",false,n.duration,0);
        }
    }
}
