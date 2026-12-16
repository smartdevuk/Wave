package uk.smartdev.wave;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.media.projection.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** The mixer always reflects the real Sonos group, even before phone audio starts. */
public final class MainActivity extends Activity {
    House house;
    private AppUpdates updates;
    private Icon settingsIcon;
    private static final String[] PAGES={"Stream","Sonos","Podcasts","Music","Video"};
    private static final String[] SYMBOLS={"wave","group","podcast","music","video"};
    private final LinearLayout[] panels=new LinearLayout[PAGES.length], tabs=new LinearLayout[PAGES.length];
    private final int[] offsets=new int[PAGES.length];
    private final Icon[] tabIcons=new Icon[PAGES.length];
    private final TextView[] tabLabels=new TextView[PAGES.length];
    private Icon timerIcon, signalIcon;
    private TextView countdown;
    private int tab, playerReturn=-1;
    private boolean tileStart, resumed;
    private ScrollView scroll;
    private PodcastScreen podcasts;
    private SonosScreen sonos;
    private MusicScreen music;
    private VideoScreen video;
    private LibrarySettings librarySettings;
    private LinearLayout phoneToggle;
    private TextView phoneText;
    private Icon phoneIcon;
    private long readMuteAfter;
    private Sleep sleep;
    private Presets presets;
    Listening listening;
    private TextView quietButton;
    boolean wide;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout page, roomList, status, destination, action;
    private Icon statusDot, actionIcon, arrow, refresh;
    private TextView target, state, clock, actionText, roomCount, note;
    private Monitor monitor;
    private final List<Fader> faders=new ArrayList<>();
    private String structure="", awaitingId="";
    private boolean visible, starting, compact;
    private static final int AUDIO=10, PROJECTION=11, VIDEO=12;
    private TextView syncAction;
    private DelayTest delayTest;
    private String videoRoom="";
    private ArrayList<String> videoMembers;
    private final Runnable observer = this::render;
    private final Runnable prepareMusic = () -> {
        if(!visible || isFinishing() || house.leader()==null || !house.problem.isEmpty())return;
        if(music==null)music=new MusicScreen(this,panels[3]);
        music.warm();
    };
    private final Runnable tick = new Runnable() {
        public void run() {
            if (!visible) return;
            audio();
            main.postDelayed(this,StreamService.active==null || tab!=0?375:80);
        }
    };
    private final Runnable refreshVolumes = new Runnable() {
        public void run() {
            if (!visible) return;
            house.poll();
            main.postDelayed(this,5000);
        }
    };
    int dp(float n) { return px(this,n); }
    LinearLayout row() {
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    LinearLayout col() {
        LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    void pad(View v,int x,int top,int bottom) { v.setPadding(dp(x),dp(top),dp(x),dp(bottom)); }
    LinearLayout.LayoutParams lp(int w,int h) {
        return new LinearLayout.LayoutParams(w>0?dp(w):w,h>0?dp(h):h);
    }
    void add(LinearLayout l,View v,int w,int h) { l.addView(v,lp(w,h)); }
    void flex(LinearLayout l,View v,int h) {
        LinearLayout.LayoutParams p=lp(0,h); p.weight=1; l.addView(v,p);
    }
    void gap(LinearLayout l,int n) { add(l,new Space(this),n,n); }
    TextView text(String s,float size,int c,String family) {
        TextView t=new TextView(this);
        t.setTypeface(Typeface.create(family,Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setTextColor(c); t.setTextSize(size); t.setText(s);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    TextView label(String s,float size,int c) { return text(s,size,c,"sans-serif-medium"); }
    TextView title(String s,float sz) {
        TextView t=text(s,sz,INK,"sans-serif");
        t.setTypeface(SoYesArt.display(this)); t.setLetterSpacing(-.035f);
        return t;
    }
    TextView mono(String s,float sz,int c) { return text(s,sz,c,"monospace"); }
    void ellipsise(TextView t) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); }
    GradientDrawable box(int bg,int border,int rad) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(bg); d.setCornerRadius(dp(rad));
        if (border!=0) d.setStroke(Math.max(1,dp(.8f)),border);
        return d;
    }
    Drawable touch(int light,int border,int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x3242f5cf),box(light,border,radius),box(Color.WHITE,0,radius));
    }
    void button(View v,String desc,View.OnClickListener action) {
        v.setContentDescription(desc);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        v.setFocusable(true);
        v.setOnClickListener(action);
    }
    void divider(LinearLayout l) {
        View v=new View(this); v.setBackgroundColor(0xff293540);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MATCH_PARENT,Math.max(1,dp(.65f)));
        p.leftMargin=p.rightMargin=dp(16); l.addView(v,p);
    }
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        house=House.get(this);
        updates=new AppUpdates(this);
        StreamControls.recover(this);
        presets=new Presets(this);
        listening=new Listening(this);
        sleep=new Sleep(this);
        tileStart=WaveTile.consume(getIntent());
        compact=getResources().getConfiguration().screenHeightDp<820;
        if (saved!=null) {awaitingId=saved.getString("request","");videoRoom=saved.getString("videoRoom","");}
        if(saved!=null)videoMembers=saved.getStringArrayList("videoMembers");
        if (Build.VERSION.SDK_INT>=30) getWindow().setDecorFitsSystemWindows(false);
        LinearLayout shell=col(); shell.setBackgroundColor(DARK);
        scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(DARK);
        if (Build.VERSION.SDK_INT>=30) shell.setOnApplyWindowInsetsListener((v,in)->{
            Insets i=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            v.setPadding(i.left,i.top,i.right,i.bottom);
            return in;
        });
        FrameLayout wrap=new FrameLayout(this);
        page=col();
        int available=getResources().getConfiguration().screenWidthDp;
        wide=available>=740;
        int width=wide?MATCH_PARENT:available>620?dp(610):MATCH_PARENT;
        wrap.addView(page,new FrameLayout.LayoutParams(width,WRAP_CONTENT,Gravity.CENTER_HORIZONTAL));
        scroll.addView(wrap,new FrameLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        LinearLayout side=col();
        if(wide) {
            LinearLayout split=row();
            flex(split,scroll,MATCH_PARENT);
            View edge=new View(this);edge.setBackgroundColor(BORDER);
            add(split,edge,1,MATCH_PARENT);
            ScrollView rail=new ScrollView(this);
            rail.setFillViewport(true);
            rail.setBackgroundColor(0xff0c1118);
            rail.addView(side,new FrameLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT));
            pad(side,16,16,30);
            add(split,rail,Math.max(318,Math.min(424,(int)(available*.38f))),MATCH_PARENT);
            shell.addView(split,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        } else shell.addView(scroll,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        setContentView(shell);
        pad(page,18,9,30);
        header();
        for(int i=0;i<panels.length;i++) {
            panels[i]=col(); page.addView(panels[i]);
        }
        page=panels[0];
        hero();
        note=text("",14,SUB,"sans-serif");
        pad(note,4,12,0); note.setLineSpacing(dp(3),1);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page,note,MATCH_PARENT,WRAP_CONTENT);
        LinearLayout mixerPage=wide?side:page;
        if(!wide)gap(page,compact?12:16);
        LinearLayout heading=row();
        add(heading,new Icon(this,"group",MINT,20),21,24); gap(heading,7);
        flex(heading,title("Rooms",21),WRAP_CONTENT);
        roomCount=mono("",12,SOFT);
        ellipsise(roomCount); roomCount.setMaxWidth(dp(152)); heading.addView(roomCount);
        gap(heading,8);
        Icon bookmark=new Icon(this,"preset",MINT,21);
        bookmark.setBackground(touch(TILE,BORDER,11));
        button(bookmark,"Save or restore room presets",v->presets.open());
        add(heading,bookmark,44,44);
        mixerPage.addView(heading);
        gap(mixerPage,8);
        roomList=col(); mixerPage.addView(roomList);
        quietButton=listening.actions(mixerPage,null);
        if(wide)listening.shelf(mixerPage);
        bottomBar(shell);
        boolean speaker=saved==null && openSonosRoom(getIntent());
        chooseTab(tileStart?0:saved!=null?saved.getInt("tab",0):speaker?1:
                getIntent().getBooleanExtra("podcast",false)?2:getIntent().getBooleanExtra("music",false)?3:0);
        if(saved==null)sharedVideo(getIntent());
        if(tab==2 && (saved==null?getIntent().getBooleanExtra("podcast",false):
                saved.getBoolean("podcastPlayer")))podcasts.nowPlaying();
        render();
    }
    private void header() {
        LinearLayout h=row();
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_wave);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        add(h,logo,35,35); gap(h,5);
        TextView word=title("",27);
        SpannableString name=new SpannableString("SoYes");
        name.setSpan(new android.text.style.ForegroundColorSpan(MINT),2,5,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        word.setText(name); word.setLetterSpacing(-.055f); word.setMaxLines(1);
        word.setAutoSizeTextTypeUniformWithConfiguration(15,27,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        flex(h,word,46);
        LinearLayout timing=row();
        timing.setGravity(Gravity.CENTER);
        timing.setMinimumWidth(dp(46)); timing.setBackground(touch(0,0,22));
        timerIcon=new Icon(this,"timer",SOFT,22);
        add(timing,timerIcon,26,24);
        countdown=mono("",11,GREEN); timing.addView(countdown);
        button(timing,"Sleep timer",v->sleep.dialog(tab));
        add(h,timing,WRAP_CONTENT,48);
        refresh=new Icon(this,"refresh",SOFT,22);
        refresh.setBackground(touch(0,0,23));
        button(refresh,"Refresh speakers",v->{
            if (house.busy.isEmpty()) {
                v.animate().rotationBy(360).setDuration(620).start();
                if(tab==3 && music!=null) music.reload();
                house.scan(null);
            }
        });
        add(h,refresh,46,48);
        Icon prefs=settingsIcon=new Icon(this,"settings",SOFT,23);
        prefs.setBackground(touch(0,0,23));
        button(prefs,"Settings and help",v->settings());
        add(h,prefs,46,48);
        updateSettingsIcon();
        page.addView(h);
        gap(page,compact?8:12);
    }
    private void hero() {
        LinearLayout card=col();
        card.setBackground(SoYesArt.player(this,true)); pad(card,18,compact?14:18,compact?14:17);
        LinearLayout line=row();
        flex(line,title("Phone audio",23),WRAP_CONTENT);
        status=row(); pad(status,10,6,6);
        signalIcon=new Icon(this,"signal",GREEN,14);
        add(line,signalIcon,24,20);
        button(signalIcon,"Connection quality",v->connection());
        statusDot=new Icon(this,"dot",SUB,8);
        add(status,statusDot,9,10); gap(status,6);
        state=mono("",11,SOFT);
        state.setLetterSpacing(.035f); status.addView(state);
        line.addView(status); card.addView(line);
        destination=row();
        destination.setMinimumHeight(dp(43));
        add(destination,new Icon(this,"cast",MINT,17),18,22); gap(destination,8);
        target=label("",15,SOFT); ellipsise(target);
        LinearLayout.LayoutParams dest=lp(0,WRAP_CONTENT); dest.width=WRAP_CONTENT; dest.weight=1;
        destination.addView(target,dest);
        gap(destination,5);
        arrow=new Icon(this,"chevron",MINT,16);
        add(destination,arrow,18,22);
        destination.setBackground(touch(0,0,9));
        button(destination,"Choose destination",v->choose());
        LinearLayout outputs=row();
        FrameLayout destinationSlot=new FrameLayout(this);
        destinationSlot.addView(destination,new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.START));
        flex(outputs,destinationSlot,WRAP_CONTENT);
        phoneToggle=row();
        phoneToggle.setMinimumHeight(dp(39)); phoneToggle.setGravity(Gravity.CENTER);
        phoneToggle.setBackground(touch(0xe6111a24,TILE_EDGE,12)); pad(phoneToggle,10,0,0);
        phoneIcon=new Icon(this,"volume",SOFT,16);
        add(phoneToggle,phoneIcon,17,22); gap(phoneToggle,6);
        phoneText=label("Mute phone",13,SOFT); phoneToggle.addView(phoneText);
        button(phoneToggle,"Mute phone",v->{
            StreamControls.togglePhoneMute(this);
            readMuteAfter=0;
            audio();
        });
        phoneToggle.setVisibility(View.GONE);
        outputs.addView(phoneToggle);
        card.addView(outputs);
        gap(card,5);
        monitor=new Monitor(this);
        monitor.spectrum=house.prefs.getBoolean("spectrum",false);
        button(monitor,"Switch waveform or frequency spectrum",v->{
            visual(!monitor.spectrum);
            Toast.makeText(this,monitor.spectrum?"Frequency spectrum":"Waveform",Toast.LENGTH_SHORT).show();
        });
        add(card,monitor,MATCH_PARENT,compact?58:77);
        gap(card,10);
        LinearLayout stats=row();
        TextView format=mono("MP3  ·  192 kbps",12,SUB); ellipsise(format);
        flex(stats,format,WRAP_CONTENT);
        clock=mono("00:00:00",12,SOFT); stats.addView(clock);
        card.addView(stats);
        gap(card,compact?13:18);
        action=row(); action.setMinimumHeight(dp(51));
        action.setGravity(Gravity.CENTER);
        actionIcon=new Icon(this,"play",DEEP,21);
        add(action,actionIcon,22,24); gap(action,7);
        actionText=label("",16,DEEP); action.addView(actionText);
        button(action,"Start streaming",v->{
            if (StreamService.active!=null) {
                stopStream();
            } else if (!starting) requestCapture();
        });
        add(card,action,MATCH_PARENT,WRAP_CONTENT);
        syncAction=label("Sync a local video",14,SOFT);
        syncAction.setGravity(Gravity.CENTER);
        syncAction.setBackground(touch(0,0,10));
        button(syncAction,"Sync a local video",v->syncVideo());
        add(card,syncAction,MATCH_PARENT,44);
        page.addView(card);
    }

    private void syncVideo(){
        StreamService.Session active=StreamService.active;
        if(active!=null){
            if(active.server==null||!active.server.connected()){
                info("Speaker delay","Wait for the stream to go live, then try again.");return;
            }
            if(delayTest!=null)delayTest.close();
            delayTest=new DelayTest(this,active.cue,
                ()->StreamService.active==active && active.server!=null && active.server.connected(),
                value->{
                    house.prefs.edit().putInt("streamDelay:"+active.room.id,value).apply();
                    info("About "+value+" ms","For a player with sync controls, try advancing the sound by "+value+" ms or delaying the picture by that amount.\n\nSoYes can’t move another app’s video. Stop streaming and open Video to watch a local film or YouTube with picture delay.");
                });
            return;
        }
        chooseVideo(false);
    }
    void watchOnline(String address){
        Room r=house.leader();
        if(starting||StreamService.active!=null||r==null||!house.problem.isEmpty()||VideoLinks.shared(address)==null){
            info("Video","Choose a connected room before starting a video.");return;
        }
        startActivity(new Intent(this,VideoActivity.class).putExtra("youtube",address)
                .putExtra("room",r.id).putStringArrayListExtra("members",Presets.members(house)));
    }
    private boolean sharedVideo(Intent intent){
        if(intent==null||!Intent.ACTION_SEND.equals(intent.getAction())||!"text/plain".equals(intent.getType()))return false;
        String address=VideoLinks.shared(intent.getStringExtra(Intent.EXTRA_TEXT));
        if(address==null){info("Video","Share a YouTube video link to watch with Sonos.");return true;}
        chooseTab(4);video.shared(address);
        return true;
    }
    void chooseVideo(boolean demo){
        if(StreamService.active!=null||starting){
            info("Phone audio is active","Stop streaming in Stream before starting a local video.");return;
        }
        Room r=house.leader();
        if(r==null||!house.problem.isEmpty()){info("Video sync","Choose a connected room first.");return;}
        ArrayList<String> members=Presets.members(house);
        new AlertDialog.Builder(this).setTitle(demo?"Try the 20-second clip":"Video on this device")
            .setMessage("SoYes will replace playback in "+house.label(r.id)+" with the soundtrack. Keep the player open while watching.\n\n"+
                (demo?"Adjust Picture delay until the flash and sound match.":"Choose a local video. MP4 with stereo AAC works best."))
            .setPositiveButton(demo?"Connect soundtrack":"Choose video",(d,i)->{
                videoRoom=r.id;videoMembers=members;
                if(demo){playVideo(VideoActivity.testClip(this));return;}
                try{
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("video/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true),VIDEO);
                }catch(ActivityNotFoundException e){info("Video sync","No document picker is installed.");}
            }).setNegativeButton("Cancel",null).show();
    }
    private void playVideo(android.net.Uri file){
        if(!videoRoom.equals(house.selected)||StreamService.active!=null||starting||house.leader()==null||videoMembers==null||
                !house.problem.isEmpty()||!new HashSet<>(videoMembers).equals(new HashSet<>(Presets.members(house)))){
            info("Video sync","The output changed. Select the room again.");return;
        }
        startActivity(new Intent(this,VideoActivity.class).setData(file).putExtra("room",videoRoom)
                .putStringArrayListExtra("members",videoMembers));
    }

    @Override protected void onStart() {
        super.onStart();
        visible=true; house.listener=observer;
        updates.start();
        if(activePlex()!=null)activePlex().recheckIdentity();
        PodPlayer.get(this).visible(true);
        if(tab==1)sonos.show();
        if(tab==2)podcasts.show();
        if(tab==3)music.show();
        if (house.rooms.isEmpty()) house.scan(null); else house.poll();
        render();
        main.post(tick);
        main.postDelayed(refreshVolumes,5000);
    }
    @Override protected void onStop() {
        if(delayTest!=null)delayTest.close();
        visible=false;
        updates.stop();
        if(tab==1)sonos.hide();
        if(tab==2)podcasts.suspend();
        if(tab==3)music.hide();
        PodPlayer.get(this).visible(false);
        main.removeCallbacks(tick); main.removeCallbacks(refreshVolumes);
        if (house.listener==observer) house.listener=null;
        super.onStop();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("videoRoom",videoRoom);
        if(videoMembers!=null)out.putStringArrayList("videoMembers",videoMembers);
        out.putString("request",awaitingId); out.putInt("tab",tab);
        if(tab==2)out.putBoolean("podcastPlayer",podcasts.showingPlayer());
        super.onSaveInstanceState(out);
    }
    private void render() {
        audio();
        if (visible && tab==1) sonos.refresh();
        if (visible && tab==2) podcasts.refresh();
        if (visible && tab==3) music.refresh();
        else if(visible && music==null && house.leader()!=null && house.problem.isEmpty() &&
                house.prefs.getBoolean("musicVisited",false) && !main.hasCallbacks(prepareMusic))
            main.postDelayed(prepareMusic,1200);
        tileIfReady();
        boolean empty=house.rooms.isEmpty();
        int n=house.size(house.selected);
        roomCount.setText(!house.busy.isEmpty()?house.busy:empty?"":n+" of "+house.rooms.size()+" selected");
        refresh.setAlpha(house.busy.isEmpty()?1f:.5f);
        StringBuilder b=new StringBuilder(house.selected);
        if (empty) b.append(house.busy).append(house.problem);
        for (Room r:house.rooms) b.append('|').append(r.id).append(r.name).append(r.coordinator).append(r.ip);
        if (!structure.equals(b.toString()) || roomList.getChildCount()==0) {
            structure=b.toString();
            roomList.removeAllViews(); faders.clear();
            if (empty) finder(); else mixer();
        }
        for (Fader f:faders) f.update();
        listening.update(quietButton);
    }
    private String lastState="", lastAction="", lastClock="";
    private void audio() {
        StreamService.Session s=StreamService.active;
        if (s!=null) starting=false;
        boolean running=s!=null, ready=house.leader()!=null && house.problem.isEmpty();
        boolean enabled=running || (ready && !starting && house.busy.isEmpty());
        if(tab==4&&video!=null)video.refresh(ready,running||starting);
        String syncLabel=running?"Measure speaker delay":"Sync a local video";
        if(!syncLabel.contentEquals(syncAction.getText())){
            syncAction.setText(syncLabel);syncAction.setContentDescription(syncLabel);
        }
        syncAction.setVisibility(enabled?View.VISIBLE:View.GONE);
        String kind=running?s.status:starting?"Starting":ready?"Ready":"Idle";
        if (!lastState.equals(kind)) {
            lastState=kind;
            boolean live="Live".equals(kind);
            int colour=live?GREEN:SOFT;
            state.setText(kind.toUpperCase(Locale.UK)); state.setTextColor(colour);
            status.setBackground(box(live?SELECTED:TILE,live?SELECTED_EDGE:TILE_EDGE,20));
            statusDot.set("dot",colour);
            clock.setTextColor(live?GREEN:SOFT);
            monitor.invalidate();
        }
        String name=house.leader()==null?(running?s.room.name:"Choose a room"):house.label(house.selected);
        if (!TextUtils.equals(target.getText(),name)) {
            target.setText(name); destination.setContentDescription("Destination, "+name+". Choose rooms");
        }
        arrow.setVisibility(running?View.GONE:View.VISIBLE);
        String next=running?"Stop streaming":starting?"Starting…":"Start streaming";
        if (!lastAction.equals(next) || action.isEnabled()!=enabled) {
            lastAction=next;
            action.setEnabled(enabled); action.setAlpha(enabled?1f:.50f);
            action.setBackground(touch(MINT,0,12));
            actionIcon.set(running?"stop":"play",DEEP);
            actionText.setText(next); action.setContentDescription(next);
        }
        long now=SystemClock.elapsedRealtime();
        phoneToggle.setVisibility(running?View.VISIBLE:View.GONE);
        if (running && tab==0) {
            monitor.invalidate();
            if (now>=readMuteAfter) {
                boolean muted=StreamControls.phoneMuted(this);
                String label=muted?"Unmute phone":"Mute phone";
                phoneIcon.set(muted?"muted":"volume",muted?GREEN:SOFT);
                if(!TextUtils.equals(phoneText.getText(),label)) phoneText.setText(label);
                phoneToggle.setContentDescription(label);
                readMuteAfter=now+500;
            }
        }
        int bars=!running || !"Live".equals(kind)?0:s.responseMs<0?1:s.responseMs<120?3:s.responseMs<400?2:1;
        signalIcon.setVisibility(bars==0?View.GONE:View.VISIBLE);
        if (bars>0)signalIcon.set("signal"+bars,bars==1?0xffffc278:GREEN);
        String remaining=sleep.remaining(tab);
        if(!TextUtils.equals(countdown.getText(),remaining))countdown.setText(remaining);
        timerIcon.set("timer",remaining.isEmpty()?SOFT:GREEN);
        long elapsed=running?Math.max(0,now-s.started):0;
        String time=timer(elapsed);
        if (!time.equals(lastClock)) { lastClock=time; clock.setText(time); }
        String msg=house.rooms.isEmpty()?"":house.problem;
        if (msg.isEmpty() && !running) msg=StreamService.lastMessage;
        if (running && msg.isEmpty() && now-s.signal>11000)
            msg="No audio detected. Play something on your phone. Some apps block audio sharing.";
        if (!TextUtils.equals(msg,note.getText())) note.setText(msg);
        note.setVisibility(msg.isEmpty()?View.GONE:View.VISIBLE);
    }

    private void finder() {
        boolean loading=!house.busy.isEmpty();
        LinearLayout card=col();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(box(PANEL,BORDER,17));
        pad(card,19,24,17);
        Icon symbol=new Icon(this,"radio",MINT,37);
        symbol.setBackground(box(TILE,TILE_EDGE,32)); add(card,symbol,62,62);
        gap(card,16);
        TextView t=title(loading?"Searching your Wi-Fi":"Find your speakers",18);
        t.setGravity(Gravity.CENTER); card.addView(t);
        gap(card,7);
        String reason=house.problem;
        if (reason.isEmpty() || loading) reason="Make sure your phone and Sonos speakers are on the same network.";
        TextView sub=text(reason,14,SUB,"sans-serif");
        sub.setGravity(Gravity.CENTER); sub.setLineSpacing(dp(3),1); card.addView(sub);
        gap(card,17);
        if (!loading) {
            TextView again=label("Search again",15,SOFT);
            again.setGravity(Gravity.CENTER); again.setBackground(touch(TILE,TILE_EDGE,12));
            button(again,"Search again",v->house.scan(null)); add(card,again,MATCH_PARENT,47);
        } else {
            ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true); add(card,progress,MATCH_PARENT,18);
        }
        TextView enter=label("Enter speaker IP",14,MINT);
        enter.setGravity(Gravity.CENTER);
        enter.setBackground(touch(0,0,10));
        button(enter,"Enter speaker IP",v->manual());
        add(card,enter,MATCH_PARENT,48);
        roomList.addView(card);
    }
    private void mixer() {
        LinearLayout group=col();
        group.setBackground(box(PANEL,SELECTED_EDGE,17));
        pad(group,1,2,2);
        String leader=house.selected;
        int count=house.size(leader);
        if (count>1) {
            LinearLayout header=col();
            header.setBackground(box(0xff113633,0,16));
            add(group,header,MATCH_PARENT,WRAP_CONTENT);
            faders.add(new Fader(header,null));
        }
        List<Room> ordered=new ArrayList<>(house.rooms);
        ordered.sort(Comparator.comparingInt(r->r.id.equals(leader)?0:r.coordinator.equals(leader)?1:2));
        boolean extra=false;
        roomList.addView(group);
        LinearLayout separate=col();
        separate.setBackground(box(PANEL,BORDER,17)); pad(separate,1,1,1);
        int i=0;
        for (Room r:ordered) {
            boolean member=leader.equals(r.coordinator);
            if (!member && !extra) {
                extra=true; gap(roomList,12); roomList.addView(separate); i=0;
            }
            LinearLayout panel=member?group:separate;
            if (i++>0) divider(panel);
            faders.add(new Fader(panel,r));
        }
    }
    final class Fader implements SeekBar.OnSeekBarChangeListener {
        final String key;
        final Level bar;
        Icon mute;
        final TextView value;
        boolean dragging;
        Fader(LinearLayout parent,Room r) {
            boolean master=r==null, primary=!master && r.id.equals(house.selected);
            boolean selected=master || r.coordinator.equals(house.selected);
            key=master?House.GROUP:r.id;
            String title=master?"Group volume":r.name;
            LinearLayout content=col(); content.setPadding(dp(15),dp(master?10:6),dp(11),dp(3));
            LinearLayout top=row(); top.setMinimumHeight(dp(master?33:43));
            Icon icon=new Icon(MainActivity.this,master?"volume":"speaker",selected?MINT:SUB,master?22:20);
            if (!master) {
                mute=icon;
                icon.setBackground(touch(0,0,20));
                button(icon,"Mute "+r.name,v->house.toggleMute(key));
                LinearLayout.LayoutParams p=lp(42,43);p.leftMargin=-dp(9);top.addView(icon,p);
            } else { add(top,icon,23,24); gap(top,10); }
            TextView name=label(title,16,master?SOFT:INK); ellipsise(name);
            flex(top,name,WRAP_CONTENT);
            if (primary) {
                TextView lead=label("Main",12,MINT);
                lead.setGravity(Gravity.CENTER); pad(lead,10,5,5);
                lead.setBackground(touch(SELECTED,SELECTED_EDGE,8));
                button(lead,"Choose main room",v->choose());
                top.addView(lead); gap(top,6);
                button(top,"Main room, "+r.name+". Choose destination",v->choose());
            } else if (!master) {
                if (!selected && (!r.id.equals(r.coordinator) || house.size(r.id)>1)) {
                    TextView linked=label("Grouped",12,SUB); top.addView(linked); gap(top,5);
                }
                FrameLayout slot=new FrameLayout(MainActivity.this);
                Icon toggle=new Icon(MainActivity.this,selected?"tick":"plus",selected?DEEP:SOFT,18);
                toggle.setBackground(box(selected?MINT:TILE,selected?0:TILE_EDGE,8));
                slot.addView(toggle,new FrameLayout.LayoutParams(dp(27),dp(27),Gravity.CENTER));
                add(top,slot,43,44);
                button(top,(selected?"Remove ":"Add ")+r.name+(selected?" from":" to")+" group",v->toggle(r.id));
                top.setBackground(touch(0,0,9));
            } else gap(top,4);
            add(content,top,MATCH_PARENT,WRAP_CONTENT);
            LinearLayout lower=row();
            bar=new Level(MainActivity.this,master); bar.linked=selected;
            bar.setContentDescription(master?title:title+" volume");
            flex(lower,bar,40); gap(lower,5);
            value=mono("–",14,master?SOFT:INK); value.setGravity(Gravity.CENTER);
            add(lower,value,43,WRAP_CONTENT);
            bar.setOnSeekBarChangeListener(this);
            content.addView(lower); parent.addView(content);
        }
        void update() {
            if(mute!=null) {
                boolean quiet=Integer.valueOf(1).equals(house.levels.get(House.MUTE+key));
                mute.set(quiet?"muted":"volume",quiet?0xffffb69c:bar.linked?MINT:SUB);
                Room room=house.find(key);
                if(room!=null) mute.setContentDescription((quiet?"Unmute ":"Mute ")+room.name);
            }
            if (dragging) return;
            Integer number=house.levels.get(key);
            bar.setEnabled(number!=null && house.problem.isEmpty());
            bar.setProgress(number==null?0:number);
            value.setText(number==null?"–":String.valueOf(number));
        }
        public void onProgressChanged(SeekBar b,int val,boolean user) {
            if (!user) return;
            value.setText(String.valueOf(val));
            house.setVolume(key,val,!dragging);
        }
        public void onStartTrackingTouch(SeekBar b) { dragging=true; }
        public void onStopTrackingTouch(SeekBar b) {
            dragging=false;
            house.setVolume(key,b.getProgress(),true);
        }
    }
    private void toggle(String id) {
        Room r=house.find(id);
        if (r==null || house.leader()==null || !house.busy.isEmpty()) return;
        if (!house.problem.isEmpty()) { house.scan(null); return; }
        if (r.id.equals(r.coordinator) && house.size(r.id)>1) {
            new AlertDialog.Builder(this).setTitle(r.name+" leads another group")
                    .setMessage("Select that group as your destination and remove its other rooms before adding "+r.name+" here.")
                    .setPositiveButton("OK",null).show();
        } else if (!r.coordinator.equals(house.selected) && !r.id.equals(r.coordinator)) {
            new AlertDialog.Builder(this).setTitle("Move "+r.name+"?")
                    .setMessage("This will remove it from its current group and play the same audio as "+house.leader().name+".")
                    .setNegativeButton("Cancel",null).setPositiveButton("Move", (d,i)->house.change(r)).show();
        } else house.change(r);
    }
    void choose() {
        if (house.rooms.isEmpty()) { manual(); return; }
        if (StreamService.active!=null || starting) {
            Toast.makeText(this,"Stop streaming to change the main room. You can still add or remove other rooms.",Toast.LENGTH_LONG).show();
            return;
        }
        if (!house.busy.isEmpty()) return;
        new GroupPicker(this,Sonos::now);
    }
    private void manual() {
        EditText ip=new EditText(this);
        ip.setHint("192.168.1.42"); ip.setTextColor(INK); ip.setHintTextColor(FAINT);
        ip.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789."));
        ip.setRawInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        ip.setSingleLine(); ip.setFilters(new InputFilter[]{new InputFilter.LengthFilter(15)});
        LinearLayout body=col(); pad(body,24,6,4); body.addView(ip);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("Speaker IP address")
                .setMessage("Enter the IPv4 address of one Sonos speaker. SoYes will look up the other rooms.")
                .setView(body).setNegativeButton("Cancel",null).setPositiveButton("Find rooms",null).show();
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String entered=ip.getText().toString().trim();
            if (!Sonos.privateIp(entered)) { ip.setError("Enter a private IPv4 address"); return; }
            if (!house.busy.isEmpty()) { ip.setError("Wait for the current search to finish"); return; }
            house.scan(entered); d.dismiss();
        });
    }

    private void bottomBar(LinearLayout shell) {
        View line=new View(this);line.setBackgroundColor(BORDER);shell.addView(line,MATCH_PARENT,Math.max(1,dp(.65f)));
        LinearLayout nav=row();nav.setBackgroundColor(0xff111923);pad(nav,8,6,6);
        String[] names=PAGES;
        String[] icons=SYMBOLS;
        for(int i=0;i<panels.length;i++){
            final int index=i;
            LinearLayout item=col();tabs[i]=item;
            item.setGravity(Gravity.CENTER);item.setMinimumHeight(dp(54));
            tabIcons[i]=new Icon(this,icons[i],SUB,23);
            add(item,tabIcons[i],44,25);gap(item,3);
            tabLabels[i]=label(names[i],12,SUB);tabLabels[i].setGravity(Gravity.CENTER);ellipsise(tabLabels[i]);item.addView(tabLabels[i]);
            tabLabels[i].setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            button(item,names[i],v->chooseTab(index));flex(nav,item,WRAP_CONTENT);
        }
        shell.addView(nav,MATCH_PARENT,WRAP_CONTENT);
    }
    void scrollTop() {scroll.scrollTo(0,0);}
    String destinationName(){return house.label(house.selected);}
    void showMixer(){chooseTab(0);scrollTop();}
    void showSonos(){offsets[1]=0;chooseTab(1);scrollTop();}
    void openPodcastPlayer(){
        offsets[2]=0;
        chooseTab(2);
        podcasts.nowPlaying();
        scrollTop();
    }
    // Follow confirmed starts, never queue-only edits or a pending network request.
    void playbackStarted(boolean onSpeakers) {
        if(isFinishing() || isDestroyed())return;
        if(!onSpeakers){openPodcastPlayer();return;}
        int origin=tab;
        showSonos();
        if(origin==2)offsets[2]=podcasts.afterRoomStart(offsets[2]);
        if(origin==2 || origin==3)playerReturn=origin;
        sonos.playbackStarted();
    }
    void openMusic(String title,String id){
        offsets[3]=0;
        chooseTab(3);
        music.open(title,id);
    }
    void openPodcast(String title,String feedUrl) {
        offsets[2]=0;
        chooseTab(2);
        podcasts.openFavourite(title,feedUrl);
    }
    void stopStream() {
        if(StreamService.active!=null)stopService(new Intent(this,StreamService.class));
    }
    void replaceStream(String nextRoom) {
        StreamService.Session live=StreamService.active;
        if(live==null)return;
        // Another command is about to set the URI. Do not race it with an old Stop.
        live.replaced=live.room.id.equals(nextRoom);
        live.ended=true;
        stopStream();
    }
    void changingSource() {
        replaceStream(house.selected);
        PodPlayer.get(this).detach();
    }
    private void chooseTab(int next) {
        if(next<0 || next>=panels.length)return;
        if(tab!=next) {
            playerReturn=-1;
            offsets[tab]=scroll.getScrollY();
            if(tab==1 && sonos!=null)sonos.hide();
            if(tab==2 && podcasts!=null)podcasts.hide();
            if(tab==3 && music!=null)music.hide();
        }
        boolean changed=tab!=next;
        tab=next;
        for(int i=0;i<panels.length;i++){
            boolean selected=i==tab;
            panels[i].setVisibility(selected?View.VISIBLE:View.GONE);
            tabs[i].setSelected(selected);
            tabs[i].setBackground(touch(selected?SELECTED:0,selected?SELECTED_EDGE:0,12));
            tabIcons[i].set(tabIcons[i].symbol,selected?MINT:FAINT);
            tabLabels[i].setTextColor(selected?MINT:SUB);
        }
        if(tab==1 && sonos==null)sonos=new SonosScreen(this,panels[1]);
        if(tab==2 && podcasts==null)podcasts=new PodcastScreen(this,panels[2]);
        if(tab==3 && music==null)music=new MusicScreen(this,panels[3]);
        if(tab==4){
            if(video==null)video=new VideoScreen(this,panels[4]);
            video.refresh(house.leader()!=null&&house.problem.isEmpty(),StreamService.active!=null||starting);
        }
        if(visible && changed) {
            if(tab==1) sonos.show();
            if(tab==2) podcasts.show();
            if(tab==3) music.show();
        }
        if(!changed)scrollTop();
        else {
            scrollTop();
            scroll.post(()->{if(tab==next)scroll.scrollTo(0,offsets[next]);});
        }
        if(visible) render();
    }
    @Override protected void onDestroy(){
        if(video!=null)video.destroy();
        if(updates!=null)updates.destroy();
        if(podcasts!=null)podcasts.destroy();
        if(librarySettings!=null)librarySettings.close();
        if(music!=null) music.destroy();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if(tab==1 && playerReturn>=0){
            chooseTab(playerReturn);
            if(tab==3 && music!=null)music.finder.afterPlayer();
            return;
        }
        if(tab==4 && video!=null && video.back())return;
        if(tab==2 && podcasts!=null && podcasts.back()) return;
        if(tab==3 && music!=null && music.back())return;
        if(tab!=0){chooseTab(0);return;}
        super.onBackPressed();
    }
    @Override protected void onPostResume(){
        super.onPostResume();resumed=true;tileIfReady();
    }
    @Override protected void onPause(){resumed=false;super.onPause();}
    private boolean openSonosRoom(Intent intent){
        if(!MusicWatch.fromPlayer(intent))return false;
        String id=intent.getStringExtra("room");
        Room room=house.find(id);
        if(room!=null && room.id.equals(room.coordinator) && !room.id.equals(house.selected))
            house.choose(room.id);
        return true;
    }
    @Override protected void onNewIntent(Intent i){
        super.onNewIntent(i);setIntent(i);
        if(sharedVideo(i))return;
        if(WaveTile.consume(i)){tileStart=true;showMixer();tileIfReady();}
        if(openSonosRoom(i))showSonos();
        if(i.getBooleanExtra("podcast",false))openPodcastPlayer();
        if(i.getBooleanExtra("music",false))chooseTab(3);
    }
    private void tileIfReady() {
        if(!tileStart || !resumed || !house.busy.isEmpty())return;
        tileStart=false;
        if(StreamService.active==null && house.leader()!=null && house.problem.isEmpty())requestCapture();
    }
    private int volumeDown;
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key=event.getKeyCode();
        if(key==KeyEvent.KEYCODE_VOLUME_DOWN || key==KeyEvent.KEYCODE_VOLUME_UP){
            if(event.getAction()==KeyEvent.ACTION_UP && volumeDown==key) {
                volumeDown=0;return true;
            }
            if(event.getAction()==KeyEvent.ACTION_DOWN){
                int direction=key==KeyEvent.KEYCODE_VOLUME_UP?1:-1;
                boolean handled=StreamService.active!=null?StreamControls.volumeKey(this,direction):roomKey(direction);
                if(handled){volumeDown=key;return true;}
            }
        }
        return super.dispatchKeyEvent(event);
    }
    private boolean roomKey(int direction) {
        if(tab==0 || house.leader()==null || !house.problem.isEmpty() || !house.busy.isEmpty())return false;
        PodPlayer player=PodPlayer.get(this);
        if(tab==2 && (!player.remote || player.target==null || !house.selected.equals(player.target.id)))return false;
        android.media.AudioManager audio=getSystemService(android.media.AudioManager.class);
        if(audio==null || audio.getMode()!=android.media.AudioManager.MODE_NORMAL)return false;
        String key=house.size(house.selected)>1?House.GROUP:house.selected;
        Integer before=house.levels.get(key);
        if(before==null)return false;
        int next=Math.min(100,Math.max(0,before+direction*2));
        house.setVolume(key,next,false);
        StreamControls.roomFeedback(this,next);
        house.postUpdate();
        return true;
    }
    private void visual(boolean on){
        monitor.spectrum=on;
        house.prefs.edit().putBoolean("spectrum",on).apply();
        StreamService.Session live=StreamService.active;
        if(live!=null)live.analyse=on;
        monitor.invalidate();
    }
    void librarySettings(){
        if(librarySettings==null)librarySettings=new LibrarySettings(this);
        librarySettings.show();
    }
    PlexConfig activePlex(){return music==null?null:music.config;}
    // Switching a local catalogue keeps speaker playback live. A remote
    // session must stop serving files when its profile is no longer selected.
    boolean selectLibrary(PlexConfig next,boolean forget){
        if(music!=null && music.changing){
            music.tell("Finish adding the current selection, then switch libraries.");return false;
        }
        PlexConfig old=PlexConfig.enabled(house.prefs)?PlexConfig.saved(house.prefs):null;
        if(old!=null && old.remote && (!old.sameConnection(next))){
            PlexMusicService.end(this);
            MusicWatch.end(this);
        }
        if(next==null)PlexConfig.disable(house.prefs,forget);
        else next.use(house.prefs);
        if(music!=null)music.destroy();
        panels[3].removeAllViews();offsets[3]=0;
        music=new MusicScreen(this,panels[3]);
        if(visible && tab==3){scrollTop();music.show();}
        else if(visible)music.warm();
        Artwork.refresh(this,true);
        return true;
    }
    LibraryIndex musicIndex(){return music==null?null:music.index;}
    void waveformChanged(){if(sonos!=null)sonos.waveformChanged();}
    void albumArtwork(){
        boolean on=Artwork.onlineEnabled(house.prefs);
        new AlertDialog.Builder(this).setTitle("Online album artwork")
            .setMessage("SoYes uses artwork from your selected library first. The top 100 includes backup covers that work offline.\n\nFor other missing covers on screen, SoYes can send artist and album names to MusicBrainz and fetch images from the Cover Art Archive. If a built-in cover is unavailable, SoYes can request it from Deezer or Spotify by image ID.\n\nImages are cached on this phone. Your music files stay unchanged.")
            .setPositiveButton(on?"Turn off":"Turn on",(d,i)->{
                house.prefs.edit().putBoolean(Artwork.ONLINE,!on).apply();
                Artwork.refresh(this,true);
            }).setNegativeButton("Cancel",null).show();
    }
    void updateSettingsIcon(){
        if(settingsIcon==null||updates==null)return;
        boolean available=updates.available();
        settingsIcon.set("settings",available?MINT:SOFT);
        settingsIcon.setContentDescription(available?"Settings and help, update available":"Settings and help");
    }
    private void settings() {
        String[] menu={"Enter speaker IP","Connection details",
            updates.available()?"Update available":"Updates   ·   "+updates.installed,
            "Using SoYes","Audio permissions","About SoYes","Play test chime",
            "Auto-mute phone   ·   "+(StreamControls.autoMute(this)?"On":"Off"),
            "Visualiser   ·   "+(monitor.spectrum?"Spectrum":"Waveform"), "Add Quick Settings tile",
            "Online album artwork   ·   "+(Artwork.onlineEnabled(house.prefs)?"On":"Off"),
            "Sonos waveforms","Music source   ·   "+(PlexConfig.enabled(house.prefs)?"Plex":"Sonos")};
        new AlertDialog.Builder(this).setTitle("Settings & help").setItems(menu,(d,which)->{
            switch(which) {
                case 0: manual(); break;
                case 1: connection();break;
                case 2: updates.show();break;
                case 7:
                    boolean enabled=StreamControls.autoMute(this);
                    new AlertDialog.Builder(this).setTitle("Auto-mute phone")
                        .setMessage("Mute phone media after sound reaches Sonos. SoYes restores the previous setting when streaming ends. If your phone also silences the captured audio, leave this off.")
                        .setPositiveButton(enabled?"Turn off":"Turn on",(a,i)->StreamControls.autoMute(this,!enabled))
                        .setNegativeButton("Cancel",null).show();break;
                case 8:
                    new AlertDialog.Builder(this).setTitle("Audio visualiser")
                        .setSingleChoiceItems(new String[]{"Waveform","Frequency spectrum"},monitor.spectrum?1:0,
                            (dialog,i)->{visual(i==1);dialog.dismiss();}).show();break;
                case 9: addTile();break;
                case 10: albumArtwork();break;
                case 11: new WaveformSettings(this).show();break;
                case 12: librarySettings();break;
                case 3: info("Using SoYes","Tap the room below Phone audio to choose a group. Tap the bookmark by Rooms for presets and the speaker icon for mute. Tap the graph to switch visualiser.\n\nTap + to group another room with Main. Tap a tick to remove it. Changes also apply in Sonos and stay in place after streaming stops. Stereo pairs and surrounds stay together.\n\nStart streaming replaces the group's current source. Open your music or podcast app and press play. Allow a few seconds for buffering. The phone may play locally too. Tap Mute phone to silence phone media separately. On some devices this may also silence capture.\n\nIf the waveform stays flat, try another audio app. Apps can prevent Android from sharing their audio."); break;
                case 4:
                    new AlertDialog.Builder(this).setTitle("Audio permissions")
                            .setMessage("Android requires audio access and sharing approval. SoYes only reads eligible media playback. It never opens the microphone, captures screen images or saves audio.\n\nAllow notifications for a Stop button while other apps are open.")
                            .setPositiveButton("App settings",(a,i)->startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName()))))
                            .setNegativeButton("Done",null).show();
                    break;
                case 6:
                    if (StreamService.active==null) {
                        info("Play test chime","Start streaming first, then return here to play three soft notes. This checks the connection independently of your music app.");
                    } else {
                        new AlertDialog.Builder(this).setTitle("Play test chime?")
                                .setMessage("Pause your music first. Three soft notes will play on the phone and pass through the same audio capture as your music. Allow a few seconds for Sonos to play them.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Play",(a,i)->Chime.play(()->
                                    main.post(()->Toast.makeText(this,"Could not play the test sound.",Toast.LENGTH_SHORT).show()))).show();
                    }
                    break;
                case 5:
                    new AlertDialog.Builder(this).setTitle("SoYes "+updates.installed)
                            .setMessage("Phone audio, video, Sonos controls, podcasts and music from Sonos or Plex. Podcast searches go to Apple. Music search uses a private index on this phone. UK now fetches a public Apple Music chart. Album picks use a bundled Spotify chart snapshot from Kworb. Feed, artwork and episode requests go to their providers. Direct playback shares the episode URL with Sonos.\n\nSoYes is an independent app. It uses Jump3r 1.0.5, a Java port of LAME distributed under LGPL 2.1 or later. Source and rebuild instructions accompany the app.")
                            .setNeutralButton("Licences",(a,i)->licences())
                            .setPositiveButton("Done",null).show();
                    break;
            }
        }).setPositiveButton("Done",null).show();
    }
    private void connection() {
                    String ip=House.local(this);
                    StringBuilder b=new StringBuilder("Phone   ").append(ip.isEmpty()?"No Wi-Fi address":ip);
                    for (Room r:house.rooms) b.append("\n").append(r.name).append("   ").append(r.ip);
                    StreamService.Session s=StreamService.active;
                    b.append("\n\nMP3 stereo  ·  44.1 kHz  ·  192 kbps");
                    if (s!=null && s.server!=null) b.append(String.format(Locale.UK,"\n%.1f MB sent  ·  %s",s.server.bytesSent()/1e6,s.status));
                    if(s!=null && s.responseMs>=0)b.append("\nSpeaker response   ").append(s.responseMs).append(" ms\nThe bars reflect control request times. Audio buffering adds its own delay.");
                    int delay=house.prefs.getInt("streamDelay:"+house.selected,-1);
                    if(delay>=0)b.append("\nLast audio estimate   ").append(delay).append(" ms  ·  tap test");
                    b.append("\n\nUse a trusted home network. Guest networks and some VPNs block direct connections. Sonos needs UPnP enabled under Connection Security.");
                    info("Local network",b.toString());
                }
    private void addTile(){
        if(Build.VERSION.SDK_INT>=33){
            try {
                getSystemService(android.app.StatusBarManager.class).requestAddTileService(
                        new ComponentName(this,WaveTile.class),"SoYes",android.graphics.drawable.Icon.createWithResource(this,R.drawable.ic_wave),
                        getMainExecutor(),result->{
                            if(result==android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)
                                Toast.makeText(this,"SoYes is already in Quick Settings",Toast.LENGTH_SHORT).show();
                            else if(result!=android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED)tileHelp();
                        });return;
            } catch (RuntimeException ignored){}
        }
        tileHelp();
    }
    private void tileHelp(){
        info("Quick Settings","Open Quick Settings, tap Edit and add SoYes. Tap the tile to start sharing with your selected room. Android asks for approval each time. Tap again to stop.");
    }
    private void licences() {
        StringBuilder b=new StringBuilder();
        for (String filename:new String[]{"Jump3r.txt","LGPL-2.1.txt","SpaceGrotesk-OFL.txt"}) {
            try (Scanner sc=new Scanner(getAssets().open("licenses/"+filename),"UTF-8")) {
                while(sc.hasNextLine()) b.append(sc.nextLine()).append('\n');
            } catch(Exception e) { b.append("See the third-party folder in the source archive."); }
        }
        info("Licences",b.toString());
    }
    void info(String title,String msg) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("Done",null).show();
    }
    private void requestCapture() {
        Room room=house.leader();
        if (room==null || starting || !house.busy.isEmpty()) return;
        awaitingId=room.id;
        if (house.prefs.getBoolean("explained",false)) { permissions(); return; }
        new AlertDialog.Builder(this).setTitle("Share phone audio?")
                .setMessage("This replaces playback on "+house.label(room.id)+".\n\nAndroid asks for microphone and screen sharing permissions. SoYes reads media audio only. It never opens the microphone or captures screen images.\n\nAllow sharing of the entire screen if prompted, then play music or a podcast. Some apps block audio capture.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,i)->{house.prefs.edit().putBoolean("explained",true).apply(); permissions();})
                .show();
    }
    private void permissions() {
        List<String> need=new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT>=33 && !house.prefs.getBoolean("notified",false) &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
            house.prefs.edit().putBoolean("notified",true).apply();
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]),AUDIO);
        else projection();
    }
    @Override public void onRequestPermissionsResult(int code,String[] keys,int[] result) {
        super.onRequestPermissionsResult(code,keys,result);
        if (code!=AUDIO) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) projection();
        else StreamService.lastMessage="Audio access is required. Open Settings & help → Audio permissions to enable it.";
    }
    private void projection() {
        MediaProjectionManager m=getSystemService(MediaProjectionManager.class);
        Intent capture=Build.VERSION.SDK_INT>=34 ?
                m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) :
                m.createScreenCaptureIntent();
        startActivityForResult(capture,PROJECTION);
    }
    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if(code==VIDEO){
            if(result!=RESULT_OK||data==null||data.getData()==null)return;
            playVideo(data.getData());
            return;
        }
        if(code==WaveformSettings.FOLDER || code==WaveformSettings.IMPORT){
            new WaveformSettings(this).result(code,result,data);return;
        }
        if (code>=300 && code<=320) {
            chooseTab(2);
            podcasts.result(code,result,data);return;
        }
        if (code!=PROJECTION) return;
        if (result!=RESULT_OK || data==null) {
            StreamService.lastMessage="Sharing cancelled. Tap Start streaming to try again."; return;
        }
        Room r=house.leader();
        if (r==null || !r.id.equals(awaitingId)) {
            StreamService.lastMessage="Rooms changed. Select a room and start again."; return;
        }
        starting=true; StreamService.lastMessage="";
        try {
            if(PodPlayer.get(this).remote) PodPlayer.get(this).detach();
            Presets.remember(house);
            MusicWatch.end(this);
            startForegroundService(new Intent(this,StreamService.class).putExtra("grant",data)
                    .putExtra("id",r.id).putExtra("ip",r.ip).putExtra("name",r.name));
            main.postDelayed(()->{starting=false; if (visible) audio();},1800);
        } catch (RuntimeException e) {
            starting=false;
            StreamService.lastMessage="Could not start sharing. Keep SoYes open during approval.";
        }
    }
}
