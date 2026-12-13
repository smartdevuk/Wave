package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.webkit.*;
import android.widget.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;

import static android.view.ViewGroup.LayoutParams.*;
import static uk.smartdev.wave.Instruments.*;

/** A foreground viewer, with its own origin-scoped media channel. Only a
 * native Play button can connect the selected room. No JavaScript interface,
 * microphone, storage access, external player or media download service. */
public final class WebVideoActivity extends Activity {
    static final int MAX_DELAY=3000;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable tick=this::sync;
    private House house;
    private String roomId,roomName,key,script,url,phase="browse",problem="";
    private ArrayList<String> members;
    private int delay,generation;
    private boolean stopped,disposed,selected,preparing,connected,hasPort,dead;
    private long deadline,started,lastFrame;
    private int frameDelay=-1;
    private FrameLayout root;
    private LinearLayout layout,controls;
    private TextView status,action,offset,play,tip;
    private WebView web;
    private WebMessagePort port;
    private VideoAudio audio;
    private WebPcm input;
    private DelayTest test;
    private View full;
    private WebChromeClient.CustomViewCallback hideFull;

    static int clamp(int n){return Math.max(0,Math.min(n,MAX_DELAY));}
    static String setting(String room){return "webPictureDelay:"+room;}

    private int dp(int n){return px(this,n);}
    private TextView label(String value,int size,int colour){
        TextView t=new TextView(this);
        t.setText(value);t.setTextColor(colour);t.setTextSize(size);
        t.setEllipsize(TextUtils.TruncateAt.END);t.setSingleLine();
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    private TextView button(String name,boolean primary,Runnable onClick){
        TextView t=label(name,15,primary?DEEP:INK);
        t.setGravity(Gravity.CENTER);t.setTypeface(SoYesArt.display(this));
        t.setAutoSizeTextTypeUniformWithConfiguration(11,15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(primary?MINT:TILE);bg.setCornerRadius(dp(13));
        t.setBackground(bg);t.setFocusable(true);
        t.setOnClickListener(v->onClick.run());
        return t;
    }
    private void add(LinearLayout parent,View v,int width){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(width==0?0:dp(width),dp(48),width==0?1:0);
        params.setMargins(dp(3),dp(3),dp(3),dp(3));parent.addView(v,params);
    }
    private void message(String text){Toast.makeText(this,text,Toast.LENGTH_SHORT).show();}
    private void styles(){
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,in)->{
                Insets i=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                layout.setPadding(i.left,i.top,i.right,i.bottom);
                return in;
            });
        }
        getWindow().setStatusBarColor(DARK);
        getWindow().setNavigationBarColor(DARK);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        house=House.get(this);
        roomId=getIntent().getStringExtra("room");
        members=getIntent().getStringArrayListExtra("members");
        url=getIntent().getDataString();
        if(roomId==null||members==null||VideoLinks.origin(url)==null||!roomValid()){
            message("Choose a connected room and try again.");finish();return;
        }
        roomName=house.label(roomId);
        key=setting(roomId);
        delay=clamp(house.prefs.getInt(key,house.prefs.getInt(VideoActivity.setting(roomId),1800)));
        root=new FrameLayout(this);root.setBackgroundColor(DARK);
        layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        root.addView(layout,MATCH_PARENT,MATCH_PARENT);styles();
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4),dp(2),dp(8),dp(2));
        Icon back=new Icon(this,"close",INK,20);back.setContentDescription("Close video");
        back.setFocusable(true);back.setOnClickListener(v->finish());
        add(header,back,48);
        LinearLayout heading=new LinearLayout(this);heading.setOrientation(LinearLayout.VERTICAL);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=label("YouTube",17,INK);title.setTypeface(SoYesArt.display(this));heading.addView(title);
        status=label("Choose a video",12,SUB);heading.addView(status);
        add(header,heading,0);
        TextView timing=button("Timing",false,this::fineTune);
        timing.setContentDescription("Adjust picture delay or measure the room");add(header,timing,78);
        layout.addView(header,MATCH_PARENT,WRAP_CONTENT);
        try{
            StringBuilder js=new StringBuilder();
            try(BufferedReader r=new BufferedReader(new InputStreamReader(getAssets().open("room-video.js"),StandardCharsets.UTF_8))){
                String line;while((line=r.readLine())!=null)js.append(line).append('\n');
            }
            script=js.toString();
            web=new WebView(this);
        }catch(IOException|RuntimeException error){
            message("Install or update Android System WebView to watch here.");finish();return;
        }
        layout.addView(web,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        LinearLayout dock=new LinearLayout(this);dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(dp(10),dp(6),dp(10),dp(7));dock.setBackgroundColor(PANEL);
        tip=label("",13,SOFT);tip.setSingleLine(false);tip.setMaxLines(3);
        tip.setGravity(Gravity.CENTER);tip.setPadding(dp(4),dp(2),dp(4),dp(5));
        tip.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        dock.addView(tip,MATCH_PARENT,WRAP_CONTENT);
        action=button("",true,this::activate);dock.addView(action,MATCH_PARENT,dp(50));
        controls=new LinearLayout(this);
        play=button("Pause",true,()->send("toggle"));add(controls,play,0);
        TextView minus=button("−",false,()->adjust(delay-50));
        minus.setContentDescription("Picture 50 milliseconds earlier");add(controls,minus,48);
        offset=button("",false,this::fineTune);offset.setTextColor(MINT);add(controls,offset,0);
        TextView plus=button("+",false,()->adjust(delay+50));
        plus.setContentDescription("Picture 50 milliseconds later");add(controls,plus,48);
        dock.addView(controls,MATCH_PARENT,WRAP_CONTENT);
        layout.addView(dock,MATCH_PARENT,WRAP_CONTENT);
        setContentView(root);
        configure();
        render();
        web.loadUrl(url);
    }
    private boolean roomValid(){
        return house.leader()!=null&&roomId.equals(house.leader().id)&&StreamService.active==null&&
                new HashSet<>(members).equals(new HashSet<>(Presets.members(house)))&&Sonos.privateIp(House.local(this));
    }
    @SuppressWarnings("SetJavaScriptEnabled")
    private void configure(){
        web.setBackgroundColor(DARK);
        WebSettings options=web.getSettings();
        options.setAllowFileAccess(false);options.setAllowContentAccess(false);
        options.setJavaScriptEnabled(true);options.setDomStorageEnabled(true);
        options.setMediaPlaybackRequiresUserGesture(false);
        options.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        options.setGeolocationEnabled(false);options.setSupportMultipleWindows(false);
        options.setJavaScriptCanOpenWindowsAutomatically(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setDownloadListener((u,a,d,m,n)->message("This viewer only plays videos."));
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onPermissionRequest(PermissionRequest request){request.deny();}
            @Override public void onShowCustomView(View v,CustomViewCallback callback){
                if(full!=null||!connected){callback.onCustomViewHidden();return;}
                full=v;hideFull=callback;
                root.addView(full,MATCH_PARENT,MATCH_PARENT);immersive(true);
            }
            @Override public void onHideCustomView(){leaveFull();}
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){
                if(!request.isForMainFrame())return false;
                if(VideoLinks.canOpen(request.getUrl().toString()))return false;
                if(request.hasGesture())message("Stay on YouTube to watch with Sonos.");
                return true;
            }
            @Override public void onPageStarted(WebView v,String at,Bitmap icon){
                if(disposed)return;
                releasePage();
                if(!VideoLinks.canOpen(at)){v.stopLoading();fail("Open a YouTube video or search again.");return;}
                problem="";
                if(VideoLinks.origin(at)!=null)url=at;
                render();
            }
            @Override public void onPageCommitVisible(WebView v,String at){attach(at);}
            @Override public void onPageFinished(WebView v,String at){attach(at);}
            @Override public void onReceivedError(WebView v,WebResourceRequest r,WebResourceError e){
                if(r.isForMainFrame()&&!disposed)fail("Couldn’t load YouTube. Check your internet connection.");
            }
            @Override public void onReceivedHttpError(WebView v,WebResourceRequest r,WebResourceResponse e){
                if(r.isForMainFrame()&&!disposed)fail("YouTube couldn’t load this page. Try another video.");
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                dead=true;releasePage();layout.removeView(v);v.destroy();web=null;
                message("The video page closed. Try opening it again.");finish();return true;
            }
        });
    }
    private void attach(String at){
        String origin=VideoLinks.origin(at);
        if(disposed||dead||port!=null||web==null||origin==null||!origin.equals(VideoLinks.origin(web.getUrl())))return;
        final int id=++generation;
        String ticket=UUID.randomUUID().toString();
        web.evaluateJavascript(script+"('"+ticket+"')", value->{
            if(disposed||web==null||generation!=id||!origin.equals(VideoLinks.origin(web.getUrl())))return;
            if(!"true".equals(value)){fail("Update Android System WebView and try again.");return;}
            WebMessagePort[] pair=web.createWebMessageChannel();
            port=pair[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                @Override public void onMessage(WebMessagePort channel,WebMessage event){
                    if(generation==id&&channel==port&&!disposed)receive(event.getData());
                }
            });
            web.postWebMessage(new WebMessage(ticket,new WebMessagePort[]{pair[1]}),Uri.parse(origin));
            ui.postDelayed(()->{
                if(generation==id&&!hasPort&&!disposed)fail("Couldn’t connect the player. Try again.");
            },9000);
        });
    }
    private void send(String packet){
        if(port==null||disposed||dead)return;
        try{port.postMessage(new WebMessage(packet));}catch(IllegalStateException ignored){}
    }
    private void receive(String packet){
        if(packet==null||packet.length()>WebPcm.ENCODED+18)return;
        if(packet.startsWith("A")){
            if(!stopped&&connected&&input!=null)input.offer(packet);
            send("ok");return;
        }
        if(packet.startsWith("frame:")){
            if(connected&&packet.length()<=10)try{
                int d=Integer.parseInt(packet.substring(6));
                if(d>=0&&d<4000){frameDelay=d;lastFrame=SystemClock.elapsedRealtime();}
            }catch(NumberFormatException ignored){}
            return;
        }
        switch(packet){
            case "hello": hasPort=true;send("delay:"+delay);break;
            case "browse":
                disconnect();selected=false;problem="";phase="browse";break;
            case "selected":
                if(connected||audio!=null)disconnect();
                selected=true;phase="selected";break;
            case "prepared":
                if(preparing&&!stopped&&audio==null)connect();
                break;
            case "seek": if(input!=null)input.reset();return;
            case "playing": case "paused": case "muted": case "buffering":
                if(!connected)return;
                if(!packet.equals(phase))started=SystemClock.elapsedRealtime();
                phase=packet;break;
            case "protected":fail("This protected video can’t share its sound. Choose another.");return;
            case "unavailable":fail("This video can’t share its picture or sound. Try another video.");return;
            default:return;
        }
        render();
    }
    private void render(){
        if(disposed||action==null)return;
        boolean error=!problem.isEmpty();
        boolean showActions=selected||error;
        String summary=!hasPort?"Loading…":!selected?"Choose a video":preparing?"Connecting…":"Ready";
        String hint=error?problem:preparing?"Connecting to "+roomName+"…":"Replaces the current sound in "+roomName+".";
        if(connected){
            boolean playing=phase.equals("playing");
            summary=playing?"Playing":phase.equals("muted")?"Muted":phase.equals("paused")?"Paused":"Buffering…";
            hint="";
            if(playing&&SystemClock.elapsedRealtime()-started>6500&&input!=null){
                if(input.audibleBlocks()==0)hint="No sound yet. Check the video’s mute control.";
                else if(SystemClock.elapsedRealtime()-lastFrame>6000)hint="Waiting for picture. Try another video if it stays still.";
            }
            play.setText(phase.equals("muted")?"Unmute":phase.equals("paused")?"Play":"Pause");
            offset.setText(String.format(Locale.UK,"%.2f s",delay/1000.0));
            offset.setContentDescription("Picture delay "+delay+" milliseconds. Adjust or measure.");
        }
        status.setText(error?"Playback stopped":summary+"  ·  "+roomName);
        status.setTextColor(connected?MINT:SUB);
        tip.setText(hint);tip.setVisibility(showActions&&!hint.isEmpty()?View.VISIBLE:View.GONE);
        action.setVisibility(showActions&&!connected?View.VISIBLE:View.GONE);
        action.setText(error?"Try again":preparing?"Cancel":"Play on "+roomName);
        controls.setVisibility(connected?View.VISIBLE:View.GONE);
        ((View)action.getParent()).setVisibility(showActions?View.VISIBLE:View.GONE);
        if(preparing||connected)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void activate(){
        if(stopped||disposed||web==null)return;
        if(!problem.isEmpty()){
            problem="";releasePage();render();web.loadUrl(url);return;
        }
        if(preparing){disconnect();send("stop");render();return;}
        if(!hasPort||!selected||connected)return;
        if(!roomValid()){
            message("The output changed. Choose your room again.");finish();return;
        }
        preparing=true;deadline=SystemClock.elapsedRealtime()+16000;
        send("prepare");render();ui.post(tick);
    }
    private void connect(){
        if(!roomValid()){fail("The output changed. Choose your room again.");return;}
        String phone=House.local(this);
        if(!Sonos.privateIp(phone)){fail("Connect to the same Wi-Fi as your speaker.");return;}
        int id=generation;
        input=new WebPcm(stamp->{
            long time=System.currentTimeMillis();
            ui.post(()->{if(generation==id&&connected)send("sent:"+stamp+":"+time);});
        });
        audio=new VideoAudio(this,input,house.leader(),phone,members);
        audio.start();
        deadline=SystemClock.elapsedRealtime()+22000;
    }
    private void sync(){
        if(stopped||disposed||(!preparing&&!connected))return;
        long now=SystemClock.elapsedRealtime();
        if(audio!=null&&!audio.error.isEmpty()){fail(audio.error);return;}
        if(preparing&&audio!=null&&audio.ready){
            preparing=false;connected=true;
            started=lastFrame=now;frameDelay=-1;
            phase="buffering";
            send("delay:"+delay);send("start");
            render();
        }else if(preparing&&now>=deadline){fail("Timed out connecting the video and speaker. Check Wi-Fi.");return;}
        else if(connected&&phase.equals("playing")&&now-started>=6500){
            if(input!=null&&(input.audibleBlocks()==0||now-lastFrame>6000||tip.getVisibility()==View.VISIBLE))render();
        }
        ui.postDelayed(tick,connected?350:100);
    }
    private void fail(String text){
        if(disposed)return;
        disconnect();problem=text;send("stop");render();
    }
    private void adjust(int value){
        delay=clamp(value);send("delay:"+delay);
        house.prefs.edit().putInt(key,delay).apply();render();
    }
    private void fineTune(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20),dp(10),dp(20),dp(6));
        TextView value=label(delay+" ms",22,MINT);
        value.setGravity(Gravity.CENTER);panel.addView(value,MATCH_PARENT,dp(42));
        SeekBar bar=new SeekBar(this);bar.setMax(MAX_DELAY/10);bar.setProgress(delay/10);bar.setContentDescription("Picture delay");
        panel.addView(bar,MATCH_PARENT,dp(48));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){if(user){adjust(p*10);value.setText(delay+" ms");}}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        TextView help=label("If you see the picture first, increase the delay. If you hear the sound first, reduce it. Saved for "+roomName+".",15,SOFT);
        help.setSingleLine(false);panel.addView(help,MATCH_PARENT,WRAP_CONTENT);
        ScrollView scroll=new ScrollView(this);scroll.addView(panel);
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("Picture delay").setView(scroll)
                .setPositiveButton("Done",null);
        if(connected)dialog.setNeutralButton("Measure",(d,i)->measure());
        dialog.show();
    }
    private void measure(){
        if(audio==null||!connected)return;
        send("pause");
        if(test!=null)test.close();
        VideoAudio current=audio;
        test=new DelayTest(this,current.cue,()->audio==current&&current.ready&&connected,MAX_DELAY,this::adjust);
    }
    private void immersive(boolean enter){
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController c=getWindow().getInsetsController();
            if(c==null)return;
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if(enter)c.hide(WindowInsets.Type.systemBars());else c.show(WindowInsets.Type.systemBars());
        }else root.setSystemUiVisibility(enter?View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN:View.SYSTEM_UI_FLAG_VISIBLE);
    }
    private void leaveFull(){
        if(full==null)return;
        root.removeView(full);full=null;immersive(false);
        WebChromeClient.CustomViewCallback callback=hideFull;
        hideFull=null;
        if(callback!=null&&!dead)callback.onCustomViewHidden();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int key=e.getKeyCode();
        if(connected&&audio!=null&&(key==KeyEvent.KEYCODE_VOLUME_UP||key==KeyEvent.KEYCODE_VOLUME_DOWN)){
            if(e.getAction()==KeyEvent.ACTION_DOWN)audio.volume(key==KeyEvent.KEYCODE_VOLUME_UP?2:-2,
                    level->ui.post(()->{if(!disposed&&connected)message(level>=0?roomName+"  ·  "+level+"%":"Check the selected room.");}));
            return true;
        }
        if(full!=null&&key==KeyEvent.KEYCODE_ESCAPE){
            if(e.getAction()==KeyEvent.ACTION_DOWN)leaveFull();return true;
        }
        return super.dispatchKeyEvent(e);
    }
    @Override public void onBackPressed(){
        if(full!=null){leaveFull();return;}
        if(web!=null&&web.canGoBack()){send("stop");disconnect();web.goBack();render();return;}
        finish();
    }
    private void disconnect(){
        ui.removeCallbacks(tick);
        leaveFull();
        preparing=connected=false;
        if(test!=null){test.close();test=null;}
        if(audio!=null){audio.close();audio=null;}
        input=null;
    }
    private void releasePage(){
        generation++;disconnect();
        selected=hasPort=false;
        if(port!=null){
            send("close");
            try{port.close();}catch(IllegalStateException ignored){}
            port=null;
        }
    }
    @Override protected void onResume(){
        super.onResume();stopped=false;
        if(web!=null)web.onResume();
    }
    @Override protected void onPause(){
        if(connected)send("pause");
        super.onPause();
    }
    @Override protected void onStop(){
        stopped=true;
        if(web!=null){
            send("stop");disconnect();web.onPause();render();
        }
        super.onStop();
    }
    @Override protected void onDestroy(){
        releasePage();disposed=true;ui.removeCallbacksAndMessages(null);
        if(web!=null){
            web.stopLoading();layout.removeView(web);
            web.setWebChromeClient(null);web.setWebViewClient(new WebViewClient());
            web.destroy();web=null;
        }
        super.onDestroy();
    }
}
