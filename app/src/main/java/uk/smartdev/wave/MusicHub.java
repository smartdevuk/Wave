package uk.smartdev.wave;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Room;
import uk.smartdev.wave.WaveLists.Listing;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Playlists and one-tap mixes for the selected household. */
final class MusicHub {
    final MainActivity a;
    final MusicScreen screen;
    final LinearLayout root;
    final WaveLists lists;
    private final PlaylistPicker picker;
    private long listVersion;
    final PlaylistScreen editor;
    final MusicRanks ranks;
    final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService work=Executors.newFixedThreadPool(2);
    private volatile boolean closed;
    private int savedRequest;
    private List<Entry> saved=Collections.emptyList();
    private int savedTotal;
    private String editing="",adding="";
    private boolean expanded;
    private volatile Job running;
    private final class Job {
        volatile boolean cancelled;
        final String origin=screen.key();
        AlertDialog dialog;
        Future<?> task;
        boolean active(){return !closed && !cancelled && running==this && !Thread.currentThread().isInterrupted();}
        void cancel(){
            cancelled=true;
            if(task!=null)task.cancel(true);
            if(dialog!=null)dialog.dismiss();
            if(running==this){running=null;screen.changing=false;}
        }
        void finish(){
            if(dialog!=null)dialog.dismiss();
            if(running==this){running=null;screen.changing=false;}
        }
    }
    MusicHub(MainActivity a,MusicScreen screen,LinearLayout root) {
        this.a=a; this.screen=screen; this.root=root;
        lists=WaveLists.get(a);
        picker=new PlaylistPicker(a,screen::dialog);
        ranks=new MusicRanks(this);
        editor=new PlaylistScreen(a,root,lists,new PlaylistScreen.Host(){
            public void back(){closeEditor();}
            public void play(List<Entry> songs,int start,boolean shuffle){playTracks(songs,start,shuffle);}
            public void browse(){
                adding=editing;editing="";
                editor.hide();
                screen.resetHome();
            }
            public void changed(){}
            public void copy(Entry song){add(song);}
        });
    }
    void hide(){
        editor.hide();
        if(running!=null && running.dialog!=null)running.dialog.dismiss();
    }
    void destroy(){
        closed=true; savedRequest++;
        if(running!=null)running.cancel();
        ranks.destroy();editor.destroy();work.shutdownNow();ui.removeCallbacksAndMessages(null);
    }
    private boolean homeVisible(){return !closed && screen.visible && !custom() && !adding() && screen.isHome();}
    void refresh(){
        // A queue song may have been saved while this tab was hidden.
        if(listVersion!=lists.version()){
            listVersion=lists.version();
            if(homeVisible() || adding() || !editing.isEmpty())screen.redraw();
        }
        if(!editing.isEmpty())editor.refresh();
        else if(homeVisible())ranks.refresh();
    }
    void changedRoom(){
        if(running!=null)running.cancel();
        savedRequest++;saved=Collections.emptyList();savedTotal=0;
        ranks.changedRoom();
    }
    void readSaved(){
        Room room=screen.leader(); int ticket=++savedRequest;
        if(room==null || closed)return;
        work.execute(()->{
            try{
                MusicCatalog.Page page=screen.browse(room.ip,screen.usingPlex()?MusicCatalog.PLAYLISTS:MusicCatalog.SAVED,0,4);
                List<Entry> items=new ArrayList<>();
                for(Entry e:page.items) if(e.folder && "playlist".equals(e.kind))items.add(e);
                ui.post(()->{
                    if(closed || ticket!=savedRequest)return;
                    boolean changed=!saved.isEmpty() || !items.isEmpty();
                    saved=items;savedTotal=page.total;
                    if(changed && homeVisible())screen.redrawPlaylists();
                });
            } catch(Exception ignored){ /* Saved queues are optional on older systems. */ }
        });
    }
    void resetNavigation(){
        editor.hide();editing=adding="";expanded=false;ranks.full=false;
    }
    boolean custom(){return !editing.isEmpty() || ranks.full;}
    void drawCustom(){
        if(!editing.isEmpty())editor.redraw();
        else ranks.drawFull();
    }
    boolean back(){
        if(!editing.isEmpty()){closeEditor();return true;}
        if(ranks.full){ranks.back();return true;}
        if(adding() && screen.isHome()){finishAdding();return true;}
        return false;
    }
    void home(){
        quick();
        playlistRows();
        a.gap(root,20);
        ranks.home();
        a.gap(root,16);
    }
    private void quick(){
        LinearLayout title=a.row();
        a.add(title,new Icon(a,"bolt",MINT,20),21,24); a.gap(title,6);
        TextView heading=a.title("Quick Play",20);
        a.button(heading,"How quick play works",v->a.info("Quick Play","Tap a mix to shuffle up to 24 tracks. Hold it to preview the mix and save it to a playlist.\n\nTap the timer to fit whole songs into 10 to 60 minutes. SoYes uses track lengths in your library. Crossfade, repeats and changes to the queue can affect the finish time.\n\nSoYes uses genres, artists, album names and song titles in your library. Christmas appears in December and Summer from June to August."));
        a.flex(title,heading,WRAP_CONTENT);
        LinearLayout timer=a.row();
        android.content.res.Configuration layout=a.getResources().getConfiguration();
        boolean label=(layout.screenWidthDp-(a.wide?360:0))/layout.fontScale>=385;
        a.add(timer,new Icon(a,"timer",MINT,18),22,22);
        if(label){
            a.gap(timer,3);
            timer.addView(a.label("Fit to time",14,MINT));
        }
        timer.setPadding(a.dp(8),0,a.dp(12),0);
        timer.setBackground(a.touch(0,0,20));
        a.button(timer,"Fit a mix to time",v->timed());
        a.add(title,timer,WRAP_CONTENT,44);
        List<String> names=QuickMix.names(Calendar.getInstance().get(Calendar.MONTH)+1);
        // Keep all six tiles on screen. Move shuffle-all to the header when a seasonal mix is available.
        if(names.size()>6){
            names.remove("All songs");
            LinearLayout all=a.row();
            a.add(all,screen.glyph("shuffle",MINT,16),20,20);a.gap(all,5);
            all.addView(a.label("Any genre",14,MINT));
            a.button(all,"Shuffle All songs",v->mix("All songs",false));
            all.setOnLongClickListener(v->{mix("All songs",true);return true;});
            a.add(title,all,WRAP_CONTENT,40);
        }else title.addView(a.label("Hold to preview",12,SUB));
        a.add(root,title,MATCH_PARENT,40);a.gap(root,7);
        int width=Math.min(610,a.getResources().getConfiguration().screenWidthDp);
        int height=Math.max(65,Math.min(94,Math.round((width-52)/4.8f)));
        for(int i=0;i<names.size();i+=3){
            if(i>0)a.gap(root,8);
            LinearLayout strip=a.row();
            for(int j=i;j<Math.min(i+3,names.size());j++){
                String name=names.get(j);
                if(j!=i)a.gap(strip,8);
                MixIcon tile=new MixIcon(a,name);
                a.button(tile,"Shuffle "+name,v->mix(name,false));
                tile.setOnLongClickListener(v->{mix(name,true);return true;});
                a.flex(strip,tile,height);
            }
            a.add(root,strip,MATCH_PARENT,WRAP_CONTENT);
        }
        a.gap(root,14);
    }
    void playlistRows(){
        listVersion=lists.version();
        List<Listing> all=lists.all();
        LinearLayout header=a.row();
        a.add(header,screen.glyph("playlist",MINT,20),21,24);a.gap(header,6);
        a.flex(header,a.title("Playlists",20),WRAP_CONTENT);
        if(all.size()+saved.size()>2){
            TextView more=a.label(expanded?"Less":"Show all",13,MINT);
            a.pad(more,8,0,0);a.button(more,"Show "+(expanded?"fewer":"all")+" playlists",v->{expanded=!expanded;screen.redraw();});
            a.add(header,more,WRAP_CONTENT,44);
        }
        screen.button(header,"plus","New playlist",()->picker.create(this::openEditor));
        root.addView(header); a.gap(root,3);
        LinearLayout card=a.col(); card.setBackground(a.box(PANEL,BORDER,16));root.addView(card);
        if(all.isEmpty() && saved.isEmpty()){
            LinearLayout row=a.row();a.pad(row,13,12,12);
            a.add(row,screen.glyph("playlist",MINT,24),30,30); a.gap(row,10);
            LinearLayout names=a.col();
            names.addView(a.label("Create a playlist",15,INK));a.gap(names,3);
            names.addView(a.text("Or hold any track or album to add it.",13,SUB,"sans-serif"));
            a.flex(row,names,WRAP_CONTENT);a.add(row,screen.glyph("right",SUB,18),23,23);
            a.button(row,"Create a playlist",v->picker.create(this::openEditor));
            card.addView(row);return;
        }
        int count=0;
        for(Listing l:all) {
            if(!expanded && count>=2)break;
            if(count++>0)a.divider(card);
            String summary=l.tracks.isEmpty()?"Add tracks":l.tracks.size()+(l.tracks.size()==1?" track":" tracks");
            Runnable open=()->openEditor(l.id);
            playlist(card,l.name,summary,PlaylistScreen.cover(a,l.tracks,47),open,
                    l.tracks.isEmpty()?null:()->playTracks(l.tracks,0,false),
                    l.tracks.isEmpty()?null:()->playTracks(l.tracks,0,true),open);
        }
        for(Entry e:saved) {
            if(!expanded && count>=2)break;
            if(count++>0)a.divider(card);
            playlist(card,e.title,screen.sourceName()+" playlist",screen.coverFor(e),()->screen.enter(e),
                    ()->playFolder(e,false),()->playFolder(e,true),()->add(e));
        }
        if(savedTotal>saved.size() && (expanded || all.size()+saved.size()<=2)){
            a.divider(card);
            String allLabel="All "+screen.sourceName()+" playlists";
            TextView jump=a.label(allLabel,14,MINT);jump.setGravity(Gravity.CENTER);
            a.button(jump,allLabel,v->screen.category(screen.usingPlex()?4:6)); a.add(card,jump,MATCH_PARENT,46);
        }
    }
    private void playlist(LinearLayout card,String title,String summary,View art,Runnable open,Runnable play,Runnable shuffle,Runnable hold){
        LinearLayout row=a.row();a.pad(row,10,9,9);
        LinearLayout tap=a.row();a.add(tap,art,47,47);a.gap(tap,11);
        LinearLayout name=a.col();name.addView(screen.line(title,16,INK));a.gap(name,4);name.addView(screen.line(summary,13,SUB));
        a.flex(tap,name,WRAP_CONTENT);a.flex(row,tap,WRAP_CONTENT);
        a.button(tap,"Open playlist "+title,v->open.run());
        tap.setOnLongClickListener(v->{hold.run();return true;});
        if(play!=null){
            screen.button(row,"shuffle","Shuffle "+title,shuffle);a.gap(row,4);
            Icon triangle=new Icon(a,"play",DEEP,21);triangle.setBackground(a.touch(MINT,0,22));
            a.button(triangle,"Play "+title+" from start",v->play.run());a.add(row,triangle,42,42);
        }else screen.button(row,"right","Open "+title,open);
        card.addView(row);
    }
    private void openEditor(String id){editing=id;adding="";editor.open(id);}
    private void closeEditor(){
        editor.hide(); editing="";
        screen.resetHome();
    }
    boolean adding(){return !adding.isEmpty();}
    boolean contains(Entry e){
        Listing l=adding()?lists.find(adding):null;
        if(l!=null && !e.folder)for(Entry t:l.tracks)if(t.uri.equals(e.uri))return true;
        return false;
    }
    private void finishAdding(){
        String id=adding;adding="";
        if(lists.find(id)==null)screen.resetHome(); else openEditor(id);
    }
    void addBanner(){
        Listing l=lists.find(adding);
        if(l==null){adding="";return;}
        LinearLayout bar=a.row();bar.setBackground(a.box(TILE,BORDER,12)); a.pad(bar,12,5,5);
        LinearLayout names=a.col(); names.addView(screen.line("Adding to "+l.name,15,INK));a.gap(names,3);
        names.addView(a.text("Tap a track or hold an album.",12,SOFT,"sans-serif"));
        a.flex(bar,names,WRAP_CONTENT);
        TextView done=a.label("Done",15,MINT); done.setGravity(Gravity.CENTER); a.button(done,"Finish adding tracks",v->finishAdding());
        a.add(bar,done,58,43);root.addView(bar);a.gap(root,14);
    }
    boolean canSave(Entry e){return e!=null && (e.playable || e.folder && ("album".equals(e.kind)||"playlist".equals(e.kind)));}
    private void chooseList(String trackUri,Consumer<String> next){
        if(adding())next.accept(adding);
        else picker.choose(editing,trackUri,next);
    }
    void add(Entry entry){
        if(!canSave(entry))return;
        chooseList(entry.folder?"":entry.uri,id->{
            if(!entry.folder){save(id,Collections.singletonList(entry));return;}
            prepare("Reading "+entry.title,room->MusicBatch.expand(room,entry,screen::browse),tracks->save(id,tracks));
        });
    }
    void saveAs(List<Entry> items){chooseList("",id->save(id,items));}
    private void save(String id,List<Entry> tracks){
        Listing before=lists.find(id);
        if(before==null){screen.tell("That playlist no longer exists.");return;}
        work.execute(()->{
            int count;
            try {count=lists.add(id,tracks);}catch(RuntimeException failure){count=-1;}
            final int result=count;
            ui.post(()->{
                if(closed)return;
                screen.tell(PlaylistPicker.confirmation(result,before.name));
                if(screen.visible && (adding() || id.equals(editing) || homeVisible()))screen.redraw();
            });
        });
    }
    private boolean ready(){
        if(screen.changing || running!=null){screen.tell("Wait for the current selection to finish.");return false;}
        if(screen.leader()==null || !a.house.busy.isEmpty()){screen.tell("Select an available room first.");return false;}
        return true;
    }
    private void mix(String name,boolean preview){
        prepare("Mixing "+name,room->QuickMix.build(room,name,24,screen::searchLibrary),tracks->{
            if(preview)ranks.preview(name,tracks);
            else playTracks(tracks,0,false);
        });
    }
    private void timed(){
        final int[] minutes={10,15,20,25,30,40,45,60};
        String[] lengths=new String[minutes.length];
        for(int i=0;i<minutes.length;i++)lengths[i]=minutes[i]+" minutes";
        screen.dialog(new AlertDialog.Builder(a).setTitle("How long have you got?")
            .setItems(lengths,(dialog,i)->{
                List<String> names=QuickMix.names(Calendar.getInstance().get(Calendar.MONTH)+1);
                names.remove("All songs");names.add(0,"All songs");
                screen.dialog(new AlertDialog.Builder(a).setTitle("Fit to "+lengths[i])
                    .setItems(names.toArray(new String[0]),(d,j)->timed(names.get(j),minutes[i]))
                    .setNegativeButton("Cancel",null));
            }).setNegativeButton("Cancel",null));
    }
    private void timed(String name,int minutes){
        Set<String> recent=new HashSet<>();
        prepare("Mixing "+minutes+" minutes",room->{
            List<Entry> pool=QuickMix.build(room,name,100,screen::searchLibrary);
            MusicHistory history=MusicHistory.get(a);
            if(history.enabled())for(MusicHistory.Hit h:history.top(7,50))recent.add(h.entry.uri);
            return pool;
        },pool->{
            List<Entry> tracks=TimedMix.select(pool,minutes*60,recent);
            if(tracks.isEmpty()){
                screen.tell("No whole songs fit. Try more time or check the track lengths.");
                return;
            }
            ranks.timed(name,minutes,tracks);
        });
    }
    void plexFolder(Entry entry,boolean append,int start){
        prepare("Reading "+entry.title,room->MusicBatch.expand(room,entry,screen::browse),
                tracks->queueTracks(tracks,start,false,append));
    }
    void playFolder(Entry entry,boolean shuffle){
        prepare("Reading "+entry.title,room->MusicBatch.expand(room,entry,screen::browse),ts->playTracks(ts,0,shuffle));
    }
    void playFrom(Entry playlist,Entry song,int position){
        prepare("Reading "+playlist.title,room->MusicBatch.expand(room,playlist,screen::browse),tracks->{
            if(position<0 || position>=tracks.size() || !tracks.get(position).uri.equals(song.uri)){
                screen.tell("The playlist changed. Open it again to choose a track.");
            }else playTracks(tracks,position,false);
        });
    }
    interface Read {List<Entry> read(Room room)throws IOException;}
    private Job begin(String title){
        Job job=new Job();running=job;screen.changing=true;
        ui.postDelayed(()->{
            if(running!=job || !screen.visible || closed || a.isFinishing())return;
            job.dialog=screen.dialog(new AlertDialog.Builder(a).setTitle(title).setMessage("Preparing tracks…")
                    .setNegativeButton("Cancel",(d,i)->job.cancel()).setOnCancelListener(d->job.cancel()));
        },450);
        return job;
    }
    private void prepare(String title,Read read,Consumer<List<Entry>> done){
        if(!ready())return;
        Room room=screen.leader();
        Job job=begin(title);
        job.task=work.submit(()->{
            List<Entry> tracks=null;
            try{tracks=read.read(room);}catch(Exception ignored){}
            List<Entry> result=tracks;
            ui.post(()->{
                if(!job.active())return;
                job.finish();
                if(!screen.visible || !job.origin.equals(screen.key()))return;
                if(result==null)screen.tell(screen.config!=null && screen.config.remote?"Couldn’t load this Plex selection. Check the connection and try again.":screen.usingPlex()?"Check the Plex connection and Sonos folder mappings.":
                        "Couldn’t read tracks from this room. Check your music library.");
                else if(result.isEmpty())screen.tell("No matching tracks in your library.");
                else done.accept(result);
            });
        });
    }
    void playTracks(List<Entry> songs,int start,boolean shuffle){
        queueTracks(songs,start,shuffle,false);
    }
    void remoteTrack(Entry item,boolean append){
        queueTracks(Collections.singletonList(item),0,false,append);
    }
    private void queueTracks(List<Entry> songs,int start,boolean shuffle,boolean append){
        if(!ready() || songs.isEmpty() || start<0 || start>=songs.size())return;
        Room room=screen.leader();
        boolean relay=false;
        for(Entry song:songs)if(PlexCatalog.remoteUri(song.uri)){relay=true;break;}
        Job job=begin(relay?"Preparing Plex music":append?"Adding to queue":shuffle?"Shuffling tracks":"Playing on "+room.name);
        if(!relay){send(job,room,songs,start,shuffle,append);return;}
        // Buffer outside the serial room-control executor. A slow server must
        // never prevent pausing the current source or turning the volume down.
        job.task=work.submit(()->{
            List<Entry> order=new ArrayList<>(songs.subList(shuffle?0:start,songs.size()));
            if(shuffle)Collections.shuffle(order);
            try{
                List<Entry> ready=PlexMusicService.prepare(a,screen.config,room,order,append);
                ui.post(()->{
                    if(!job.active())return;
                    if(!job.origin.equals(screen.key())){job.finish();return;}
                    send(job,room,ready,0,false,append);
                });
            }catch(IOException|RuntimeException failed){
                String reason=failed instanceof IOException?failed.getMessage():null;
                ui.post(()->{
                    if(!job.active())return;
                    job.finish();
                    if(screen.visible)screen.tell(reason==null?"Check the Plex connection and try again.":reason);
                });
            }
        });
    }
    private void send(Job job,Room room,List<Entry> songs,int start,boolean shuffle,boolean append){
        if(!append)a.changingSource();
        job.task=a.house.control.submit(()->{
            String problem="";
            try{
                MusicBatch.Progress progress=new MusicBatch.Progress(){
                    public boolean update(int n,int total){
                        if(job.active())ui.post(()->{
                            if(job.active() && job.dialog!=null)job.dialog.setMessage(n+" of "+total+" tracks queued");
                        });
                        return job.active();
                    }
                    public void started(){
                        ui.post(()->{
                            if(job.active() && job.origin.equals(screen.key())){
                                MusicWatch.start(a,room);
                                if(screen.visible)a.playbackStarted(true);
                            }
                        });
                    }
                };
                if(append)MusicBatch.append(room,songs,progress);
                else MusicBatch.play(room,songs,start,shuffle,progress);
            }catch(MusicCatalog.Queued partial){problem=partial.getMessage();}
            catch(Exception e){problem="Couldn’t start this selection. Check the room and Sonos queue.";}
            final String error=problem;
            ui.post(()->{
                if(!job.active())return;
                job.finish();
                if(!job.origin.equals(screen.key()))return;
                if(!error.isEmpty())screen.tell(error);
                else if(append)screen.tell("Added to the queue in "+room.name);
            });
        });
    }
}
