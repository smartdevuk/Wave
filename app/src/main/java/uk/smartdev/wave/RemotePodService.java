package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.*;
import android.widget.Toast;

import java.io.IOException;
import uk.smartdev.wave.PodService.Buttons;
import uk.smartdev.wave.Sonos.Room;
import uk.smartdev.wave.PodcastStore.Episode;

/**
 * Remote transport and volume only. Never instantiate a MediaPlayer, request
 * audio focus or send audio to the phone when the user chose a Sonos room.
 */
public final class RemotePodService extends Service {
    private static final String CHANNEL="podcast_sonos";
    private static final String START="remote.begin", PAUSE="remote.pause", PLAY="remote.play",
            STOP="remote.end", TOKEN="route", DOWN="remote.quieter", UP="remote.louder";
    private static final int ID=65;
    private static volatile int request=(int)SystemClock.elapsedRealtime();
    // PodPlayer changes output synchronously on the main thread. Keep this
    // foreground service alive when its own Previous or Next starts an episode.
    private static RemotePodService advancing;
    private volatile int route;
    private volatile boolean running;
    private final Handler main=new Handler(Looper.getMainLooper());
    private PodPlayer player;
    private House house;
    private AudioManager audio;
    private MediaSession session;
    private VolumeProvider volume;
    private PowerManager.WakeLock lock;
    private int level=-1, pending;
    private boolean writing,navigating;
    private Bitmap cover;
    private Buttons buttons;
    private long renewed, lastState;
    private String lastLabel="";
    private int lastPlayback=-1, lastDuration=-1;
    private final Runnable notifyLevel=()->{if (active()) publish(true);};
    private final Runnable refresh=new Runnable(){
        @Override public void run() {
            if (!active()) {
                if (running && route==request) stopSelf();
                return;
            }
            if (!writing && house.listener!=null) knownLevel();
            power(player.bridging && (player.busy || player.playing));
            publish(false);
            main.postDelayed(this,player.busy?500:1200);
        }
    };

    static void start(Context c) {
        int token=++request;
        if (advancing!=null) {advancing.begin(token);return;}
        try {
            c.startForegroundService(new Intent(c,RemotePodService.class).setAction(START).putExtra(TOKEN,token));
        } catch (RuntimeException denied) {
            Toast.makeText(c,"Open SoYes to control this podcast. Background controls are unavailable.",Toast.LENGTH_LONG).show();
        }
    }

    static void end(Context c) {
        request++;
        if (advancing!=null) return;
        try { c.stopService(new Intent(c,RemotePodService.class)); }
        catch (RuntimeException ignored) {}
    }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        player=PodPlayer.get(this);
        house=House.get(this);
        audio=getSystemService(AudioManager.class);
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL,"Podcasts on Sonos",NotificationManager.IMPORTANCE_LOW));
    }
    private boolean active() {
        return running && route==request && player.remote && player.current!=null && player.target!=null;
    }
    @Override public int onStartCommand(Intent i,int flags,int id) {
        int token=i==null?-1:i.getIntExtra(TOKEN,-1);
        if (i==null || token!=request || !player.remote || player.target==null || player.current==null) {
            if (!active()) stopSelfResult(id);
            return START_NOT_STICKY;
        }
        String action=i.getAction();
        if (START.equals(action)) begin(token);
        else if (!active()) stopSelfResult(id);
        else perform(token,action);
        return START_NOT_STICKY;
    }

    private void begin(int token) {
        release();
        running=true; route=token;
        knownLevel();
        attachControls(token);
        buttons=new Buttons(player,!player.busy);
        try {
            startForeground(ID,notification(label()),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            refresh.run();
        } catch (RuntimeException denied) {
            release();
            stopSelf();
            Toast.makeText(this,"Background podcast controls are unavailable.",Toast.LENGTH_SHORT).show();
            return;
        }
        Episode item=player.current;
        MediaCover.load(this,item.art,item.showArt,image->{
            if (active() && token==route && player.current==item) {cover=image;publish(true);}
        });
    }

    private void perform(int token,String action){
        if (!active() || token!=route) return;
        if (STOP.equals(action)) {player.endRemote();return;}
        if (player.busy) return;
        if (PAUSE.equals(action) && player.playing) player.pause();
        else if (PLAY.equals(action) && !player.playing) player.toggle();
        else if (Buttons.REW.equals(action)) player.seek(player.position-15);
        else if (Buttons.FWD.equals(action)) player.seek(player.position+30);
        else if (Buttons.PREVIOUS.equals(action)) advance(false);
        else if (Buttons.NEXT.equals(action)) advance(true);
        else if (DOWN.equals(action)) adjust(-1);
        else if (UP.equals(action)) adjust(1);
    }

    private void advance(boolean forward) {
        if (navigating || !(forward?player.hasNextEpisode():player.hasPreviousEpisode())) return;
        int token=route;
        Episode episode=player.current;
        Room room=player.target;
        navigating=true;
        // A TV or another player may have taken over between status polls.
        house.control.execute(()->{
            boolean owned=false;
            try {
                owned=matches(token,episode,room) && !House.local(this).isEmpty() &&
                        player.ownsRemote(Sonos.currentUri(room.ip));
            } catch (IOException | RuntimeException unavailable) {}
            boolean allowed=owned;
            main.post(()->{
                if (token!=route) return;
                navigating=false;
                if (!allowed || !matches(token,episode,room) || player.busy) return;
                advancing=this;
                try {
                    if (forward) player.nextEpisode();
                    else player.previousEpisode();
                } finally { advancing=null; }
            });
        });
    }

    private void adjust(int direction) {
        if (direction!=1 && direction!=-1) return;
        try { if (audio!=null && audio.getMode()!=AudioManager.MODE_NORMAL) return; }
        catch (RuntimeException denied) { return; }
        pending=Math.max(-10,Math.min(10,pending+direction*2));
        if (!writing) send();
    }

    private void attachControls(int token) {
        try {
            volume=new VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE,100,Math.max(0,level)) {
                @Override public void onAdjustVolume(int direction) {
                    main.post(()->{
                        if (active() && route==token && !player.busy) adjust(direction);
                    });
                }
            };
            session=new MediaSession(this,"SoYes podcast on Sonos");
            session.setCallback(new MediaSession.Callback() {
                private boolean current() { return active() && route==token; }
                @Override public void onPause() { perform(token,PAUSE); }
                @Override public void onPlay() { perform(token,PLAY); }
                @Override public void onStop() { perform(token,STOP); }
                @Override public void onSkipToNext() { perform(token,Buttons.NEXT); }
                @Override public void onSkipToPrevious() { perform(token,Buttons.PREVIOUS); }
                @Override public void onRewind() { perform(token,Buttons.REW); }
                @Override public void onFastForward() { perform(token,Buttons.FWD); }
                @Override public void onCustomAction(String action,Bundle extras) { perform(token,action); }
                @Override public void onSeekTo(long ms) {
                    if (current() && !player.busy && ms>=0 && ms/1000L<Integer.MAX_VALUE) player.seek((int)(ms/1000L));
                }
            },main);
            session.setPlaybackToRemote(volume);
            session.setSessionActivity(open());
            session.setActive(true);
        } catch (RuntimeException unavailable) { releaseSession(); }
    }

    // A paused direct episode needs no CPU lock. Limit a bridge lock to two
    // minutes at a time and renew it only while the file transfer is needed.
    private void power(boolean needed) {
        try {
            if (needed) {
                if (lock==null) {
                    lock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SoYes:podcastRelay");
                    lock.setReferenceCounted(false);
                }
                long now=SystemClock.elapsedRealtime();
                if (!lock.isHeld() || now-renewed>=60000L) {lock.acquire(120000L);renewed=now;}
            } else if (lock!=null && lock.isHeld()) lock.release();
        } catch (RuntimeException ignored) {}
    }
    private void knownLevel() {
        Room room=player.target;
        if (room==null || !room.id.equals(house.selected)) return;
        Integer current=house.levels.get(house.size(room.id)>1?House.GROUP:room.id);
        if (current!=null) level=current;
    }
    private String label() {
        Room room=player.target;
        int n=house.size(room.id);
        String label=room.name+(n>1?" + "+(n-1):"")+(level>=0?"  ·  "+level+"%":"");
        String status=player.stage;
        if (status==null || status.isEmpty()) {
            if (player.busy) status="Connecting";
            else if (player.error.startsWith("Sonos offline")) status="Sonos offline";
            else if (!player.playing) status="Paused";
            else status=player.bridging?"Local relay":"Direct to Sonos";
        }
        return label+"  ·  "+status;
    }
    private PendingIntent command(String action) {
        return PendingIntent.getService(this,route,new Intent(this,RemotePodService.class)
                .setAction(action).putExtra(TOKEN,route),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private PendingIntent open() {
        return PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class).putExtra("podcast",true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private Notification notification(String label) {
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.ic_wave).setContentIntent(open())
                .setContentTitle(player.current.title).setContentText(label)
                .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
                .setCategory(Notification.CATEGORY_TRANSPORT);
        if (Build.VERSION.SDK_INT>=31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (cover!=null) b.setLargeIcon(cover);
        // Android 13+ takes actions from PlaybackState. Keep the original
        // stop action on the fallback notification and during buffering.
        boolean modern=Build.VERSION.SDK_INT>=33 && session!=null;
        boolean legacyVolume=!modern && player.playing && !player.busy;
        if (!player.busy) {
            if (!modern) buttons.left(b,command(buttons.previous?Buttons.PREVIOUS:Buttons.REW));
            b.addAction(player.playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,
                    player.playing?"Pause":"Play",command(player.playing?PAUSE:PLAY));
            if (!modern) buttons.right(b,command(buttons.next?Buttons.NEXT:Buttons.FWD));
        }
        if (legacyVolume) {
            b.addAction(R.drawable.ic_volume_down,volumeName(false),command(DOWN));
            b.addAction(R.drawable.ic_volume_up,volumeName(true),command(UP));
        } else b.addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",command(STOP));
        if (!player.busy && modern) {
            buttons.left(b,command(buttons.previous?Buttons.PREVIOUS:Buttons.REW));
            buttons.right(b,command(buttons.next?Buttons.NEXT:Buttons.FWD));
        }
        if (session!=null) b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(player.busy?new int[]{0}:modern?new int[]{2,0,3}:new int[]{0,1,2}));
        return b.build();
    }
    private String volumeName(boolean up){
        return (up?"Volume up · ":"Volume down · ")+player.target.name;
    }
    private void publish(boolean force) {
        String label=label();
        int state=player.busy?PlaybackState.STATE_BUFFERING:player.playing?
                PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED;
        boolean changed=force || !label.equals(lastLabel) || state!=lastPlayback || player.duration!=lastDuration;
        long now=SystemClock.elapsedRealtime();
        if (!changed && now-lastState<6000) return;
        Buttons available=new Buttons(player,!player.busy);
        changed|=available.previous!=buttons.previous || available.next!=buttons.next;
        buttons=available;
        if (session!=null) {
            try {
                if (level>=0 && volume.getCurrentVolume()!=level) volume.setCurrentVolume(level);
                if (changed) {
                    MediaMetadata.Builder metadata=new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE,player.current.title)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST,label)
                            .putString(MediaMetadata.METADATA_KEY_ALBUM,player.current.show)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION,player.duration>0?player.duration*1000L:-1L);
                    if (cover!=null) metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,cover);
                    session.setMetadata(metadata.build());
                }
                PlaybackState.Builder playback=new PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_STOP|(player.busy?0L:buttons.actions()))
                        .setState(state,player.position*1000L,player.playing?1f:0f);
                if (!player.busy) buttons.fill(playback);
                // Five visible controls. Pausing frees space to end the session.
                if (player.playing && !player.busy) {
                    playback.addCustomAction(DOWN,volumeName(false),R.drawable.ic_volume_down);
                    playback.addCustomAction(UP,volumeName(true),R.drawable.ic_volume_up);
                }
                playback.addCustomAction(STOP,"Stop",android.R.drawable.ic_menu_close_clear_cancel);
                session.setPlaybackState(playback.build());
            } catch (RuntimeException unavailable) { releaseSession(); }
        }
        if (changed) {
            try { getSystemService(NotificationManager.class).notify(ID,notification(label)); }
            catch (RuntimeException ignored) {}
        }
        lastState=now;lastLabel=label;
        lastPlayback=state;lastDuration=player.duration;
    }

    private void send() {
        int delta=pending;
        pending=0;
        if (!active() || delta==0) return;
        Room room=player.target;
        Episode e=player.current;
        int token=route;
        writing=true;
        house.writer.execute(()->{
            int result=-1;
            try {
                if (matches(token,e,room) && player.ownsRemote(Sonos.currentUri(room.ip)) && matches(token,e,room)) {
                    try { result=Sonos.adjustGroup(room.ip,delta); }
                    catch(IOException unavailable) {
                        // Only retry when the speaker explicitly rejected this operation.
                        if (unavailable.getMessage()==null ||
                                !unavailable.getMessage().contains("SetRelativeGroupVolume failed (HTTP 500")) throw unavailable;
                        int next=Math.max(0,Math.min(100,Sonos.groupVolume(room.ip)+delta));
                        if (matches(token,e,room) && player.ownsRemote(Sonos.currentUri(room.ip)) && matches(token,e,room)) {
                            Sonos.groupVolume(room.ip,next);
                            result=next;
                        }
                    }
                }
            } catch (Exception ignored) {}
            final int current=result;
            main.post(()->{
                if (!active() || route!=token) return;
                writing=false;
                if (!matches(token,e,room)) { pending=0;return; }
                if (current<0) {
                    pending=0;
                    Toast.makeText(this,"Couldn’t adjust "+room.name+". Check the speaker and source.",Toast.LENGTH_SHORT).show();
                    return;
                }
                level=current;
                if (room.id.equals(house.selected)) {
                    house.levels.put(house.size(room.id)>1?House.GROUP:room.id,current);
                    house.postUpdate();
                }
                StreamControls.roomFeedback(this,room,current);
                // Avoid Android notification rate limits during a long press.
                main.removeCallbacks(notifyLevel);
                if (pending!=0) {
                    if (SystemClock.elapsedRealtime()-lastState>=350) publish(true);
                    else main.postDelayed(notifyLevel,350);
                    send();
                } else { publish(true);main.postDelayed(house::poll,220); }
            });
        });
    }
    private boolean matches(int token,Episode episode,Room room) {
        Room latest=player.target;
        return active() && route==token && player.current==episode && latest!=null &&
                latest.id.equals(room.id) && latest.ip.equals(room.ip);
    }

    private void releaseSession() {
        if (session!=null) {
            try { session.setActive(false);session.release(); } catch (RuntimeException ignored) {}
        }
        session=null; volume=null;
    }
    private void release() {
        running=false;
        main.removeCallbacksAndMessages(null);
        releaseSession();
        power(false);
        writing=navigating=false;
        cover=null;
        lastLabel="";
        level=-1;pending=0;
    }
    @Override public void onDestroy() {
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
