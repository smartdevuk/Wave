package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/** Foreground service only while using the phone player. Direct Sonos playback is autonomous. */
public final class PodService extends Service {
    static final String START="uk.smartdev.wave.POD_START";
    private static final String PLAY="pod.play", PAUSE="pod.pause", END="pod.end", GENERATION="generation";
    private static final int ID=64;
    private static final String CHANNEL="podcasts";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AudioAttributes attributes=new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build();
    private MediaSession session;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private MediaPlayer mp;
    private PodPlayer model;
    private int route=-1;
    private Bitmap cover;
    private boolean prepared, resumeAfterFocus, requested, inForeground, closing, registered;
    private long ignoreSamplesBefore;
    private final BroadcastReceiver unplugged=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))
                pausePlayback(false);
        }
    };
    private final Runnable expired=()->closePlayer(true);
    private final Runnable timeout=()->{
        if (!prepared && !closing) model.phoneError(this,"This episode took too long to open. Check the network or try downloading it.");
    };
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if (mp==null || !prepared || !model.playing) return;
            try {
                sample(false);
                if (model.duration<=0 && mp.getDuration()>0) {
                    model.duration=mp.getDuration()/1000;
                    publish();
                }
                main.postDelayed(this,1000);
            } catch (RuntimeException problem) { failed(); }
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        model=PodPlayer.get(this);
        manager=getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(value->{
                    if (!requested || closing) return;
                    if (value==AudioManager.AUDIOFOCUS_GAIN && resumeAfterFocus) resumePlayback();
                    else if (value==AudioManager.AUDIOFOCUS_LOSS) pausePlayback(false);
                    else if (value==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                            value==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) pausePlayback(true);
                },main).build();
        session=new MediaSession(this,"SoYes podcast");
        session.setPlaybackToLocal(attributes);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { perform(PLAY); }
            @Override public void onPause() { perform(PAUSE); }
            @Override public void onStop() { perform(END); }
            @Override public void onSeekTo(long ms) {
                if (active() && prepared && ms>=0 && ms/1000L<Integer.MAX_VALUE) model.seek((int)(ms/1000L));
            }
            @Override public void onRewind() { perform(Buttons.REW); }
            @Override public void onFastForward() { perform(Buttons.FWD); }
            @Override public void onSkipToPrevious() { perform(Buttons.PREVIOUS); }
            @Override public void onSkipToNext() { perform(Buttons.NEXT); }
            @Override public void onSetPlaybackSpeed(float speed) { if (active() && prepared) model.speed(speed); }
            @Override public void onCustomAction(String action,Bundle extras) { perform(action); }
        },main);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"Podcast playback",NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        String action=intent==null?null:intent.getAction();
        int token=intent==null?-1:intent.getIntExtra(GENERATION,-1);
        if (START.equals(action) && token==model.requestId() && !model.remote) {
            begin(token);
        } else if (!inForeground || closing || model.remote) {
            stopSelfResult(id);
        } else if (token==route) perform(action);
        return START_NOT_STICKY;
    }
    private boolean active() {
        return inForeground && !closing && !model.remote && route==model.requestId() && model.current!=null;
    }
    private void perform(String action) {
        if (!active()) return;
        if (END.equals(action)) model.detach();
        else if (prepared) {
            if (PLAY.equals(action) && !model.playing) resumePlayback();
            else if (PAUSE.equals(action) && model.playing) pausePlayback(false);
            else if (Buttons.FWD.equals(action)) skip(30);
            else if (Buttons.REW.equals(action)) skip(-15);
            else if (Buttons.PREVIOUS.equals(action)) model.previousEpisode();
            else if (Buttons.NEXT.equals(action)) model.nextEpisode();
        }
    }
    void begin(int token) {
        route=token;cover=null;closing=false;
        try {
            if (!inForeground) {
                startForeground(ID,notification(new Buttons(model,false)),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                inForeground=true;
            }
            if (!model.attach(this,token)) {
                if (mp==null) closePlayer(true);
                return;
            }
            if (!closing) {
                session.setActive(true);
                publish();
                PodcastStore.Episode item=model.current;
                MediaCover.load(this,item.art,item.showArt,image->{
                    if (active() && route==token && item==model.current) {cover=image;publish();}
                });
                main.removeCallbacks(timeout);
                main.postDelayed(timeout,35000);
            }
        } catch (RuntimeException failure) {
            model.startupError(token);
            closePlayer(true);
        }
    }
    private void skip(int seconds) {
        if (prepared && !closing) model.seek(model.position+seconds);
    }
    void prepare(String path) {
        try {
            MediaPlayer player=new MediaPlayer();
            mp=player;
            prepared=false;
            player.setAudioAttributes(attributes);
            player.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnErrorListener((p,what,extra)->{
                if (mp==p) failed();
                return true;
            });
            player.setOnPreparedListener(p->{
                if (mp!=p || closing) return;
                try {
                    main.removeCallbacks(timeout);
                    prepared=true;
                    int length=p.getDuration()/1000;
                    if (!model.acceptLength(length)) return;
                    if (model.position>0 && (length<=0 || model.position<length))
                        p.seekTo(model.position*1000L,MediaPlayer.SEEK_CLOSEST);
                    else model.position=0;
                    ignoreSamplesBefore=SystemClock.elapsedRealtime()+1200;
                    resumePlayback();
                    if (mp==p && model.playing) model.started(length);
                } catch (RuntimeException badAudio) { failed(); }
            });
            player.setOnCompletionListener(p->{ if (p==mp && prepared) model.finished(); });
            player.setDataSource(path);
            player.prepareAsync();
        } catch (Exception problem) { failed(); }
    }
    private void failed() {
        model.phoneError(this,"Playback failed. Check the episode link, audio format or connection.");
    }
    void resumePlayback() {
        if (!prepared || closing || mp==null) return;
        try {
            main.removeCallbacks(expired);
            resumeAfterFocus=false;
            if (!requested) {
                requested=manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                if (!requested) {
                    model.phoneError(this,"Audio is in use. Try again after the call or other playback.");
                    return;
                }
            }
            if (!registered) {
                IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
                if (android.os.Build.VERSION.SDK_INT>=33) registerReceiver(unplugged,filter,Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(unplugged,filter);
                registered=true;
            }
            mp.start();
            model.playing=true;
            model.busy=false;
            rate();
            main.removeCallbacks(tick);
            main.postDelayed(tick,1000);
        } catch (RuntimeException failure) { failed(); }
    }
    void rate() {
        if (!prepared || !model.playing || mp==null) return;
        try {
            mp.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(model.speed).setPitch(1f));
        } catch (RuntimeException unsupported) {
            model.speed=1;
            model.error="Speed changes are unavailable for this episode.";
        }
        publish();
    }
    void jump(int seconds) {
        if (mp==null || !prepared) return;
        try {
            mp.seekTo(seconds*1000L,MediaPlayer.SEEK_CLOSEST);
            ignoreSamplesBefore=SystemClock.elapsedRealtime()+1200;
            model.save(seconds,true);
            publish();
        } catch (RuntimeException unsupported) { model.error="This episode does not support seeking."; }
    }
    private void sample(boolean force) {
        if (prepared && mp!=null) {
            int seconds=SystemClock.elapsedRealtime()>=ignoreSamplesBefore?mp.getCurrentPosition()/1000:model.position;
            model.save(Math.max(0,seconds),force);
        }
    }
    private void abandon() {
        if (requested) {
            requested=false;
            manager.abandonAudioFocusRequest(focus);
        }
        resumeAfterFocus=false;
        if (registered) {
            unregisterReceiver(unplugged);
            registered=false;
        }
    }
    void pausePlayback(boolean transientLoss) {
        if (mp==null || !prepared || closing) return;
        try {
            if (model.playing) {
                sample(true);
                mp.pause();
                model.playing=false;
                resumeAfterFocus=transientLoss;
            }
            if (!transientLoss) abandon();
            main.removeCallbacks(tick);
            main.removeCallbacks(expired);
            main.postDelayed(expired,90000);
            publish();
        } catch (RuntimeException problem) { failed(); }
    }
    void completed() { prepared=false; }
    void closePlayer(boolean stop) {
        closing=true;
        cover=null;
        main.removeCallbacksAndMessages(null);
        try { if (model.playing) sample(true); } catch (RuntimeException ignored) {}
        MediaPlayer old=mp;
        mp=null;
        prepared=false;
        if (old!=null) old.release();
        abandon();
        session.setActive(false);
        model.released(this);
        if (stop) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            inForeground=false;
            stopSelf();
        }
    }
    @Override public void onDestroy() {
        closePlayer(false);
        session.release();
        super.onDestroy();
    }

    private PendingIntent command(String name) {
        return PendingIntent.getService(this,route,new Intent(this,PodService.class).setAction(name).putExtra(GENERATION,route),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private PendingIntent open() {
        return PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class).putExtra("podcast",true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    /** Fill an empty previous or next slot with a short seek. */
    static final class Buttons {
        static final String PREVIOUS="pod.previous",NEXT="pod.next",REW="pod.back",FWD="pod.forward";
        final boolean previous,next;
        Buttons(PodPlayer player,boolean ready) {
            previous=ready && player.hasPreviousEpisode();
            next=ready && player.hasNextEpisode();
        }
        long actions(){
            return PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|
                    PlaybackState.ACTION_SEEK_TO|PlaybackState.ACTION_REWIND|PlaybackState.ACTION_FAST_FORWARD|
                    (previous?PlaybackState.ACTION_SKIP_TO_PREVIOUS:0L)|(next?PlaybackState.ACTION_SKIP_TO_NEXT:0L);
        }
        void left(Notification.Builder b,PendingIntent action){
            b.addAction(previous?android.R.drawable.ic_media_previous:android.R.drawable.ic_media_rew,
                    previous?"Previous episode":"Back 15 seconds",action);
        }
        void right(Notification.Builder b,PendingIntent action){
            b.addAction(next?android.R.drawable.ic_media_next:android.R.drawable.ic_media_ff,
                    next?"Next episode":"Forward 30 seconds",action);
        }
        void fill(PlaybackState.Builder state){
            if (!previous) state.addCustomAction(REW,"Back 15 seconds",android.R.drawable.ic_media_rew);
            if (!next) state.addCustomAction(FWD,"Forward 30 seconds",android.R.drawable.ic_media_ff);
        }
    }
    private Notification notification(Buttons buttons) {
        PodcastStore.Episode e=model.current;
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.ic_wave)
                .setContentTitle(e==null?"SoYes":e.title)
                .setContentText(e==null?"Preparing podcast":e.show)
                .setContentIntent(open())
                .setDeleteIntent(command(END))
                .setOngoing(model.playing)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false).setCategory(Notification.CATEGORY_TRANSPORT);
        if (cover!=null) b.setLargeIcon(cover);
        if (prepared) {
            buttons.left(b,command(buttons.previous?Buttons.PREVIOUS:Buttons.REW));
            b.addAction(model.playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,
                    model.playing?"Pause":"Play",command(model.playing?PAUSE:PLAY));
            buttons.right(b,command(buttons.next?Buttons.NEXT:Buttons.FWD));
        }
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",command(END));
        return b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(prepared?new int[]{0,1,2}:new int[]{0})).build();
    }
    void publish() {
        PodcastStore.Episode e=model.current;
        if (!active()) return;
        Buttons buttons=new Buttons(model,prepared);
        session.setSessionActivity(open());
        MediaMetadata.Builder metadata=new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,e.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,e.show)
                .putLong(MediaMetadata.METADATA_KEY_DURATION,model.duration>0?model.duration*1000L:-1L);
        if (cover!=null) metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,cover);
        session.setMetadata(metadata.build());
        PlaybackState.Builder state=new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_STOP|(prepared?buttons.actions()|PlaybackState.ACTION_SET_PLAYBACK_SPEED:0L))
                .setState(!prepared?PlaybackState.STATE_BUFFERING:model.playing?
                        PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED,
                        model.position*1000L,model.playing?model.speed:0f);
        if (prepared) {
            buttons.fill(state);
            if (buttons.previous) state.addCustomAction(Buttons.REW,"Back 15 seconds",android.R.drawable.ic_media_rew);
            if (buttons.next) state.addCustomAction(Buttons.FWD,"Forward 30 seconds",android.R.drawable.ic_media_ff);
        }
        state.addCustomAction(END,"Stop",android.R.drawable.ic_menu_close_clear_cancel);
        session.setPlaybackState(state.build());
        getSystemService(NotificationManager.class).notify(ID,notification(buttons));
    }
}
