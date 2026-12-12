package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.*;
import uk.smartdev.wave.Sonos.Now;
import uk.smartdev.wave.Sonos.Room;

/** Android's player for a single Sonos coordinator. No audio focus or local audio. */
final class MusicControls {
    static final String PLAY="music.play", PAUSE="music.pause", PREV="music.previous",
            NEXT="music.next", DOWN="music.quieter", UP="music.louder", SEEK="music.seek",
            STOP="music.stop", HIDE="music.hide";
    interface Actions {void send(String action,long millis);}
    private final Context context;
    private final Room room;
    private final int token;
    private final Actions actions;
    private final PendingIntent open;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaSession media;
    private VolumeProvider volume;
    private Now now;
    private boolean radio,queued,closed;
    private int level=-1;
    private String artKey="",description="";
    private Bitmap cover;
    private long observed;
    private final Runnable posted=()->publish(true);

    MusicControls(Context context,Room room,int token,Actions actions){
        this.context=context;this.room=room;this.token=token;this.actions=actions;
        open=PendingIntent.getActivity(context,MusicWatch.ID,new Intent(context,MainActivity.class)
                .putExtra("sonos",true).putExtra("token",token).putExtra("room",room.id)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        House house=House.get(context);
        if(room.id.equals(house.selected)){
            Integer last=house.levels.get(house.size(room.id)>1?House.GROUP:room.id);
            if(last!=null)level=last;
        }
        try{
            media=new MediaSession(context,"SoYes on Sonos");
            media.setSessionActivity(open);
            media.setCallback(new MediaSession.Callback(){
                @Override public void onPlay(){send(PLAY);}
                @Override public void onPause(){send(PAUSE);}
                @Override public void onSkipToPrevious(){send(PREV);}
                @Override public void onSkipToNext(){send(NEXT);}
                @Override public void onStop(){send(STOP);}
                @Override public void onSeekTo(long ms){if(!closed)actions.send(SEEK,ms);}
                @Override public void onCustomAction(String action,Bundle extras){
                    if(UP.equals(action) || DOWN.equals(action))send(action);
                }
            },main);
            volume=new VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE,100,Math.max(0,level)){
                @Override public void onAdjustVolume(int direction){
                    if(direction==1 || direction==-1)main.post(()->send(direction>0?UP:DOWN));
                }
            };
            media.setPlaybackToRemote(volume);
            state();
            media.setActive(true);
        }catch(RuntimeException unavailable){releaseMedia();}
    }

    private void send(String action){if(!closed)actions.send(action,-1);}
    private boolean playing(){return now!=null && "PLAYING".equals(now.state);}
    boolean canSkip(){return now!=null && queued;}
    boolean canSeek(){return now!=null && !radio && now.duration>0 && now.position>=0;}
    private boolean busy(){return now==null || "TRANSITIONING".equals(now.state);}
    private String title(){return now==null?"Connecting to "+room.name:Sonos.first(now.title,radio?"Radio":"Sonos music");}
    private String route(){
        int count=House.get(context).size(room.id);
        return room.name+(count>1?" + "+(count-1):"")+(level<0?"":" · "+level+"%");
    }
    private String details(){
        String artist=now==null?"":Sonos.first(now.artist,now.album);
        return artist.isEmpty()?route():artist+"  ·  "+route();
    }
    private PendingIntent command(String action){
        return PendingIntent.getService(context,token,new Intent(context,MusicWatch.class)
                .setAction(action).putExtra("token",token),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    Notification notification(){
        Notification.Builder n=new Notification.Builder(context,MusicWatch.CHANNEL)
                .setSmallIcon(R.drawable.ic_wave).setContentTitle(title()).setContentText(details())
                .setContentIntent(open).setDeleteIntent(command(HIDE))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_TRANSPORT)
                .setColor(0xff42f5cf).setOnlyAlertOnce(true).setShowWhen(false).setOngoing(busy() || playing());
        if(Build.VERSION.SDK_INT>=31)n.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if(cover!=null)n.setLargeIcon(cover);
        Notification.MediaStyle style=new Notification.MediaStyle();
        if(media!=null)style.setMediaSession(media.getSessionToken());
        if(!busy()){
            if(queued)n.addAction(android.R.drawable.ic_media_previous,"Previous",command(PREV));
            n.addAction(playing()?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,
                    playing()?"Pause":"Play",command(playing()?PAUSE:PLAY));
            if(queued)n.addAction(android.R.drawable.ic_media_next,"Next",command(NEXT));
            n.addAction(R.drawable.ic_volume_down,"Sonos volume down",command(DOWN))
                    .addAction(R.drawable.ic_volume_up,"Sonos volume up",command(UP));
            style.setShowActionsInCompactView(0,1,2);
        }
        return n.setStyle(style).build();
    }

    void show(Now value,boolean queue,boolean station,int percent,long sampled){
        now=value;queued=queue;radio=station;observed=sampled;
        if(percent>=0)level=percent;
        String key=now.trackUri+"\n"+now.title+"\n"+now.album+"\n"+now.artist+"\n"+now.art;
        boolean changed=!key.equals(artKey);
        if(changed){artKey=key;cover=null;}
        publish(changed);
        if(changed){
            java.util.function.Consumer<Bitmap> ready=bitmap->{
                if(!closed && key.equals(artKey) && bitmap!=null){cover=bitmap;publish(true);}
            };
            if(MusicHistory.library(now.trackUri))MediaCover.music(context,now.art,now.artist,now.album,now.trackUri,ready);
            else MediaCover.speaker(context,now.art,ready);
        }
    }
    void level(int percent){
        level=percent;
        if(volume!=null)try{volume.setCurrentVolume(level);}catch(RuntimeException ignored){}
        main.removeCallbacks(posted);
        main.postDelayed(posted,180);
    }
    // Modern Android builds the buttons from PlaybackState. Older versions use
    // the corresponding pending intents in the notification above.
    private void state(){
        int state=busy()?PlaybackState.STATE_BUFFERING:playing()?PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED;
        PlaybackState.Builder playback=new PlaybackState.Builder();
        long buttons=0;
        if(!busy()){
            buttons=PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_STOP;
            if(canSkip())buttons|=PlaybackState.ACTION_SKIP_TO_PREVIOUS|PlaybackState.ACTION_SKIP_TO_NEXT;
            if(canSeek())buttons|=PlaybackState.ACTION_SEEK_TO;
            playback.addCustomAction(DOWN,"Sonos volume down",R.drawable.ic_volume_down)
                    .addCustomAction(UP,"Sonos volume up",R.drawable.ic_volume_up);
        }
        long pos=canSeek()?now.position*1000L:PlaybackState.PLAYBACK_POSITION_UNKNOWN;
        media.setPlaybackState(playback.setActions(buttons).setState(state,pos,playing()?1f:0f,
                observed>0?observed:SystemClock.elapsedRealtime()).build());
    }
    private void publish(boolean force){
        if(closed || now==null)return;
        String summary=details()+"\n"+now.state+"\n"+now.duration+"\n"+canSeek();
        boolean update=force || !summary.equals(description);
        description=summary;
        if(media!=null)try{
            if(level>=0 && volume.getCurrentVolume()!=level)volume.setCurrentVolume(level);
            if(update){
                MediaMetadata.Builder m=new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE,title())
                        .putString(MediaMetadata.METADATA_KEY_ARTIST,details())
                        .putString(MediaMetadata.METADATA_KEY_ALBUM,now.album)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION,canSeek()?now.duration*1000L:-1L);
                if(cover!=null)m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,cover);
                media.setMetadata(m.build());
            }
            state();
        }catch(RuntimeException unavailable){releaseMedia();}
        if(update)try{
            context.getSystemService(NotificationManager.class).notify(MusicWatch.ID,notification());
        }catch(RuntimeException ignored){}
    }
    private void releaseMedia(){
        if(media!=null){
            try{media.setActive(false);}catch(RuntimeException ignored){}
            try{media.release();}catch(RuntimeException ignored){}
        }
        media=null;volume=null;
    }
    void close(){
        closed=true;
        main.removeCallbacksAndMessages(null);releaseMedia();cover=null;
    }
}
