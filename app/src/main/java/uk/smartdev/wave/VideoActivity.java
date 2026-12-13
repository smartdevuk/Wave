package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.*;

/** Local videos only. The phone shows the muted picture. Sonos pulls the
 * soundtrack from a private, single-speaker relay while this window is visible. */
public final class VideoActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private VideoView screen;
    private VideoAudio audio;
    private MediaPlayer picture;
    private SeekBar progress;
    private TextView play,offset,time,measure;
    private LinearLayout controls;
    private DelayTest test;
    private String key;
    private int delay,duration;
    private boolean dragging,prepared,failed;
    private long lastCorrection;
    private final Runnable update=this::sync;

    static String setting(String id){return "pictureDelay1:"+id;}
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
        t.setOnClickListener(v->handler.run());return t;
    }
    private void add(LinearLayout row,View v,int width){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(width>0?dp(width):0,dp(46),width>0?0:1);
        p.setMargins(dp(3),dp(3),dp(3),dp(3));row.addView(v,p);
    }
    private void fail(String message){
        if(failed||isFinishing())return;
        failed=true;main.removeCallbacks(update);
        if(audio!=null)audio.close();
        if(picture!=null)try{picture.pause();}catch(Exception ignored){}
        new AlertDialog.Builder(this).setTitle("Video sync").setMessage(message)
            .setPositiveButton("Close",(d,i)->finish()).setOnCancelListener(d->finish()).show();
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        House h=House.get(this);
        Sonos.Room lead=h.leader();
        Uri file=getIntent().getData();
        String phone=House.local(this);
        if(lead==null||!lead.id.equals(getIntent().getStringExtra("room"))||
                !Sonos.privateIp(phone)||file==null||!"content".equals(file.getScheme())||StreamService.active!=null){
            fail("Choose the room again and check Wi-Fi.");return;
        }
        key=setting(lead.id);
        delay=SyncClock.clamp(h.prefs.getInt(key,1800));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(0xff030506);
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,in)->{
            Insets i=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(i.left,i.top,i.right,i.bottom);return in;
        });
        screen=new VideoView(this);
        screen.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
        root.addView(screen,new FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT,Gravity.CENTER));
        controls=new LinearLayout(this);controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(0xf2090c11);controls.setPadding(dp(10),dp(6),dp(10),dp(12));
        root.addView(controls,new FrameLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT,Gravity.BOTTOM));
        time=label("Connecting to "+lead.name+"…",13,SUB);controls.addView(time);
        progress=new SeekBar(this);progress.setContentDescription("Video position");
        progress.setEnabled(false);controls.addView(progress,MATCH_PARENT,dp(35));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){dragging=true;}
            public void onProgressChanged(SeekBar b,int p,boolean user){
                if(user){time.setText(clock(p)+" / "+clock(duration));if(!dragging&&audio!=null)audio.jump(p);}
            }
            public void onStopTrackingTouch(SeekBar b){dragging=false;if(audio!=null)audio.jump(b.getProgress());}
        });
        LinearLayout row=new LinearLayout(this);controls.addView(row);
        play=button("Wait…",true,()->{
            if(audio.finished)audio.jump(0);
            audio.playing=!audio.playing;
        });
        play.setEnabled(false);add(row,play,0);
        measure=button("Measure",false,this::calibrate);measure.setEnabled(false);add(row,measure,0);
        add(row,button("Close",false,this::finish),75);
        LinearLayout lower=new LinearLayout(this);controls.addView(lower);
        add(lower,button("−50 ms",false,()->adjust(delay-50)),77);
        offset=label("",14,MINT);offset.setOnClickListener(v->fineTune());
        add(lower,offset,0);
        add(lower,button("+50 ms",false,()->adjust(delay+50)),77);
        showDelay();
        setContentView(root);
        root.setOnClickListener(v->controls.setVisibility(controls.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        controls.setClickable(true);
        screen.setOnErrorListener((mp,what,extra)->{fail("Android cannot play this video. Try a local MP4 with stereo AAC.");return true;});
        screen.setOnPreparedListener(mp->{
            mp.setVolume(0,0);
            if(isFinishing()||failed||audio!=null)return;
            duration=mp.getDuration();
            if(duration<=0||mp.getVideoWidth()<=0){fail("Choose a local video with a known length.");return;}
            picture=mp;prepared=true;progress.setMax(duration);
            audio=new VideoAudio(this,file,lead,phone,duration,getIntent().getStringArrayListExtra("members"));
            audio.start();main.post(update);
        });
        screen.setVideoURI(file);
    }
    private String clock(int ms){return String.format(Locale.UK,"%d:%02d",ms/60000,(ms/1000)%60);}
    private void showDelay(){
        offset.setText("Picture +"+delay+" ms");
        offset.setContentDescription("Picture delay "+delay+" milliseconds. Set delay.");
    }
    private void adjust(int value){
        delay=SyncClock.clamp(value);showDelay();lastCorrection=0;
        House.get(this).prefs.edit().putInt(key,delay).apply();
        if(picture!=null&&audio!=null&&audio.ready){
            SyncClock.Picture p=audio.timeline.at(SystemClock.elapsedRealtime(),delay);
            try{picture.seekTo(p.ms,MediaPlayer.SEEK_CLOSEST);}catch(IllegalStateException ignored){}
        }
    }
    private void fineTune(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(8),dp(22),0);
        TextView prompt=label("If the picture comes first, increase the delay. If sound comes first, decrease it.",15,SOFT);
        panel.addView(prompt);
        TextView val=label(delay+" ms",23,MINT);panel.addView(val,MATCH_PARENT,dp(48));
        SeekBar bar=new SeekBar(this);bar.setMax(SyncClock.MAX_DELAY/10);bar.setProgress(delay/10);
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
        if(test!=null)test.close();
        test=new DelayTest(this,audio.cue,()->audio!=null&&audio.ready&&!audio.closed,this::adjust);
    }
    private void sync(){
        if(!prepared||failed||isFinishing())return;
        if(!audio.error.isEmpty()){fail(audio.error);return;}
        boolean ready=audio.ready;
        play.setEnabled(ready);measure.setEnabled(ready);progress.setEnabled(ready);
        long now=SystemClock.elapsedRealtime();
        SyncClock.Picture p=audio.timeline.at(now,delay);
        play.setText(!ready?"Wait…":audio.playing?"Pause":audio.finished?"Replay":"Play");
        if(!dragging){
            progress.setProgress(p.ms);
            String hint=!ready?"Connecting…":audio.playing&&!p.moving?"Buffering…":
                    !audio.playing&&p.moving?"Playing buffered audio…":audio.room.name;
            time.setText(hint+"   ·   "+clock(p.ms)+" / "+clock(duration));
        }
        try{
            boolean moving=ready&&p.moving&&p.ms<duration-80;
            if(!moving&&picture.isPlaying())picture.pause();
            int drift=Math.abs(picture.getCurrentPosition()-p.ms);
            if(ready&&drift>160&&now-lastCorrection>1100){
                picture.seekTo(Math.min(p.ms,duration-1),MediaPlayer.SEEK_CLOSEST);
                lastCorrection=now;
            }
            if(moving&&!picture.isPlaying())picture.start();
        }catch(IllegalStateException e){fail("Video playback stopped. Reopen the file to reconnect.");return;}
        main.postDelayed(update,65);
    }
    @Override protected void onPause(){
        if(test!=null)test.close();
        if(audio!=null)audio.playing=false;
        super.onPause();
    }
    @Override protected void onStop(){
        release();super.onStop();finish();
    }
    private void release(){
        prepared=false;main.removeCallbacksAndMessages(null);
        if(audio!=null){audio.close();audio=null;}
        if(screen!=null)screen.stopPlayback();
        picture=null;
    }
    @Override protected void onDestroy(){release();super.onDestroy();}
}
