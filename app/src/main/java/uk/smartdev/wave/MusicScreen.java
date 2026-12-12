package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.text.InputFilter;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** A paged view of the selected Sonos household's own music index. */
final class MusicScreen {
    private static final int PAGE=24, SHELF=8;
    private static final String[] ids={MusicCatalog.ARTISTS,MusicCatalog.ALBUMS,MusicCatalog.TRACKS,
            MusicCatalog.GENRES,MusicCatalog.PLAYLISTS,MusicCatalog.ALBUM_ARTISTS,MusicCatalog.SAVED,MusicCatalog.FOLDERS};
    private static final String[] labels={"Artists","Albums","Tracks","Genres","Imported playlists","Album artists","Sonos playlists","Folders"};
    private static final String[] icons={"artist","album","track","genre","playlist","artist","saved","folder"};
    private static final class Place {
        final String title,id,query;
        Entry parent;
        boolean fromFavourite;
        final Deque<Integer> previous=new ArrayDeque<>();
        int offset,scroll;
        Page results;
        Place(String title,String id,String query,Entry parent) {
            this.title=title; this.id=id; this.query=query; this.parent=parent;
        }
    }
    private final MainActivity a;
    private final LinearLayout root;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService reads=Executors.newFixedThreadPool(2);
    private final ArrayDeque<Place> stack=new ArrayDeque<>();
    private final Random random=new Random();
    private List<Entry> picks;
    private String selected="", problem="";
    private int albums, generation;
    final LibraryIndex index;
    final PlexConfig config;
    private final PlexCatalog plex;
    private TextView sourceLabel;
    private final Runnable retryPlex=this::retryPlex;
    private boolean probingPlex,plexInterrupted,resumeIndex;
    final MusicSearch finder;
    private List<Entry> candidates=Collections.emptyList();
    private int checkedAlbums=-1, albumClock;
    private boolean albumsReady, shelfReading, shelfRequested;
    private LinearLayout albumShelf;
    private TextView albumCount;
    private PopularAlbums catalogue;
    private final Runnable readShelf=this::readShelf;
    boolean visible, loading, closed, changing;
    private Future<?> pending;
    private AlertDialog sheet;
    private TextView roomName;
    private HorizontalScrollView carousel;
    private int shelfX;
    private final int contentWidth;
    final MusicHub hub;

    MusicScreen(MainActivity activity,LinearLayout panel) {
        a=activity; root=panel; hub=new MusicHub(activity,this,panel);
        config=PlexConfig.enabled(a.house.prefs)?PlexConfig.saved(a.house.prefs):null;
        plex=config==null?null:new PlexCatalog(config);
        index=plex==null?new LibraryIndex(a,this::indexed):
            new LibraryIndex(a,this::indexed,(ip,id,start,limit)->{
                if(start==0)config.refreshSection();
                return plex.browse(ip,id,start,limit);
            },config.key);
        finder=new MusicSearch(a,this);
        if(config!=null)config.onStatus(()->{
            boolean interrupted=!config.status().isEmpty();
            ui.post(()->{
                if(interrupted)plexInterrupted=true;
                plexStatus();
            });
        });
        contentWidth=Math.min(610,a.getResources().getConfiguration().screenWidthDp)-36;
    }

    boolean usingPlex(){return plex!=null;}
    String sourceName(){return usingPlex()?"Plex":"Sonos";}
    private boolean plexPage(String id){
        return usingPlex() && (id.startsWith("plex:") || id.equals(MusicCatalog.ARTISTS) ||
                id.equals(MusicCatalog.TRACKS) || id.equals(MusicCatalog.ALBUMS) ||
                id.equals(MusicCatalog.GENRES) || id.equals(MusicCatalog.PLAYLISTS) ||
                id.equals(MusicCatalog.ALBUM_ARTISTS));
    }
    Page browse(String ip,String id,int offset,int limit)throws java.io.IOException{
        return plexPage(id)?plex.browse(ip,id,offset,limit):MusicCatalog.browse(ip,id,offset,limit);
    }
    Page searchLibrary(String ip,String id,String term,int offset,int limit)throws java.io.IOException{
        return plexPage(id)?plex.search(ip,id,term,offset,limit):MusicCatalog.search(ip,id,term,offset,limit);
    }
    private String categoryName(int i){
        return usingPlex() && i==4?"Plex playlists":labels[i];
    }
    private void showSource(){
        if(sourceLabel==null)return;
        LibraryIndex.State s=index.state();
        String count=String.format(Locale.UK,"%,d",s.scanned);
        String status=config.status();
        String detail=!status.isEmpty()?status:
                s.busy && !s.tracksComplete?s.total>0?count+String.format(Locale.UK," / %,d",s.total):"Indexing…":
                s.unmapped>0?String.format(Locale.UK,"%,d unavailable",s.unmapped):
                !s.error.isEmpty()?"Check server":count+" tracks";
        sourceLabel.setText((config.remote?"Plex remote":"Plex")+"  ·  "+detail);
    }

    // One timer for the visible Music tab. Never repeat a play or queue
    // command on reconnect, only the reads that populate this screen.
    private void plexStatus(){
        if(config==null || !visible || closed)return;
        ui.removeCallbacks(retryPlex);
        showSource();
        if(leader()==null || !selected.equals(key()))return;
        Place p=stack.peek();
        boolean failed=p!=null && !p.fromFavourite && plexPage(p.id) && !problem.isEmpty();
        if(!config.status().isEmpty()){
            plexInterrupted=true;
            if(config.retrying() && !probingPlex)
                ui.postDelayed(retryPlex,Math.max(250,config.retryDelay()));
            if(failed && !config.retrying())redraw();
            if(isHome() && !hub.custom() && (picks==null || picks.isEmpty()))drawShelf();
            return;
        }
        if(!plexInterrupted)return;
        plexInterrupted=false;
        resumeIndex=true;
        resumePlexIndex();
        Artwork.reconnected(a,config);
        hub.readSaved();
        finder.reconnected();
        if(failed)load();
    }
    private void retryPlex(){
        if(!visible || closed || probingPlex || leader()==null || !config.retrying())return;
        probingPlex=true;
        reads.execute(()->{
            try{config.refreshSection();}
            catch(java.io.IOException ignored){ /* The config tracks backoff and sign-in state. */ }
            finally{ui.post(()->{probingPlex=false;plexStatus();});}
        });
    }
    private void resumePlexIndex(){
        if(!resumeIndex || leader()==null || !config.status().isEmpty())return;
        LibraryIndex.State s=index.state();
        if(s.busy)return; // indexed() will run again when the scan finishes.
        resumeIndex=false;
        if(!s.complete || !s.error.isEmpty())index.reconnected(leader());
    }

    void show() {
        if (closed) return;
        visible=true;
        a.house.prefs.edit().putBoolean("musicVisited",true).apply();
        refresh();
        plexStatus();
        warm();
        indexed();
        if (root.getChildCount()==0) redraw();
    }
    void hide() {
        visible=false; hub.hide();finder.hide();
        ui.removeCallbacks(retryPlex);
        if (sheet!=null) sheet.dismiss();
    }
    void destroy() {
        closed=true;
        if(config!=null)config.stop();
        hide(); cancel(); hub.destroy(); finder.close(); index.close();reads.shutdownNow();
        ui.removeCallbacksAndMessages(null);
    }
    Room leader() {
        Room r=a.house.leader();
        return r!=null && r.coordinator.equals(r.id) && a.house.problem.isEmpty()?r:null;
    }
    String key() {
        Room r=leader(); return r==null?"":r.id+"|"+r.ip;
    }
    void refresh() {
        if (!visible || closed) return;
        if (!selected.equals(key())) {
            if (sheet!=null) sheet.dismiss();
            hub.changedRoom();
            finder.reset();
            selected=key(); picks=null; albums=shelfX=0; checkedAlbums=-1;
            albumClock++;albumsReady=false;
            candidates=Collections.emptyList();
            index.start(leader(),false);
            for (Place p:stack) p.results=null;
            reload();
            plexStatus();
        } else if (roomName!=null) roomName.setText(a.destinationName());
        hub.refresh();
    }
    void reload() {
        if (closed) return;
        if (stack.isEmpty()) {shelfX=0;hub.readSaved();}
        warm();
        load();
    }
    private void cancel() {
        generation++;
        if (pending!=null) pending.cancel(true);
        pending=null; loading=false; problem="";
    }
    int scrollY() {
        for (ViewParent v=root.getParent();v!=null;v=v.getParent())
            if (v instanceof ScrollView) return ((ScrollView)v).getScrollY();
        return 0;
    }
    void scrollBack(int y) {
        int capture=generation;
        root.post(()->{
            if (closed || !visible || capture!=generation) return;
            for (ViewParent v=root.getParent();v!=null;v=v.getParent())
                if (v instanceof ScrollView) {((ScrollView)v).scrollTo(0,y);return;}
        });
    }
    void redrawPlaylists(){
        int y=scrollY();
        if(carousel!=null)shelfX=carousel.getScrollX();
        redraw();
        if(y>0)scrollBack(y);
    }
    boolean back() {
        if (hub.back()) return true;
        if (stack.isEmpty()) return false;
        cancel(); stack.pop();
        Place p=stack.peek();
        a.scrollTop();
        if (p==null?picks==null:p.results==null) load();
        else {redraw(); if (p!=null) scrollBack(p.scroll);}
        finder.onReturn(stack.size());
        return true;
    }
    private void navigate(Place p) {
        if (!stack.isEmpty()) stack.peek().scroll=scrollY();
        else if (carousel!=null) shelfX=carousel.getScrollX();
        stack.push(p); a.scrollTop(); load();
    }
    void warm(){
        if(!closed && leader()!=null)index.start(leader(),false);
    }
    void open(String title,String id) {
        hub.resetNavigation();finder.reset();
        if (closed || id==null || id.isEmpty()) return;
        stack.clear();
        Place p=new Place(title==null || title.isEmpty()?"Music":title,id,"",null);
        p.fromFavourite=true;
        navigate(p);
    }
    void category(int i) { navigate(new Place(categoryName(i),ids[i],"",null)); }
    void enter(Entry item) {
        if (item.folder) navigate(new Place(item.title,item.id,"",item));
        else if (item.playable && hub.adding()) hub.add(item);
        else if (item.playable) play(item,false,0);
        else tell(config!=null && config.remote?"This Plex track has no supported audio file.":item.id.startsWith("plex:")?"No matching Sonos file. Check the shared folders in Music source.":
                "This item has no playable link. Check the music library in Sonos.");
    }
    private void page(Place p,int offset) {
        if (offset>p.offset) p.previous.push(p.offset);
        else if (!p.previous.isEmpty() && p.previous.peek()==offset) p.previous.pop();
        else p.previous.clear();
        p.offset=Math.max(0,offset); p.scroll=0; a.scrollTop(); load();
    }
    int depth(){return stack.size();}
    private void shuffle(){
        if(candidates.isEmpty())return;
        List<Entry> mix=new ArrayList<>(candidates);
        Collections.shuffle(mix,random);
        if(picks!=null && !picks.isEmpty() && mix.size()>1 && mix.get(0).id.equals(picks.get(0).id))
            Collections.rotate(mix,1);
        picks=new ArrayList<>(mix.subList(0,Math.min(SHELF,mix.size())));
        shelfX=0;carousel=null;
        drawShelf();
    }
    /** Only refresh the shelf when its data changes, keeping the rest of the page still. */
    private boolean albumCoversReady,trackCoversReady;
    private void indexed(){
        if(closed)return;
        LibraryIndex.State state=index.state();
        if((state.albumsComplete && !albumCoversReady) || (state.tracksComplete && !trackCoversReady))
            Artwork.refresh(a,false);
        albumCoversReady=state.albumsComplete;trackCoversReady=state.tracksComplete;
        if(!visible || !selected.equals(key()) || selected.isEmpty())return;
        resumePlexIndex();
        showSource();
        finder.indexed();
        hub.ranks.indexed();
        if(checkedAlbums!=state.albums || albumsReady!=state.albumsComplete || (picks==null && !state.busy)){
            if(!shelfReading && !shelfRequested){
                shelfRequested=true;
                ui.postDelayed(readShelf,checkedAlbums<=0 || state.albumsComplete?0:1100);
            }
        }
    }
    private void readShelf(){
        shelfRequested=false;
        if(closed || !visible || leader()==null || !selected.equals(key()))return;
        LibraryIndex.State state=index.state();
        int clock=albumClock;
        checkedAlbums=state.albums;albumsReady=state.albumsComplete;
        shelfReading=true;
        reads.submit(()->{
            List<Entry> results=Collections.emptyList();
            try{
                if(catalogue==null)catalogue=PopularAlbums.read(a);
                results=catalogue.find(index.albums(catalogue));
            }catch(Exception ignored){}
            List<Entry> found=results;
            ui.post(()->{
                if(closed)return;
                shelfReading=false;
                if(clock==albumClock){
                    albums=state.albums;
                    if(albumCount!=null)albumCount.setText(albums>0?String.valueOf(albums):"");
                    boolean initial=picks==null || picks.isEmpty();
                    candidates=found;
                    boolean changed=initial || state.albumsComplete || picks.size()<SHELF && found.size()>picks.size();
                    if(changed && !found.isEmpty()){
                        List<Entry> shuffled=new ArrayList<>(found);
                        Collections.shuffle(shuffled,random);
                        if(!initial && !state.albumsComplete){
                            // Leave early picks in place while more albums arrive.
                            List<Entry> stable=new ArrayList<>();
                            for(Entry old:picks)if(shuffled.removeIf(e->old.id.equals(e.id)))stable.add(old);
                            stable.addAll(shuffled);shuffled=stable;
                        }
                        picks=new ArrayList<>(shuffled.subList(0,Math.min(SHELF,shuffled.size())));
                    } else if(found.isEmpty() && (initial || state.albumsComplete))picks=Collections.emptyList();
                    if(visible && !hub.custom() && isHome() && (changed || !state.busy)) drawShelf();
                }
                indexed();
            });
        });
    }
    private void load() {
        cancel();
        Room room=leader();
        if (room==null) { redraw(); return; }
        Place p=stack.peek();
        if (p==null){redraw();indexed();return;}
        int ticket=generation,offset=p.offset;
        boolean fetchDetails=p.fromFavourite && p.parent==null;
        p.results=null;
        loading=true; redraw();
        pending=reads.submit(()->{
            Page result=null;
            Entry details=null;
            try{
                result=p.fromFavourite?MusicCatalog.browse(room.ip,p.id,offset,PAGE):
                        searchLibrary(room.ip,p.id,p.query,offset,PAGE);
                if(fetchDetails && !Thread.currentThread().isInterrupted())
                    details=MusicCatalog.metadata(room.ip,p.id);
            }catch(Exception ignored){}
            Page loaded=result;
            Entry metadata=details;
            ui.post(()->{
                if(closed || ticket!=generation || stack.peek()!=p)return;
                loading=false;pending=null;
                if(loaded==null)problem=plexPage(p.id)?"Couldn’t read this Plex collection. Try again or check Music source.":
                        "Couldn’t read this collection. Check the speaker connection and try again.";
                else{
                    if(metadata!=null && metadata.folder)p.parent=metadata;
                    p.results=loaded;
                }
                redraw();
            });
        });
    }

    void tell(String message) {
        if (!closed) Toast.makeText(a.getApplicationContext(),message,Toast.LENGTH_SHORT).show();
    }
    AlertDialog dialog(AlertDialog.Builder builder) {
        if (sheet!=null) sheet.dismiss();
        AlertDialog d=builder.create(); sheet=d;
        d.setOnDismissListener(ignored->{if(sheet==d)sheet=null;});
        d.show(); return d;
    }
    void play(Entry item,boolean append,int at) {
        Room room=leader();
        if (changing) {tell("Waiting for Sonos…");return;}
        if (room==null || !selected.equals(key()) || !a.house.busy.isEmpty()) {
            tell("Check the selected room and try again."); return;
        }
        if (!item.playable) {tell("Choose a track to play.");return;}
        if(PlexCatalog.remoteUri(item.uri)){hub.remoteTrack(item,append);return;}
        if(item.folder && item.id.startsWith("plex:")){
            hub.plexFolder(item,append,Math.max(0,at-1));return;
        }
        changing=true;
        if (!append) a.changingSource();
        String origin=selected;
        a.house.control.execute(()->{
            boolean ok=false; String notice="";
            try {
                if (at>0) MusicCatalog.play(room,item,at);
                else MusicCatalog.play(room,item,append);
                ok=true;
            } catch(MusicCatalog.Queued added) {notice=added.getMessage();}
            catch(Exception ignored) {}
            String partial=notice;
            boolean sent=ok;
            ui.post(()->{
                changing=false;
                if(sent && !append && !closed && origin.equals(key())) MusicWatch.start(a,room);
                if (closed || !visible || !origin.equals(key())) return;
                if (sent && !append) a.playbackStarted(true);
                else if(sent) tell("Added to the queue in "+room.name);
                else if (!partial.isEmpty()) tell(partial);
                else tell("Sonos couldn’t "+(append?"queue":"play")+" this item. Check the music share and queue.");
            });
        });
    }
    void options(Entry item,Entry album,int number) {
        boolean from=album!=null && album.playable && "album".equals(album.kind);
        List<String> menu=new ArrayList<>();
        menu.add("playlist".equals(item.kind)?"Copy to Wave playlist":"Add to playlist");
        if(item.playable) {menu.add(from?"Play track":"Play now");menu.add("Add to queue");}
        if(from)menu.add("Play album from here");
        if(album!=null && "playlist".equals(album.kind) && !item.folder)menu.add("Play playlist from here");
        if(item.folder)menu.add("Shuffle");
        dialog(new AlertDialog.Builder(a).setTitle(item.title).setItems(menu.toArray(new String[0]),(d,i)->{
            String action=menu.get(i);
            if (i==0) hub.add(item);
            else if ("Play album from here".equals(action)) play(album,false,number);
            else if ("Play playlist from here".equals(action)) hub.playFrom(album,item,number-1);
            else if ("Shuffle".equals(action)) hub.playFolder(item,true);
            else play(item,"Add to queue".equals(action),0);
        }).setNegativeButton("Cancel",null));
    }

    void search(){finder.show(false);}
    void searchMore(String title,String id,String query){
        navigate(new Place(title,id,query,null));
    }
    TextView line(String text,float sz,int color) {
        TextView t=a.label(text,sz,color); a.ellipsise(t); return t;
    }
    Icon button(LinearLayout parent,String type,String label,Runnable action) {
        Icon icon=new Glyph(type,PASTEL,22);
        icon.setBackground(a.touch(0,0,22)); a.button(icon,label,v->action.run()); a.add(parent,icon,44,44);
        return icon;
    }
    TextView action(String label,boolean primary,Runnable fn) {
        TextView t=a.label(label,15,primary?DEEP:PASTEL); t.setMinimumHeight(a.dp(46));
        t.setGravity(Gravity.CENTER); t.setBackground(a.touch(primary?PURPLE:0xff2e2341,primary?0:BORDER,12));
        a.button(t,label,v->fn.run()); return t;
    }
    void tip(String s) {
        TextView txt=a.text(s,14,SUB,"sans-serif"); txt.setLineSpacing(a.dp(4),1);
        a.pad(txt,2,8,10); root.addView(txt);
    }
    void redraw() {
        if (closed) return;
        if (hub.custom()) {hub.drawCustom();return;}
        root.removeAllViews(); roomName=null; sourceLabel=null; carousel=null;
        Place p=stack.peek();
        LinearLayout top=a.row();
        if(p!=null || hub.adding())button(top,"back","Back",this::back);
        TextView title=a.title(p==null?"Music":p.parent==null?p.title:kind(p.parent),p==null?24:21);
        a.ellipsise(title); a.flex(top,title,WRAP_CONTENT);
        if(p==null && usingPlex()){
            sourceLabel=line("",13,PASTEL);
            sourceLabel.setMaxWidth(a.dp(Math.max(120,contentWidth-141)));
            sourceLabel.setGravity(Gravity.CENTER_VERTICAL);
            a.button(sourceLabel,"Plex music source",v->a.librarySettings());
            a.add(top,sourceLabel,WRAP_CONTENT,44);showSource();
        }
        if (leader()!=null) button(top,"search","Search music library",this::search);
        root.addView(top); a.gap(root,5);
        if (leader()==null) {
            tip("Connect to a Sonos room to browse music.");
            a.add(root,action("Go to speakers",true,a::showMixer),MATCH_PARENT,WRAP_CONTENT);
            a.gap(root,18);hub.playlistRows();return;
        }
        route();
        if(hub.adding())hub.addBanner();
        if (p==null) home(); else collection(p);
    }
    private String kind(Entry e) {
        if ("album".equals(e.kind)) return "Album";
        if ("playlist".equals(e.kind)) return "Playlist";
        if ("artist".equals(e.kind)) return "Artist";
        if ("genre".equals(e.kind)) return "Genre";
        return "Collection";
    }
    void route() {
        LinearLayout bar=a.row();
        LinearLayout pick=a.row(); pick.setBackground(a.touch(0xff251d33,BORDER,20));
        a.pad(pick,12,0,0);
        a.add(pick,new Icon(a,"cast",PURPLE,17),18,20); a.gap(pick,7);
        roomName=line(a.destinationName(),14,PASTEL);
        roomName.setMaxWidth(a.dp(Math.max(70,contentWidth-194))); pick.addView(roomName);
        a.gap(pick,5); a.add(pick,new Icon(a,"chevron",PURPLE,15),16,16);
        a.button(pick,"Choose room or group",v->a.choose());
        a.add(bar,pick,WRAP_CONTENT,41); a.flex(bar,new Space(a),1);
        LinearLayout now=a.row(); now.setBackground(a.touch(0,0,15));
        a.add(now,new Icon(a,"wave",PURPLE,18),21,22); a.gap(now,5);
        now.addView(line("Now playing",14,PURPLE)); a.button(now,"Now playing",v->a.showSonos());
        a.add(bar,now,WRAP_CONTENT,42); root.addView(bar); a.gap(root,13);
    }
    private void aboutPicks(){
        AlertDialog.Builder info=new AlertDialog.Builder(a).setTitle("Album picks")
                .setMessage("Wave shuffles up to eight albums from your selected library that match Kworb’s worldwide Spotify top 100 from 12 December 2026. Alternate editions count once.\n\nWave uses your library artwork when available. Built-in thumbnails from Deezer and Spotify fill gaps even when online artwork is off.")
                .setPositiveButton("Done",null)
                .setNeutralButton("Artwork",(d,i)->a.albumArtwork());
        if(catalogue!=null && picks!=null && !picks.isEmpty())
            info.setNegativeButton("Sources",(d,i)->coverSources());
        dialog(info);
    }
    private void coverSources(){
        List<String> labels=new ArrayList<>(),links=new ArrayList<>();
        for(Entry item:picks){
            PopularAlbums.Cover cover=catalogue.cover(item.title,item.artist);
            if(cover==null)continue;
            labels.add(cover.title+" · "+cover.provider);links.add(cover.link);
        }
        dialog(new AlertDialog.Builder(a).setTitle("Online cover sources")
                .setItems(labels.toArray(new String[0]),(d,i)->{
                    try{a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(links.get(i))));}
                    catch(android.content.ActivityNotFoundException e){tell("No browser available.");}
                }).setPositiveButton("Close",null));
    }
    private void drawShelf(){
        if(albumShelf==null)return;
        if(carousel!=null && carousel.getWidth()>0 && carousel.getParent()==albumShelf)shelfX=carousel.getScrollX();
        albumShelf.removeAllViews();
        LinearLayout heading=a.row();
        a.flex(heading,a.title("Album picks",20),WRAP_CONTENT);
        TextView artLink=a.label("Global top 100",12,PASTEL);
        a.button(artLink,"About album picks",v->aboutPicks());
        a.add(heading,artLink,WRAP_CONTENT,44);
        if (picks!=null && picks.size()>1) button(heading,"shuffle","Show other albums",this::shuffle);
        albumShelf.addView(heading);
        if (picks==null || picks.isEmpty()) {
            LibraryIndex.State state=index.state();
            boolean retrying=usingPlex() && config.retrying() && !state.albumsComplete;
            String hint=retrying?"Album picks will update when Plex reconnects.":
                state.albumsComplete?(state.albums==0?"No indexed albums yet. Check the selected library and refresh Wave.":"No albums from this top 100 in your library. Browse your collection below."):
                state.busy || state.error.isEmpty()?"Finding albums in your library…":"Couldn’t finish indexing. Tap to retry.";
            TextView message=a.text(hint,14,SUB,"sans-serif");
            a.pad(message,0,6,8);albumShelf.addView(message);
            if(!retrying && !state.busy && !state.albumsComplete)a.button(message,"Retry indexing",v->warm());
        } else {
            a.gap(albumShelf,4);
            carousel=new HorizontalScrollView(a);
            carousel.setHorizontalScrollBarEnabled(false); carousel.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout row=a.row(); row.setGravity(Gravity.TOP);
            int cover=Math.min(158,Math.max(115,Math.round((contentWidth-25)/2.52f)));
            for (int i=0;i<picks.size();i++) {
                if (i>0) a.gap(row,12);
                a.add(row,tile(picks.get(i)),cover,WRAP_CONTENT);
            }
            carousel.addView(row,new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT));
            a.add(albumShelf,carousel,MATCH_PARENT,WRAP_CONTENT);
            if(shelfX>0){
                HorizontalScrollView copy=carousel;
                copy.post(()->{if(!closed && copy==carousel) copy.scrollTo(shelfX,0);});
            }
        }
    }
    private void home() {
        if(!hub.adding())hub.home();
        albumShelf=a.col();root.addView(albumShelf);
        drawShelf();
        a.gap(root,22);
        root.addView(a.title("Browse library",20)); a.gap(root,12);
        LinearLayout box=a.col(); box.setBackground(a.box(PANEL,BORDER,16)); root.addView(box);
        for (int i=0;i<ids.length;i++) {
            if(usingPlex() && (i==5 || i==7))continue; // Plex artist pages already group albums.
            if (i>0) a.divider(box);
            int which=i;
            LinearLayout row=a.row(); a.pad(row,15,9,9); row.setMinimumHeight(a.dp(54));
            row.setBackground(a.touch(0,0,14));
            a.add(row,new Glyph(icons[i],PURPLE,22),23,24); a.gap(row,14);
            TextView name=a.label(categoryName(i),16,INK); a.flex(row,name,WRAP_CONTENT);
            if(i==1){albumCount=line(albums>0?Integer.toString(albums):"",13,SUB);row.addView(albumCount);a.gap(row,9);}
            a.add(row,new Glyph("right",SUB,17),18,21);
            a.button(row,categoryName(i),v->category(which)); box.addView(row);
        }
    }
    private void progress() {
        LinearLayout bar=a.row(); bar.setGravity(Gravity.CENTER);
        ProgressBar wait=new ProgressBar(a);
        wait.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(PURPLE));
        a.add(bar,wait,23,23); a.gap(bar,10);
        bar.addView(line("Reading library…",14,SUB)); a.add(root,bar,MATCH_PARENT,90);
    }
    private void retry() {
        tip(problem); a.add(root,action("Try again",false,this::load),MATCH_PARENT,WRAP_CONTENT);
    }
    private void collection(Place p) {
        if (!p.query.isEmpty()) {
            TextView q=a.title("“"+p.query+"”",21); q.setMaxLines(2);
            q.setEllipsize(TextUtils.TruncateAt.END); root.addView(q); a.gap(root,9);
        }
        if (p.parent!=null) detail(p.parent);
        if (loading) { progress(); return; }
        if (!problem.isEmpty()) {
            if(!p.fromFavourite && plexPage(p.id) && !config.status().isEmpty()){
                tip(config.detail());
                if(!config.retrying())a.add(root,action("Music source",false,a::librarySettings),MATCH_PARENT,WRAP_CONTENT);
            } else retry();
            return;
        }
        if (p.results==null) return;
        List<Entry> list=p.results.items;
        int total=p.results.total;
        if (list.isEmpty()) {
            if (p.offset>0) {
                tip("The library changed. Return to the beginning of this collection.");
                a.add(root,action("First page",false,()->page(p,0)),MATCH_PARENT,WRAP_CONTENT);
            } else if (!p.query.isEmpty()) {
                tip("No matches in "+p.title.toLowerCase(Locale.UK)+". Try a different name or category.");
                a.add(root,action("Search again",false,this::search),MATCH_PARENT,WRAP_CONTENT);
            } else tip("No entries here. Check the selected music library.");
            return;
        }
        boolean more=p.offset>0 || p.offset+list.size()<total;
        if (more) {pager(p);a.gap(root,7);}
        boolean grid=true;
        for (Entry e:list) if(!"album".equals(e.kind)) {grid=false;break;}
        if (grid) grid(list);
        else {
            LinearLayout panel=a.col(); panel.setBackground(a.box(PANEL,BORDER,16));
            for (int i=0;i<list.size();i++) {
                if (i!=0) a.divider(panel);
                panel.addView(item(p,list.get(i),p.offset+i+1));
            }
            root.addView(panel);
        }
        if (more && list.size()>4) {a.gap(root,8);pager(p);}
    }
    private void detail(Entry e) {
        LinearLayout info=a.row();
        if ("album".equals(e.kind) || "playlist".equals(e.kind) || !e.art.isEmpty()) {
            a.add(info,new Cover(e),84,84);a.gap(info,14);
        }
        LinearLayout title=a.col();
        TextView name=a.title(e.title,21); name.setMaxLines(3); name.setEllipsize(TextUtils.TruncateAt.END);
        title.addView(name);
        if (!e.artist.isEmpty() && !e.artist.equals(e.title)) {
            a.gap(title,5);title.addView(line(e.artist,15,PASTEL));
        }
        a.flex(info,title,WRAP_CONTENT); root.addView(info); a.gap(root,14);
        if(hub.canSave(e)) {
            button(info,"plus","Add "+e.title+" to playlist",()->hub.add(e));
            info.setOnLongClickListener(v->{hub.add(e);return true;});
        }
        if (hub.canSave(e) && !hub.adding()) {
            LinearLayout bar=a.row();
            boolean playlist="playlist".equals(e.kind);
            a.flex(bar,action("Play now",true,()->{
                if(playlist || !e.playable) hub.playFolder(e,false);
                else play(e,false,0);
            }),WRAP_CONTENT);
            if(e.playable){
                a.gap(bar,8);a.flex(bar,action("Add to queue",false,()->play(e,true,0)),WRAP_CONTENT);
            }
            a.gap(bar,3);button(bar,"shuffle","Shuffle "+e.title,()->hub.playFolder(e,true));
            root.addView(bar);a.gap(root,15);
        }
    }
    private void pager(Place p) {
        int end=p.offset+p.results.items.size(), total=p.results.total;
        LinearLayout row=a.row();
        Icon prev=button(row,"left","Previous page",()->page(p,p.previous.isEmpty()?p.offset-PAGE:p.previous.peek()));
        TextView range=a.label((p.offset+1)+"–"+end+" of "+total,14,PASTEL);
        range.setMaxLines(1); range.setEllipsize(TextUtils.TruncateAt.END);
        range.setGravity(Gravity.CENTER); range.setBackground(a.touch(0,0,14));
        a.button(range,range.getText()+". Jump to item",v->jump(p,total));
        a.flex(row,range,44);
        Icon next=button(row,"right","Next page",()->page(p,end));
        prev.setEnabled(p.offset>0); next.setEnabled(end<total);
        if (!prev.isEnabled()) prev.setAlpha(.32f);
        if (!next.isEnabled()) next.setAlpha(.32f);
        root.addView(row);
    }
    private void jump(Place p,int total) {
        EditText field=new EditText(a);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(9)});
        field.setTextColor(INK); field.setHintTextColor(FAINT); field.setSingleLine();
        field.setHint("1–"+total); field.setContentDescription("Item number");
        LinearLayout body=a.col();a.pad(body,20,8,2);body.addView(field);
        AlertDialog d=dialog(new AlertDialog.Builder(a).setTitle("Jump to item").setView(body)
                .setPositiveButton("Go",null).setNegativeButton("Cancel",null));
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            int at=0;
            try {at=Integer.parseInt(field.getText().toString());} catch(NumberFormatException ignored){}
            if(at<1 || at>total) {field.setError("Enter a number from 1 to "+total);return;}
            d.dismiss(); p.previous.clear(); p.offset=at-1; p.scroll=0; a.scrollTop(); load();
        });
    }
    private void grid(List<Entry> entries) {
        int columns=contentWidth>=460?3:2;
        for(int start=0;start<entries.size();start+=columns){
            if(start>0) a.gap(root,17);
            LinearLayout row=a.row();row.setGravity(Gravity.TOP);
            for(int n=0;n<columns;n++){
                if(n>0) a.gap(row,13);
                View child=start+n<entries.size()?tile(entries.get(start+n)):new Space(a);
                a.flex(row,child,WRAP_CONTENT);
            }
            root.addView(row);
        }
    }
    private LinearLayout tile(Entry entry) {
        LinearLayout card=a.col();
        card.setBackground(a.touch(0,0,12));
        a.add(card,new Cover(entry),MATCH_PARENT,WRAP_CONTENT);
        a.gap(card,8);card.addView(line(entry.title,15,INK));
        if(!entry.artist.isEmpty()) {
            a.gap(card,3); card.addView(line(entry.artist,13,SUB));
        }
        a.button(card,entry.title+" "+entry.artist,v->enter(entry));
        if (hub.canSave(entry)) card.setOnLongClickListener(v->{hub.add(entry);return true;});
        return card;
    }
    private LinearLayout item(Place p,Entry entry,int index) {
        boolean album=p.parent!=null && "album".equals(p.parent.kind) && !entry.folder;
        LinearLayout row=a.row();
        LinearLayout select=a.row();
        select.setMinimumHeight(a.dp(60)); select.setBackground(a.touch(0,0,14));
        select.setPadding(a.dp(12),a.dp(10),a.dp(3),a.dp(10));
        if (album) {
            TextView n=a.mono(String.valueOf(entry.track>0?entry.track:index),13,SUB);
            n.setGravity(Gravity.CENTER); a.add(select,n,27,28);
        } else if (!entry.art.isEmpty() || !entry.folder || entry.kind.equals("playlist") || entry.kind.equals("album")) {
            a.add(select,new Cover(entry),43,43);
        } else a.add(select,new Glyph(entry.kind,PURPLE,23),27,29);
        a.gap(select,11);
        LinearLayout words=a.col();
        TextView title=a.label(entry.title,15,INK);
        title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END); words.addView(title);
        String desc=entry.artist;
        if(!entry.playable && !entry.folder && entry.id.startsWith("plex:"))desc="Check shared folder";
        if (album && desc.equals(p.parent.artist)) desc="";
        if (!album && !entry.album.isEmpty() && !entry.album.equals(entry.title))
            desc+=(desc.isEmpty()?"":"  ·  ")+entry.album;
        if(!desc.isEmpty()) {a.gap(words,4);words.addView(line(desc,13,SUB));}
        a.flex(select,words,WRAP_CONTENT);
        if (!entry.folder && entry.duration>0) {
            a.gap(select,7);
            select.addView(a.mono(String.format(Locale.UK,"%d:%02d",entry.duration/60,entry.duration%60),12,SUB));
        }
        boolean fromPlaylist=!hub.adding() && p.parent!=null && "playlist".equals(p.parent.kind) && entry.playable && !entry.folder;
        a.button(select,(entry.folder?"Open ":hub.adding()?"Add ":fromPlaylist?"Play from ":"Play ")+entry.title+" "+desc,v->{
            if(fromPlaylist)hub.playFrom(p.parent,entry,index-1);
            else enter(entry);
        });
        if(hub.canSave(entry))select.setOnLongClickListener(v->{hub.add(entry);return true;});
        a.flex(row,select,WRAP_CONTENT);
        if (hub.canSave(entry)) {
            if(hub.adding()) button(row,hub.contains(entry)?"tick":"plus","Add "+entry.title+" to playlist",()->hub.add(entry));
            else button(row,"more","Options for "+entry.title,()->options(entry,p.parent,index));
        }
        else if (entry.folder) {
            a.add(select,new Glyph("right",SUB,17),29,24); a.gap(select,5);
        } else a.gap(row,12);
        return row;
    }

    Icon glyph(String type,int color,int size){return new Glyph(type,color,size);}
    View coverFor(Entry entry){return new Cover(entry);}
    void resetHome(){cancel();stack.clear();a.scrollTop();if(picks==null && leader()!=null)load();else redraw();}
    boolean isHome(){return stack.isEmpty();}
    private final class Glyph extends Icon {
        Glyph(String type,int color,int size) {super(a,type,color,size);}
        @Override protected void onDraw(Canvas c) {
            float dim=a.dp(dp);
            c.translate((getWidth()-dim)/2f,(getHeight()-dim)/2f);
            c.scale(dim/24f,dim/24f);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.75f); p.setColor(colour);
            switch(symbol){
                case "plus": lines(c,5,12,19,12);lines(c,12,5,12,19);break;
                case "tick": lines(c,4,12,10,18,20,6);break;
                case "left": case "back": lines(c,15,5,8,12,15,19);break;
                case "right":lines(c,9,5,16,12,9,19);break;
                case "shuffle":
                    path.reset();path.moveTo(3,6);path.cubicTo(11,6,12,18,20,18);
                    c.drawPath(path,p); lines(c,17,15,20,18,17,21);
                    path.reset();path.moveTo(3,18);path.quadTo(7,18,9.5f,14.6f);
                    path.moveTo(13.5f,9.4f);path.quadTo(16.5f,6,20,6);
                    c.drawPath(path,p);lines(c,17,3,20,6,17,9);break;
                case "artist":
                    c.drawCircle(10,7,3.7f,p);c.drawArc(3,14,17,25,180,180,false,p);
                    c.drawArc(11,3.7f,19,10.7f,-61,122,false,p);
                    c.drawArc(11,14,22,25,-63,63,false,p);break;
                case "album":
                    c.drawCircle(12,12,9.2f,p);c.drawCircle(12,12,2.4f,p);
                    c.drawArc(6.3f,6.3f,17.7f,17.7f,187,67,false,p);
                    c.drawArc(6.3f,6.3f,17.7f,17.7f,7,67,false,p);break;
                case "track":
                    lines(c,9,17,9,6,20,3,20,14);
                    c.drawOval(2,14,9,20,p);c.drawOval(13,11,20,17,p);break;
                case "genre":
                    for(int i=0;i<4;i++){
                        if(i==1)c.drawCircle(17,7,3.4f,p);
                        else {
                            int x=4+10*(i%2),y=4+10*(i/2);c.drawRoundRect(x,y,x+6,y+6,1.4f,1.4f,p);
                        }
                    } break;
                case "saved": lines(c,5,3,19,3,19,21,12,16,5,21,5,3);break;
                case "playlist":
                    lines(c,3,5,19,5); lines(c,3,11,11,11); lines(c,3,17,9,17);
                    lines(c,18,18,18,10,22,10);c.drawOval(12,15,18,21,p);break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    for(int i=5;i<20;i+=7)c.drawCircle(i,12,1.9f,p);break;
                case "search": c.drawCircle(10.5f,10.5f,7,p); lines(c,16,16,21,21); break;
                default:
                    lines(c,3,7,3,19,21,19,21,7,13,7,10,4,3,4,3,7);break;
            }
        }
    }
    /** The speaker artwork replaces the vector sleeve as soon as it is ready. */
    private final class Cover extends FrameLayout {
        private final Path clip=new Path();
        Cover(Entry item) {
            super(a);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setBackground(a.box(0xff292137,0,11));
            addView(new Sleeve(a,item),MATCH_PARENT,MATCH_PARENT);
            if (!item.art.isEmpty() || "album".equals(item.kind) || "track".equals(item.kind)) {
                ImageView actual=new ImageView(a); actual.setScaleType(ImageView.ScaleType.CENTER_CROP);
                addView(actual,MATCH_PARENT,MATCH_PARENT);
                PopularAlbums.Cover fallback=catalogue==null || !"album".equals(item.kind)?null:
                        catalogue.cover(item.title,item.artist);
                if(fallback!=null)Artwork.pick(actual,item,fallback);
                else Artwork.music(actual,item,0);
            }
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            int r=Math.min(a.dp(11),w/5);
            clip.rewind(); clip.addRoundRect(0,0,w,h,r,r,Path.Direction.CW);
        }
        @Override protected void dispatchDraw(Canvas c) {
            int save=c.save();
            c.clipPath(clip);
            super.dispatchDraw(c);
            c.restoreToCount(save);
        }
        @Override protected void onMeasure(int width,int height) {
            int exact=MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(width),MeasureSpec.EXACTLY);
            super.onMeasure(exact,exact);
        }
    }
    private static final int[][] PALETTES={
            {0xff2b165c,0xff844ac5,0xfffaadac,0xffffefdc},
            {0xff092a48,0xff15878e,0xff8df5c3,0xfffdffeb},
            {0xff381549,0xffbe4461,0xffffa461,0xfffff1cc},
            {0xff1c194f,0xff6049d7,0xff75c3ff,0xffe5feff},
            {0xff371b5b,0xffcc5893,0xffffdebd,0xfffffae4},
            {0xff152442,0xff357f9e,0xffefb094,0xfffff8da}
    };
    static final class Sleeve extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path curve=new Path();
        final int[] palette;
        final int motif;
        final LinearGradient background,glow;
        Sleeve(MainActivity a,Entry item) {
            super(a);
            String name="track".equals(item.kind) && !item.album.isEmpty()?item.album:item.title;
            int hash=(item.artist+"\n"+name).hashCode()&0x7fffffff;
            motif=hash/11%5; palette=PALETTES[hash%PALETTES.length];
            background=new LinearGradient(5,4,79,108,palette[0],palette[1],Shader.TileMode.CLAMP);
            glow=new LinearGradient(22,4,61,95,palette[3],palette[2],Shader.TileMode.CLAMP);
        }
        @Override protected void onDraw(Canvas c) {
            c.scale(getWidth()/100f,getHeight()/100f);
            paint.setStyle(Paint.Style.FILL); paint.setShader(background); c.drawRect(0,0,100,100,paint);
            paint.setShader(glow);
            if(motif==0) {
                c.drawCircle(65,33,18,paint);paint.setShader(null);
                for(int i=0;i<5;i++){
                    paint.setColor(i%2==0?palette[1]:palette[0]); paint.setAlpha(155);
                    float off=i*10;
                    curve.reset();curve.moveTo(0,40+off);
                    curve.cubicTo(26,11+off,63,80+off,101,30+off);
                    curve.lineTo(101,101);curve.lineTo(0,101);curve.close();c.drawPath(curve,paint);
                    paint.setStyle(Paint.Style.STROKE);paint.setColor(palette[2]);paint.setStrokeWidth(.65f);
                    c.drawPath(curve,paint);paint.setStyle(Paint.Style.FILL);
                }
            } else if(motif==1) {
                c.rotate(-26,50,50);paint.setStrokeWidth(1.1f);paint.setStyle(Paint.Style.STROKE);
                for(int i=0;i<20;i++) c.drawOval(-12+i*2.1f,6+i,78+i*1.6f,94-i,paint);
            } else if(motif==2) {
                c.drawCircle(50,48,34,paint);paint.setShader(background);
                for(int i=0;i<10;i++)c.drawRect(0,41+i*4.6f,100,41+i*4.6f+(1+i*.38f),paint);
                paint.setShader(null);paint.setColor(palette[0]);paint.setAlpha(180);
                curve.reset();curve.moveTo(0,82);curve.lineTo(19,66);curve.lineTo(49,84);
                curve.lineTo(79,57);curve.lineTo(100,72);curve.lineTo(100,100);
                curve.lineTo(0,100);curve.close();c.drawPath(curve,paint);
            } else if(motif==3){
                paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.25f);
                for(int i=0;i<25;i++){
                    c.rotate(4,50,50);
                    c.drawRoundRect(6+i*1.5f,6+i*1.5f,94-i*1.5f,94-i*1.5f,3,3,paint);
                }
            } else {
                c.drawCircle(48,50,36,paint);
                paint.setShader(background);c.drawCircle(57,45,32,paint);
                paint.setShader(glow);c.drawCircle(70,27,7,paint);
                paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.1f);
                c.rotate(-36,50,50);
                for(int i=0;i<4;i++)c.drawOval(-9,34+i*2.7f,108,66-i*2.7f,paint);
            }
        }
    }
}
