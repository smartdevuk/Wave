package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

/**
 * Lifetime follows one live stream. The foreground activity handles hardware keys
 * directly. Android may also route volume controls to this remote session when
 * SoYes is in the background. SoYes never requests audio focus for a capture.
 */
final class StreamControls {
    private static final String ENABLED = "auto_mute_media";
    private static final String OWNED = "wave_muted_at";
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private static StreamControls current;

    private final Context context;
    private final AudioManager audio;
    private final House house;
    private final StreamService.Session stream;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaSession media;
    private VolumeProvider volume;
    private boolean enabled, attempted, muted, manual, keyWrite;
    private volatile boolean closed;
    private long verifyFrom, muteRequested;
    private int pending;
    private final Runnable update = this::check;
    private final Runnable refresh;
    private final Runnable statusChanged;

    StreamControls(Context c,StreamService.Session s) {
        this(c,s,null);
    }

    StreamControls(Context c,StreamService.Session s,Runnable statusChanged) {
        context=c.getApplicationContext();
        house=House.get(context);
        stream=s;
        audio=context.getSystemService(AudioManager.class);
        refresh=house::poll;
        this.statusChanged=statusChanged;
    }

    static boolean autoMute(Context c) {
        return House.get(c).prefs.getBoolean(ENABLED,false);
    }

    static void autoMute(Context c,boolean enabled) {
        House.get(c).prefs.edit().putBoolean(ENABLED,enabled).apply();
        StreamControls self=current;
        if (self==null || self.enabled==enabled) return;
        self.enabled=enabled;
        if (self.manual && self.muted) return;
        self.attempted=false;
        if (!enabled) self.releaseMute();
        self.check();
    }

    static boolean phoneMuted(Context c) {
        try {
            AudioManager a=c.getSystemService(AudioManager.class);
            return a!=null && (a.isStreamMute(MUSIC) || a.getStreamVolume(MUSIC)==0);
        } catch (RuntimeException restricted) { return false; }
    }

    static void togglePhoneMute(Context c) {
        StreamControls self=current;
        if (self!=null && self.active()) self.setPhoneMute(!phoneMuted(c));
    }

    // This is a per-stream override. Never redirect this action through the
    // remote volume provider, or change automatic muting for future streams.
    void setPhoneMute(boolean silence) {
        if (!active()) return;
        try {
            if (audio==null || audio.isVolumeFixed() || audio.getMode()!=AudioManager.MODE_NORMAL) {
                tell(context,"Phone media volume is unavailable right now.");
                return;
            }
            boolean wasMuted=audio.isStreamMute(MUSIC) || audio.getStreamVolume(MUSIC)==0;
            if (silence!=wasMuted) {
                attempted=true;
                if (silence) {
                    manual=true;
                    applyMute(SystemClock.elapsedRealtime());
                } else {
                    // A dedicated Unmute press can also unmute a phone the
                    // user silenced before starting SoYes.
                    audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_UNMUTE,0);
                    clearMute();
                }
            }
        } catch (RuntimeException restricted) {
            if (silence) releaseMute();
            tell(context,"Android restricted the phone’s media volume.");
        }
        check();
        house.postUpdate();
    }

    private void applyMute(long now) {
        // ADJUST_MUTE preserves Android's own level for each physical route.
        house.prefs.edit().putLong(OWNED,System.currentTimeMillis()).apply();
        muted=true;
        audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_MUTE,0);
        muteRequested=now;
        // Test for device-specific coupling only when we heard audio before
        // the mute. A paused player cannot tell us if capture was silenced.
        verifyFrom=stream.signal>stream.started && now-stream.signal<400 ? now : 0;
    }

    private void clearMute() {
        house.prefs.edit().remove(OWNED).apply();
        muted=manual=false;
        verifyFrom=0;
    }

    // A killed process cannot run Service.onDestroy(). Recover on the next
    // launch, provided the user has not already restored media themselves.
    static void recover(Context c) {
        if (current!=null || StreamService.active!=null) return;
        SharedPreferences prefs=House.get(c).prefs;
        if (prefs.contains(OWNED))
            restore(c.getApplicationContext(),c.getSystemService(AudioManager.class),prefs,true);
    }

    void start() {
        if (closed || current==this) return;
        if (current!=null) current.close();
        current=this;
        enabled=autoMute(context);
        if (house.prefs.contains(OWNED)) restore(context,audio,house.prefs,true);
        attachVolume();
        check();
    }

    void close() {
        if (closed) return;
        closed=true;
        if (current==this) current=null;
        pending=0;
        main.removeCallbacksAndMessages(null);
        Feedback.clear();
        releaseMute();
        releaseVolume();
    }

    private boolean active() {
        return !closed && !stream.ended && StreamService.active==stream;
    }

    private static void tell(Context c,String message) {
        Toast.makeText(c,message,Toast.LENGTH_LONG).show();
    }

    private void check() {
        main.removeCallbacks(update);
        if (!active()) return;
        if (!keyWrite && pending==0 && house.listener!=null) {
            Integer level=knownLevel();
            if (level!=null) publish(level);
        }
        if ((enabled || muted) && audio!=null) {
            try {
                long now=SystemClock.elapsedRealtime();
                if (enabled && !attempted && "Live".equals(stream.status) && stream.signal>stream.started
                        && now-stream.signal<400 && !house.prefs.contains(OWNED)) {
                    attempted=true;
                    if (audio.isVolumeFixed()) {
                        tell(context,"Android has fixed media volume. Phone audio was left unchanged.");
                    } else if (!audio.isStreamMute(MUSIC) && audio.getStreamVolume(MUSIC)>0) {
                        applyMute(now);
                    }
                } else if (muted && now-muteRequested>=250) {
                    if (!audio.isStreamMute(MUSIC)) {
                        // A physical button, another app or a route switch has
                        // already unmuted media. Never impose the old level.
                        if (now-muteRequested<1100)
                            tell(context,"Android left phone audio on. Adjust the phone volume manually.");
                        clearMute();
                    } else if (verifyFrom!=0 && now-verifyFrom>=2600) {
                        if (stream.signal<=verifyFrom+500) {
                            releaseMute();
                            tell(context,"Captured audio went silent. SoYes released phone mute for this stream.");
                        }
                        verifyFrom=0;
                    }
                }
            } catch (RuntimeException restricted) {
                attempted=true;
                releaseMute();
                tell(context,"Android restricted automatic muting. Check the phone’s media volume.");
            }
        }
        if (statusChanged!=null) statusChanged.run();
        main.postDelayed(update,(enabled && !attempted) || verifyFrom!=0 ? 300:1000);
    }

    private void releaseMute() {
        verifyFrom=0;
        if (!muted) return;
        muted=manual=false;
        restore(context,audio,house.prefs,false);
    }

    private static void restore(Context c,AudioManager audio,SharedPreferences prefs,boolean recovery) {
        long when=prefs.getLong(OWNED,0);
        prefs.edit().remove(OWNED).apply();
        if (when==0 || audio==null) return;
        try {
            if (!audio.isStreamMute(MUSIC)) return;
            // Never undo a mute based on an old, ambiguous recovery marker.
            long age=System.currentTimeMillis()-when;
            if ((recovery && (age<0 || age>24*60*60*1000L)) || audio.isVolumeFixed()) {
                tell(c,"Media volume is muted. Use the phone’s volume buttons to restore it.");
                return;
            }
            audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_UNMUTE,0);
        } catch (RuntimeException restricted) {
            tell(c,"Android could not restore phone audio. Check your media volume.");
        }
    }

    Integer knownLevel() {
        if (!stream.room.id.equals(house.selected)) return null;
        return house.levels.get(house.size(house.selected)>1 ? House.GROUP : house.selected);
    }

    private void attachVolume() {
        try {
            Integer level=knownLevel();
            volume=new VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE,100,level==null?0:level) {
                @Override public void onAdjustVolume(int direction) {
                    main.post(()->{ if (active()) volumeKey(context,direction); });
                }
            };
            media=new MediaSession(context,"SoYes Sonos volume");
            // Android delivers remote volume events through this callback's
            // handler. Explicitly leave all transport buttons unhandled.
            media.setCallback(new MediaSession.Callback() {
                @Override public boolean onMediaButtonEvent(android.content.Intent event) {
                    return false;
                }
            },main);
            media.setPlaybackToRemote(volume);
            media.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,"Phone audio")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,stream.room.name).build());
            // No transport actions, media button receiver or focus request.
            media.setPlaybackState(new PlaybackState.Builder().setActions(0)
                    .setState(PlaybackState.STATE_PLAYING,PlaybackState.PLAYBACK_POSITION_UNKNOWN,1f)
                    .build());
            media.setActive(true);
        } catch (RuntimeException unavailable) {
            // The activity still handles volume keys while it is in front.
            releaseVolume();
        }
    }

    private void releaseVolume() {
        if (media!=null) {
            try { media.setActive(false); } catch (RuntimeException ignored) {}
            try { media.release(); } catch (RuntimeException ignored) {}
        }
        media=null;
        volume=null;
    }

    private void publish(int level) {
        if (volume!=null && volume.getCurrentVolume()!=level) {
            try { volume.setCurrentVolume(level); }
            catch (RuntimeException unavailable) { releaseVolume(); }
        }
    }

    static void roomFeedback(Context c,int level) {
        House house=House.get(c);
        roomFeedback(c,house.leader(),level);
    }

    static void roomFeedback(Context c,Sonos.Room room,int level) {
        if (room!=null) Feedback.level(House.get(c),room,level);
    }

    // Text-only toasts work from a background service. Keep a single pending
    // value for long presses. Android can suppress background toasts, so the
    // persistent stream notification also reports the last confirmed level.
    private static final class Feedback {
        private static final Handler ui=new Handler(Looper.getMainLooper());
        private static Toast toast;
        private static long last=-2000;
        private static final Runnable reset=()->toast=null;
        private static Runnable pending;

        static void level(House h,Sonos.Room room,int level) {
            int count=h.size(room.id);
            String name=room.name+(count>1?" + "+(count-1):"");
            String message="Sonos  ·  "+level+"%  ·  "+name;
            if (pending!=null) ui.removeCallbacks(pending);
            pending=()->{
                pending=null;
                if (toast!=null) toast.cancel();
                toast=Toast.makeText(h.context,message,Toast.LENGTH_SHORT);
                toast.show();
                last=SystemClock.uptimeMillis();
                ui.removeCallbacks(reset);
                ui.postDelayed(reset,2400);
            };
            long interval=h.listener==null?1000:350;
            if (SystemClock.uptimeMillis()-last>=interval) pending.run();
            else ui.postDelayed(pending,170);
        }

        static void clear() {
            if (pending!=null) ui.removeCallbacks(pending);
            pending=null;
            ui.removeCallbacks(reset);
            if (toast!=null) toast.cancel();
            toast=null;
            last=-2000;
        }
    }

    static boolean volumeKey(Context c,int direction) {
        StreamControls self=current;
        if (self==null || !self.active()) return false;
        if (direction!=AudioManager.ADJUST_LOWER && direction!=AudioManager.ADJUST_RAISE) return false;
        // Keep Android's normal call and communication volume controls.
        try {
            if (self.audio!=null && self.audio.getMode()!=AudioManager.MODE_NORMAL) return false;
        } catch (RuntimeException blocked) { return false; }
        self.adjust(direction);
        return true;
    }

    private void adjust(int direction) {
        if (!active() || (direction!=1 && direction!=-1)) return;
        // Coalesce long-press repeats. Never build an unbounded backlog of
        // increases that could be applied minutes later after a reconnection.
        pending=Math.max(-10,Math.min(10,pending+2*direction));
        if (!keyWrite) sendAdjustment();
    }

    private void sendAdjustment() {
        final int delta=pending;
        pending=0;
        if (!active() || delta==0) return;
        keyWrite=true;
        house.writer.execute(()->{
            try {
                String ip=stream.room.ip;
                if (stream.ended || stream!=StreamService.active || !stream.owns(Sonos.currentUri(ip)))
                    throw new java.io.IOException("Source changed");
                if (!active()) return;
                int next=adjustSpeaker(ip,delta,this::active);
                main.post(()->complete(next));
            } catch (Exception offline) { main.post(()->complete(-1)); }
        });
    }

    static int adjustSpeaker(String ip,int delta,java.util.function.BooleanSupplier owner) throws java.io.IOException {
        try {
            return Sonos.adjustGroup(ip,delta);
        } catch (java.io.IOException e) {
            // A definite SOAP rejection on older firmware permits an absolute
            // retry. A timeout could mean the change was already applied.
            String reason=e.getMessage();
            if (reason==null || !reason.contains("SetRelativeGroupVolume failed (HTTP 500")) throw e;
            int old=Sonos.groupVolume(ip);
            int next=Math.min(100,Math.max(0,old+delta));
            if (next!=old && owner.getAsBoolean()) Sonos.groupVolume(ip,next);
            return next;
        }
    }

    private void complete(int next) {
        if (!active()) return;
        keyWrite=false;
        if (next<0) {
            pending=0;
            Feedback.clear();
            tell(context,"Could not change Sonos volume. Check the stream connection.");
        } else {
            publish(next);
            if (stream.room.id.equals(house.selected)) {
                String key=house.size(house.selected)>1?House.GROUP:house.selected;
                house.levels.put(key,next);
                house.postUpdate();
            }
            Feedback.level(house,stream.room,next);
            if (statusChanged!=null) statusChanged.run();
        }
        main.removeCallbacks(refresh);
        main.postDelayed(refresh,220);
        if (pending!=0) sendAdjustment();
    }
}
