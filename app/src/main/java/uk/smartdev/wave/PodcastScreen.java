package uk.smartdev.wave;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import uk.smartdev.wave.PodcastStore.Episode;
import uk.smartdev.wave.PodcastStore.Show;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Browsing never starts playback. The service owns media, not the activity. */
final class PodcastScreen {
    private static final int HOME=0, SEARCH=1, SERIES=2, IMPORT=301, EXPORT=302;
    private static final int SHOWS=0, QUEUE=1, SAVED=2, PAGE=25;
    private static final String PHONE="@phone", MIRROR="@mirror";
    private final MainActivity a;
    private final LinearLayout root;
    private final PodcastStore db;
    private final PodPlayer player;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newFixedThreadPool(3);
    private final Set<String> downloads=new HashSet<>();
    private final List<Dialog> dialogs=new ArrayList<>();
    private final SimpleDateFormat stamp=new SimpleDateFormat("d MMM yyyy",Locale.UK);

    private int screen=HOME, shelf=SHOWS, parent=HOME, count=PAGE, request;
    private boolean visible, destroyed, working, dragging, hidePlayed;
    private boolean fullPlayer, priorList;
    private int pendingStart=-1, playerCount=PAGE, returnOffset, shownSession=-1;
    private TextView opening;
    private String message="", query="", route="";
    private boolean wasBusy, wasPlaying;
    private List<Show> results=Collections.emptyList();
    private Show series;
    private Episode displayed;
    private EditText entry;
    private TextView outputName, left, right, rate, failure, undo, status;
    private Level timeline;
    private Symbol toggle;
    private int undoSeconds=-1;
    private String undoUrl="";
    private long undoUntil;
    private final Runnable tick=new Runnable() {
        public void run() {
            if (!visible || destroyed) return;
            refresh();
            main.postDelayed(this,650);
        }
    };

    PodcastScreen(MainActivity activity,LinearLayout root) {
        a=activity;
        this.root=root;
        db=PodcastStore.get(a);
        player=PodPlayer.get(a);
    }
    void show() {
        if (destroyed) return;
        if (!visible) {
            visible=true;
            redraw();
            main.removeCallbacks(tick);
            main.post(tick);
        }
    }
    // Backgrounding during loading (for example to answer a permission prompt)
    // should not lose a user-initiated start. Changing tabs deliberately cancels navigation.
    void suspend() { visible=false; main.removeCallbacks(tick); closeKeyboard(); }
    void hide() { pendingStart=-1; suspend(); }
    void destroy() {
        hide(); destroyed=true;
        for (Dialog dialog:new ArrayList<>(dialogs)) dialog.dismiss();
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
    private ScrollView scroller() {
        for (android.view.ViewParent p=root.getParent();p!=null;p=p.getParent())
            if (p instanceof ScrollView) return (ScrollView)p;
        return null;
    }
    void nowPlaying() {
        if (destroyed || recent()==null) return;
        pendingStart=-1;
        openPlayer();
    }
    private void openPlayer() {
        if (!fullPlayer) {
            ScrollView scroll=scroller();
            returnOffset=scroll==null?0:scroll.getScrollY();
        }
        closeKeyboard();
        fullPlayer=true; priorList=false; playerCount=PAGE;
        redraw(); a.scrollTop();
    }
    boolean showingPlayer() { return fullPlayer; }
    int afterRoomStart(int offset) {
        if (!fullPlayer || screen!=SERIES) return offset;
        fullPlayer=false;
        return returnOffset;
    }
    boolean back() {
        pendingStart=-1;
        if (fullPlayer) {
            fullPlayer=false; redraw();
            int y=returnOffset;
            root.post(()->{
                ScrollView scroll=scroller();
                if (scroll!=null && !destroyed && visible && !fullPlayer) scroll.scrollTo(0,y);
            });
            return true;
        }
        if (screen==HOME) return false;
        closeKeyboard();
        cancelRequest();
        screen=screen==SERIES?parent:HOME;
        count=PAGE;
        redraw(); a.scrollTop();
        return true;
    }
    private void home() {
        fullPlayer=false; pendingStart=-1;
        cancelRequest(); closeKeyboard();
        screen=HOME; count=PAGE; redraw(); a.scrollTop();
    }
    private void cancelRequest() { ++request; working=false; message=""; }
    private void toast(String s) {
        if (!destroyed) Toast.makeText(a.getApplicationContext(),s,Toast.LENGTH_SHORT).show();
    }
    private AlertDialog dialog(AlertDialog.Builder builder) {
        return present(builder.create());
    }
    private AlertDialog present(AlertDialog d) {
        dialogs.add(d);
        d.setOnDismissListener(ignored->dialogs.remove(d));
        if (!destroyed && !a.isFinishing()) d.show();
        return d;
    }
    private boolean same(Episode e, Episode other) {
        return e==other || (e!=null && other!=null && (e.url.equals(other.url) ||
                (!e.guid.isEmpty() && e.feed.equals(other.feed) && e.guid.equals(other.guid))));
    }
    private Episode recent() { return player.current!=null?player.current:db.recent(); }
    private int position(Episode e) { return Math.max(0,same(e,player.current)?player.position:db.position(e)); }
    private int duration(Episode e) { return same(e,player.current) && player.duration>0?player.duration:e.duration; }
    private String time(int sec) { return PodcastJump.time(sec); }
    private String summary(Episode e) {
        ArrayList<String> parts=new ArrayList<>();
        if (db.played(e)) parts.add("Played");
        if (e.date>0) parts.add(stamp.format(new Date(e.date)));
        int total=duration(e), pos=position(e);
        if (pos>0 && total>pos && !db.played(e)) parts.add(((total-pos+59)/60)+" min left");
        else if (total>0) parts.add(((total+59)/60)+" min");
        if (downloads.contains(e.url)) parts.add("Saving…");
        else if (db.offline(e)!=null) parts.add("Saved");
        return TextUtils.join("  ·  ",parts);
    }
    private void redraw() {
        if (!visible || destroyed) return;
        root.removeAllViews();
        timeline=null; outputName=null; entry=null; dragging=false; failure=opening=null;
        displayed=recent();
        wasBusy=player.busy; wasPlaying=player.playing;
        shownSession=player.confirmed()?player.requestId():-1;
        if (fullPlayer && displayed!=null) { playerPage(displayed); return; }
        if (pendingStart>=0 && screen!=HOME) {
            LinearLayout progress=panel(false),bar=a.row();
            a.pad(bar,12,3,3);
            opening=lines(a.label(loadingLabel(),14,SOFT),2);
            a.flex(bar,opening,WRAP_CONTENT);
            TextView cancel=a.label("Cancel",14,MINT);
            a.pad(cancel,10,0,0); a.button(cancel,"Cancel episode",v->{
                if (pendingStart!=player.requestId()) return;
                pendingStart=-1;
                if(player.remote)player.endRemote();else player.detach();
                redraw();
            });
            a.add(bar,cancel,WRAP_CONTENT,44);progress.addView(bar);root.addView(progress);a.gap(root,12);
        }
        if (screen==SERIES && series!=null) showSeries();
        else if (screen==SEARCH) searchView();
        else library();
    }
    private String loadingLabel(){
        return player.stage.isEmpty()?player.remote?"Waiting for "+player.roomName+"…":"Opening episode…":player.stage;
    }
    private void awaitPlayback() {
        pendingStart=player.requestId();
        if (!player.busy && !player.playing && !player.error.isEmpty()) {
            pendingStart=-1;toast(player.error);
        }
        // Show transport controls straight away when starting from a show.
        // Queue removal and the switch to a live Sonos room still require confirmation.
        if (pendingStart>=0 && screen==SERIES && !fullPlayer) openPlayer();
        else {
            redraw();
            if (fullPlayer || screen==HOME) a.scrollTop();
            else if(pendingStart>=0)toast(loadingLabel());
        }
        refresh();
    }
    void refresh() {
        if (!visible || destroyed) return;
        if (pendingStart>=0) {
            if (pendingStart!=player.requestId() || !player.busy && !player.playing && !player.error.isEmpty()) {
                pendingStart=-1;
                if (!player.error.isEmpty() && !fullPlayer && screen!=HOME) toast(player.error);
                redraw(); return;
            }
            if (player.confirmed()) {
                pendingStart=-1;
                if (player.remote) a.playbackStarted(true);
                else if (!fullPlayer) nowPlaying();
                else redraw();
                return;
            }
            if (opening!=null) opening.setText(loadingLabel());
        }
        if ((fullPlayer || screen==HOME) && (!same(displayed,recent()) || ((fullPlayer || shelf==QUEUE) &&
                (wasBusy && !player.busy || !wasPlaying && player.playing ||
                 player.confirmed() && shownSession!=player.requestId())))) { redraw(); return; }
        wasBusy=player.busy; wasPlaying=player.playing;
        if (outputName!=null) outputName.setText(routeLabel());
        if (timeline!=null && displayed!=null) playerState();
    }

    // Small vector controls share the Port22 palette and 24-unit grid.
    private final class Symbol extends Icon {
        Symbol(String symbol,int colour,int size) { super(a,symbol,colour,size); }
        @Override protected void onDraw(Canvas c) {
            int mark=c.save();
            super.onDraw(c);
            p.setStyle(Paint.Style.STROKE); p.setColor(colour); p.setStrokeWidth(1.8f);
            switch (symbol) {
                case "back": lines(c,15,5,8,12,15,19); break;
                case "right": lines(c,9,5,16,12,9,19); break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    for (int x=5;x<=19;x+=7) c.drawCircle(x,12,1.8f,p);
                    break;
                case "hold":
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5,4,10,20,1.3f,1.3f,p);
                    c.drawRoundRect(14,4,19,20,1.3f,1.3f,p); break;
                case "mark":
                    lines(c,5.5f,4,5.5f,21,12,16.6f,18.5f,21,18.5f,4,18,3,6,3,5.5f,4); break;
                case "phone":
                    c.drawRoundRect(5.5f,1.8f,18.5f,22.2f,2.6f,2.6f,p);
                    lines(c,10,18.5f,14,18.5f); break;
                case "previousEpisode": case "nextEpisode":
                    if ("previousEpisode".equals(symbol)) c.scale(-1,1,12,12);
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    lines(c,5,5,15.5f,12,5,19,5,5); lines(c,19,5,19,19);break;
                case "rewind": case "forward":
                    boolean forward=symbol.equals("forward");
                    int x=c.save();
                    if (forward) c.scale(-1,1,12,12);
                    p.setStrokeWidth(1.55f);
                    c.drawArc(3,4.5f,21,22.5f,-91,308,false,p);
                    lines(c,14,1.6f,10.5f,4.5f,14,7.6f);
                    c.restoreToCount(x);
                    p.setTextAlign(Paint.Align.CENTER); p.setTextSize(8.1f);
                    p.setFakeBoldText(true); p.setStyle(Paint.Style.FILL);
                    c.drawText(forward?"30":"15",12,16.5f,p);
                    break;
            }
            c.restoreToCount(mark);
        }
    }
    private Symbol icon(LinearLayout l,String name,String desc,int size,Runnable run) {
        Symbol icon=new Symbol(name,SOFT,size);
        icon.setBackground(a.touch(0,0,22));
        a.button(icon,desc,v->run.run());
        a.add(l,icon,44,44);
        return icon;
    }
    private TextView action(String text,boolean primary,Runnable fn) {
        TextView v=a.label(text,15,primary?DEEP:SOFT);
        a.pad(v,12,10,10);
        v.setGravity(Gravity.CENTER); v.setMinimumHeight(a.dp(46));
        v.setBackground(a.touch(primary?MINT:TILE,primary?0:TILE_EDGE,12));
        a.button(v,text,b->fn.run()); return v;
    }
    private TextView lines(TextView t,int max) {
        t.setMaxLines(max); t.setEllipsize(TextUtils.TruncateAt.END);
        t.setLineSpacing(a.dp(2),1); return t;
    }
    private TextView copy(String s) {
        TextView v=a.text(s,14,SUB,"sans-serif"); v.setLineSpacing(a.dp(4),1); return v;
    }
    private LinearLayout panel(boolean hero) {
        LinearLayout c=a.col();
        if (hero) {
            c.setBackground(SoYesArt.player(a,false));
            a.pad(c,16,15,15);
        } else c.setBackground(a.box(PANEL,BORDER,16));
        return c;
    }
    private void cover(LinearLayout r,String url,int size) {
        artwork(r,url,"",size);
    }
    private FrameLayout episodeArt(LinearLayout row,Episode e,int size) {
        String backup=e.showArt;
        if (backup.isEmpty() && series!=null && e.feed.equals(series.feed)) backup=series.art;
        if (backup.isEmpty()) for (Show show:db.shows()) if (show.feed.equals(e.feed)) {backup=show.art;break;}
        return artwork(row,e.art,backup,size);
    }
    private FrameLayout artwork(LinearLayout r,String url,String backup,int size) {
        FrameLayout frame=new SoYesArt.Cover(a,11);
        frame.setBackground(a.box(TILE,TILE_EDGE,11));
        frame.addView(new Icon(a,"radio",MINT,Math.round(size*.53f)),
                new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT));
        if (url!=null && !url.isEmpty() || !backup.isEmpty()) {
            ImageView image=new ImageView(a);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(image,new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT));
            Artwork.load(image,url,backup,size);
        }
        a.add(r,frame,size,size);
        return frame;
    }
    private LinearLayout heading(String name,boolean back) {
        LinearLayout row=a.row();
        if (back) icon(row,"back","Back",24,this::back);
        a.flex(row,lines(a.title(name,23),1),WRAP_CONTENT);
        root.addView(row); a.gap(root,11);
        return row;
    }
    private void tip(String s) {
        TextView v=copy(s);
        a.pad(v,4,13,8); root.addView(v);
    }
    private void progress() {
        if (working) {
            ProgressBar bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(true); a.add(root,bar,MATCH_PARENT,20);
        }
        if (!message.isEmpty()) tip(message);
    }

    private void library() {
        List<Show> shows=db.shows();
        List<Episode> queue=db.queue(), saved=db.downloads();
        boolean empty=displayed==null && shows.isEmpty() && saved.isEmpty() && queue.isEmpty();
        LinearLayout h=heading("Podcasts",false);
        if (!empty) icon(h,"search","Find a podcast",22,this::openSearch);
        icon(h,"more","Podcast options",22,this::options);
        if (empty) {
            LinearLayout hero=panel(true);
            a.pad(hero,18,20,20);
            a.add(hero,new WelcomeArt(),MATCH_PARENT,130);
            a.gap(hero,12);
            TextView title=a.title("Find a show",22);
            title.setGravity(Gravity.CENTER); hero.addView(title);
            a.gap(hero,8);
            TextView intro=copy("Search by name or paste a feed link.\nListen on your phone or Sonos.");
            intro.setGravity(Gravity.CENTER); hero.addView(intro);
            a.gap(hero,20);
            searchBox(hero,"");
            root.addView(hero);
            progress();
            a.gap(root,21);
            LinearLayout card=panel(false);
            LinearLayout row=a.row(); a.pad(row,15,16,16);
            a.add(row,new Icon(a,"plus",MINT,20),22,24); a.gap(row,11);
            LinearLayout labels=a.col();
            labels.addView(a.label("Import subscriptions",16,INK)); a.gap(labels,4);
            labels.addView(copy("Open an OPML file from another player."));
            a.flex(row,labels,WRAP_CONTENT); a.gap(row,8);
            a.add(row,new Symbol("right",SUB,18),20,20);
            a.button(row,"Import OPML subscriptions",v->pick(false)); card.addView(row); root.addView(card);
            return;
        }
        if (displayed!=null) playerCard(displayed);
        else output(root,false);
        progress();
        a.gap(root,18);
        LinearLayout tabs=a.row(); tabs.setBackground(a.box(PANEL,BORDER,13)); a.pad(tabs,4,4,4);
        String[] names={"Shows","Up next","Downloads"};
        for (int i=0;i<names.length;i++) {
            int idx=i;
            TextView t=a.label(names[i],14,shelf==i?INK:SUB);
            a.pad(t,2,8,8); t.setGravity(Gravity.CENTER); t.setMinimumHeight(a.dp(38));
            t.setBackground(a.touch(shelf==i?SELECTED:0,shelf==i?SELECTED_EDGE:0,10));
            t.setSelected(shelf==i);
            a.button(t,names[i],v->{shelf=idx; count=PAGE; redraw();});
            a.flex(tabs,t,WRAP_CONTENT);
        }
        root.addView(tabs); a.gap(root,13);
        if (shelf==SHOWS) {
            showRows(shows,false);
            if (shows.isEmpty()) {
                tip("Follow a podcast to keep its episodes here.");
                a.gap(root,12);
                a.add(root,action("Find a podcast",false,this::openSearch),MATCH_PARENT,WRAP_CONTENT);
            }
        } else if (shelf==QUEUE) {
            episodeRows(queue,true,true);
            if (queue.isEmpty()) tip("Open an episode’s options and choose Add to queue.");
            else tip("On your phone, queued episodes play after the current episode. Sonos plays one direct link at a time.");
        } else {
            episodeRows(saved,false,true);
            if (saved.isEmpty()) tip("Choose Download on an episode to listen offline on your phone.");
        }
    }
    private final class WelcomeArt extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        WelcomeArt() { super(a); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight(), x=w/2,y=h/2,d=h/130f;
            paint.setStrokeCap(Paint.Cap.ROUND); paint.setStyle(Paint.Style.STROKE);
            paint.setShader(null);
            for (int r=0;r<4;r++) {
                paint.setStrokeWidth(d*.8f);
                paint.setColor(0xff319ba6); paint.setAlpha(80-r*18);
                c.drawCircle(x,y,(30+r*11)*d,paint);
            }
            paint.setShader(new LinearGradient(0,0,w,0,new int[]{0xff1da99a,0xff42f5cf,0xff80ebcf},null,Shader.TileMode.CLAMP));
            paint.setStrokeWidth(d*2.7f);
            for (int j=-1;j<=1;j+=2) {
                for (int i=0;i<24;i++) {
                    float t=(i+.5f)/24f;
                    float dx=36*d+(x-39*d)*t;
                    float dy=(float)(1+Math.sin(t*3.14)*(.5+.5*Math.cos(10*t+2.2*j))*d*22);
                    paint.setAlpha((int)(230*Math.sin(t*3.14)+17));
                    c.drawLine(x+j*dx,y-dy,x+j*dx,y+dy,paint);
                }
            }
            paint.setAlpha(255); paint.setStrokeWidth(d*3);
            c.drawRoundRect(x-8*d,y-20*d,x+8*d,y+5*d,8*d,8*d,paint);
            c.drawArc(x-15*d,y-16*d,x+15*d,y+13*d,0,180,false,paint);
            c.drawLine(x,y+13*d,x,y+20*d,paint);
            c.drawLine(x-7*d,y+20*d,x+7*d,y+20*d,paint);
        }
    }

    private void closeKeyboard() {
        if (entry!=null && entry.hasFocus()) {
            entry.clearFocus();
            a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(entry.getWindowToken(),0);
        }
    }
    private void openSearch() {
        cancelRequest();
        screen=SEARCH; count=PAGE; query=""; results=Collections.emptyList();
        redraw(); a.scrollTop();
        final EditText field=entry;
        if (field!=null) field.post(()->{
            if (!visible || field!=entry || working) return;
            field.requestFocus();
            a.getSystemService(InputMethodManager.class).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);
        });
    }
    private void searchBox(LinearLayout parent,String initial) {
        LinearLayout bar=a.row(); bar.setBackground(a.box(0xff0b111a,TILE_EDGE,14));
        EditText field=new EditText(a);
        entry=field;
        field.setTextColor(INK); field.setHintTextColor(FAINT); field.setTextSize(15);
        field.setHint("Show name or RSS link"); field.setContentDescription("Show name or RSS feed address");
        field.setBackground(null); field.setText(initial); field.setSelection(initial.length());
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSingleLine(); field.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setPadding(a.dp(13),a.dp(9),a.dp(6),a.dp(9));
        field.setOnEditorActionListener((t,id,event)->{
            if (id==EditorInfo.IME_ACTION_SEARCH || (event!=null && event.getKeyCode()==KeyEvent.KEYCODE_ENTER && event.getAction()==KeyEvent.ACTION_UP)) {
                submit(field); return true;
            }
            return false;
        });
        a.flex(bar,field,50);
        Icon go=icon(bar,"search","Search podcasts",21,()->submit(field));
        go.set("search",DEEP); go.setBackground(a.touch(MINT,0,11));
        a.gap(bar,4);
        parent.addView(bar);
    }
    /** Open a Sonos show without starting playback or changing a subscription. */
    void openFavourite(String title,String feedUrl) {
        fullPlayer=false;pendingStart=-1;
        cancelRequest();
        closeKeyboard();
        Room room=a.house.leader();
        route=room!=null && room.id.equals(room.coordinator)?room.id:"";
        screen=SEARCH; series=null; count=PAGE; results=Collections.emptyList();
        query=title==null?"":title.trim();
        if (query.contains("://") || query.equals("Untitled")) query="";
        a.scrollTop();
        String feed=feedUrl==null?"":feedUrl.trim();
        List<Show> local=db.shows();
        Show saved=null;
        for (Show show:local) if (!feed.isEmpty() && show.feed.equals(feed)) { saved=show; break; }
        if (saved==null) {
            List<Show> matches=favouriteMatches(local,query);
            if (matches.size()==1) saved=matches.get(0);
            else if (matches.size()>1 && feed.isEmpty()) {
                results=matches; message="Choose a show from your subscriptions."; redraw(); return;
            }
        }
        if (saved!=null && !saved.episodes.isEmpty()) {
            screen=HOME; openShow(saved); return;
        }
        if (feed.isEmpty() && saved!=null) feed=saved.feed;
        if (feed.isEmpty()) { findFavourite(query,""); return; }
        final String url=feed, name=query;
        work("Checking for episodes…",()->{
            try { return db.fetch(url); } catch (java.io.IOException unavailable) { return (Show)null; }
        },show->{
            if (show==null || show.episodes.isEmpty()) findFavourite(name,url);
            else { screen=HOME; openShow(show); }
        },"Couldn’t open the saved feed. Search for the show by name.");
    }
    private static String showKey(String value) {
        String key=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKD);
        return key.toLowerCase(Locale.ROOT).replace("&","and").replaceAll("[^\\p{L}\\p{N}]","");
    }
    private static List<Show> favouriteMatches(List<Show> choices,String name) {
        String key=showKey(name);
        List<Show> matches=new ArrayList<>();
        if (!key.isEmpty()) for (Show choice:choices) {
            if (key.equals(showKey(choice.title))) matches.add(choice);
        }
        return matches;
    }
    private void findFavourite(String name,String failedFeed) {
        if (name.isEmpty()) {
            message="Enter the podcast name or paste its feed link."; redraw(); return;
        }
        work("Searching Apple Podcasts…",()->db.search(name),rows->{
            results=rows;
            List<Show> matches=favouriteMatches(rows,name);
            if (matches.size()==1 && !matches.get(0).feed.equals(failedFeed)) openShow(matches.get(0));
            else if (rows.isEmpty()) message="No public show found. Try another title or paste an RSS link.";
            else message=failedFeed.isEmpty()?"Choose a show to browse its episodes.":
                    "The saved feed didn’t open. Choose a show or try a different link.";
        },"Couldn’t search for this show. Check the connection and try again.");
    }

    private void submit(EditText field) {
        String term=field.getText().toString().trim();
        if (term.isEmpty()) { field.setError("Enter a name or RSS link"); return; }
        closeKeyboard();
        String lower=term.toLowerCase(Locale.ROOT);
        boolean direct=lower.startsWith("https://") || lower.startsWith("http://");
        if (!direct && (term.contains("://") || !term.contains(" ") && (term.contains("/") || term.contains("?") || term.contains("=")))) {
            field.setError("Use an http or https feed link"); return;
        }
        screen=SEARCH; count=PAGE; results=Collections.emptyList();
        query=direct?"":term;
        a.scrollTop();
        if (direct) {
            Show pending=new Show(); pending.feed=term;
            openShow(pending);
        } else work("Searching Apple Podcasts…",()->db.search(term),
                rows->{results=rows; if (rows.isEmpty()) message="No matching shows. Try the title or publisher.";},
                "Could not search Apple Podcasts. Check the connection and try again.");
    }
    private void searchView() {
        LinearLayout top=heading("Find a show",true);
        icon(top,"more","Podcast options",22,this::options);
        searchBox(root,query);
        progress();
        if (!results.isEmpty()) {
            a.gap(root,18);
            showRows(results,true);
        } else if (!working && message.isEmpty()) {
            tip("Show searches use Apple Podcasts UK. Paste a full RSS or Atom link to open a feed directly.");
            a.gap(root,15);
            a.add(root,action("Import subscriptions",false,()->pick(false)),MATCH_PARENT,WRAP_CONTENT);
        }
    }
    private void showRows(List<Show> rows,boolean search) {
        if (rows.isEmpty()) return;
        LinearLayout card=panel(false);
        for (int i=0;i<Math.min(rows.size(),count);i++) {
            Show s=rows.get(i);
            if (i>0) a.divider(card);
            LinearLayout r=a.row(); a.pad(r,13,13,13);
            cover(r,s.art,54); a.gap(r,12);
            LinearLayout names=a.col(); names.addView(lines(a.label(s.title,16,INK),2));
            String sub=s.artist;
            if (search && db.subscribed(s.feed)) sub="Following"+(sub.isEmpty()?"":"  ·  "+sub);
            if (sub.isEmpty() && !s.episodes.isEmpty()) sub=s.episodes.size()+" episodes";
            if (!sub.isEmpty()) { a.gap(names,4); names.addView(lines(copy(sub),1)); }
            a.flex(r,names,WRAP_CONTENT);
            a.gap(r,6); a.add(r,new Symbol("right",SUB,17),18,22);
            a.button(r,"Browse "+s.title,v->openShow(s));
            r.setBackground(a.touch(0,0,14)); card.addView(r);
        }
        root.addView(card); more(rows.size());
    }
    private void more(int total) {
        if (total<=count) return;
        a.gap(root,12);
        a.add(root,action("Show more",false,()->{count+=PAGE; redraw();}),MATCH_PARENT,WRAP_CONTENT);
    }
    private <T> void work(String loading,Callable<T> task,Consumer<T> ready,String failed) {
        int id=++request;
        working=true; message=loading; redraw();
        io.execute(()->{
            try {
                T value=task.call();
                main.post(()->{
                    if (destroyed || id!=request) return;
                    working=false; message="";
                    ready.accept(value); redraw();
                });
            } catch(Exception e) {
                main.post(()->{
                    if (destroyed || id!=request) return;
                    working=false; message=failed; redraw();
                });
            }
        });
    }
    private void openShow(Show item) {
        cancelRequest();
        parent=screen==SEARCH?SEARCH:HOME;
        hidePlayed=false; screen=SERIES; series=item; count=PAGE;
        for (Show s:db.shows()) if (s.feed.equals(item.feed)) { series=s; break; }
        redraw(); a.scrollTop();
        if (series.episodes.isEmpty()) fetchShow();
    }
    private void fetchShow() {
        if (working) return;
        final String feed=series.feed;
        work("Checking for episodes…",()->db.fetch(feed),s->{series=s; count=PAGE;},
                "Could not open the feed. Check the link or connection and tap refresh.");
    }
    private void follow(Show s) {
        if (db.subscribed(s.feed)) {
            dialog(new AlertDialog.Builder(a).setTitle("Unfollow this show?")
                    .setMessage("Saved audio, listening positions and bookmarks will stay on this phone.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Unfollow",(d,i)->{db.unsubscribe(s.feed); redraw();}));
        } else {
            db.subscribe(s);
            redraw(); toast("Added to Shows");
        }
    }
    private void showSeries() {
        Show s=series;
        LinearLayout h=heading("Episodes",true);
        icon(h,"refresh","Refresh episodes",21,this::fetchShow);
        icon(h,"more","Show options",21,()->{
            String[] labels={"Show description","Your podcasts"};
            dialog(new AlertDialog.Builder(a).setItems(labels,(d,i)->{
                if (i==0) a.info(s.title,s.description.isEmpty()?"The publisher supplied no description.":s.description);
                else home();
            }));
        });
        if (!s.title.isEmpty()) {
            LinearLayout hero=panel(true);
            LinearLayout row=a.row();
            cover(row,s.art,72); a.gap(row,13);
            LinearLayout names=a.col();
            names.addView(lines(a.title(s.title,18),3));
            if (!s.artist.isEmpty()) { a.gap(names,5); names.addView(lines(copy(s.artist),2)); }
            a.flex(row,names,WRAP_CONTENT); hero.addView(row);
            a.gap(hero,12);
            LinearLayout actions=a.row();
            output(actions,true);
            boolean followed=db.subscribed(s.feed);
            a.gap(actions,8);
            actions.addView(action(followed?"Following":"Follow",!followed,()->follow(s)));
            hero.addView(actions);
            if (displayed!=null && displayed.feed.equals(s.feed)) {
                a.gap(hero,10);
                LinearLayout link=a.row();
                link.setMinimumHeight(a.dp(48));
                link.setBackground(a.touch(SELECTED,SELECTED_EDGE,12));
                a.pad(link,12,6,6);
                link.addView(a.label("Open player",14,MINT));
                a.gap(link,10);
                a.flex(link,lines(a.label(displayed.title,13,SOFT),1),WRAP_CONTENT);
                a.add(link,new Icon(a,"chevron",MINT,16),20,24);
                a.button(link,"Open podcast player",v->nowPlaying());
                hero.addView(link);
            }
            root.addView(hero);
        }
        progress();
        if (s.episodes.isEmpty()) {
            if (message.isEmpty()) tip("No playable episodes were found in this feed.");
            return;
        }
        List<Episode> rows=new ArrayList<>();
        for (Episode e:s.episodes) if (!hidePlayed || !db.played(e)) rows.add(e);
        a.gap(root,8); LinearLayout controls=a.row();
        a.flex(controls,a.label(rows.size()+" episode"+(rows.size()==1?"":"s"),14,SUB),WRAP_CONTENT);
        TextView show=a.label(hidePlayed?"Show all":"Hide played",14,MINT);
        show.setBackground(a.touch(0,0,12));
        a.button(show,show.getText().toString(),v->{hidePlayed=!hidePlayed; count=PAGE; redraw();});
        a.add(controls,show,WRAP_CONTENT,45); root.addView(controls);
        episodeRows(rows,false,false);
    }
    private void episodeRows(List<Episode> rows,boolean queue,boolean showNames) {
        if (rows.isEmpty()) return;
        LinearLayout card=panel(false);
        for (int i=0;i<Math.min(rows.size(),fullPlayer?playerCount:count);i++) {
            Episode e=rows.get(i);
            if (i>0) a.divider(card);
            LinearLayout row=a.row(); row.setPadding(a.dp(9),a.dp(13),a.dp(4),a.dp(13));
            FrameLayout thumb=episodeArt(row,e,58);
            Symbol play=new Symbol("play",INK,14);
            play.setBackground(a.box(0xe90b111a,0x90f3f6fa,14));
            FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(a.dp(25),a.dp(25),Gravity.END|Gravity.BOTTOM);
            badge.setMarginEnd(a.dp(3)); badge.bottomMargin=a.dp(3);
            thumb.addView(play,badge);
            a.button(thumb,"Play "+e.title,v->listen(e,-1));
            a.gap(row,12);
            LinearLayout info=a.col();
            if (showNames) {
                info.addView(lines(a.label((queue?(i+1)+"  ·  ":"")+e.show,12,MINT),1)); a.gap(info,3);
            }
            info.addView(lines(a.label(e.title,15,db.played(e)?SUB:INK),3));
            String meta=summary(e);
            if (!meta.isEmpty()) { a.gap(info,5); info.addView(lines(a.label(meta,12,SUB),2)); }
            info.setBackground(a.touch(0,0,8));
            if (fullPlayer || queue) {
                a.button(info,"Play episode "+e.title,v->listen(e,-1));
                info.setOnLongClickListener(v->{episodeOptions(e);return true;});
            } else a.button(info,"Episode details, "+e.title+", "+meta,v->details(e));
            a.flex(row,info,WRAP_CONTENT);
            icon(row,"more","Options for "+e.title,19,()->episodeOptions(e));
            card.addView(row);
        }
        root.addView(card);
        if (fullPlayer && rows.size()>playerCount) {
            a.gap(root,12);
            a.add(root,action("Show more",false,()->{playerCount+=PAGE;redraw();}),MATCH_PARENT,WRAP_CONTENT);
        } else if(!fullPlayer) more(rows.size());
    }

    private void playerPage(Episode e) {
        LinearLayout header=heading("Now playing",true);
        icon(header,"more","Episode options",22,()->episodeOptions(e));
        playerCard(e);
        a.gap(root,17);
        List<Episode> next=db.queue(), previous=player.previousEpisodes();
        next.removeIf(item->same(e,item));
        LinearLayout tabs=a.row();
        tabs.setBackground(a.box(PANEL,BORDER,13));a.pad(tabs,4,4,4);
        for (int i=0;i<2;i++) {
            boolean history=i==1, active=history==priorList;
            String title=history?"Recent":"Up next";
            int size=history?previous.size():next.size();
            TextView t=a.label(title+(size==0?"":"  ·  "+size),14,active?INK:SUB);
            t.setGravity(Gravity.CENTER);
            t.setBackground(a.touch(active?SELECTED:0,active?SELECTED_EDGE:0,10));
            t.setSelected(active); a.button(t,title,v->{priorList=history;playerCount=PAGE;redraw();});
            a.flex(tabs,t,39);
        }
        root.addView(tabs);a.gap(root,12);
        if(priorList) {
            if (previous.isEmpty()) tip("Episodes you’ve played in this session will appear here.");
            else episodeRows(previous,false,true);
            return;
        }
        if (next.isEmpty()) {
            Episode follow=db.next(e,player.autoNext());
            if(follow!=null){
                root.addView(a.label(player.remote?"More from this show":"Next from this show",14,SUB));
                a.gap(root,9);episodeRows(Collections.singletonList(follow),false,true);
            } else tip("Choose Add to queue from an episode’s menu.");
        } else episodeRows(next,true,true);
        if (player.remote && !next.isEmpty()) tip("Tap an episode to play it in this room. Sonos plays one episode at a time.");
        else if (!player.remote && player.stopAfter()) tip("Playback will stop after this episode.");
    }
    private void step(LinearLayout controls,boolean forward){
        String symbol=forward?"nextEpisode":"previousEpisode";
        Symbol icon=new Symbol(symbol,SOFT,23);
        boolean active=forward?player.hasNextEpisode():player.hasPreviousEpisode();
        a.button(icon,forward?"Next episode":"Previous episode",v->{
            if (player.busy) return;
            if(forward)player.nextEpisode();else player.previousEpisode();
            priorList=false;playerCount=PAGE;redraw();a.scrollTop();
        });
        icon.setBackground(a.touch(0,0,22));icon.setEnabled(active);icon.setAlpha(active?1f:.27f);
        a.flex(controls,icon,48);
    }

    // The player is deliberately compact so the library is still visible on a small phone.
    private void playerCard(Episode e) {
        LinearLayout hero=panel(true), row=a.row();
        FrameLayout cover=episodeArt(row,e,fullPlayer?90:68);
        if (!fullPlayer) a.button(cover,"Open podcast player",v->nowPlaying());
        a.gap(row,12);
        LinearLayout centre=a.col();
        centre.addView(lines(a.title(e.title,fullPlayer?19:17),fullPlayer?4:2)); a.gap(centre,5);
        centre.addView(lines(a.label(e.show,fullPlayer?14:13,SOFT),fullPlayer?2:1));
        a.button(centre,"Show episode details for "+e.title,v->details(e));
        a.flex(row,centre,WRAP_CONTENT);
        if (!fullPlayer) icon(row,"more","Episode options",20,()->episodeOptions(e));
        hero.addView(row);
        a.gap(hero,6);
        LinearLayout routeLine=a.row();
        output(routeLine,true); a.gap(routeLine,5);
        status=a.mono("",11,GREEN);
        status.setMaxWidth(a.dp(102)); a.ellipsise(status); routeLine.addView(status);
        undo=a.label("Undo",14,GREEN);
        undo.setGravity(Gravity.CENTER);
        undo.setBackground(a.touch(0,0,12));
        a.button(undo,"Undo last seek",v->{
            if (same(e,player.current) && undoSeconds>=0 && undoUrl.equals(e.url)) {
                player.seek(undoSeconds); undoSeconds=-1; refresh();
            }
        });
        a.add(routeLine,undo,68,48);
        routeLine.setMinimumHeight(a.dp(48));
        hero.addView(routeLine);
        timeline=new Level(a,false); timeline.setContentDescription("Episode position");
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar b) { dragging=true; }
            public void onProgressChanged(SeekBar b,int value,boolean user) {
                if (!user) return;
                if (!dragging) jump(e,value); else left.setText(time(value));
            }
            public void onStopTrackingTouch(SeekBar b) {
                if (timeline!=b) return;
                dragging=false;
                if (timeline.cancelled()) playerState(); else jump(e,b.getProgress());
            }
        });
        a.add(hero,timeline,MATCH_PARENT,44);
        LinearLayout times=a.row();
        left=a.mono("",12,SUB); right=a.mono("",12,SUB); right.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        for (TextView t:new TextView[]{left,right}) {
            t.setMaxLines(1);
            t.setAutoSizeTextTypeUniformWithConfiguration(a.dp(9),a.dp(12),1,android.util.TypedValue.COMPLEX_UNIT_PX);
        }
        a.flex(times,left,44);
        a.add(times,PodcastJump.button(a,"Jump to",()->chooseTime(e,false)),WRAP_CONTENT,WRAP_CONTENT);
        a.flex(times,right,44); hero.addView(times);
        a.gap(hero,10);
        LinearLayout controls=a.row(); controls.setGravity(Gravity.CENTER);
        rate=a.label("",14,SOFT); rate.setGravity(Gravity.CENTER);
        rate.setBackground(a.touch(0,0,20));
        a.button(rate,"Playback speed",v->speed());
        if (fullPlayer) step(controls,false); else a.flex(controls,rate,48);
        Symbol rewind=new Symbol("rewind",SOFT,27);
        a.button(rewind,"Back 15 seconds",v->jump(e,position(e)-15));
        rewind.setBackground(a.touch(0,0,22)); a.flex(controls,rewind,48);
        toggle=new Symbol("play",DEEP,28); toggle.setBackground(a.touch(MINT,0,30));
        a.button(toggle,"Play episode",v->{
            if (player.busy) {
                if(player.remote) player.endRemote();
                else player.detach();
                pendingStart=-1;
                redraw();
                return;
            }
            if (same(e,player.current) && player.playing) player.pause();
            else if (same(e,player.current) && currentRoute().equals(chosenRoute()) && player.error.isEmpty()) {
                if (!player.remote) notifications();
                player.toggle();
                if (!fullPlayer) awaitPlayback();
            } else listen(e,-1);
            refresh();
        });
        a.add(controls,toggle,55,55);
        Symbol next=new Symbol("forward",SOFT,27);
        a.button(next,"Forward 30 seconds",v->jump(e,position(e)+30));
        next.setBackground(a.touch(0,0,22)); a.flex(controls,next,48);
        Symbol mark=new Symbol("mark",SOFT,22);
        a.button(mark,"Save bookmark",v->{
            int t=position(e); db.mark(e,t); toast("Bookmark saved at "+time(t));
        });
        mark.setBackground(a.touch(0,0,22));
        if (fullPlayer) step(controls,true);else a.flex(controls,mark,48);
        hero.addView(controls);
        if (fullPlayer) {
            LinearLayout extras=a.row();a.gap(hero,5);
            a.add(extras,rate,52,42);
            TextView notes=a.label("Episode notes",14,MINT);
            notes.setGravity(Gravity.CENTER);notes.setBackground(a.touch(0,0,12));
            a.button(notes,"Episode notes",v->details(e));a.flex(extras,notes,42);
            a.add(extras,mark,52,42);hero.addView(extras);
        }
        failure=copy(""); a.pad(failure,0,10,0);
        failure.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hero.addView(failure);
        root.addView(hero); playerState();
    }
    private void playerState() {
        Episode e=displayed;
        boolean playing=player.playing && same(player.current,e);
        int seconds=position(e), total=duration(e);
        if (!dragging) {
            timeline.setEnabled(total>0);
            timeline.setMax(Math.max(1,total));
            timeline.setKeyProgressIncrement(10);
            timeline.setProgress(total<=0?0:seconds);
            left.setText(time(seconds));
        }
        right.setText(total>0?time(total):"–:––");
        boolean canUndo=undoSeconds>=0 && undoUrl.equals(e.url) && android.os.SystemClock.uptimeMillis()<undoUntil;
        undo.setVisibility(canUndo?View.VISIBLE:View.GONE);
        status.setVisibility(canUndo?View.GONE:View.VISIBLE);
        String text=player.busy?"LOADING":playing?"PLAYING":seconds>0?"PAUSED":"READY";
        status.setText(text); status.setTextColor(playing?GREEN:SUB);
        boolean cancel=player.busy;
        toggle.set(cancel?"stop":playing?"hold":"play",DEEP);
        toggle.setContentDescription(cancel?(player.remote?"Stop Sonos playback":"Cancel episode"):
                playing?"Pause podcast":"Play podcast");
        rate.setText(player.remote?"1×":Float.toString(player.speed).replaceFirst("\\.0$","")+"×");
        rate.setTextColor(player.remote?FAINT:SOFT);
        String error=player.error==null?"":player.error;
        if(error.isEmpty() && player.busy && player.remote) error=player.stage;
        if (!TextUtils.equals(failure.getText(),error)) failure.setText(error);
        failure.setVisibility(error.isEmpty()?View.GONE:View.VISIBLE);
    }
    private void jump(Episode e,int sec) {
        if (!same(e,player.current)) return;
        undoSeconds=position(e); undoUrl=e.url; undoUntil=android.os.SystemClock.uptimeMillis()+8500;
        player.seek(Math.max(0,sec)); refresh();
    }
    private void chooseTime(Episode e,boolean start) {
        int session=player.requestId();
        PodcastJump.show(a,this::dialog,start,position(e),()->duration(e),seconds->{
            if (!visible || destroyed) return;
            if (session!=player.requestId() || !start && !same(e,player.current)) {
                toast("Playback changed. Choose a time again.");
                return;
            }
            if (start) listen(e,seconds); else jump(e,seconds);
        });
    }
    private void speed() {
        if (player.remote) {
            a.info("Playback speed","Direct Sonos playback uses normal speed. Choose phone playback to change speed.");
            return;
        }
        float[] rates={.5f,.75f,1f,1.1f,1.25f,1.5f,1.75f,2f,2.5f,3f};
        String[] labels=new String[rates.length]; int checked=-1;
        for (int i=0;i<rates.length;i++) {
            labels[i]=Float.toString(rates[i]).replaceFirst("\\.0$","")+"×";
            if (player.speed==rates[i]) checked=i;
        }
        dialog(new AlertDialog.Builder(a).setTitle("Playback speed")
                .setSingleChoiceItems(labels,checked,(d,i)->{player.speed(rates[i]); d.dismiss(); refresh();})
                .setNegativeButton("Cancel",null));
    }
    private void output(LinearLayout holder,boolean flexible) {
        LinearLayout target=a.row();
        target.setMinimumHeight(a.dp(44)); target.setBackground(a.touch(0,0,10));
        a.add(target,new Symbol(PHONE.equals(chosenRoute())?"phone":"cast",MINT,18),21,24); a.gap(target,7);
        outputName=a.label(routeLabel(),14,SOFT); a.ellipsise(outputName);
        LinearLayout.LayoutParams params=a.lp(WRAP_CONTENT,WRAP_CONTENT); params.weight=1;
        target.addView(outputName,params);
        a.gap(target,5); a.add(target,new Icon(a,"chevron",MINT,16),17,20);
        a.button(target,"Choose playback output",v->chooseOutput());
        if (flexible) {
            LinearLayout space=a.row();
            a.add(space,target,WRAP_CONTENT,WRAP_CONTENT);
            a.flex(holder,space,WRAP_CONTENT);
        } else a.add(holder,target,WRAP_CONTENT,WRAP_CONTENT);
    }
    private String currentRoute() {
        if (player.remote && player.target!=null) return player.target.id;
        if (StreamService.active!=null && !StreamService.active.ended) return MIRROR;
        if (player.retryTarget!=null) return player.retryTarget.id;
        return PHONE;
    }
    private String chosenRoute() {
        if (route.isEmpty()) return currentRoute();
        StreamService.Session active=StreamService.active;
        if (route.equals(MIRROR) && (active==null || active.ended)) route="";
        else if (route.equals(PHONE) && active!=null && !active.ended) route="";
        return route.isEmpty()?currentRoute():route;
    }
    private String routeLabel() {
        String id=chosenRoute();
        if (PHONE.equals(id)) return "This phone";
        if (MIRROR.equals(id)) return "Through SoYes";
        if (a.house.find(id)!=null) return a.house.label(id)+(id.equals(currentRoute()) && player.bridging?" · Relay":"");
        if(player.retryTarget!=null && player.retryTarget.id.equals(id))return player.retryTarget.name;
        return id.equals(currentRoute()) && !player.roomName.isEmpty()?player.roomName:"Choose output";
    }
    private void chooseOutput() {
        List<String> ids=new ArrayList<>(), names=new ArrayList<>();
        ids.add(PHONE); names.add("This phone");
        if (StreamService.active!=null) { ids.add(MIRROR); names.add("Through SoYes  ·  "+a.destinationName()); }
        for (Room r:a.house.rooms) if (r.id.equals(r.coordinator)) {
            ids.add(r.id); names.add(a.house.label(r.id)+"  ·  Sonos");
        }
        CharSequence[] items=names.toArray(new String[0]);
        final int[] selected={ids.indexOf(chosenRoute())};
        boolean transfer=player.current!=null && player.playing;
        TextView note=copy("Sonos gets the episode link, including access tokens. If it can’t open the link, SoYes can send a local copy over Wi-Fi. Your phone speaker stays off for both.");
        a.pad(note,22,9,8);
        dialog(new AlertDialog.Builder(a).setTitle(transfer?"Move playback":"Play podcasts on")
                .setSingleChoiceItems(items,selected[0],(d,i)->selected[0]=i).setView(note)
                .setNeutralButton("Rooms",(d,i)->a.showMixer()).setNegativeButton("Cancel",null)
                .setPositiveButton(transfer?"Move":"Select",(d,i)->{
                    if (selected[0]<0) return;
                    route=ids.get(selected[0]);
                    if (route.equals(PHONE) && StreamService.active!=null) a.replaceStream(PHONE);
                    if (transfer && player.playing && !currentRoute().equals(route)) listen(player.current,-1);
                    else refresh();
                }));
    }
    private void notifications() {
        if (Build.VERSION.SDK_INT>=33 && !a.house.prefs.getBoolean("notified",false) &&
                a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            a.house.prefs.edit().putBoolean("notified",true).apply();
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},310);
        }
    }
    private void listen(Episode e,int offset) { listen(e,offset,false); }
    private void listen(Episode e,int offset,boolean localRelay) {
        String id=chosenRoute();
        boolean phone=id.equals(PHONE) || id.equals(MIRROR);
        Room dest=phone?null:a.house.find(id);
        if (!phone && (dest==null || !dest.id.equals(dest.coordinator))) {
            toast("Choose an available room or this phone."); chooseOutput(); return;
        }
        if (!localRelay && player.playing && same(e,player.current) && currentRoute().equals(id)) {
            if (offset>=0) jump(e,offset);
            a.playbackStarted(player.remote); return;
        }
        if (!MIRROR.equals(id) && StreamService.active!=null) a.replaceStream(id);
        undoSeconds=-1;
        player.play(e,dest,localRelay);
        if (dest!=null) selectRoom(dest.id,0);
        notifications();
        if (offset>=0) player.seek(offset);
        route="";
        priorList=false;playerCount=PAGE;
        awaitPlayback();
    }

    private void selectRoom(String id,int tries) {
        // Android stops the capture service asynchronously. Keep the mixer on the
        // same room as direct playback as soon as its selection lock is released.
        if (destroyed || player.target==null || !id.equals(player.target.id)) return;
        if (StreamService.active==null) {
            if (!id.equals(a.house.selected)) a.house.choose(id);
        } else if (tries<12) main.postDelayed(()->selectRoom(id,tries+1),100);
    }

    private void menu(String title,List<String> labels,List<Runnable> commands) {
        dialog(new AlertDialog.Builder(a).setTitle(title).setItems(labels.toArray(new String[0]),
                (d,i)->commands.get(i).run()).setNegativeButton("Cancel",null));
    }
    private void option(List<String> labels,List<Runnable> jobs,String text,Runnable action) {
        labels.add(text); jobs.add(action);
    }
    private int queued(Episode e) {
        int i=0;
        for (Episode item:db.queue()) { if (same(item,e)) return i; i++; }
        return -1;
    }
    private void queue(Episode e) {
        if (queued(e)<0) { db.enqueue(e); toast("Added to Up next"); }
        else { db.dequeue(e); toast("Removed from Up next"); }
        player.queueChanged();redraw();
    }
    private void reorder(Episode e,int delta) {
        int at=queued(e);
        if (at>=0) {db.move(at,at+delta); redraw();}
    }
    private void episodeOptions(Episode e) {
        List<String> labels=new ArrayList<>();
        List<Runnable> jobs=new ArrayList<>();
        int at=queued(e);
        if (!same(e,player.current) || !player.playing)
            option(labels,jobs,(position(e)>0?"Resume on ":"Play on ")+routeLabel(),()->listen(e,-1));
        boolean start=!same(e,player.current) || !player.playing;
        option(labels,jobs,start?"Start at":"Jump to",()->chooseTime(e,start));
        Room selected=a.house.find(chosenRoute());
        if(selected==null)selected=a.house.leader();
        if(selected!=null && selected.id.equals(selected.coordinator)) {
            Room relayRoom=selected;
            option(labels,jobs,"Play via local relay · "+relayRoom.name,()->{
                route=relayRoom.id;listen(e,-1,true);
            });
        }
        if(same(e,player.current) && player.remote)
            option(labels,jobs,"Stop on Sonos",()->{player.endRemote();refresh();});
        option(labels,jobs,"Episode details",()->details(e));
        if (!e.chapters.isEmpty()) option(labels,jobs,"Chapters",()->chapters(e));
        if (!db.marks(e).isEmpty()) option(labels,jobs,"Bookmarks",()->bookmarks(e));
        if (at>0) option(labels,jobs,"Move up",()->reorder(e,-1));
        if (at>=0 && at+1<db.queue().size()) option(labels,jobs,"Move down",()->reorder(e,1));
        option(labels,jobs,at<0?"Add to queue":"Remove from queue",()->queue(e));
        if (!downloads.contains(e.url)) {
            if (db.offline(e)==null) option(labels,jobs,"Download",()->download(e));
            else option(labels,jobs,"Remove download",()->deleteDownload(e));
        }
        if (same(e,player.current) && !player.remote) {
            option(labels,jobs,player.stopAfter()?"Continue after this episode":"Stop after this episode",
                    ()->{player.stopAfter(!player.stopAfter()); toast(player.stopAfter()?"Stops after this episode":"Playback will continue");});
        }
        if (!same(e,player.current) || !(player.playing||player.busy))
            option(labels,jobs,db.played(e)?"Mark unplayed":"Mark played",()->{
                boolean played=!db.played(e);
                if (played && same(e,player.current)) {
                    if (player.playing || player.busy) { toast("Pause this episode first."); return; }
                    player.detach(); player.position=0; undoSeconds=-1;
                }
                db.played(e,played); redraw();
            });
        menu("Episode",labels,jobs);
    }
    private void details(Episode e) {
        ScrollView scroll=new ScrollView(a);
        LinearLayout body=a.col(); a.pad(body,22,20,8);
        scroll.addView(body);
        LinearLayout header=a.row(), names=a.col();
        episodeArt(header,e,74); a.gap(header,13);
        names.addView(a.title(e.title,18)); a.gap(names,7);
        names.addView(a.label(e.show,14,MINT)); a.flex(header,names,WRAP_CONTENT);
        body.addView(header); a.gap(body,11);
        body.addView(copy(summary(e))); a.gap(body,15);
        boolean start=!same(e,player.current) || !player.playing;
        String action=!start?"Player":position(e)>0?"Resume":"Play";
        AlertDialog info=new AlertDialog.Builder(a).setView(scroll)
                .setNeutralButton("Options",(d,i)->episodeOptions(e))
                .setNegativeButton("Close",null)
                .setPositiveButton(action,(d,i)->{
                    if (same(e,player.current) && player.playing) a.playbackStarted(player.remote); else listen(e,-1);
                }).create();
        body.addView(PodcastJump.button(a,start?"Start at":"Jump to",()->{info.dismiss(); chooseTime(e,start);}));
        a.gap(body,15);
        body.addView(copy(e.description.isEmpty()?"No episode notes were provided.":e.description));
        present(info);
    }
    private void jumpOrPlay(Episode e,int t) {
        if (same(e,player.current) && player.playing) {jump(e,t); a.playbackStarted(player.remote);}
        else listen(e,t);
    }
    private void bookmarks(Episode e) {
        List<String> labels=new ArrayList<>();
        List<Runnable> jobs=new ArrayList<>();
        for (int t:db.marks(e))
            option(labels,jobs,time(t),()->dialog(new AlertDialog.Builder(a).setTitle("Bookmark at "+time(t))
                    .setPositiveButton("Play here",(d,i)->jumpOrPlay(e,t))
                    .setNeutralButton("Remove",(d,i)->{db.unmark(e,t); toast("Bookmark removed");})
                    .setNegativeButton("Cancel",null)));
        menu("Bookmarks",labels,jobs);
    }
    private void chapters(Episode e) {
        List<String> labels=new ArrayList<>();
        List<Runnable> jobs=new ArrayList<>();
        e.chapters.forEach((t,title)->option(labels,jobs,time(t)+"   "+title,()->jumpOrPlay(e,t)));
        menu("Play chapter",labels,jobs);
    }
    private void download(Episode e) {
        if (!downloads.add(e.url)) return;
        toast("Downloading episode"); redraw();
        io.execute(()->{
            String result;
            try { db.download(e); result="Episode saved to Downloads"; }
            catch (Exception failed) {
                result=db.wifiOnly()?"Download failed. Check your Wi-Fi connection and storage.":
                        "Could not save the episode. Check your connection and storage.";
            }
            String text=result;
            main.post(()->{
                if (destroyed) return;
                downloads.remove(e.url); toast(text);
                if (screen!=SEARCH) redraw();
            });
        });
    }
    private void deleteDownload(Episode e) {
        dialog(new AlertDialog.Builder(a).setTitle("Remove download?")
                .setMessage("Your listening position and bookmarks will stay on this phone.")
                .setPositiveButton("Remove",(d,i)->{db.deleteDownload(e); redraw();}).setNegativeButton("Cancel",null));
    }
    private void options() {
        List<String> labels=new ArrayList<>();
        List<Runnable> jobs=new ArrayList<>();
        if (!db.shows().isEmpty()) option(labels,jobs,"Refresh shows",this::refreshShows);
        option(labels,jobs,"Playback and downloads",this::preferences);
        option(labels,jobs,"Import OPML",()->pick(false));
        if (!db.shows().isEmpty()) option(labels,jobs,"Export OPML",()->dialog(new AlertDialog.Builder(a)
                .setTitle("Export subscriptions?")
                .setMessage("The OPML file contains feed links, which can include private access tokens. Save it somewhere private. Listening history and audio are excluded.")
                .setPositiveButton("Choose file",(d,i)->pick(true))
                .setNegativeButton("Cancel",null)));
        option(labels,jobs,"Using podcasts",()->a.info("Using podcasts",
                "Search by show name or paste an RSS link. Tap Follow to keep a show here. Tap the title for notes or the play icon to listen.\n\n"+
                "Choose a room from the output menu to send an episode link directly to Sonos. SoYes checks redirected links first. If Sonos can’t play one, SoYes downloads a temporary copy and serves it to that room. Keep Wi-Fi on while Relay is shown.\n\n"+
                "For a saved episode or a private link, use Play via local relay. To change speed, start streaming in Stream and choose Through SoYes.\n\n"+
                "On your phone, Up next takes priority over automatic continuation. The bookmark icon saves your place. Episode options contain your bookmarks and any publisher chapters.\n\n"+
                "Name searches go to Apple Podcasts UK. Feeds, artwork and audio come from their providers. Your subscriptions and listening history are stored locally."));
        menu("Podcast options",labels,jobs);
    }
    private void preferences() {
        boolean[] flags={player.autoNext(),player.stopAfter(),db.wifiOnly()};
        dialog(new AlertDialog.Builder(a).setTitle("Phone playback")
                .setMultiChoiceItems(new String[]{"Continue to next newer episode","Stop after this episode","Download on Wi-Fi only"},flags,
                        (d,i,checked)->flags[i]=checked)
                .setPositiveButton("Save",(d,i)->{
                    player.autoNext(flags[0]); player.stopAfter(flags[1]); db.wifiOnly(flags[2]);
                }).setNegativeButton("Cancel",null));
    }
    private void refreshShows() {
        if (working) return;
        screen=HOME; shelf=SHOWS;
        List<Show> list=db.shows();
        if (list.isEmpty()) {redraw(); return;}
        work("Refreshing shows…",()->{
            int done=0;
            for (Show show:list) {
                if (Thread.currentThread().isInterrupted()) break;
                try { db.fetch(show.feed); done++; } catch(Exception ignored) {}
            }
            return done;
        },n->toast(n+" of "+list.size()+" shows refreshed"),"Unable to refresh shows.");
    }
    private void pick(boolean export) {
        closeKeyboard();
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(export?"text/xml":"*/*");
        if (export) i.putExtra(Intent.EXTRA_TITLE,"SoYes-subscriptions.opml");
        try { a.startActivityForResult(i,export?EXPORT:IMPORT); }
        catch (RuntimeException unavailable) { toast("No file picker available."); }
    }
    void result(int code,int result,Intent data) {
        if (result!=Activity.RESULT_OK || data==null || data.getData()==null || (code!=IMPORT && code!=EXPORT)) return;
        Uri uri=data.getData();
        if (!"content".equals(uri.getScheme())) { toast("Choose a document from the Android file picker."); return; }
        screen=HOME; shelf=SHOWS;
        if (code==IMPORT) work("Reading subscriptions…",()->{
            try (InputStream in=a.getContentResolver().openInputStream(uri)) {
                if (in==null) throw new java.io.IOException();
                return db.importOpml(in);
            }
        },n->toast(n==0?"No new subscriptions found":n+" subscriptions added"),
                "Could not import that OPML file. Check the file and try again.");
        else work("Saving subscriptions…",()->{
            try (OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")) {
                if (out==null) throw new java.io.IOException();
                db.exportOpml(out); return true;
            }
        },done->toast("Subscriptions exported"),"Unable to export OPML to that document.");
    }
}
