package uk.smartdev.wave;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static uk.smartdev.wave.Instruments.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Item;
import uk.smartdev.wave.Sonos.Now;
import uk.smartdev.wave.Sonos.Room;
import uk.smartdev.wave.Sonos.QueuePage;

/** Direct control of the selected Sonos group, independent of playback capture. */
final class SonosScreen {
    private final MainActivity a;
    private final LinearLayout root;
    private final House house;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService reads = Executors.newFixedThreadPool(3);
    private static final ExecutorService commands = Executors.newSingleThreadExecutor();
    private LinearLayout card, empty, roomLine, status, timeline, controls, volumeLine, podcastControls;
    private TextView room, state, title, artist, album, elapsed, duration, volumeValue, hint;
    private ImageView cover;
    private Glyph sourceIcon;
    private WaveformBar scrub;
    private final PlayerWaveform waveform;
    private Level volume;
    private String currentTrack="",dragTrack="";
    private Icon centre, statusDot;
    private View back, next, episodeLink, queueLink;
    private LinearLayout queuePreview, neighbours;
    private TextView queuePosition, shuffleLabel;
    private LinearLayout shuffleControl;
    private Glyph shuffleIcon;
    private int previewTrack, previewCount, previewTicket;
    private long previewDue;
    private Future<?> previewTask;
    private QueuePage preview;
    private AlertDialog roomSheet;
    private LinearLayout roomPanel;
    private TextView roomHint;
    private String roomStructure="";
    private final List<MainActivity.Fader> roomFaders=new ArrayList<>();
    private boolean visible, opening, polling, changing, scrubbing, adjusting;
    private Now now;
    private String selected="", artwork="", error="", dragKey="";
    private long timestamp, due;
    private int generation, revision;
    private int podcastSeek=-1;
    private AlertDialog sheet;
    private Future<?> sheetRead;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            opening=false;
            if (connected()) {
                updateTime();
                if (SystemClock.elapsedRealtime()>=due) poll();
            }
            ui.postDelayed(this,500);
        }
    };

    SonosScreen(MainActivity a, LinearLayout root) {
        this.a=a;
        this.root=root;
        house=a.house;
        build();
        waveform=new PlayerWaveform(a,scrub);
    }

    void show() {
        if (visible) { refresh(); return; }
        visible=true;
        // show() and playbackStarted() can arrive in the same UI callback.
        // Coalesce their first read on the next main-loop iteration.
        opening=true;
        due=0;
        refresh();
        ui.post(tick);
    }

    /** New playback can begin on the same coordinator that was just displayed. */
    void playbackStarted() {
        generation++;
        podcastSeek=-1;
        polling=false;
        now=null;
        error="";
        due=0;
        clearPreview();
        if(visible) { closeSheet(); refresh(); }
    }

    void hide() {
        visible=false;
        podcastSeek=-1;
        resetTimeline();
        ui.removeCallbacks(tick);
        generation++;
        polling=false;
        clearPreview();
        closeSheet();
    }

    private boolean connected() {
        Room r=house.leader();
        return r!=null && r.id.equals(r.coordinator) && house.problem.isEmpty();
    }

    private String key() {
        Room r=house.leader();
        return r==null ? "" : r.id+"|"+r.ip;
    }

    void refresh() {
        if (!visible) return;
        boolean online=connected();
        String id=online?key():"";
        if (!id.equals(selected)) {
            generation++;
            podcastSeek=-1;
            selected=id;
            due=0;
            now=null;
            error="";
            scrubbing=adjusting=polling=false;
            clearPreview();
            closeSheet();
        }
        empty.setVisibility(online?View.GONE:View.VISIBLE);
        card.setVisibility(online?View.VISIBLE:View.GONE);
        if (!online) {
            resetTimeline();
            hint.setText(!house.problem.isEmpty()?house.problem:house.busy.isEmpty()?
                    "Find a room on the Stream tab to control your speakers.":"Looking for your speakers…");
            return;
        }
        room.setText(a.destinationName());
        if(android.os.Build.VERSION.SDK_INT>=30)roomLine.setStateDescription(a.destinationName());
        updateVolume();
        updateRooms();
        draw();
        if (SystemClock.elapsedRealtime()>=due) poll();
    }

    private void poll() {
        if (!visible || opening || polling || changing || !connected()) return;
        if (podcastSeek>=0) {
            PodPlayer p=podcast();
            if (p!=null && p.requestId()==podcastSeek) {
                if (p.busy) return;
                if (!p.error.isEmpty()) toast(p.error);
            }
            podcastSeek=-1;
        }
        int view=generation, issued=revision;
        String ip=house.leader().ip;
        polling=true;
        reads.execute(()->{
            Now value=null;
            try { value=Sonos.now(ip); } catch (Exception ignored) {}
            // Only the active queue screen needs settings. Radio, podcast, TV
            // and background playback monitoring still use the shorter poll.
            if(value!=null && value.track>0 && value.uri.startsWith("x-rincon-queue:")){
                try{value.queueMode=Sonos.queueMode(ip);}catch(IOException ignored){}
            }
            final Now result=value;
            ui.post(()->{
                if (view!=generation) return;
                polling=false;
                if (issued!=revision || !selected.equals(key()) || changing || !connected()) return;
                // Keep the estimate moving across polls when a room omits RelTime.
                // A reported position or a different source always wins.
                if (result!=null && result.position<0 && now!=null && now.uri.equals(result.uri)) {
                    PodPlayer p=podcast();
                    if (p!=null && p.error.isEmpty()) result.position=currentSecond();
                }
                timestamp=SystemClock.elapsedRealtime();
                now=result;
                error=now==null?"Couldn’t read playback":"";
                due=timestamp+(now==null?6500:3500);
                draw();
            });
        });
    }

    private void build() {
        empty=a.col(); empty.setBackground(a.box(PANEL,BORDER,17)); a.pad(empty,20,25,20);
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        a.add(empty,new Icon(a,"radio",MINT,42),58,58);
        a.gap(empty,12); empty.addView(a.title("Sonos controls",21)); a.gap(empty,8);
        hint=a.text("",14,SUB,"sans-serif"); hint.setGravity(Gravity.CENTER);
        empty.addView(hint); a.gap(empty,18);
        TextView open=a.label("Go to speakers",15,SOFT); open.setGravity(Gravity.CENTER);
        open.setBackground(a.touch(TILE,TILE_EDGE,12));
        a.button(open,"Go to speakers",v->a.showMixer());
        a.add(empty,open,MATCH_PARENT,48); root.addView(empty);
        card=a.col(); root.addView(card);
        LinearLayout player=a.col();
        player.setBackground(SoYesArt.player(a,false)); a.pad(player,17,9,6);
        card.addView(player);

        LinearLayout header=a.row();
        roomLine=a.row(); roomLine.setBackground(a.touch(0,0,10));
        a.add(roomLine,new Icon(a,"group",MINT,21),22,24);
        a.gap(roomLine,8);
        room=a.title("",a.getResources().getConfiguration().screenWidthDp<350?17:20); a.ellipsise(room);
        LinearLayout.LayoutParams name=a.lp(WRAP_CONTENT,WRAP_CONTENT); name.weight=1;
        roomLine.addView(room,name);
        a.gap(roomLine,4);
        a.add(roomLine,new Icon(a,"chevron",MINT,18),20,24);
        a.button(roomLine,"Add or remove rooms",v->manageRooms());
        FrameLayout slot=new FrameLayout(a);
        slot.addView(roomLine,new FrameLayout.LayoutParams(WRAP_CONTENT,MATCH_PARENT,Gravity.START));
        a.flex(header,slot,48); a.gap(header,6);
        status=a.row(); a.pad(status,10,6,6);
        statusDot=new Icon(a,"dot",GREEN,8); a.add(status,statusDot,9,10); a.gap(status,6);
        state=a.mono("",11,GREEN); state.setLetterSpacing(.035f); status.addView(state);
        header.addView(status); player.addView(header);
        a.gap(player,11);

        LinearLayout detail=a.row();
        int size=a.getResources().getConfiguration().screenWidthDp<365 ? 82:96;
        FrameLayout frame=artFrame(size); cover=(ImageView)frame.getChildAt(1);
        sourceIcon=(Glyph)frame.getChildAt(0);
        a.add(detail,frame,size,size); a.gap(detail,15);
        LinearLayout meta=a.col();
        title=a.title("",21); title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
        artist=a.label("",15,SOFT); a.ellipsise(artist);
        album=a.text("",13,SUB,"sans-serif"); a.ellipsise(album);
        meta.addView(title); a.pad(artist,0,6,0); meta.addView(artist); a.pad(album,0,4,0); meta.addView(album);
        a.flex(detail,meta,WRAP_CONTENT);
        player.addView(detail);
        a.gap(player,14);

        timeline=a.col();
        scrub=new WaveformBar(a);
        a.add(timeline,scrub,MATCH_PARENT,54);
        scrub.setOnSeekBarChangeListener(new Slider(){
            @Override public void onStartTrackingTouch(SeekBar b){
                scrubbing=true;dragTrack=currentTrack;elapsed.setTextColor(MINT);
            }
            @Override public void onStopTrackingTouch(SeekBar b) {
                scrubbing=false;elapsed.setTextColor(SUB);
                if(!scrub.cancelled() && !dragTrack.isEmpty() && dragTrack.equals(currentTrack))
                    seek(b.getProgress());
                else if(!dragTrack.equals(currentTrack))draw();
                else updateTime();
            }
            @Override public void onProgressChanged(SeekBar b,int value,boolean user) {
                if (!user || scrubbing && !dragTrack.equals(currentTrack))return;
                elapsed.setText(clock(value));
                if(!scrubbing)seek(value);
            }
        });
        player.addView(timeline);
        podcastControls=a.row();
        podcastControls.setVisibility(View.GONE);
        podcastStep("−15 s","Back 15 seconds",-15);
        a.add(podcastControls,PodcastJump.button(a,"Jump to",this::choosePodcastTime),WRAP_CONTENT,WRAP_CONTENT);
        podcastStep("+30 s","Forward 30 seconds",30);
        player.addView(podcastControls);

        controls=a.row(); controls.setGravity(Gravity.CENTER);
        elapsed=a.mono("0:00",12,SUB);
        duration=a.mono("0:00",12,SUB);
        duration.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        for(TextView t:new TextView[]{elapsed,duration}){
            t.setMaxLines(1);
            t.setAutoSizeTextTypeUniformWithConfiguration(a.dp(9),a.dp(12),1,android.util.TypedValue.COMPLEX_UNIT_PX);
        }
        back=new Glyph("previous",SOFT,26);
        next=new Glyph("next",SOFT,26);
        centre=new Glyph("play",DEEP,29); centre.setBackground(a.touch(MINT,0,32));
        for(View v:new View[]{back,next}) v.setBackground(a.touch(0,0,28));
        a.button(back,"Previous track",v->skip(false));
        a.button(next,"Next track",v->skip(true));
        a.button(centre,"Play",v->togglePlayback());
        int width=a.getResources().getConfiguration().screenWidthDp;
        int space=Math.max(1,Math.min(22,(width-332)/3));
        a.flex(controls,elapsed,44);
        a.add(controls,back,48,48); a.gap(controls,space);
        a.add(controls,centre,56,56); a.gap(controls,space);
        a.add(controls,next,48,48);
        a.flex(controls,duration,44);
        a.pad(controls,0,8,7); player.addView(controls);

        volumeLine=a.row();
        Icon sound=new Icon(a,"volume",MINT,22);
        sound.setBackground(a.touch(0,0,20));
        a.button(sound,"Show room mixer",v->manageRooms());
        volume=new Level(a,false); volumeValue=a.mono("",14,SOFT);
        volumeValue.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        a.add(volumeLine,sound,42,48); a.flex(volumeLine,volume,48);
        a.add(volumeLine,volumeValue,32,48);
        volume.setOnSeekBarChangeListener(new Slider(){
            @Override public void onStartTrackingTouch(SeekBar b){adjusting=true;dragKey=volumeKey();}
            @Override public void onStopTrackingTouch(SeekBar b){
                adjusting=false;
                if (connected() && dragKey.equals(volumeKey())) house.setVolume(dragKey,b.getProgress(),true);
                updateVolume();
            }
            @Override public void onProgressChanged(SeekBar b,int value,boolean user){
                if (!user || !connected() || adjusting && !volumeKey().equals(dragKey)) return;
                volumeValue.setText(String.valueOf(value));
                house.setVolume(volumeKey(),value,!adjusting);
            }
        });
        player.addView(volumeLine);

        buildPreview();
        a.gap(card,17);
        LinearLayout heading=a.row(); a.flex(heading,a.title("My Sonos",21),WRAP_CONTENT);
        TextView mixer=a.label("Room mixer",14,MINT);
        a.pad(mixer,6,0,0); mixer.setBackground(a.touch(0,0,9));
        a.button(mixer,"Room mixer",v->manageRooms()); a.add(heading,mixer,WRAP_CONTENT,36);
        card.addView(heading); a.gap(card,8);
        LinearLayout library=a.col(); library.setBackground(a.box(PANEL,BORDER,17)); card.addView(library);
        episodeLink=entry(library,"podcast","Episodes",a::openPodcastPlayer);
        queueLink=entry(library,"queue","Queue",()->browse(Collection.QUEUE));
        entry(library,"heart","Favourites",()->browse(Collection.FAVOURITES));
        entry(library,"tuner","Radio stations",()->browse(Collection.RADIO));
        entry(library,"equaliser","Sound settings",this::rooms);
        card.setVisibility(View.GONE);
    }

    private View entry(LinearLayout menu,String type,String txt,Runnable tap) {
        LinearLayout line=a.row(); line.setMinimumHeight(a.dp(56));
        a.pad(line,16,9,9); line.setBackground(a.touch(0,0,15));
        a.add(line,new Glyph(type,MINT,22),24,24); a.gap(line,13);
        TextView label=a.label(txt,16,INK); a.ellipsise(label); a.flex(line,label,WRAP_CONTENT);
        Icon more=new Icon(a,"chevron",FAINT,18); more.setRotation(-90);
        a.add(line,more,20,24); a.button(line,txt,v->tap.run());
        LinearLayout wrapper=a.col();wrapper.addView(line);
        if(!"equaliser".equals(type))a.divider(wrapper);
        menu.addView(wrapper);return wrapper;
    }

    private FrameLayout artFrame(int size) {
        int radius=size>=80?13:8;
        FrameLayout f=new SoYesArt.Cover(a,radius);
        f.setBackground(a.box(TILE,TILE_EDGE,radius));
        f.addView(new Glyph("record",MINT,size*3/5),new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT));
        ImageView image=new ImageView(a); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        f.addView(image,new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT));
        return f;
    }

    private static abstract class Slider implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar b) {}
        @Override public void onStopTrackingTouch(SeekBar b) {}
    }
    private String volumeKey(){
        return house.size(house.selected)>1 ? House.GROUP : house.selected;
    }
    private void updateVolume() {
        if(adjusting) return;
        String key=volumeKey();
        Integer level=house.levels.get(key);
        volume.setContentDescription(House.GROUP.equals(key)?"Group volume":"Room volume");
        volume.setEnabled(level!=null);
        volume.setProgress(level==null?0:level);
        volumeValue.setText(level==null?"–":level.toString());
    }
    private static String clock(int total) { return PodcastJump.time(total); }
    private boolean capture() {
        StreamService.Session s=StreamService.active;
        return s!=null && s.room.id.equals(house.selected);
    }
    private boolean playing() {return now!=null && "PLAYING".equals(now.state);}
    private boolean tv() {return now!=null && (now.uri.startsWith("x-sonos-htastream:") || now.trackUri.startsWith("x-sonos-htastream:"));}
    private boolean radio() {return now!=null && (now.uri.startsWith("x-rincon-mp3radio:")
            || now.uri.startsWith("x-sonosapi-stream:") || now.uri.startsWith("x-sonosapi-radio:"));}
    private static void enable(View v,boolean value) {v.setEnabled(value);v.setAlpha(value?1f:.38f);}
    private void draw() {
        boolean capture=capture();
        boolean running=playing() || capture;
        boolean endedStream=!capture && now!=null && now.uri.startsWith("x-rincon-mp3radio://")
                && now.uri.matches(".*/[a-f0-9]{32}[.]mp3") && !playing();
        boolean loaded=now!=null && !endedStream && (!now.uri.isEmpty() || !now.trackUri.isEmpty() || playing());
        String badge=changing?"WAIT":capture?"LIVE":now==null?(error.isEmpty()?"READING":"OFFLINE"):
                playing()?"PLAYING":now.state.startsWith("PAUSED")?"PAUSED":
                now.state.equals("TRANSITIONING")?"STARTING":"IDLE";
        int colour=running?GREEN:SOFT;
        state.setText(badge); state.setTextColor(colour); statusDot.set("dot",colour);
        status.setBackground(a.box(running?SELECTED:TILE,running?SELECTED_EDGE:TILE_EDGE,20));
        String name=now==null?"":now.title;
        String by=now==null?"":now.artist;
        String extra=now==null?"":now.album;
        String url=now==null?"":now.art;
        PodPlayer podcast=podcast();
        Entry remote=loaded && !capture && podcast==null && !tv() && error.isEmpty()?
                MusicHistory.original(now.trackUri):null;
        String fallback="";
        sourceIcon.set(capture || endedStream?"wave":podcast!=null?"podcast":tv()?"tv":radio()?"tuner":"record",MINT);
        if (endedStream) {
            name="Stream ended"; by="Start on Stream tab"; extra=""; url="";
        } else if (capture) {
            name="Phone audio"; by="SoYes"; extra="Live stream"; url="";
        } else if (podcast!=null && podcast.current!=null) {
            PodcastStore.Episode episode=podcast.current;
            name=episode.title; by=episode.show;
            extra=podcast.bridging?"Local relay":"Podcast";
            url=episode.art; fallback=episode.showArt;
            if (now.duration<=0) now.duration=podcast.duration>0?podcast.duration:episode.duration;
            if (now.position<0) now.position=podcast.position;
        } else if (tv()) {
            name="TV audio"; by=house.leader().name; extra=""; url="";
        } else if (!error.isEmpty()) {
            name=error; by="Check the room connection";
        } else if(now==null) {
            name="Reading playback…"; by="";
        } else if (remote!=null) {
            name=remote.title;by=remote.artist;extra=remote.album;url=remote.art;
            if(now.duration<=0 && remote.duration>0)now.duration=remote.duration;
        } else if (name.isEmpty()) {
            name=!loaded?"Nothing playing":radio()?"Radio":now.uri.startsWith("x-rincon-queue:")?"Sonos queue":"Sonos audio";
            if(!loaded) by="Choose music below";
        }
        title.setText(name);
        artist.setText(by); artist.setVisibility(by.isEmpty()?View.GONE:View.VISIBLE);
        album.setText(extra); album.setVisibility(extra.isEmpty() || extra.equals(by)?View.GONE:View.VISIBLE);
        String track=remote!=null?remote.uri:now==null?"":now.trackUri;
        boolean library=loaded && !capture && podcast==null && !tv() && error.isEmpty() &&
                MusicHistory.library(track);
        String artKey=url+"\n"+fallback+(library?"\n"+track+"\n"+by+"\n"+extra:"");
        if(!artwork.equals(artKey)){
            artwork=artKey;
            if(library)Artwork.music(cover,url,by,extra,track,96);
            else Artwork.load(cover,url,fallback,96);
        }
        bindCoverSave(library,remote);
        boolean episode=podcast!=null && podcast.current!=null;
        podcastControls.setVisibility(episode?View.VISIBLE:View.GONE);
        if (episode) for(int i=0;i<podcastControls.getChildCount();i++)
            enable(podcastControls.getChildAt(i),!changing);
        boolean seekable=loaded && !tv() && !capture && !radio() && now.duration>0 && now.position>=0;
        timeline.setVisibility(seekable?View.VISIBLE:View.GONE);
        elapsed.setVisibility(seekable || episode?View.VISIBLE:View.INVISIBLE);
        duration.setVisibility(seekable || episode?View.VISIBLE:View.INVISIBLE);
        if (episode && !seekable) { duration.setText("–:––"); updateTime(); }
        String identity=seekable?selected+"\n"+now.uri+"\n"+now.trackUri+"\n"+now.track+"\n"+now.duration:"";
        if(!currentTrack.equals(identity)){
            currentTrack=identity;
            if(!seekable)resetTimeline();
            else waveform.bind(now,podcast);
        }
        scrub.setEnabled(seekable && !changing);
        if(seekable && !scrubbing) {
            scrub.setMax(now.duration);
            scrub.setKeyProgressIncrement(10);
            duration.setText(clock(now.duration)); updateTime();
        }
        controls.setVisibility(tv() && !capture?View.GONE:View.VISIBLE);
        boolean canSkip=loaded && !capture && !radio() && !changing;
        back.setContentDescription(podcast!=null?"Previous episode":"Previous track");
        next.setContentDescription(podcast!=null?"Next episode":"Next track");
        enable(back,canSkip && (podcast==null || !podcast.busy && podcast.hasPreviousEpisode()));
        enable(next,canSkip && (podcast==null || !podcast.busy && podcast.hasNextEpisode()));
        episodeLink.setVisibility(podcast==null?View.GONE:View.VISIBLE);
        updatePreview();
        enable(centre,capture || (loaded && !changing));
        boolean stop=capture || running && radio();
        centre.set(stop?"stop":running?"pause":"play",DEEP);
        centre.setContentDescription(stop?capture?"Stop streaming":"Stop radio":running?"Pause":"Play");
    }
    private int currentSecond() {
        long millis=playing()?Math.max(0,SystemClock.elapsedRealtime()-timestamp):0;
        int position=Math.max(0,now.position)+(int)(millis/1000);
        return now.duration>0?Math.min(now.duration,position):position;
    }
    private void updateTime() {
        if(now==null || scrubbing || elapsed.getVisibility()!=View.VISIBLE) return;
        int current=currentSecond();
        elapsed.setText(clock(current));
        if(timeline.getVisibility()!=View.VISIBLE) return;
        long millis=playing()?Math.max(0,SystemClock.elapsedRealtime()-timestamp):0;
        scrub.position(current,(millis%1000)/1000f);
        scrub.describe(elapsed.getText().toString(),duration.getText().toString());
    }
    private void resetTimeline(){
        currentTrack=dragTrack="";scrubbing=false;
        elapsed.setTextColor(SUB);
        waveform.cancel();
    }
    void waveformChanged(){
        resetTimeline();
        if(visible && connected())draw();
    }

    private PodPlayer podcast(){
        if(now==null || now.uri.isEmpty() || capture())return null;
        PodPlayer player=PodPlayer.get(a);
        Room destination=player.target;
        return player.remote && destination!=null && destination.id.equals(house.selected)
                && player.ownsRemote(now.uri)?player:null;
    }
    private void podcastStep(String label,String description,int delta) {
        TextView step=a.label(label,15,SOFT);
        step.setGravity(Gravity.CENTER);
        step.setBackground(a.touch(0,0,16));
        a.button(step,description,v->{ if (podcast()!=null) seek(currentSecond()+delta); });
        a.flex(podcastControls,step,48);
    }
    private void choosePodcastTime() {
        PodPlayer p=podcast();
        if (p==null || changing) return;
        int session=p.requestId(), view=generation;
        PodcastJump.show(a,this::showSheet,false,currentSecond(),()->now==null?0:now.duration,seconds->{
            if (!visible || view!=generation || p!=podcast() || session!=p.requestId() || !selected.equals(key())) {
                toast("Playback changed. Choose a time again.");
                return;
            }
            seek(seconds);
        });
    }
    private void skip(boolean forward){
        PodPlayer player=podcast();
        if(player!=null){
            if(player.busy)return;
            if(forward)player.nextEpisode(); else player.previousEpisode();
            due=0;
        }else if(forward)transport("Next",r->Sonos.next(r.ip));
        else transport("Previous",r->Sonos.previous(r.ip));
    }

    /** Keep grouping controls and volume on this tab, sharing Stream's fader
     * implementation and all its existing cross-group confirmation checks. */
    private void manageRooms(){
        if(!connected())return;
        LinearLayout panel=a.col();
        a.pad(panel,10,6,0);
        roomHint=a.label("",14,SOFT);
        a.pad(roomHint,16,4,12);panel.addView(roomHint);
        a.listening.actions(panel, this::closeSheet);
        roomPanel=a.col();
        ScrollView scroll=new ScrollView(a);
        scroll.addView(roomPanel);
        panel.addView(scroll);
        roomStructure="";
        roomSheet=showSheet(new AlertDialog.Builder(a).setTitle("Rooms")
                .setView(panel).setPositiveButton("Done",null)
                .setNeutralButton("Choose group",(d,i)->a.choose()));
        updateRooms();
    }
    private void updateRooms(){
        if(roomSheet==null || roomSheet!=sheet || !roomSheet.isShowing())return;
        roomHint.setText(house.busy.isEmpty()?house.size(house.selected)+" of "+house.rooms.size()+" selected":house.busy+"…");
        roomSheet.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(house.busy.isEmpty() && StreamService.active==null);
        StringBuilder b=new StringBuilder(house.selected);
        for(Room r:house.rooms)b.append('|').append(r.id).append(r.name).append(r.coordinator);
        String signature=b.toString();
        if(!signature.equals(roomStructure)){
            roomStructure=signature;
            roomPanel.removeAllViews();
            roomFaders.clear();
            List<Room> list=new ArrayList<>(house.rooms);
            list.sort((first,second)->Integer.compare(priority(first),priority(second)));
            if(house.size(house.selected)>1){
                LinearLayout group=a.col();
                group.setBackground(a.box(0xff113633,0,15));
                roomFaders.add(a.new Fader(group,null));
                roomPanel.addView(group);a.gap(roomPanel,4);
            }
            for(Room r:list){
                if(!r.id.equals(house.selected))a.divider(roomPanel);
                roomFaders.add(a.new Fader(roomPanel,r));
            }
        }
        for(MainActivity.Fader f:roomFaders)f.update();
    }

    /** Only query the ten neighbouring tracks, never the whole queue on
     * each transport refresh. A late response must not replace a newer room. */
    private void buildPreview(){
        queuePreview=a.col();card.addView(queuePreview);
        queuePreview.setVisibility(View.GONE);
        a.gap(queuePreview,14);
        LinearLayout header=a.row();
        boolean compact=a.getResources().getConfiguration().screenWidthDp<390;
        LinearLayout info=compact?a.col():a.row();
        if(!compact && a.getResources().getConfiguration().screenWidthDp>=405){
            a.add(info,new Icon(a,"queue",MINT,20),21,23);a.gap(info,7);
        }
        info.addView(a.title("Queue",compact?19:21));a.gap(info,compact?2:7);
        queuePosition=a.label("",compact?12:13,SUB);a.ellipsise(queuePosition);
        info.addView(queuePosition);
        a.button(info,"Queue",v->browse(Collection.QUEUE));
        a.flex(header,info,WRAP_CONTENT);a.gap(header,4);

        shuffleControl=a.row();shuffleControl.setGravity(Gravity.CENTER);
        shuffleControl.setMinimumWidth(a.dp(compact?116:129));
        shuffleIcon=new Glyph("shuffle",MINT,18);
        a.add(shuffleControl,shuffleIcon,20,22);a.gap(shuffleControl,5);
        shuffleLabel=a.label("Shuffle queue",compact?12:13,SOFT);
        shuffleControl.addView(shuffleLabel);
        a.pad(shuffleControl,compact?8:11,0,0);
        a.button(shuffleControl,"Shuffle queue",v->toggleShuffle());
        a.add(header,shuffleControl,WRAP_CONTENT,40);a.gap(header,compact?10:15);

        LinearLayout all=a.row();
        all.addView(a.label("View all",14,MINT));a.gap(all,3);
        Icon arrow=new Icon(a,"chevron",MINT,17);arrow.setRotation(-90);
        a.add(all,arrow,18,23);
        a.button(all,"View full queue",v->browse(Collection.QUEUE));
        a.add(header,all,WRAP_CONTENT,44);
        a.add(queuePreview,header,MATCH_PARENT,WRAP_CONTENT);a.gap(queuePreview,7);
        neighbours=a.col();neighbours.setBackground(a.box(PANEL,BORDER,16));queuePreview.addView(neighbours);
    }
    private void clearPreview(){
        previewTicket++;
        if(previewTask!=null)previewTask.cancel(true);
        previewTask=null;
        preview=null;
        previewTrack=previewCount=0;previewDue=0;
        queuePosition.setText("");
        neighbours.removeAllViews();
    }
    private boolean queued(){
        return !capture() && now!=null && now.uri.startsWith("x-rincon-queue:") && now.track>0;
    }
    private void drawShuffle(){
        boolean known=now.queueMode!=null;
        boolean on=known && now.queueMode.shuffled();
        shuffleControl.setSelected(on);
        shuffleControl.setBackground(a.touch(on?MINT:TILE,on?0:TILE_EDGE,13));
        shuffleIcon.set("shuffle",on?DEEP:MINT);
        shuffleLabel.setTextColor(on?DEEP:SOFT);
        shuffleLabel.setText(!known?"Check shuffle":on?"Shuffle on":"Shuffle queue");
        String action=known?(on?"Turn off queue shuffle":"Shuffle entire queue"):"Read queue shuffle setting";
        shuffleControl.setContentDescription(action);
        shuffleControl.setTooltipText(action);
        enable(shuffleControl,!changing && house.busy.isEmpty());
    }
    private void toggleShuffle(){
        if(!queued() || changing || !house.busy.isEmpty())return;
        if(now.queueMode==null){
            // Never guess the current setting if the speaker did not report it.
            due=0;poll();toast("Checking Sonos shuffle setting…");return;
        }
        boolean enabled=!now.queueMode.shuffled();
        Sonos.QueueMode[] result=new Sonos.QueueMode[1];
        commit(house.leader(),"Shuffle queue",r->result[0]=Sonos.shuffleQueue(r,enabled),()->{
            if(!queued())return;
            now.queueMode=result[0];
            if(now.queueMode.shuffled()!=enabled)toast("Sonos hasn’t confirmed the change yet.");
            else if(!enabled)toast("Queue shuffle off");
            else if(now.queueMode==Sonos.QueueMode.SHUFFLE_REPEAT_ONE)
                toast("Shuffle on. Repeat one is still active.");
            else toast("Shuffling the entire Sonos queue");
        });
    }
    private void updatePreview(){
        boolean queued=queued();
        queuePreview.setVisibility(queued?View.VISIBLE:View.GONE);
        queueLink.setVisibility(queued?View.GONE:View.VISIBLE);
        if(!queued){
            if(previewTrack!=0)clearPreview();
            return;
        }
        drawShuffle();
        if(!visible || opening || !connected() || changing)return;
        int track=now.track;
        if(previewTrack!=track){
            clearPreview();
            previewTrack=track;
            queuePosition.setText(now.tracks>=track?track+" of "+now.tracks:"Track "+track);
        }
        if (previewTask!=null || (previewCount==now.tracks && SystemClock.elapsedRealtime()<previewDue))return;
        int ticket=++previewTicket;
        previewCount=now.tracks;
        int totalHint=now.tracks>=track || preview==null?now.tracks:preview.total;
        Room r=house.leader();
        previewTask=reads.submit(()->{
            QueuePage found=null;
            try {found=Sonos.queuePreview(r.ip,track,totalHint);}catch(IOException ignored){}
            final QueuePage result=found;
            ui.post(()->{
                if(ticket!=previewTicket)return;
                previewTask=null;
                if(!current(r)||!queued()||now.track!=track)return;
                if(previewCount!=now.tracks){updatePreview();return;}
                boolean ok=result!=null;
                previewDue=SystemClock.elapsedRealtime()+(ok?14000:4000);
                if(ok)presentQueue(result);
                else if(preview==null)queuePosition.setText("Tap to open");
            });
        });
    }
    private void presentQueue(QueuePage page){
        if(!queued())return;
        int current=now.track;
        queuePosition.setText(current+" of "+page.total);
        if(preview!=null && preview.total==page.total && preview.items.size()==page.items.size()){
            boolean match=true;
            for(int i=0;i<page.items.size();i++){
                Item before=preview.items.get(i),after=page.items.get(i);
                if(!same(before,after)||!before.subtitle.equals(after.subtitle)||!before.art.equals(after.art)){
                    match=false;break;
                }
            }
            if(match)return;
        }
        preview=page;
        neighbours.removeAllViews();
        Room room=house.leader();
        for(Item item:page.items){
            boolean active=item.index==current;
            if(neighbours.getChildCount()>0)a.divider(neighbours);
            LinearLayout row=a.row();a.pad(row,10,7,7);
            row.setBackground(a.touch(active?SELECTED:0,active?SELECTED_EDGE:0,12));
            if(active)a.add(row,new Icon(a,"wave",MINT,20),27,27);
            else {
                TextView index=a.mono(String.valueOf(item.index),item.index>=1000?10:12,FAINT);
                index.setGravity(Gravity.CENTER);
                a.add(row,index,item.index>=1000?35:27,27);
            }
            a.gap(row,7);
            FrameLayout art=artFrame(40);
            Entry remote=MusicHistory.original(item.uri);
            if(remote==null)Artwork.queue((ImageView)art.getChildAt(1),item,40);
            else Artwork.music((ImageView)art.getChildAt(1),remote,40);
            a.add(row,art,40,40);a.gap(row,11);
            LinearLayout copy=a.col();
            String title=remote==null?item.title:remote.title;
            String subtitle=remote==null?item.subtitle:remote.artist;
            TextView name=a.label(title,15,active?MINT:INK);a.ellipsise(name);copy.addView(name);
            if(!subtitle.isEmpty()){
                a.gap(copy,3);
                TextView sub=a.text(subtitle,13,SUB,"sans-serif");a.ellipsise(sub);copy.addView(sub);
            }
            a.flex(row,copy,WRAP_CONTENT);
            if(active){
                a.gap(row,6);
                row.addView(a.label("Now",12,MINT));
            }else a.add(row,new Icon(a,"play",SUB,15),29,27);
            // Queue neighbours are in saved order, even when the next track is random.
            String desc=active?"Restart ":"Play queue track "+item.index+", ";
            a.button(row,desc+title,v->{
                if(queued() && preview==page && current==now.track)play(room,Collection.QUEUE,item);
            });
            if(remote!=null || MusicHistory.library(item.uri))bindSave(row,item);
            neighbours.addView(row);
        }
    }

    private static final View.AccessibilityDelegate SAVE_LABEL=new View.AccessibilityDelegate(){
        @Override public void onInitializeAccessibilityNodeInfo(View host,AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(host,info);
            info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK,"Add to playlist"));
        }
    };
    private void bindSave(View view,Item item){
        view.setOnLongClickListener(v->{saveTrack(item);return true;});
        view.setAccessibilityDelegate(SAVE_LABEL);
    }
    private void bindCoverSave(boolean library,Entry remote){
        if(library){
            cover.setContentDescription("Album cover, "+(remote==null?now.title:remote.title));
            bindSave(cover,new Item(now.title,now.artist,now.art,now.trackUri,"",now.track,
                    now.artist,now.album,now.duration));
        }else if(cover.isLongClickable()){
            cover.setOnLongClickListener(null);
            cover.setLongClickable(false);
            cover.setAccessibilityDelegate(null);
            cover.setContentDescription(null);
        }
    }
    private void saveTrack(Item item){
        // Capture before opening the chooser. The queue can move on or the
        // relay can finish while the listener is picking a playlist.
        Entry remote=MusicHistory.original(item.uri);
        String stable=remote==null?item.uri:remote.uri;
        if(!MusicHistory.library(stable)){
            toast("Only music library tracks can be added to a SoYes playlist.");
            return;
        }
        if(!MusicHistory.belongs(MusicHistory.scope(a),stable)){
            toast("Switch to this song’s music library to save it.");
            return;
        }
        new PlaylistPicker(a,this::queuePopup).choose("",stable,id->{
            WaveLists lists=WaveLists.get(a);
            WaveLists.Listing target=lists.find(id);
            if(target==null){toast("That playlist no longer exists.");return;}
            LibraryIndex index=a.musicIndex();
            reads.execute(()->{
                int count;
                try{
                    Entry track=remote==null?WaveLists.fromQueue(item,index):remote;
                    count=track==null?-1:lists.add(id,java.util.Collections.singletonList(track));
                }catch(RuntimeException failure){count=-1;}
                String result=PlaylistPicker.confirmation(count,target.name);
                ui.post(()->toast(result));
            });
        });
    }

    private interface Action {void call(Room room) throws Exception;}
    private void toast(String message){
        if (visible && !a.isFinishing()) Toast.makeText(a,message,Toast.LENGTH_LONG).show();
    }
    private boolean current(Room room) {
        if (!visible || !connected() || room==null || !key().equals(selected)) return false;
        Room actual=house.find(room.id);
        return actual!=null && room.ip.equals(actual.ip);
    }
    private void transport(String label,Action action) {
        Room room=house.leader();
        String source=now==null?"":now.uri;
        boolean player=now!=null && !tv() && !capture() && podcast()==null && !source.isEmpty();
        commit(room,label,action,()->{
            if(player && !MusicWatch.refresh(room))MusicWatch.start(a,room,source);
        });
    }
    private void commit(Room r,String label,Action action,Runnable done) {
        commit(r,label,action,done,null);
    }
    private void commit(Room r,String label,Action action,Runnable done,Runnable failed) {
        if (!current(r)) {toast("The room changed. Check the selected room and try again.");return;}
        if (changing) {toast("Wait for the current change to finish.");return;}
        changing=true;
        revision++;
        draw();
        int view=generation;
        commands.execute(()->{
            String fault="";
            try { action.call(r); }
            catch(Exception e) {
                String message=e.getMessage();
                if (e instanceof Changed) fault=message;
                else if (message!=null && message.contains("UPnP"))
                    fault=label+" isn’t available for this source or speaker.";
                else fault="Couldn’t "+label.toLowerCase(Locale.UK)+". Check the connection and try again.";
            }
            final String result=fault;
            ui.post(()->{
                changing=false;
                due=0;
                if(view!=generation || !current(r)) return;
                if (!result.isEmpty()) {
                    if (failed!=null) failed.run();
                    else toast(result);
                }
                else if(done!=null) done.run();
                previewDue=0;
                draw();
                poll();
            });
        });
    }
    private void seek(int seconds) {
        if (now==null || changing || !connected() || !selected.equals(key())) return;
        PodPlayer p=podcast();
        if (p!=null) {
            // Use the same URI guard, serialized requests and saved progress as the
            // podcast player. Ignore any room reading issued before this jump.
            revision++;
            podcastSeek=p.requestId();
            int target=Math.max(0,now.duration>0?Math.min(seconds,now.duration-1):seconds);
            now.position=target;
            timestamp=SystemClock.elapsedRealtime();
            due=timestamp+600;
            p.seek(target);
            updateTime();
            return;
        }
        if (now.duration<=0 || currentTrack.isEmpty()) return;
        // Keep the thumb at the chosen time until the coordinator confirms it.
        int old=now.position;
        long observed=timestamp;
        Now track=now;
        now.position=seconds;timestamp=SystemClock.elapsedRealtime();
        commit(house.leader(),"Seek",r->Sonos.seek(r.ip,seconds),()->MusicWatch.refresh(house.leader()),()->{
            if(now==track){now.position=old;timestamp=observed;}
            toast("Couldn’t seek on this source.");
        });
    }
    private void togglePlayback() {
        if(capture()) {
            a.stopStream();
            due=0;
            return;
        }
        if(now==null) return;
        if (playing()) {
            if(radio()) transport("Stop radio",r->Sonos.stop(r.ip));
            else transport("Pause",r->Sonos.pause(r.ip));
        } else transport("Play",r->Sonos.resume(r.ip));
    }

    private enum Collection {
        QUEUE("Queue","Nothing queued in this room."),
        FAVOURITES("Favourites","No saved favourites are available on this system."),
        RADIO("Radio stations","No saved radio stations. Try Favourites for stations saved there.");
        final String label, empty;
        Collection(String label,String empty){this.label=label;this.empty=empty;}
        List<Item> library(String ip) throws IOException {
            return this==FAVOURITES?Sonos.favourites(ip):Sonos.radios(ip);
        }
    }
    private static final class Changed extends IOException {Changed(String s){super(s);}}

    private void cancelRead() {
        if (sheetRead!=null) sheetRead.cancel(true);
        sheetRead=null;
    }
    private void closeSheet() {
        cancelRead();
        if(queueDialog!=null)queueDialog.dismiss();
        queueDialog=null;
        if(sheet!=null) sheet.dismiss();
        sheet=null;
    }
    // Keep the full queue (including its current page and scroll position) underneath
    // the row menu and playlist chooser. Only transport changes close the queue itself.
    private AlertDialog queueDialog;
    private AlertDialog queuePopup(AlertDialog.Builder builder){
        if(queueDialog!=null)queueDialog.dismiss();
        AlertDialog dialog=builder.create();
        queueDialog=dialog;
        dialog.setOnDismissListener(ignored->{if(queueDialog==dialog)queueDialog=null;});
        dialog.show();
        return dialog;
    }
    private AlertDialog showSheet(AlertDialog.Builder b) {
        closeSheet();
        final AlertDialog d=b.create();
        sheet=d;
        d.setOnDismissListener(dialog->{ if(sheet==d) { cancelRead(); sheet=null; } });
        d.show();
        return d;
    }
    private TextView loading() {
        TextView t=a.label("Loading…",14,SUB); t.setGravity(Gravity.CENTER);
        t.setLineSpacing(a.dp(3),1); a.pad(t,18,28,28);
        return t;
    }
    private static final int QUEUE_PAGE=64;
    private void browse(Collection section) {
        int focus=section==Collection.QUEUE && queued()?now.track:1;
        browse(section,focus);
    }
    private void browse(Collection section,int focus) {
        final Room r=house.leader();
        if(!current(r)) return;
        final LinearLayout body=a.col();
        TextView message=loading(); body.addView(message);
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle(section.label)
                .setView(body).setPositiveButton("Done",null);
        if (section==Collection.QUEUE)b.setNeutralButton("Clear queue",null);
        final AlertDialog d=showSheet(b);
        Button clear=d.getButton(AlertDialog.BUTTON_NEUTRAL);
        if(clear!=null) clear.setVisibility(View.GONE);
        sheetRead=reads.submit(()->{
            QueuePage result=null;
            try{
                if(section==Collection.QUEUE){
                    int start=(focus-1)/QUEUE_PAGE*QUEUE_PAGE;
                    result=Sonos.queuePage(r.ip,start,QUEUE_PAGE);
                    // A just-removed item may have been the last one on its page.
                    if(result.items.isEmpty() && result.total>0 && start>=result.total)
                        result=Sonos.queuePage(r.ip,(result.total-1)/QUEUE_PAGE*QUEUE_PAGE,QUEUE_PAGE);
                }else{
                    List<Item> library=section.library(r.ip);
                    result=new QueuePage(library,library.size(),"");
                }
            }catch(IOException ignored){}
            final QueuePage page=result;
            ui.post(()->{
                if(sheet!=d || !d.isShowing() || !current(r)) return;
                if(page==null) {
                    message.setText("Couldn’t load "+section.label.toLowerCase(Locale.UK)+
                            " from "+r.name+". Tap here to retry.");
                    a.button(message,message.getText().toString(),v->browse(section,focus));
                    return;
                }
                List<Item> rows=page.items;
                if(rows.isEmpty()) {message.setText(section.empty);return;}
                body.removeAllViews();
                ListView list=new ListView(a);
                list.setDivider(null);
                list.setAdapter(new Items(r,section,page));
                list.setOnItemClickListener((parent,v,pos,id)->play(r,section,rows.get(pos)));
                boolean paged=page.total>rows.size();
                if(paged)queuePager(body,page);
                int max=Math.max(170,(int)(a.getResources().getConfiguration().screenHeightDp*(paged?.49f:.56f)));
                a.add(body,list,MATCH_PARENT,Math.min(max,rows.size()*67+8));
                if (section==Collection.QUEUE) {
                    list.setOnItemLongClickListener((parent,v,pos,id)->{
                        saveTrack(rows.get(pos));
                        return true;
                    });
                    clear.setVisibility(View.VISIBLE);
                    clear.setOnClickListener(v->clearQueue(r,page));
                    int from=rows.get(0).index;
                    list.setSelection(Math.max(0,Math.min(rows.size()-1,focus-from-1)));
                }
            });
        });
    }
    private void queuePager(LinearLayout body,QueuePage page){
        int from=page.items.get(0).index, to=from+page.items.size()-1;
        LinearLayout bar=a.row();a.pad(bar,12,0,0);
        Icon prev=new Icon(a,"chevron",MINT,20),next=new Icon(a,"chevron",MINT,20);
        prev.setRotation(90);next.setRotation(-90);
        a.button(prev,"Previous queue page",v->browse(Collection.QUEUE,Math.max(1,from-QUEUE_PAGE)));
        a.button(next,"Next queue page",v->browse(Collection.QUEUE,to+1));
        enable(prev,from>1);enable(next,to<page.total);
        a.add(bar,prev,43,44);
        TextView range=a.label(from+"–"+to+" of "+page.total,14,SOFT);
        range.setGravity(Gravity.CENTER);range.setBackground(a.touch(TILE,0,12));
        a.button(range,"Jump to queue position",v->jumpToQueuePage(from,page.total));
        a.flex(bar,range,40);a.add(bar,next,43,44);
        body.addView(bar);
    }
    private void jumpToQueuePage(int start,int total){
        EditText value=new EditText(a);value.setHint("1–"+total);
        value.setSingleLine();value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        value.setTextColor(INK);value.setHintTextColor(SUB);
        LinearLayout panel=a.col();a.pad(panel,21,9,0);panel.addView(value);
        AlertDialog dialog=showSheet(new AlertDialog.Builder(a).setTitle("Go to track")
                .setView(panel).setNegativeButton("Back",(d,i)->browse(Collection.QUEUE,start))
                .setPositiveButton("Go",null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int position=0;
            try{position=Integer.parseInt(value.getText().toString().trim());}catch(NumberFormatException ignored){}
            if(position<1 || position>total){value.setError("Choose a track from 1 to "+total);return;}
            browse(Collection.QUEUE,position);
        });
        value.setOnEditorActionListener((v,action,event)->dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        value.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
    private final class Items extends BaseAdapter {
        final Room room;
        final Collection section;
        final List<Item> items;
        final int total;
        Items(Room room, Collection section,QueuePage page) {
            this.room=room; this.section=section; this.items=page.items;this.total=page.total;
        }
        @Override public int getCount(){return items.size();}
        @Override public Item getItem(int pos){return items.get(pos);}
        @Override public long getItemId(int pos){return pos;}
        @Override public View getView(int pos,View recycled,ViewGroup parent) {
            Cell cell=recycled==null?new Cell(section!=Collection.RADIO):(Cell)recycled.getTag();
            Item item=getItem(pos);
            Entry remote=section==Collection.QUEUE?MusicHistory.original(item.uri):null;
            String name=remote!=null?remote.title:item.title.isEmpty()?"Untitled":item.title;
            boolean current=section==Collection.QUEUE && now!=null
                    && now.uri.startsWith("x-rincon-queue:") && now.track==item.index;
            cell.name.setText(name);
            cell.name.setTextColor(current?GREEN:INK);
            String subtitle=remote==null?item.subtitle:remote.artist, action="Play ";
            if(section==Collection.QUEUE){
                String number=current?"Now playing":Integer.toString(item.index);
                subtitle=number+(subtitle.isEmpty()?"":"  ·  "+subtitle);
            }
            if(section==Collection.FAVOURITES) {
                if(item.podcast) { subtitle="Podcast  ·  Browse episodes"; action="Browse episodes of "; }
                else if(!item.musicId.isEmpty()) { subtitle="Music library"; action="Browse "; }
                else if(item.shortcut) { action="Open "; if(subtitle.isEmpty()) subtitle="Sonos shortcut"; }
            }
            cell.subtitle.setText(subtitle);
            cell.subtitle.setVisibility(subtitle.isEmpty()?View.GONE:View.VISIBLE);
            if(cell.more!=null) {
                a.button(cell.more,"Options for "+name,v->{
                    if(section==Collection.FAVOURITES) favouriteOptions(room,item,false);
                    else options(room,item,total);
                });
                cell.more.setFocusable(false);
            }
            cell.line.setContentDescription((current?"Current track, ":"")+action+name);
            if(remote==null)Artwork.queue(cell.image,item,44);
            else Artwork.music(cell.image,remote,44);
            return cell.line;
        }
    }
    private final class Cell {
        final LinearLayout line=a.row();
        final TextView name=a.label("",15,INK);
        final TextView subtitle=a.text("",13,SUB,"sans-serif");
        final ImageView image;
        final View more;
        Cell(boolean options) {
            line.setTag(this); line.setMinimumHeight(a.dp(67));
            line.setPadding(a.dp(20),a.dp(8),a.dp(options?6:16),a.dp(8));
            FrameLayout frame=artFrame(44);
            image=(ImageView)frame.getChildAt(1);
            a.add(line,frame,44,44); a.gap(line,12);
            LinearLayout copy=a.col();
            a.ellipsise(name); a.ellipsise(subtitle); a.pad(subtitle,0,4,0);
            copy.addView(name);copy.addView(subtitle);a.flex(line,copy,WRAP_CONTENT);
            if(options) {
                more=new Glyph("more",SOFT,22); more.setBackground(a.touch(0,0,24));
                a.add(line,more,48,48);
            } else more=null;
        }
    }

    private void play(Room r, Collection section, Item item) {
        if (!current(r) || changing) return;
        // Opening a collection must leave the current source playing until a
        // particular episode, album or track has actually been selected.
        if (section==Collection.FAVOURITES) {
            if(item.podcast) openEpisodes(r,item);
            else if(!item.musicId.isEmpty()) openMusic(r,item);
            else if(item.shortcut) favouriteOptions(r,item,false);
            else playFavourite(r,item);
            return;
        }
        closeSheet(); a.changingSource();
        if (section==Collection.QUEUE) {
            commit(r,"Play queue",room->{
                verify(room,item);
                Sonos.playQueue(room.ip,room.id,item.index);
            },()->MusicWatch.start(a,r));
        } else commit(r,"Play selection",room->Sonos.playItem(room.ip,room.id,item),
                ()->MusicWatch.start(a,r,Sonos.queues(item)?"":item.uri));
    }
    private void openEpisodes(Room r,Item item) {
        if(!current(r))return;
        closeSheet();
        a.openPodcast(item.referenceTitle,item.feed);
    }
    private void openMusic(Room r,Item item) {
        if(!current(r))return;
        closeSheet();
        a.openMusic(item.referenceTitle,item.musicId);
    }
    private void playFavourite(Room r,Item item) {
        if(!current(r) || changing || item.uri.isEmpty())return;
        closeSheet(); a.changingSource();
        commit(r,"Play favourite",room->Sonos.playItem(room.ip,room.id,item),()->MusicWatch.start(a,r,Sonos.queues(item)?"":item.uri),
                ()->favouriteOptions(r,item,true));
    }
    private void favouriteOptions(Room r,Item item,boolean failed) {
        if(!current(r))return;
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle(item.title)
                .setNegativeButton("Back",(d,i)->browse(Collection.FAVOURITES));
        if (item.musicId.isEmpty() && (failed || item.uri.isEmpty() && !item.podcast)) {
            String message=failed?"Sonos couldn’t play this favourite.":"Sonos saved this as a shortcut.";
            showSheet(b.setMessage(message+" If it’s a podcast, SoYes can look up episodes by show title.")
                    .setPositiveButton("Find episodes",(d,i)->openEpisodes(r,item)));
            return;
        }
        List<String> labels=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        if (!item.musicId.isEmpty()) {
            labels.add("Open in Music");
            actions.add(()->openMusic(r,item));
        } else {
            labels.add(item.podcast?"Browse episodes":"Find podcast episodes");
            actions.add(()->openEpisodes(r,item));
        }
        if(!item.uri.isEmpty() && item.feed.isEmpty() && !failed) {
            labels.add("Play on "+r.name);
            actions.add(()->playFavourite(r,item));
        }
        showSheet(b.setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()));
    }
    private boolean same(Item first,Item second) {
        return first.index==second.index && first.uri.equals(second.uri) && first.title.equals(second.title);
    }
    private void verify(Room r,Item expected) throws IOException {
        for(Item item:Sonos.queuePage(r.ip,expected.index-1,1).items) if(same(item,expected)) return;
        throw new Changed("The queue changed. Reopen it and try again.");
    }
    private void clearQueue(Room r,QueuePage page) {
        if (!current(r)) return;
        List<Item> items=page.items;
        int first=items.get(0).index;
        showSheet(new AlertDialog.Builder(a).setTitle("Clear the queue?")
                .setMessage("This removes the full queue ("+page.total+") from "+r.name+" and may stop playback.")
                .setNegativeButton("Cancel",(d,i)->browse(Collection.QUEUE,first))
                .setPositiveButton("Clear queue",(d,i)->commit(r,"Clear queue",room->{
                    QueuePage fresh=Sonos.queuePage(room.ip,first-1,QUEUE_PAGE);
                    if(fresh.total!=page.total || !fresh.version.equals(page.version) || fresh.items.size()!=items.size())
                        throw new Changed("The queue changed. Review it before clearing.");
                    for(int n=0;n<items.size();n++) if(!same(items.get(n),fresh.items.get(n)))
                        throw new Changed("The queue changed. Review it before clearing.");
                    Sonos.clearQueue(room.ip);
                },()->toast("Queue cleared."))));
    }
    private void options(Room r,Item item,int total) {
        if (!current(r)) return;
        int pos=item.index-1;
        List<String> labels=new ArrayList<>();
        List<Integer> destination=new ArrayList<>();
        Entry remote=MusicHistory.original(item.uri);
        if(remote!=null || MusicHistory.library(item.uri)){labels.add("Add to playlist");destination.add(-1);}
        if(pos>0) { labels.add("Move up");destination.add(item.index-1); }
        if(pos+1<total) { labels.add("Move down");destination.add(item.index+1); }
        if(pos>1) { labels.add("Move to top");destination.add(1); }
        if(pos+2<total) { labels.add("Move to bottom");destination.add(total); }
        labels.add("Remove from queue");destination.add(0);
        queuePopup(new AlertDialog.Builder(a).setTitle(remote==null?item.title:remote.title)
                .setNegativeButton("Back",null)
                .setItems(labels.toArray(new String[0]),(d,index)->{
                    int to=destination.get(index);
                    if(to<0){saveTrack(item);return;}
                    closeSheet();
                    commit(r,to==0?"Remove track":"Move track",room->{
                        verify(room,item);
                        if(to==0) Sonos.removeQueue(room.ip,item.index);
                        else Sonos.moveQueue(room.ip,item.index,to);
                    },()->browse(Collection.QUEUE,to==0?item.index:to));
                }));
    }

    private void rooms() {
        if(!connected()) return;
        List<Room> speakers=new ArrayList<>(house.rooms);
        if(speakers.size()==1) { settings(speakers.get(0)); return; }
        speakers.sort((a,b)->Integer.compare(priority(a),priority(b)));
        String[] names=new String[speakers.size()];
        for(int i=0;i<names.length;i++) names[i]=speakers.get(i).name;
        showSheet(new AlertDialog.Builder(a).setTitle("Sound settings")
                .setItems(names,(d,i)->settings(speakers.get(i))).setNegativeButton("Cancel",null));
    }
    private int priority(Room r){
        return r.id.equals(house.selected)?0:r.coordinator.equals(house.selected)?1:2;
    }
    private void settings(Room r) {
        if (!current(r)) return;
        LinearLayout panel=a.col(); a.pad(panel,21,6,3);
        TextView message=loading(); panel.addView(message);
        ScrollView scroll=new ScrollView(a); scroll.addView(panel);
        AlertDialog d=showSheet(new AlertDialog.Builder(a).setTitle(r.name)
                .setView(scroll).setPositiveButton("Done",null));
        sheetRead=reads.submit(()->{
            boolean tv=false;
            try { tv=Sonos.isBeam(r.ip); } catch(Exception ignored) {}
            String[] keys={"Bass","Treble","Loudness","NightMode","DialogLevel"};
            String[] labels={"Bass","Treble","Loudness","Night mode","Speech enhancement"};
            final boolean bar=tv;
            int n=bar?5:3;
            Integer[] values=new Integer[n];
            for(int i=0;i<n;i++) {
                if (Thread.currentThread().isInterrupted()) return;
                try {values[i]=Sonos.tone(r.ip,keys[i]);}
                catch (Exception ignored) { }
            }
            ui.post(()->{
                if(sheet!=d || !d.isShowing() || !current(r)) return;
                panel.removeAllViews();
                boolean partial=false;
                for (int i=0;i<n;i++) {
                    if(values[i]==null) {partial=true; continue;}
                    if(i<2) tone(panel,r,keys[i],values[i]);
                    else toggle(panel,r,keys[i],labels[i],values[i]!=0);
                }
                if (bar) {
                    a.gap(panel,12);
                    LinearLayout line=a.row(); line.setGravity(Gravity.CENTER);
                    line.setBackground(a.touch(TILE,TILE_EDGE,12));
                    a.add(line,new Glyph("tv",MINT,21),24,24); a.gap(line,9);
                    line.addView(a.label("Switch to TV",15,SOFT));
                    a.button(line,"Switch "+r.name+" to TV audio",v->switchToTV(r));
                    a.add(panel,line,MATCH_PARENT,48);
                }
                if (partial) {
                    TextView unavailable=a.text(panel.getChildCount()==0?
                            "Couldn’t read sound settings. Tap to retry.":
                            "Some controls aren’t available. Tap to retry.",13,SUB,"sans-serif");
                    a.pad(unavailable,1,15,8);
                    a.button(unavailable,"Retry sound settings",v->settings(r)); panel.addView(unavailable);
                }
            });
        });
    }
    private void switchToTV(Room room) {
        String change="Switch "+room.name+" to TV audio?";
        if(!room.id.equals(room.coordinator) || house.size(room.id)>1)
            change+=" This may also change which rooms are grouped.";
        showSheet(new AlertDialog.Builder(a).setTitle("TV audio").setMessage(change)
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Switch",(d,i)->{
                    if (!current(room) || changing) return;
                    if(room.id.equals(house.selected)) a.changingSource();
                    commit(room,"Switch to TV",r->Sonos.tv(r.ip,r.id),()->{
                        MusicWatch.endRoom(room);
                        toast(room.name+" switched to TV audio.");
                        house.poll();
                    });
                }));
    }

    private void setTone(View control,Room r,String key,int value,Runnable ok,Runnable revert) {
        if(!current(r)) {revert.run();return;}
        control.setEnabled(false);
        commands.execute(()->{
            boolean sent;
            try { Sonos.tone(r.ip,key,value); sent=true; }
            catch(Exception failure){sent=false;}
            final boolean success=sent;
            ui.post(()->{
                if (success) ok.run();
                else {
                    revert.run();
                    if(current(r)) toast("Couldn’t update the sound on "+r.name+".");
                }
                control.setEnabled(true);
            });
        });
    }
    private String signed(int n) {return n>0?"+"+n:String.valueOf(n);}
    private void tone(LinearLayout panel,Room r,String key,int value) {
        LinearLayout line=a.row(); a.flex(line,a.label(key,16,INK),WRAP_CONTENT);
        TextView number=a.mono(signed(value),14,SOFT); line.addView(number);
        a.pad(line,1,7,0); panel.addView(line);
        Level bar=new Level(a,false); bar.setMax(20); bar.setProgress(value+10);
        bar.setContentDescription(key+", "+signed(value));
        a.add(panel,bar,MATCH_PARENT,43);
        bar.setOnSeekBarChangeListener(new Slider(){
            private boolean sliding;
            private int saved=value;
            private void save(int desired) {
                if(desired==saved) return;
                setTone(bar,r,key,desired,()->saved=desired,()->bar.setProgress(saved+10));
            }
            @Override public void onStartTrackingTouch(SeekBar b){sliding=true;}
            @Override public void onStopTrackingTouch(SeekBar b){sliding=false;save(b.getProgress()-10);}
            @Override public void onProgressChanged(SeekBar b,int value,boolean user) {
                number.setText(signed(value-10));
                bar.setContentDescription(key+", "+signed(value-10));
                if(user && !sliding)save(value-10);
            }
        });
    }
    private void toggle(LinearLayout panel,Room r,String key,String name,boolean active) {
        Switch field=new Switch(a);
        field.setText(name); field.setTextColor(INK); field.setTextSize(16);
        field.setSwitchPadding(a.dp(8)); field.setMinimumHeight(a.dp(49));
        field.setChecked(active);
        field.setOnClickListener(v->{
            boolean setting=field.isChecked();
            setTone(field,r,key,setting?1:0,()->{},()->field.setChecked(!setting));
        });
        a.add(panel,field,MATCH_PARENT,WRAP_CONTENT);
    }

    private final class Glyph extends Icon {
        Glyph(String symbol,int colour,int size) {super(a,symbol,colour,size);}
        @Override protected void onDraw(Canvas c) {
            if ("play".equals(symbol)||"stop".equals(symbol)||"wave".equals(symbol)||"podcast".equals(symbol)) {super.onDraw(c);return;}
            float size=a.dp(dp);
            c.translate((getWidth()-size)/2,(getHeight()-size)/2);
            c.scale(size/24,size/24);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.8f); p.setColor(colour);
            switch(symbol){
                case "pause":
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5.5f,4.5f,10,19.5f,1.4f,1.4f,p);
                    c.drawRoundRect(14,4.5f,18.5f,19.5f,1.4f,1.4f,p); break;
                case "previous": case "next":
                    if("previous".equals(symbol)) c.scale(-1,1,12,12);
                    p.setStyle(Paint.Style.FILL_AND_STROKE);p.setStrokeWidth(1.5f);
                    lines(c,4.5f,5,15.3f,12,4.5f,19,4.5f,5);
                    p.setStrokeWidth(2.8f);c.drawLine(18.5f,5.5f,18.5f,18.5f,p); break;
                case "record":
                    p.setStrokeWidth(.8f);
                    c.drawCircle(12,12,10,p); c.drawCircle(12,12,3,p);
                    c.drawArc(4.5f,4.5f,19.5f,19.5f,185,67,false,p);
                    c.drawArc(6.5f,6.5f,17.5f,17.5f,191,55,false,p);
                    c.drawArc(4.5f,4.5f,19.5f,19.5f,5,67,false,p);
                    c.drawArc(6.5f,6.5f,17.5f,17.5f,11,55,false,p); break;
                case "shuffle":
                    path.reset();path.moveTo(3,6);path.cubicTo(11,6,12,18,20,18);
                    c.drawPath(path,p);lines(c,17,15,20,18,17,21);
                    path.reset();path.moveTo(3,18);path.quadTo(7,18,9.5f,14.6f);
                    path.moveTo(13.5f,9.4f);path.quadTo(16.5f,6,20,6);
                    c.drawPath(path,p);lines(c,17,3,20,6,17,9);break;
                case "queue":
                    lines(c,3,5,21,5); lines(c,3,11,12,11);lines(c,3,17,10,17);
                    lines(c,16,10,22,14.5f,16,19,16,10); break;
                case "heart":
                    path.reset(); path.moveTo(12,20.7f);
                    path.cubicTo(9.4f,18,2.2f,13.4f,2.2f,8.6f);
                    path.cubicTo(2.2f,3,8.2f,1,12,6.2f);
                    path.cubicTo(15.8f,1,21.8f,3,21.8f,8.6f);
                    path.cubicTo(21.8f,13.4f,14.6f,18,12,20.7f);
                    c.drawPath(path,p); break;
                case "tuner":
                    c.drawCircle(12,12,2,p);
                    for(int radius:new int[]{6,10}) for(int angle:new int[]{0,180})
                        c.drawArc(12-radius,12-radius,12+radius,12+radius,angle-45,90,false,p);
                    break;
                case "equaliser":
                    lines(c,5,3,5,11); lines(c,5,16,5,21); c.drawCircle(5,13.5f,2.5f,p);
                    lines(c,12,3,12,5); lines(c,12,10,12,21); c.drawCircle(12,7.5f,2.5f,p);
                    lines(c,19,3,19,13); lines(c,19,18,19,21); c.drawCircle(19,15.5f,2.5f,p); break;
                case "tv":
                    c.drawRoundRect(2,4,22,17,2,2,p); lines(c,8,20,16,20);break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    for(int x:new int[]{5,12,19}) c.drawCircle(x,12,1.8f,p);
                    break;
            }
        }
    }
}
