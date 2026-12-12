package uk.smartdev.wave;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Room;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static uk.smartdev.wave.Instruments.*;

/** Search the phone's local catalogue while the speaker index fills in. */
final class MusicSearch {
    private static final String[] FILTER={"All","Artists","Tracks","Albums","Genres","Playlists","Album artists"};
    private static final String[] ID={"",MusicCatalog.ARTISTS,MusicCatalog.TRACKS,MusicCatalog.ALBUMS,
            MusicCatalog.GENRES,MusicCatalog.PLAYLISTS,MusicCatalog.ALBUM_ARTISTS};
    private static final int LIMIT=24;
    private final MainActivity a;
    private final MusicScreen music;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService local=Executors.newSingleThreadExecutor(),remote=Executors.newSingleThreadExecutor();
    private Future<?> cachedJob,networkJob;
    private AlertDialog dialog;
    private EditText field;
    private LinearLayout results,chips;
    private ScrollView viewport;
    private TextView status;
    private int filter,depth=-1,limit=LIMIT,scroll;
    private long lastUpdate;
    private volatile int request;
    private int localTicket;
    private boolean pending,reading,waiting;
    private String text="",origin;
    private List<Entry> cached=Collections.emptyList(),direct=Collections.emptyList();
    private final Runnable readLocal=this::readLocal,readSpeaker=this::readSpeaker;

    MusicSearch(MainActivity a,MusicScreen music){this.a=a;this.music=music;}
    void close(){hide();local.shutdownNow();remote.shutdownNow();}
    void reset(){hide();depth=-1;text="";filter=0;scroll=0;}
    void hide(){
        if(dialog!=null)dialog.dismiss();
        dialog=null;cancel();
    }
    private void cancel(){
        request++;localTicket++;
        ui.removeCallbacksAndMessages(null);
        if(cachedJob!=null)cachedJob.cancel(true);
        if(networkJob!=null)networkJob.cancel(true);
        pending=reading=waiting=false;
    }
    void afterPlayer(){
        if(music.visible && depth==music.depth())onReturn(depth);
    }
    void onReturn(int level){
        if(depth!=level)return;
        depth=-1;
        if(music.visible && music.leader()!=null)show(true);
    }
    void show(boolean returning){
        if(music.leader()==null || music.closed || a.isFinishing())return;
        hide();origin=music.key();
        if(!returning){depth=-1;filter=0;scroll=0;text="";}
        LinearLayout body=a.col();a.pad(body,13,12,8);
        LinearLayout header=a.row();
        music.button(header,"back","Close music search",this::hide);
        field=new EditText(a);
        field.setBackground(a.box(0xff15111f,0xff58466e,12));field.setTextColor(INK);
        field.setTextSize(16);field.setHintTextColor(FAINT);
        field.setSingleLine();field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        field.setHint("Artist, track or album");field.setContentDescription("Music library search");
        a.pad(field,12,9,9);field.setText(text);field.setSelection(text.length());
        a.flex(header,field,48);body.addView(header);a.gap(body,10);
        HorizontalScrollView filters=new HorizontalScrollView(a);filters.setHorizontalScrollBarEnabled(false);
        chips=a.row();filters.addView(chips);a.add(body,filters,MATCH_PARENT,40);drawChips();
        status=a.label("",12,SUB);a.pad(status,4,10,9);body.addView(status);
        viewport=new ScrollView(a);viewport.setFillViewport(true);
        results=a.col();viewport.addView(results);
        body.addView(viewport,new LinearLayout.LayoutParams(MATCH_PARENT,0,1f));
        int height=Math.max(340,Math.min(695,a.getResources().getConfiguration().screenHeightDp-80));
        // Respect the resized dialog viewport when the software keyboard appears.
        FrameLayout box=new FrameLayout(a){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int available=MeasureSpec.getMode(heightSpec)==MeasureSpec.UNSPECIFIED?
                        a.dp(height):Math.min(a.dp(height),MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(available,MeasureSpec.EXACTLY));
            }
        };
        box.addView(body,MATCH_PARENT,MATCH_PARENT);
        AlertDialog d=music.dialog(new AlertDialog.Builder(a).setView(box));
        dialog=d;
        d.setOnDismissListener(ignored->{if(dialog==d){dialog=null;cancel();}});
        Window w=d.getWindow();
        w.setBackgroundDrawable(a.box(DARK,BORDER,20));
        w.setLayout(Math.min(a.dp(580),a.getResources().getDisplayMetrics().widthPixels-a.dp(20)),WRAP_CONTENT);
        w.setSoftInputMode((returning?WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN:
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        field.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int count,int after){}
            public void onTextChanged(CharSequence s,int st,int before,int count){}
            public void afterTextChanged(Editable value){
                text=value.toString().trim();scroll=0;query(false);
            }
        });
        field.setOnEditorActionListener((v,id,e)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH && (e==null || e.getKeyCode()!=KeyEvent.KEYCODE_ENTER))return false;
            a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(),0);
            if(!text.isEmpty())query(true);
            return true;
        });
        field.requestFocus();query(true);
        if(returning && filter>3)filters.post(()->filters.fullScroll(View.FOCUS_RIGHT));
    }
    private void drawChips(){
        chips.removeAllViews();
        for(int i=0;i<FILTER.length;i++){
            int position=i;boolean chosen=filter==i;
            TextView t=a.label(FILTER[i],14,chosen?DEEP:PASTEL);
            t.setGravity(Gravity.CENTER);a.pad(t,13,0,0);
            t.setBackground(a.touch(chosen?PURPLE:PANEL,chosen?0:BORDER,15));
            a.button(t,"Search "+FILTER[i],v->{
                if(position==filter)return;
                filter=position;scroll=0;
                field.setHint(filter==0?"Artist, track or album":"Search "+FILTER[filter].toLowerCase(Locale.UK));
                drawChips();query(true);
            });
            t.setSelected(chosen);
            if(i>0)a.gap(chips,6);a.add(chips,t,WRAP_CONTENT,38);
        }
    }
    private boolean valid(int stamp){
        return request==stamp && dialog!=null && dialog.isShowing() && music.visible && origin.equals(music.key());
    }
    private void query(boolean now){
        cancel();limit=LIMIT;
        results.removeAllViews();cached=direct=Collections.emptyList();
        if(text.isEmpty()){status.setText("Start typing to see matches");return;}
        status.setText("Searching…");
        if(filter<=3)ui.postDelayed(readLocal,now?0:105);
        // Only use speaker searches for non-indexed categories, or to fill cold gaps.
        if(filter>3 || text.length()>=2 && !complete()){
            waiting=true;ui.postDelayed(readSpeaker,now?0:filter>3?320:485);
        }
    }
    private boolean complete(){
        LibraryIndex.State s=music.index.state();
        return filter==1?s.artistsComplete:filter==2?s.tracksComplete:filter==3?s.albumsComplete:s.complete;
    }
    void reconnected(){
        if(!waiting && !text.isEmpty() && valid(request) &&
                (filter>3 || text.length()>=2 && !complete())){
            waiting=true;
            ui.post(readSpeaker);
        }
    }
    void indexed(){
        if(dialog==null || text.isEmpty() || filter>3 || !valid(request))return;
        if(complete()){ui.removeCallbacks(readSpeaker);waiting=false;direct=Collections.emptyList();}
        if(reading){pending=true;return;}
        if(!ui.hasCallbacks(readLocal))ui.postDelayed(readLocal,complete()?0:Math.max(0,800-SystemClock.uptimeMillis()+lastUpdate));
    }
    private void readLocal(){
        if(!valid(request))return;
        final int stamp=request,ticket=++localTicket,cap=limit;
        String term=text,type=ID[filter];
        reading=true;pending=false;lastUpdate=SystemClock.uptimeMillis();
        cachedJob=local.submit(()->{
            List<Entry> rows;
            try{rows=music.index.search(term,type,cap+1);}catch(RuntimeException e){rows=Collections.emptyList();}
            List<Entry> found=rows;
            ui.post(()->{
                if(!valid(stamp) || ticket!=localTicket)return;
                reading=false;cached=found;draw();
                if(pending)indexed();
            });
        });
    }
    private void readSpeaker(){
        final int stamp=request,which=filter;
        Room room=music.leader();
        if(!valid(stamp) || room==null)return;
        if(which<=3 && complete()){waiting=false;draw();return;}
        String term=text;
        networkJob=remote.submit(()->{
            List<Entry> snapshot=new ArrayList<>();
            int[] categories=which==0?new int[]{1,2,3}:new int[]{which};
            for(int category:categories){
                if(stamp!=request || Thread.currentThread().isInterrupted())return;
                LibraryIndex.State state=music.index.state();
                if(category==1 && state.artistsComplete || category==2 && state.tracksComplete || category==3 && state.albumsComplete)continue;
                try{
                    snapshot.addAll(music.searchLibrary(room.ip,ID[category],term,0,which==0?6:LIMIT).items);
                }catch(Exception ignored){}
            }
            ui.post(()->{
                if(!valid(stamp))return;
                waiting=false;direct=complete() && which<=3?Collections.emptyList():snapshot;draw();
            });
        });
    }
    private void draw(){
        int old=results.getChildCount()==0?scroll:viewport.getScrollY();
        LinkedHashMap<String,Entry> unique=new LinkedHashMap<>();
        for(List<Entry> list:Arrays.asList(cached,direct))
            for(Entry item:list)unique.putIfAbsent(item.folder || item.uri.isEmpty()?item.kind+"|"+item.id:item.uri,item);
        boolean more=unique.size()>limit,building=filter<=3 && !complete();
        String message=unique.isEmpty()?(waiting?"Searching…":building?"No matches yet":"No matches"):
                Math.min(unique.size(),limit)+(more?"+":"")+(unique.size()==1?" match":" matches");
        if((building || filter>3) && music.usingPlex() && !music.config.status().isEmpty())
            message=(unique.isEmpty()?"":message+"  ·  ")+"Plex · "+music.config.status();
        else if(building)message+=music.index.state().busy?"  ·  Updating library":"  ·  Partial index";
        status.setText(message);
        results.removeAllViews();int i=0;
        for(Entry item:unique.values()){
            if(i++>=limit)break;
            results.addView(row(item));
        }
        if(more && limit<120){
            results.addView(music.action("Show more",false,()->{limit+=LIMIT;readLocal();}));
        }else if(filter!=0 && (filter>3 || building || more)){
            results.addView(music.action("Browse results on "+music.sourceName(),false,()->{
                depth=music.depth();scroll=viewport.getScrollY();hide();music.searchMore(FILTER[filter],ID[filter],text);
            }));
        }
        int stamp=request;viewport.post(()->{if(valid(stamp))viewport.scrollTo(0,old);});
    }
    private View row(Entry item){
        LinearLayout line=a.row(),tap=a.row();a.pad(tap,4,8,8);
        String kind=item.kind.equals("artist")?"Artist":item.kind.equals("track")?"Track":
                item.kind.equals("album")?"Album":item.kind.equals("playlist")?"Playlist":"Genre";
        if("artist".equals(item.kind) && item.art.isEmpty()){
            View portrait=music.glyph("artist",PURPLE,23);portrait.setBackground(a.box(0xff292038,0,21));a.add(tap,portrait,42,42);
        }else a.add(tap,music.coverFor(item),42,42);
        a.gap(tap,11);
        LinearLayout words=a.col();
        words.addView(music.line(item.title,15,INK));a.gap(words,3);
        String artist=item.artist.isEmpty() || item.artist.equals(item.title)?"":"  ·  "+item.artist;
        if(!item.folder && !item.album.isEmpty()){
            String visible=(item.title+" "+item.artist).toLowerCase(Locale.UK);
            for(String word:text.toLowerCase(Locale.UK).split("\\s+")){
                if(!visible.contains(word) && item.album.toLowerCase(Locale.UK).contains(word)){
                    artist+="  ·  "+item.album;
                    break;
                }
            }
        }
        words.addView(music.line(kind+artist,13,SUB));a.flex(tap,words,WRAP_CONTENT);
        a.button(tap,"Result "+kind+" "+item.title,v->{
            if(item.folder || !music.hub.adding()){depth=music.depth();scroll=viewport.getScrollY();}
            if(item.folder || !music.hub.adding())hide();
            music.enter(item);
        });
        tap.setBackground(a.touch(0,0,12));a.flex(line,tap,WRAP_CONTENT);
        if(music.hub.canSave(item)){
            Runnable add=()->{if(!music.hub.adding() || item.folder)hide();music.hub.add(item);};
            tap.setOnLongClickListener(v->{add.run();return true;});
            music.button(line,music.hub.contains(item)?"tick":"plus","Add "+item.title+" to playlist",add);
        }else a.add(line,music.glyph("right",FAINT,18),36,40);
        return line;
    }
}
