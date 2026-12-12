package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/** Foreground service only while using the phone player. Direct Sonos playback is autonomous. */
public final class PodService extends Service {
    static final String START="uk.smartdev.wave.POD_START";
    private static final String TOGGLE="pod.toggle", REW="pod.back", FWD="pod.forward", END="pod.end";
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
        session=new MediaSession(this,"Wave podcast");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resumePlayback(); }
            @Override public void onPause() { pausePlayback(false); }
            @Override public void onStop() { if (!closing) model.detach(); }
            @Override public void onSeekTo(long ms) { if (prepared) model.seek((int)(ms/1000)); }
            @Override public void onRewind() { skip(-15); }
            @Override public void onFastForward() { skip(30); }
            @Override public void onSkipToPrevious() { if (prepared && !closing) model.previousEpisode(); }
            @Override public void onSkipToNext() { if (prepared && !closing) model.nextEpisode(); }
            @Override public void onSetPlaybackSpeed(float speed) { if (prepared) model.speed(speed); }
        },main);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"Podcast playback",NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        String action=intent==null?null:intent.getAction();
        if (START.equals(action)) {
            begin(intent.getIntExtra("generation",-1));
        } else if (!inForeground || closing || model.remote) {
            stopSelfResult(id);
        } else if (END.equals(action)) model.detach();
        else if (TOGGLE.equals(action)) model.toggle();
        else if (FWD.equals(action)) skip(30);
        else if (REW.equals(action)) skip(-15);
        return START_NOT_STICKY;
    }
    void begin(int token) {
        closing=false;
        try {
            if (!inForeground) {
                startForeground(ID,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                inForeground=true;
            }
            if (!model.attach(this,token)) {
                if (mp==null) closePlayer(true);
                return;
            }
            if (!closing) {
                session.setActive(true);
                publish();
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
                    if (length>0) model.duration=length;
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
        return PendingIntent.getService(this,ID,new Intent(this,PodService.class).setAction(name),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private PendingIntent open() {
        return PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class).putExtra("podcast",true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    private Notification notification() {
        PodcastStore.Episode e=model.current;
        return new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.ic_wave)
                .setContentTitle(e==null?"Wave":e.title)
                .setContentText(e==null?"Preparing podcast":e.show)
                .setContentIntent(open())
                .setDeleteIntent(command(END))
                .setOngoing(model.playing)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0,1,2))
                .addAction(android.R.drawable.ic_media_rew,"Back 15 seconds",command(REW))
                .addAction(model.playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,
                        model.playing?"Pause":"Play",command(TOGGLE))
                .addAction(android.R.drawable.ic_media_ff,"Forward 30 seconds",command(FWD))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",command(END))
                .build();
    }
    void publish() {
        PodcastStore.Episode e=model.current;
        if (e==null || closing || !inForeground) return;
        session.setSessionActivity(open());
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,e.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,e.show)
                .putLong(MediaMetadata.METADATA_KEY_DURATION,model.duration*1000L).build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE |
                        PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD |
                        PlaybackState.ACTION_STOP | PlaybackState.ACTION_SET_PLAYBACK_SPEED |
                        (prepared && model.hasNextEpisode()?PlaybackState.ACTION_SKIP_TO_NEXT:0L) |
                        (prepared && model.hasPreviousEpisode()?PlaybackState.ACTION_SKIP_TO_PREVIOUS:0L))
                .setState(!prepared?PlaybackState.STATE_BUFFERING:model.playing?
                        PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED,
                        model.position*1000L,model.playing?model.speed:0f).build());
        getSystemService(NotificationManager.class).notify(ID,notification());
    }
}
