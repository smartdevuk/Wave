package uk.smartdev.wave;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Now;
import uk.smartdev.wave.Sonos.Room;

/**
 * Observes a Sonos queue after a user starts library music in Wave. The
 * speaker owns playback. Stopping the observer never stops the music.
 */
public final class MusicWatch extends Service {
    private static final int ID=67;
    private static final String CHANNEL="wave-library-history", BEGIN="music.watch", END="music.unwatch";
    private static volatile int latest=(int)SystemClock.elapsedRealtime();

    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile Session session;

    static void start(Context c,Room r) {
        if (r==null || !r.id.equals(r.coordinator) || !Sonos.privateIp(r.ip)
                || !MusicHistory.get(c).enabled()) return;
        Intent request=new Intent(c,MusicWatch.class).setAction(BEGIN).putExtra("token",++latest)
                .putExtra("id",r.id).putExtra("ip",r.ip).putExtra("room",r.name);
        try { c.startForegroundService(request); }
        catch (RuntimeException denied) {
            end(c);
            Toast.makeText(c,"Music is playing. Android couldn’t start listening history.",Toast.LENGTH_SHORT).show();
        }
    }

    static void end(Context context) {
        ++latest;
        try {context.stopService(new Intent(context,MusicWatch.class));}
        catch (RuntimeException ignored) {}
    }

    @Override public IBinder onBind(Intent request) {return null;}

    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel channel=new NotificationChannel(CHANNEL,"Music listening history",NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent==null || !MusicHistory.get(this).enabled()) {
            finishSession();
            return START_NOT_STICKY;
        }
        int token=intent.getIntExtra("token",-1);
        if (token!=latest) {
            if (session==null) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (END.equals(intent.getAction())) {
            finishSession();
            return START_NOT_STICKY;
        }
        String id=intent.getStringExtra("id"),ip=intent.getStringExtra("ip");
        if (!BEGIN.equals(intent.getAction()) || id==null || !Sonos.privateIp(ip)) {
            finishSession();
            return START_NOT_STICKY;
        }
        Room room=new Room(id,intent.getStringExtra("room"),ip,id);
        Session old=session;
        Session next=new Session(token,room);
        if (old!=null && old.history==next.history && old.room.id.equals(room.id)) next.counter=old.counter;
        session=next;
        main.removeCallbacksAndMessages(null);
        try {
            startForeground(ID,notification(next),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            main.postDelayed(next,700);
        } catch (RuntimeException denied) {
            finishSession();
        }
        return START_NOT_STICKY;
    }

    private Notification notification(Session s) {
        int flags=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open=PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class)
                .putExtra("music",true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),flags);
        PendingIntent stop=PendingIntent.getService(this,s.token,new Intent(this,MusicWatch.class)
                .setAction(END).putExtra("token",s.token),flags);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_wave)
                .setContentTitle("Listening history · "+s.room.name)
                .setContentText("Counting music plays on this phone")
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop counting",stop).build();
    }

    private void finishSession() {
        session=null;
        main.removeCallbacksAndMessages(null);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        session=null;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    // An immutable subscription identifies the one coordinator under observation.
    // Its timing state is confined to a single worker thread.
    private final class Session implements Runnable {
        final int token;
        final Room room;
        final MusicHistory history=MusicHistory.get(MusicWatch.this);
        final long started=SystemClock.elapsedRealtime();
        MusicHistory.Counter counter=new MusicHistory.Counter();
        long lastResponse=started, lastAdvance=started;
        int lastPosition=-1;
        String lastTrack="";
        boolean seenQueue;

        Session(int token,Room room){this.token=token;this.room=room;}

        boolean active() {return session==this && latest==token && history.enabled();}

        @Override public void run() {
            if (!active())return;
            worker.execute(()->{
                if (!active())return;
                long delay;
                try {delay=poll();}
                catch (IOException | RuntimeException problem) {
                    // Never credit an unobserved interval after a lost connection.
                    counter.sample(null,0);
                    delay=SystemClock.elapsedRealtime()-lastResponse>=90000?-1:12000;
                }
                final long wait=delay;
                main.post(()->{
                    if (!active())return;
                    if (wait<0)finishSession();
                    else main.postDelayed(this,wait);
                });
            });
        }

        private long poll() throws IOException {
            if (!history.current())return -1;
            if (House.local(MusicWatch.this).isEmpty())throw new IOException();
            long revision=history.version();
            Now n=Sonos.now(room.ip);
            if (!active())return -1;
            long now=SystemClock.elapsedRealtime();
            lastResponse=now;
            if (!("x-rincon-queue:"+room.id+"#0").equalsIgnoreCase(n.uri)) {
                // Allow the old transport a moment to hand off after Play.
                return !seenQueue && now-started<8000?1800:-1;
            }
            seenQueue=true;
            if ("STOPPED".equals(n.state) || "NO_MEDIA_PRESENT".equals(n.state)) {
                counter.sample(null,now);
                return now-lastAdvance<18000?5500:-1;
            }
            // This worker owns its Now snapshot. Count a replay by its stable
            // library identity, irrespective of this session's temporary HTTP URL.
            Entry remote=MusicHistory.original(n.trackUri);
            if(remote!=null){
                n.trackUri=remote.uri;
                if(n.duration<=0)n.duration=remote.duration;
            }
            if ("PLAYING".equals(n.state) && MusicHistory.library(n.trackUri) &&
                    (n.position!=lastPosition || !n.trackUri.equals(lastTrack))) {
                lastAdvance=now;
                lastTrack=n.trackUri;
                lastPosition=n.position;
            }
            if ("PLAYING".equals(n.state) && !n.trackUri.isEmpty() &&
                    !MusicHistory.library(n.trackUri)) return -1;
            if (now-lastAdvance>=("PLAYING".equals(n.state)?105000:300000)) return -1;
            if (counter.sample(n,now)) {
                Entry e=remote==null?metadata(n):remote;
                if (e!=null && active()) history.record(e,System.currentTimeMillis(),revision);
            }
            return n.state.startsWith("PAUSED")?20000:counter.delay(n);
        }

        private Entry metadata(Now n) {
            if (n.track>0) {
                try {
                    MusicCatalog.Page page=MusicCatalog.browse(room.ip,"Q:0",n.track-1,1);
                    if (!page.items.isEmpty()) {
                        Entry found=page.items.get(0);
                        if (found.uri.equals(n.trackUri) && !found.folder &&
                                !found.title.equals("Untitled")) return found;
                    }
                } catch (IOException ignored) { /* Position metadata is still usable. */ }
            }
            if (n.title.isEmpty())return null;
            return new Entry(MusicHistory.trackId(n.trackUri),n.title,n.artist,n.album,
                    n.art,n.trackUri,"track",false,n.duration,0);
        }
    }
}
