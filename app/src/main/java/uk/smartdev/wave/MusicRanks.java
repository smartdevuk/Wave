package uk.smartdev.wave;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Room;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static uk.smartdev.wave.Instruments.*;

/** Two separate rankings. The public list is only matched on listener request. */
final class MusicRanks {
    private static final int PREVIEW=5, LIMIT=100;
    private static final int[] DAYS={30,365,0};
    private static final String[] WINDOWS={"30 days","12 months","All time"};
    private static final String[] CHOICES={"Last 30 days","Last 12 months","All time"};
    private final MusicHub hub;
    private final MainActivity a;
    private final MusicScreen screen;
    private final LinearLayout root;
    private final MusicHistory history;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private boolean chart, loading, closed;
    private int window,period;
    private volatile int revision;
    private long historyRev=-1;
    private Future<?> active;
    private List<Entry> matches;
    private HitCharts.Ranking source;
    private boolean computing;
    private long compared=-1;
    private final Runnable recompute=this::compare;
    private String notice="", note="";
    private TextView status;
    private LinearLayout area;
    boolean full;
    private int homeScroll;
    private String title="",description="";
    private List<Entry> selection=Collections.emptyList();
    private Map<String,Integer> counts=Collections.emptyMap();

    MusicRanks(MusicHub h){
        hub=h;a=h.a;root=h.root;screen=h.screen;
        history=MusicHistory.get(a);
        window=Math.max(0,Math.min(2,a.house.prefs.getInt("historyWindow",0)));
        period=Math.max(0,Math.min(HitCharts.PERIODS.length-1,a.house.prefs.getInt("hitPeriod",0)));
    }
    void destroy(){closed=true;cancel();io.shutdownNow();}
    void changedRoom(){
        cancel();
        matches=null;note="";
        full=false;
    }
    private void cancel(){
        revision++;loading=false;source=null;compared=-1;computing=false;
        hub.ui.removeCallbacks(recompute);
        if(active!=null)active.cancel(true);
        active=null;notice="";
    }
    void refresh(){
        if(!chart && !full && historyRev!=history.version() && area!=null && area.isAttachedToWindow())render();
    }
    void home(){
        area=a.col();root.addView(area);
        if(chart && source==null && !loading && matches==null && notice.isEmpty() && screen.leader()!=null)load(false);
        else {render();indexed();}
    }
    private void render(){
        if(closed || area==null)return;
        area.removeAllViews(); status=null;
        LinearLayout row=a.row();
        boolean narrow=a.getResources().getConfiguration().screenWidthDp<372;
        for(int i=0;i<2;i++){
            boolean active=chart==(i==1);
            String name=i==0?"Most played":"UK hits";
            TextView t=a.label(name,narrow?15:17,active?INK:FAINT);
            t.setMaxLines(1);t.setGravity(Gravity.CENTER);
            t.setBackground(a.touch(active?SELECTED:0,active?SELECTED_EDGE:0,11));
            final boolean hits=i==1;
            a.button(t,name,v->{
                if(chart==hits)return;
                chart=hits;
                if(chart && matches==null && !loading){
                    load(false);return;
                }
                render();indexed();
            });
            t.setSelected(active);
            a.add(row,t,narrow?(i==0?99:65):(i==0?116:77),40);a.gap(row,3);
        }
        a.flex(row,new Space(a),1);
        LinearLayout picker=a.row();
        TextView label=screen.line(chart?HitCharts.PERIODS[period]:WINDOWS[window],narrow?12:13,MINT);
        picker.addView(label);a.gap(picker,3);a.add(picker,new Icon(a,"chevron",MINT,16),16,21);
        a.button(picker,"Choose ranking period",v->choose());
        a.add(row,picker,WRAP_CONTENT,43);
        area.addView(row);a.gap(area,8);
        if(chart){
            if(loading && (matches==null || matches.isEmpty())){
                LinearLayout loadingRow=panel();LinearLayout line=a.row();a.pad(line,13,8,8);
                status=a.label(notice,13,SOFT);a.flex(line,status,WRAP_CONTENT);
                link(line,"Cancel",()->{cancel();render();});
                loadingRow.addView(line);area.addView(loadingRow);return;
            }
            if(matches==null || matches.isEmpty()){
                String text=matches!=null && !screen.index.state().tracksComplete?"Indexing paused. Retry when the library is available.":
                        matches!=null?"No matches in your library. Try another period.":
                        !notice.isEmpty()?notice:period>=HitCharts.LIVE?
                        "Compare Apple Music’s UK Top 100 with your library on this phone.":
                        "Find UK hits in your library.";
                boolean retry=matches==null || !screen.index.state().tracksComplete;
                empty(text,retry?"Find matches":"Change period",retry?()->load(false):this::choose);
                if(matches!=null || !notice.isEmpty()) {
                    LinearLayout info=a.row();
                    link(info,"Chart info",this::about);
                    area.addView(info);
                }
                return;
            }
            if(loading || !screen.index.state().tracksComplete){
                status=a.label(notice,12,SUB);a.pad(status,5,0,9);area.addView(status);
            }
            if(note.contains("Saved chart from")){
                TextView cached=a.label(note.substring(note.indexOf("Saved chart from")),12,SOFT);
                a.pad(cached,5,0,8);area.addView(cached);
            }
            rows(matches,Collections.emptyMap());
        }else{
            historyRev=history.version();
            List<MusicHistory.Hit> hits=history.top(DAYS[window],LIMIT);
            if(hits.isEmpty()){
                empty(history.enabled()?"Your top tracks will appear as you listen to library music in SoYes.":"Listening history is off on this phone.","History",this::settings);
                return;
            }
            List<Entry> tracks=new ArrayList<>();Map<String,Integer> values=new HashMap<>();
            for(MusicHistory.Hit hit:hits){tracks.add(hit.entry);values.put(hit.entry.uri,hit.plays);}
            rows(tracks,values);
        }
    }
    private LinearLayout panel(){LinearLayout card=a.col();card.setBackground(a.box(PANEL,BORDER,15));return card;}
    private void empty(String message,String action,Runnable click){
        LinearLayout card=panel(),line=a.row();a.pad(line,14,12,12);
        TextView hint=a.text(message,13,SUB,"sans-serif");hint.setLineSpacing(a.dp(3),1);
        a.flex(line,hint,WRAP_CONTENT);a.gap(line,9);
        link(line,action,click);card.addView(line);area.addView(card);
    }
    private void link(LinearLayout row,String text,Runnable action){
        TextView v=a.label(text,13,MINT);a.pad(v,5,0,0);v.setGravity(Gravity.CENTER);
        v.setBackground(a.touch(0,0,10));a.button(v,text,k->action.run());
        a.add(row,v,WRAP_CONTENT,42);
    }
    private void choose(){
        if(chart){
            String[] names=HitCharts.PERIODS.clone();
            names[8]="All eras · UK Top 10";
            names[9]="UK now · Apple Music";
            names[10]="UK now · Released in the last year";
            names[11]="UK now · Released in the last 5 years";
            screen.dialog(new AlertDialog.Builder(a).setTitle("UK hits in your library")
                    .setSingleChoiceItems(names,period,(d,i)->{
                        d.dismiss();period=i;
                        a.house.prefs.edit().putInt("hitPeriod",i).apply();
                        load(false);
                    }).setPositiveButton("Close",null).setNeutralButton("How it works",(d,i)->about()));
        }else{
            screen.dialog(new AlertDialog.Builder(a).setTitle("Most played")
                    .setSingleChoiceItems(CHOICES,window,(d,i)->{
                        d.dismiss();window=i;
                        a.house.prefs.edit().putInt("historyWindow",i).apply();
                        render();
                    }).setPositiveButton("Close",null).setNeutralButton("History",(d,i)->settings()));
        }
    }
    private void settings(){
        boolean on=history.enabled();
        screen.dialog(new AlertDialog.Builder(a).setTitle("Listening history")
                .setMessage("SoYes counts a play after 30 seconds or halfway through a shorter track. It follows the most recent library queue started in SoYes, including while the phone is locked. Turning off history leaves playback and the Android media controls available.\n\nHistory stays on this phone. Remote Plex profiles have their own play counts.")
                .setPositiveButton(on?"Turn off":"Turn on",(d,i)->{history.enabled(!on);render();})
                .setNegativeButton("Close",null).setNeutralButton("Clear history",(d,i)->
                        screen.dialog(new AlertDialog.Builder(a).setTitle("Clear listening history?")
                                .setMessage("Remove play counts for this library on this phone? Your playlists and music files will stay in place.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Clear",(a1,i1)->{history.clear();render();}))));
    }
    private void about(){
        screen.dialog(new AlertDialog.Builder(a).setTitle("How UK hits work")
            .setMessage("Decades use a track’s first UK Top 10 appearance, from 1952 to 3 December 2026. SoYes ranks hits using peak position and weeks in the Top 10. This is a SoYes score, independent of sales. Data adapted from Wikipedia contributors under CC BY-SA 4.0.\n\nUK now uses Apple Music’s UK Top 100. Its one-year and five-year options filter that chart by release date.\n\nSoYes compares titles and artists on this phone. Your library stays private. Some editions or credits may differ. The index stays on this phone and resumes after interruption. Results can change while indexing. Refresh matches rebuilds the index from the selected library.")
            .setNegativeButton("Close",null).setNeutralButton("Sources",(d,i)->sources())
            .setPositiveButton("Refresh matches",(d,i)->load(true)));
    }
    private void sources(){
        StringBuilder text=new StringBuilder("Current chart\n"+HitCharts.FEED+"\n\n");
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(a.getAssets().open("charts/SOURCES.md"),StandardCharsets.UTF_8))){
            String line;while((line=reader.readLine())!=null)text.append(line).append('\n');
        }catch(IOException unavailable){text.append("See the UK hits attribution in the SoYes source archive.");}
        TextView copy=a.text(text.toString(),14,SUB,"sans-serif");copy.setTextIsSelectable(true);
        a.pad(copy,20,14,14);ScrollView scroll=new ScrollView(a);scroll.addView(copy);
        screen.dialog(new AlertDialog.Builder(a).setTitle("Chart sources").setView(scroll).setNegativeButton("Done",null));
    }
    private void load(boolean refresh){
        Room room=screen.leader();
        if(room==null)return;
        cancel();int ticket=revision,index=period;
        matches=null;loading=true;note="";
        screen.index.start(room,refresh);
        notice=index>=HitCharts.LIVE?"Getting the UK chart…":"Reading UK hits…";render();
        active=io.submit(()->{
            try{
                HitCharts.Ranking list=HitCharts.read(a,index,refresh);
                hub.ui.post(()->{
                    if(ticket!=revision || closed)return;
                    active=null;source=list;note=list.note;
                    compare();
                });
            }catch(Exception problem){
                hub.ui.post(()->{
                    if(ticket!=revision || closed)return;
                    loading=false;active=null;notice=index>=HitCharts.LIVE?"Couldn’t load this chart. Check Wi-Fi or try a decade.":"Couldn’t read the UK chart.";
                    if(chart)render();
                });
            }
        });
    }
    void indexed(){
        if(!chart || closed || source==null || !screen.visible)return;
        LibraryIndex.State state=screen.index.state();
        if(status!=null && !state.tracksComplete)status.setText(progress(state));
        if(compared==state.version || computing)return;
        if(state.tracksComplete || !state.busy)hub.ui.removeCallbacks(recompute);
        if(!hub.ui.hasCallbacks(recompute))
            hub.ui.postDelayed(recompute,state.tracksComplete || !state.busy || matches==null || matches.isEmpty()?0:900);
    }
    private static String progress(LibraryIndex.State s){
        if(!s.busy && !s.tracksComplete)return "Partial results · Indexing paused";
        return s.total>0?String.format(Locale.UK,"Updating · %,d of %,d tracks",s.scanned,s.total):"Checking your library…";
    }
    private void compare(){
        if(source==null || computing || closed)return;
        HitCharts.Ranking list=source;
        int ticket=revision;
        LibraryIndex.State state=screen.index.state();
        compared=state.version;computing=true;
        active=io.submit(()->{
            List<Entry> found=screen.index.hits(list.songs,LIMIT);
            hub.ui.post(()->{
                if(ticket!=revision || closed)return;
                computing=false;active=null;
                boolean more=state.busy && !state.tracksComplete;
                boolean redraw=loading!=more || matches==null || found.size()!=matches.size();
                if(!redraw)for(int i=0;i<Math.min(PREVIEW,found.size());i++)
                    if(!found.get(i).uri.equals(matches.get(i).uri)){redraw=true;break;}
                loading=more;
                notice=progress(state);
                matches=found;
                if(chart && redraw)render();
                else if(status!=null)status.setText(notice);
                indexed();
            });
        });
    }
    private void rows(List<Entry> tracks,Map<String,Integer> plays){
        LinearLayout bar=a.row(),play=a.row();
        a.pad(play,8,0,0);
        a.add(play,new Icon(a,"play",MINT,16),18,22);a.gap(play,4);
        play.addView(a.label("Play all",14,MINT));
        play.setBackground(a.touch(0,0,11));
        // A running index may have replaced matches below the five visible rows.
        a.button(play,"Play all",v->hub.playTracks(ranked(tracks),0,false));
        a.add(bar,play,WRAP_CONTENT,44);
        a.flex(bar,new Space(a),1);
        LinearLayout more=a.row();
        String label="View all ("+tracks.size()+")";
        more.addView(a.label(label,14,MINT));a.gap(more,5);
        a.add(more,screen.glyph("right",MINT,14),19,22);
        more.setBackground(a.touch(0,0,11));
        a.button(more,label,v->show(chart?"UK hits · "+HitCharts.PERIODS[period]:"Most played",
                chart?note:CHOICES[window],ranked(tracks),plays));
        a.add(bar,more,WRAP_CONTENT,44);
        area.addView(bar);
        LinearLayout card=panel();
        for(int i=0;i<Math.min(PREVIEW,tracks.size());i++){
            if(i>0)a.divider(card);
            card.addView(row(tracks,i,plays,false));
        }
        area.addView(card);
    }
    private List<Entry> ranked(List<Entry> entries){
        return chart && matches!=null?matches:entries;
    }
    private View row(List<Entry> tracks,int index,Map<String,Integer> plays,boolean playFrom){
        Entry item=tracks.get(index);
        LinearLayout row=a.row(),tap=a.row();
        tap.setPadding(a.dp(5),a.dp(8),0,a.dp(8));
        TextView ordinal=a.mono(String.valueOf(index+1),12,FAINT);ordinal.setGravity(Gravity.CENTER);
        a.add(tap,ordinal,29,34);a.add(tap,screen.coverFor(item),41,41);a.gap(tap,10);
        LinearLayout words=a.col();
        words.addView(screen.line(item.title,15,INK));a.gap(words,4);
        words.addView(screen.line(item.artist.isEmpty()?item.album:item.artist,13,SUB));a.flex(tap,words,WRAP_CONTENT);
        if(plays.containsKey(item.uri)){
            a.gap(tap,8);tap.addView(a.mono(plays.get(item.uri)+"×",12,SOFT));
        }
        tap.setBackground(a.touch(0,0,11));a.flex(row,tap,WRAP_CONTENT);
        a.button(tap,"Play "+item.title+" by "+item.artist,v->{
            if(playFrom)hub.playTracks(tracks,index,false);else screen.play(item,false,0);
        });
        tap.setOnLongClickListener(v->{hub.add(item);return true;});
        screen.button(row,"more","Options for "+item.title,()->screen.options(item,null,0));
        return row;
    }
    void preview(String name,List<Entry> tracks){show(name+" mix",tracks.size()+" tracks · Shuffled selection",tracks,Collections.emptyMap());}
    void timed(String name,int minutes,List<Entry> tracks){
        int total=0;
        for(Entry track:tracks)total+=track.duration;
        String length=String.format(Locale.UK,"%d:%02d",total/60,total%60);
        show(name+" · "+minutes+" min",length+" · "+tracks.size()+(tracks.size()==1?" track":" tracks")+
                " · Whole songs by listed length. Playback settings may change the finish time.",tracks,Collections.emptyMap());
    }
    private void show(String name,String note,List<Entry> tracks,Map<String,Integer> plays){
        homeScroll=screen.scrollY();
        full=true;title=name;description=note;counts=plays;selection=tracks;
        drawFull();a.scrollTop();
    }
    void back(){
        full=false;selection=Collections.emptyList();counts=Collections.emptyMap();
        screen.redraw();screen.scrollBack(homeScroll);
    }
    void drawFull(){
        root.removeAllViews();
        LinearLayout top=a.row();
        screen.button(top,"back","Back to music",hub::back);
        TextView heading=a.title(title,21);a.ellipsise(heading);a.flex(top,heading,WRAP_CONTENT);
        screen.button(top,"plus","Save selection to playlist",()->hub.saveAs(selection));
        root.addView(top);a.gap(root,6);screen.route();
        screen.tip(description);
        LinearLayout actions=a.row();
        a.flex(actions,screen.action("Play all",true,()->hub.playTracks(selection,0,false)),WRAP_CONTENT);
        a.gap(actions,10);a.flex(actions,screen.action("Shuffle",false,()->hub.playTracks(selection,0,true)),WRAP_CONTENT);
        root.addView(actions);a.gap(root,13);
        LinearLayout card=panel();
        for(int i=0;i<selection.size();i++){
            if(i>0)a.divider(card);
            card.addView(row(selection,i,counts,true));
        }
        root.addView(card);
    }
}
