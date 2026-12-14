package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityManager;
import android.widget.*;
import java.util.Locale;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.*;

/** The phone shows the muted picture for both local and online videos. Sonos pulls the
 * soundtrack from a private, single-speaker relay while this window is visible. */
public final class VideoActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private VideoFrames screen;
    private VideoAudio audio;
    private SeekBar progress;
    private TextView play,offset,time,measure,back,forward,hint;
    private Icon full;
    private SyncDial dial;
    private String lastStatus="",lastAction="",totalTime;
    private int lastSecond=-1;
    private boolean immersive,touching,cancelling;
    private GestureDetector gestures;
    private final Runnable hide=()->{
        if(!this.dragging&&!touching&&audio!=null&&audio.playing&&audio.ready&&!accessible())
            this.controls.setVisibility(View.GONE);
    };
    private LinearLayout controls;
    private DelayTest test;
    private String key,problem="";
    private int delay,duration,maximum=SyncClock.MAX_DELAY;
    private YouTube.Movie movie;
    private Thread opening;
    private boolean startWhenReady,measureWhenReady,released;
    private ScrollView confirm;
    private TextView startOnline,measureOnline;
    private boolean dragging,prepared,failed;
    private final Runnable update=this::sync;
    private final Runnable clearHint=()->hint.setVisibility(View.GONE);

    static String setting(String id){return "pictureDelay1:"+id;}
    static Uri testClip(Context context){
        return Uri.parse("android.resource://"+context.getPackageName()+"/"+R.raw.soyes_timing);
    }
    private int dp(int n){return px(this,n);}
    private TextView label(String name,int size,int colour){
        TextView t=new TextView(this);t.setText(name);t.setTextColor(colour);
        t.setGravity(Gravity.CENTER);t.setTextSize(size);
        return t;
    }
    private TextView button(String text,boolean mint,Runnable handler){
        TextView t=label(text,14,mint?DEEP:INK);
        t.setTypeface(SoYesArt.display(this));
        GradientDrawable d=new GradientDrawable();
        d.setColor(mint?MINT:TILE);d.setCornerRadius(dp(12));t.setBackground(d);
        t.setSingleLine();
        t.setAutoSizeTextTypeUniformWithConfiguration(11,15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        t.setFocusable(true);t.setOnClickListener(v->{handler.run();reveal();});return t;
    }
    private Icon icon(String symbol,String name,Runnable handler){
        Icon v=new Icon(this,symbol,INK,21);
        v.setContentDescription(name);v.setFocusable(true);v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        v.setOnClickListener(b->{reveal();handler.run();});return v;
    }
    private void add(LinearLayout row,View v,int width){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(width>0?dp(width):0,dp(48),width>0?0:1);
        p.setMargins(dp(3),dp(3),dp(3),dp(3));row.addView(v,p);
    }
    private void fail(String message){fail(message,false);}
    private void fail(String message,boolean retry){
        if(failed||isFinishing())return;
        failed=true;problem=message;main.removeCallbacks(update);
        if(dial!=null)dial.hide();
        if(audio!=null)audio.close();
        if(screen!=null)screen.close();
        AlertDialog.Builder dialog=new AlertDialog.Builder(this)
            .setTitle(getIntent().hasExtra("youtube")?"YouTube":"Video sync").setMessage(message)
            .setOnCancelListener(d->finish());
        if(retry){
            // Resolve afresh, revalidate the group and ask for confirmation again.
            dialog.setNegativeButton("Back",(d,i)->finish()).setPositiveButton("Try again",(d,i)->{
                startActivity(new Intent(getIntent()).setFlags(0));finish();
            });
        }else dialog.setPositiveButton("Close",(d,i)->finish());
        dialog.show();
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        House h=House.get(this);
        Sonos.Room lead=h.leader();
        Uri file=getIntent().getData();
        String phone=House.local(this);
        VideoLinks target=VideoLinks.parse(getIntent().getStringExtra("youtube"));
        boolean online=target!=null&&target.id!=null;
        if(lead==null||!lead.id.equals(getIntent().getStringExtra("room"))||
                !Sonos.privateIp(phone)||(!online&&(file==null||(!"content".equals(file.getScheme())&&!testClip(this).equals(file))))||StreamService.active!=null){
            fail("Choose the room again and check Wi-Fi.");return;
        }
        key=online?YouTube.setting(lead.id):setting(lead.id);
        if(online)maximum=YouTube.MAX_DELAY;
        delay=Math.min(maximum,SyncClock.clamp(h.prefs.getInt(key,h.prefs.getInt(setting(lead.id),1800))));
        if(online){
            load(target,lead,phone);
        }else build(file,lead,phone);
    }
    private void load(VideoLinks target,Sonos.Room lead,String phone){
        LinearLayout wait=new LinearLayout(this);
        wait.setBackgroundColor(DARK);wait.setGravity(Gravity.CENTER);wait.setOrientation(LinearLayout.VERTICAL);
        ProgressBar spinner=new ProgressBar(this);
        wait.addView(spinner,dp(40),dp(40));
        TextView status=label(getString(R.string.youtube_opening),16,INK);
        wait.addView(status,MATCH_PARENT,dp(70));
        wait.addView(button("Cancel",false,this::finish),dp(150),dp(48));
        setContentView(wait);
        int max=getResources().getConfiguration().smallestScreenWidthDp>=600?1080:720;
        opening=new Thread(()->{
            try{
                YouTube.Movie resolved=YouTube.open(target,max,()->main.post(()->{
                    if(!released&&!isFinishing())status.setText(R.string.youtube_reconnecting);
                }));
                main.post(()->{
                    if(released||isFinishing())return;
                    movie=resolved;
                    build(null,lead,phone);
                });
            }catch(Exception problem){
                main.post(()->{if(!released)fail(YouTube.explain(problem),YouTube.canRetry(problem));});
            }
        },"SoYes open video");
        opening.start();
    }
    private void build(Uri file,Sonos.Room lead,String phone){
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root=new FrameLayout(this){
            @Override public boolean onTouchEvent(MotionEvent e){
                return gestures!=null&&gestures.onTouchEvent(e);
            }
            @Override public boolean performClick(){return super.performClick();}
        };
        root.setBackgroundColor(0xff030506);
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,in)->{
            Insets i=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(i.left,i.top,i.right,i.bottom);return in;
        });
        screen=new VideoFrames(this,file,movie,new VideoFrames.Listener(){
            @Override public void failed(){
                fail(movie==null?"Android cannot play this video. Try a local MP4 with stereo AAC.":
                    "The video stopped loading. Check your connection or try a different video.",movie!=null&&audio==null);
            }
            @Override public void prepared(int length){
                if(isFinishing()||released||failed)return;
                duration=length;progress.setMax(duration);totalTime=clock(duration);
                if(audio!=null){screen.follow(audio,delay);return;}
                if(movie==null)connect(file,lead,phone,false);
                else {
                    startOnline.setEnabled(true);measureOnline.setEnabled(true);
                    startOnline.setText("Play on "+lead.name);
                }
            }
        });
        root.addView(screen,new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT,Gravity.CENTER));
        dial=new SyncDial(this);
        root.addView(dial,new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.CENTER));
        hint=label("",18,INK);hint.setBackgroundColor(0xe50b151d);
        hint.setPadding(dp(15),dp(8),dp(15),dp(8));hint.setVisibility(View.GONE);
        root.addView(hint,new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.CENTER));
        controls=new LinearLayout(this);controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00090c11,0xe8090c11,0xfa090c11}));
        controls.setPadding(dp(8),dp(18),dp(8),dp(6));
        root.addView(controls,new FrameLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT,Gravity.BOTTOM));
        // Keep the dial above the controls even in a short landscape
        // window. Never reserve room for it in the picture itself.
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int above=controls.getVisibility()==View.VISIBLE?controls.getTop()+dp(8):v.getHeight()-v.getPaddingBottom();
            int centre=dial.getTop()+dial.getHeight()/2;
            int y=Math.max(v.getPaddingTop()+dial.getHeight()/2,Math.min(centre,above-dial.getHeight()/2));
            dial.setTranslationY(y-centre);
        });
        time=label("Connecting to "+lead.name+"…",13,INK);time.setShadowLayer(5,0,1,0xff000000);time.setSingleLine();
        time.setEllipsize(android.text.TextUtils.TruncateAt.START);controls.addView(time);
        progress=new SeekBar(this);progress.setContentDescription("Video position");
        progress.setEnabled(false);controls.addView(progress,MATCH_PARENT,dp(44));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){dragging=true;lastSecond=-1;dial.hide();main.removeCallbacks(hide);}
            public void onProgressChanged(SeekBar b,int p,boolean user){
                if(!user||audio==null)return;
                time.setText(clock(p)+" / "+clock(duration));
                if(dragging){
                    screen.preview(p);
                    hint.setText(clock(p));hint.setVisibility(View.VISIBLE);
                }else jump(p);
            }
            public void onStopTrackingTouch(SeekBar b){
                dragging=false;
                if(!cancelling&&audio!=null&&audio.ready)jump(b.getProgress());
                screen.preview(-1);hint.setVisibility(View.GONE);reveal();
            }
        });
        LinearLayout row=new LinearLayout(this);controls.addView(row);
        back=button("−10",false,()->skip(-10000));back.setContentDescription("Back 10 seconds");
        forward=button("+10",false,()->skip(10000));forward.setContentDescription("Forward 10 seconds");
        back.setEnabled(false);forward.setEnabled(false);
        add(row,back,48);
        play=button("Wait…",true,this::toggle);
        play.setEnabled(false);add(row,play,0);
        add(row,forward,48);
        full=icon("fullscreen","Full screen",()->fullscreen(!immersive));add(row,full,48);
        add(row,icon("close","Close video",this::finish),48);
        LinearLayout lower=new LinearLayout(this);controls.addView(lower);
        measure=button("Measure",false,this::calibrate);measure.setEnabled(false);add(lower,measure,78);
        TextView earlier=button("−",false,()->adjust(delay-50));
        earlier.setContentDescription("Picture 50 milliseconds earlier");add(lower,earlier,48);
        offset=label("",14,MINT);offset.setOnClickListener(v->fineTune());offset.setFocusable(true);
        offset.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        offset.setMaxLines(2);
        add(lower,offset,0);
        TextView later=button("+",false,()->adjust(delay+50));
        later.setContentDescription("Picture 50 milliseconds later");add(lower,later,48);
        showDelay();
        if(movie!=null)confirm(root,lead,phone);
        setContentView(root);
        root.setOnClickListener(v->{
            if(controls.getVisibility()==View.VISIBLE&&!accessible()&&audio!=null&&audio.ready)controls.setVisibility(View.GONE);
            else reveal();
        });
        gestures=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent e){root.performClick();return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(e.getX()<root.getWidth()*.35f)skip(-10000);
                else if(e.getX()>root.getWidth()*.65f)skip(10000);
                else fullscreen(!immersive);
                return true;
            }
        });
        controls.setClickable(true);
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::backOrClose);
    }
    private void confirm(FrameLayout root,Sonos.Room lead,String phone){
        controls.setVisibility(View.GONE);
        confirm=new ScrollView(this);
        confirm.setFillViewport(true);
        confirm.setBackgroundColor(0xc904090e);
        LinearLayout panel=new LinearLayout(this);
        panel.setGravity(Gravity.CENTER);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(20),dp(22),dp(20));
        int w=Math.min(dp(440),getResources().getDisplayMetrics().widthPixels-dp(48));
        TextView badge=label("YouTube   ·   "+movie.quality,14,MINT);
        panel.addView(badge,MATCH_PARENT,dp(32));
        TextView title=label(movie.title,21,INK);title.setTypeface(SoYesArt.display(this));
        title.setMaxLines(3);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panel.addView(title,w,WRAP_CONTENT);
        TextView author=label(movie.author,14,SUB);
        author.setSingleLine();author.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panel.addView(author,w,dp(32));
        String note="This will replace what’s playing on "+lead.name+". Picture delay is "+delay+" ms.";
        if(movie.offset>0)note+=" Start at "+clock(movie.offset)+".";
        TextView prompt=label(note,15,SOFT);prompt.setPadding(dp(6),dp(10),dp(6),dp(20));
        panel.addView(prompt,w,WRAP_CONTENT);
        startOnline=button("Preparing picture…",true,()->connect(null,lead,phone,false));
        measureOnline=button("Measure",false,()->connect(null,lead,phone,true));
        startOnline.setEnabled(false);measureOnline.setEnabled(false);
        startOnline.setSingleLine();startOnline.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panel.addView(startOnline,Math.min(w,dp(300)),dp(50));
        panel.addView(new View(this),1,dp(10));
        panel.addView(measureOnline,Math.min(w,dp(300)),dp(50));
        TextView cancel=button("Cancel",false,this::finish);
        cancel.setBackgroundColor(0);panel.addView(cancel,dp(150),dp(54));
        confirm.addView(panel,MATCH_PARENT,WRAP_CONTENT);
        root.addView(confirm,MATCH_PARENT,MATCH_PARENT);
    }
    private void connect(Uri file,Sonos.Room lead,String phone,boolean measuring){
        if(released||audio!=null||duration<=0||failed||isFinishing())return;
        House h=House.get(this);
        if(h.leader()==null||!lead.id.equals(h.leader().id)||StreamService.active!=null||
                !phone.equals(House.local(this))||!h.problem.isEmpty()){
            fail("Choose the room again and check Wi-Fi.");return;
        }
        if(confirm!=null)confirm.setVisibility(View.GONE);
        controls.setVisibility(View.VISIBLE);
        prepared=true;
        audio=new VideoAudio(this,file,lead,phone,duration,getIntent().getStringArrayListExtra("members"),
                movie==null?null:movie.audio);
        if(movie!=null){
            if(movie.offset>0)audio.jump(movie.offset);
            measureWhenReady=measuring;
            startWhenReady=!measuring;
        }
        screen.follow(audio,delay);audio.start();refresh();
    }
    private String clock(int ms){
        return duration>=3600000?String.format(Locale.UK,"%d:%02d:%02d",ms/3600000,ms/60000%60,ms/1000%60):
            String.format(Locale.UK,"%d:%02d",ms/60000,ms/1000%60);
    }
    private boolean accessible(){
        AccessibilityManager a=getSystemService(AccessibilityManager.class);
        return a!=null&&a.isTouchExplorationEnabled();
    }
    private void reveal(){
        if(controls==null||audio==null)return;
        main.removeCallbacks(hide);
        controls.setVisibility(View.VISIBLE);
        if(audio!=null&&audio.playing&&!dragging&&!touching)main.postDelayed(hide,3400);
    }
    private void toggle(){
        if(audio==null||!audio.ready)return;
        if(audio.finished)audio.jump(0);
        audio.playing=!audio.playing;
        reveal();refresh();
    }
    private void jump(int ms){
        if(audio==null||!audio.ready)return;
        int target=Math.max(0,Math.min(duration-50,ms));
        audio.jump(target);
        progress.setProgress(target);
        lastSecond=-1;
        reveal();refresh();
    }
    private void skip(int amount){
        if(audio==null||!audio.ready||dragging)return;
        int pos=audio.timeline.at(SystemClock.elapsedRealtime(),delay).ms;
        jump(pos+amount);
        // When playing, the dial and timeline already confirm the new
        // destination. Avoid placing a second hint over the countdown.
        if(audio.playing)return;
        hint.setText((amount<0?"−10 s":"+10 s")+"   "+clock(progress.getProgress()));
        hint.setVisibility(View.VISIBLE);
        main.removeCallbacks(clearHint);main.postDelayed(clearHint,750);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){touching=true;main.removeCallbacks(hide);main.removeCallbacks(clearHint);if(hint!=null)hint.setVisibility(View.GONE);}
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            touching=false;
            if(controls!=null&&controls.getVisibility()==View.VISIBLE)reveal();
        }
        // SeekBar also calls onStopTrackingTouch when Android cancels a
        // gesture. Only a real release should commit a soundtrack jump.
        cancelling=action==MotionEvent.ACTION_CANCEL;
        try{return super.dispatchTouchEvent(event);}
        finally{cancelling=false;}
    }
    @SuppressWarnings("deprecation")
    private void fullscreen(boolean value){
        immersive=value;
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController c=getWindow().getInsetsController();
            if(c!=null){
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if(value)c.hide(WindowInsets.Type.systemBars());
                else c.show(WindowInsets.Type.systemBars());
            }
        }else{
            getWindow().getDecorView().setSystemUiVisibility(value?
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN:View.SYSTEM_UI_FLAG_VISIBLE);
        }
        full.set(value?"exitfull":"fullscreen",INK);
        full.setContentDescription(value?"Exit full screen":"Full screen");
        reveal();
        if(value&&audio!=null&&audio.playing&&!accessible())controls.setVisibility(View.GONE);
    }
    private void backOrClose(){if(immersive)fullscreen(false);else finish();}
    @Override public void onBackPressed(){backOrClose();}
    private int volumeKey;
    @Override public boolean dispatchKeyEvent(KeyEvent event){
        int key=event.getKeyCode();
        if(key==KeyEvent.KEYCODE_VOLUME_DOWN||key==KeyEvent.KEYCODE_VOLUME_UP){
            if(event.getAction()==KeyEvent.ACTION_UP&&volumeKey==key){volumeKey=0;return true;}
            android.media.AudioManager manager=getSystemService(android.media.AudioManager.class);
            if(event.getAction()==KeyEvent.ACTION_DOWN&&audio!=null&&audio.ready&&!failed&&
                    manager!=null&&manager.getMode()==android.media.AudioManager.MODE_NORMAL){
                volumeKey=key;
                audio.volume(key==KeyEvent.KEYCODE_VOLUME_UP?2:-2,value->main.post(()->{
                    if(isFinishing()||audio==null||audio.closed)return;
                    dial.hide();
                    hint.setText(value<0?"Check the selected rooms":"Sonos volume  "+value);
                    hint.setVisibility(View.VISIBLE);main.removeCallbacks(clearHint);main.postDelayed(clearHint,1200);
                }));
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean onKeyDown(int code,KeyEvent e){
        if(audio==null&&code==KeyEvent.KEYCODE_ESCAPE){finish();return true;}
        if(audio==null||failed||e.isAltPressed()||e.isCtrlPressed())return super.onKeyDown(code,e);
        switch(code){
            case KeyEvent.KEYCODE_ESCAPE:if(e.getRepeatCount()==0)backOrClose();return true;
            case KeyEvent.KEYCODE_F:if(e.getRepeatCount()==0)fullscreen(!immersive);return true;
            case KeyEvent.KEYCODE_SPACE:case KeyEvent.KEYCODE_K:case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if(e.getRepeatCount()==0)toggle();return true;
            case KeyEvent.KEYCODE_J:case KeyEvent.KEYCODE_MEDIA_REWIND:case KeyEvent.KEYCODE_DPAD_LEFT:skip(-10000);return true;
            case KeyEvent.KEYCODE_L:case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:case KeyEvent.KEYCODE_DPAD_RIGHT:skip(10000);return true;
            default:
                if(code>=KeyEvent.KEYCODE_0&&code<=KeyEvent.KEYCODE_9){
                    jump((int)((long)duration*(code-KeyEvent.KEYCODE_0)/10));return true;
                }
                return super.onKeyDown(code,e);
        }
    }
    private void showDelay(){
        offset.setText("Picture +"+delay+" ms");
        offset.setContentDescription("Picture delay "+delay+" milliseconds. Set delay.");
    }
    private void adjust(int value){
        delay=Math.min(maximum,SyncClock.clamp(value));showDelay();
        House.get(this).prefs.edit().putInt(key,delay).apply();
        if(screen!=null)screen.follow(audio,delay);
        refresh();
    }
    private void fineTune(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(8),dp(22),0);
        TextView prompt=label("If the picture comes first, increase the delay. If sound comes first, decrease it.",15,SOFT);
        panel.addView(prompt);
        TextView val=label(delay+" ms",23,MINT);panel.addView(val,MATCH_PARENT,dp(48));
        SeekBar bar=new SeekBar(this);bar.setMax(maximum/10);bar.setProgress(delay/10);
        bar.setContentDescription("Picture delay");panel.addView(bar,MATCH_PARENT,dp(48));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){}
            public void onProgressChanged(SeekBar b,int n,boolean user){val.setText(n*10+" ms");}
            public void onStopTrackingTouch(SeekBar b){}
        });
        new AlertDialog.Builder(this).setTitle("Picture delay").setView(panel)
            .setPositiveButton("Apply",(d,i)->adjust(bar.getProgress()*10)).setNegativeButton("Cancel",null).show();
    }
    private void calibrate(){
        if(audio==null||!audio.ready)return;
        audio.playing=false;
        dial.hide();
        if(test!=null)test.close();
        test=new DelayTest(this,audio.cue,()->audio!=null&&audio.ready&&!audio.closed,maximum,this::adjust);
    }
    private void refresh(){
        main.removeCallbacks(update);
        main.post(update);
    }
    private void sync(){
        if(!prepared||released||failed||isFinishing())return;
        if(!audio.error.isEmpty()){fail(audio.error);return;}
        if(movie!=null&&audio.waitingForFrame())audio.frameAt(screen.displayedMillis());
        boolean ready=audio.ready;
        if(ready&&startWhenReady){
            startWhenReady=false;
            audio.playing=true;reveal();
        }
        if(ready&&measureWhenReady){
            measureWhenReady=false;
            calibrate();
        }
        if(play.isEnabled()!=ready){
            play.setEnabled(ready);measure.setEnabled(ready);progress.setEnabled(ready);
            back.setEnabled(ready);forward.setEnabled(ready);
        }
        if(!ready||audio.finished)reveal();
        long now=SystemClock.elapsedRealtime();
        SyncClock.Picture p=audio.timeline.at(now,delay);
        boolean playing=audio.playing;
        String action=!ready?"Wait…":playing?"Pause":audio.finished?"Replay":"Play";
        if(!lastAction.equals(action)){lastAction=action;play.setText(action);}
        boolean waiting=audio.waitingForFrame();
        boolean pending=ready&&!p.moving&&(playing||audio.finished);
        long due=pending&&!waiting?audio.timeline.startsAt(now,delay):0;
        if(!dragging){
            progress.setProgress(p.ms);
            String status=!ready?"Connecting…":waiting?"Finding frame…":
                    !playing&&p.moving?"Playing buffered audio…":audio.room.name;
            // Only the progress bar changes at 10 Hz. Avoid reformatting
            // timestamps or measuring labels ten times per second.
            if(p.ms/1000!=lastSecond||!lastStatus.equals(status)){
                lastSecond=p.ms/1000;lastStatus=status;
                time.setText(status+"   ·   "+clock(p.ms)+" / "+totalTime);
            }
        }
        if(dragging||hint.getVisibility()==View.VISIBLE||isFinishing())dial.hide();
        else if(!ready)dial.show("Connecting to Sonos…",0,delay);
        else if(waiting)dial.show("Finding frame…",0,delay);
        else if(due>0)dial.show(null,due,delay);
        else if(pending&&playing)dial.show("Preparing video…",0,delay);
        else dial.hide();
        // Poll promptly only until the first real audio sample arrives.
        // The dial follows its absolute deadline independently of this loop.
        main.postDelayed(update,pending&&playing&&due==0&&!waiting?26:100);
    }
    @Override protected void onPause(){
        if(test!=null)test.close();
        startWhenReady=measureWhenReady=false;
        if(audio!=null)audio.playing=false;
        super.onPause();
    }
    @Override protected void onStop(){
        release();super.onStop();finish();
    }
    private void release(){
        released=true;
        if(opening!=null)opening.interrupt();
        prepared=false;main.removeCallbacksAndMessages(null);
        if(dial!=null)dial.hide();
        if(audio!=null){audio.close();audio=null;}
        if(screen!=null)screen.close();
    }
    @Override protected void onDestroy(){release();super.onDestroy();}
}
