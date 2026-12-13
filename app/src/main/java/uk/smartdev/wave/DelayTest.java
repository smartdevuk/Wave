package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import static uk.smartdev.wave.Instruments.*;

/** A foreground-only, user-triggered estimate. It never opens an audio input. */
final class DelayTest {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final int[] trials=new int[3];
    private int n;
    private boolean waiting;
    private final SyncClock.Cue cue;
    private final Activity activity;
    private final BooleanSupplier connected;
    private final IntConsumer accept;
    private final TextView caption,action,check,earlier,later;
    private final LinearLayout adjust;
    private int offset;
    private final int limit;
    private final AlertDialog dialog;
    private final Runnable expired=()->reset("No tap received. Check the volume and try again.");

    DelayTest(Activity a,SyncClock.Cue cue,BooleanSupplier connected,IntConsumer accept){
        this(a,cue,connected,SyncClock.MAX_DELAY,accept);
    }
    DelayTest(Activity a,SyncClock.Cue cue,BooleanSupplier connected,int maximum,IntConsumer accept){
        limit=SyncClock.clamp(maximum);
        this.cue=cue;this.activity=a;this.connected=connected;this.accept=accept;
        LinearLayout panel=new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(a,24),px(a,10),px(a,24),0);
        caption=new TextView(a);caption.setTextSize(16);caption.setTextColor(SOFT);
        caption.setLineSpacing(px(a,3),1);
        caption.setText("Pause other audio and check your volume. Listen for a soft double note from Sonos. Tap as soon as you hear it, three times. No microphone is used.");
        panel.addView(caption);
        check=button("Check timing");check.setVisibility(View.GONE);
        check.setOnClickListener(v->compare());
        LinearLayout.LayoutParams preview=new LinearLayout.LayoutParams(-1,px(a,56));preview.topMargin=px(a,12);
        panel.addView(check,preview);
        earlier=button("Earlier");later=button("Later");
        earlier.setOnClickListener(v->change(-50));later.setOnClickListener(v->change(50));
        earlier.setContentDescription("Show the pulse 50 milliseconds earlier");
        later.setContentDescription("Show the pulse 50 milliseconds later");
        adjust=new LinearLayout(a);
        adjust.setVisibility(View.GONE);
        for(TextView t:new TextView[]{earlier,later}){
            t.setBackgroundColor(TILE);
            LinearLayout.LayoutParams move=new LinearLayout.LayoutParams(0,px(a,48),1);
            move.setMargins(t==later?px(a,8):0,px(a,10),0,0);adjust.addView(t,move);
        }
        panel.addView(adjust);
        action=button("Play first cue");
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,px(a,64));params.topMargin=px(a,14);
        panel.addView(action,params);
        ScrollView scroll=new ScrollView(a);scroll.addView(panel);
        dialog=new AlertDialog.Builder(a).setTitle("Measure speaker delay").setView(scroll).setNegativeButton("Cancel",null).create();
        dialog.setOnDismissListener(d->cancelTimers());
        action.setOnClickListener(v->tap());
        dialog.show();
    }
    private TextView button(String label){
        TextView b=new TextView(activity);b.setText(label);b.setTextSize(17);b.setTextColor(MINT);
        b.setFocusable(true);b.setGravity(Gravity.CENTER);b.setBackgroundColor(SELECTED);
        return b;
    }
    private void change(int delta){
        offset=Math.min(limit,SyncClock.clamp(offset+delta));
        earlier.setEnabled(offset>0);later.setEnabled(offset<limit);
        earlier.setAlpha(earlier.isEnabled()?1f:.42f);later.setAlpha(later.isEnabled()?1f:.42f);
        action.setText("Use "+offset+" ms");
    }
    private void compare(){
        if(!connected.getAsBoolean()){reset("Wait for the speaker to connect.");return;}
        check.setEnabled(false);check.setText("Listen…");earlier.setEnabled(false);later.setEnabled(false);
        action.setEnabled(false);cue.arm();
        long timeout=SystemClock.elapsedRealtime()+1000;
        // Use the actual first PCM frame, including its wait for the encoder thread.
        handler.post(new Runnable(){
            public void run(){
                if(!dialog.isShowing())return;
                long now=SystemClock.elapsedRealtime(),start=cue.start();
                if(!connected.getAsBoolean()||(start<0&&now>timeout)){reset("Check the speaker and try again.");return;}
                if(start<0){handler.postDelayed(this,12);return;}
                if(now<start+offset){handler.postDelayed(this,start+offset-now);return;}
                check.setBackgroundColor(MINT);check.setTextColor(DEEP);check.setText("Now");
                handler.postDelayed(()->{
                    check.setBackgroundColor(SELECTED);check.setTextColor(MINT);check.setText("Check timing");
                    check.setEnabled(true);action.setEnabled(true);change(0);
                },550);
            }
        });
    }
    private void reset(String note){
        n=0;waiting=false;cue.cancel();handler.removeCallbacksAndMessages(null);
        adjust.setVisibility(View.GONE);check.setVisibility(View.GONE);
        action.setOnClickListener(v->tap());
        caption.setText(note);action.setText("Try again");action.setEnabled(true);
    }
    private void emit(){
        if(!dialog.isShowing()||activity.isFinishing()||!connected.getAsBoolean()){
            reset("Wait for the speaker to connect.");return;
        }
        action.setEnabled(true);action.setText("I hear it");
        caption.setText("Cue "+(n+1)+" of 3   ·   Tap at the first note.");
        waiting=true;cue.arm();
        handler.postDelayed(expired,9000);
    }
    private void tap(){
        if(!waiting){emit();return;}
        long start=cue.start(),delta=SystemClock.elapsedRealtime()-start;
        if(start<0||delta<90)return;
        if(delta>SyncClock.MAX_DELAY+500||!connected.getAsBoolean()){reset("The cue arrived too late. Try again.");return;}
        handler.removeCallbacks(expired);
        trials[n++]=(int)delta;
        waiting=false;action.setEnabled(false);
        if(n<3){
            action.setText("Listen…");handler.postDelayed(this::emit,850);return;
        }
        int value=SyncClock.estimate(trials);
        if(value<0){reset("Those taps were too far apart. Check the room and try again.");return;}
        if(value>limit)caption.setText("This room measured "+value+" ms. The picture delay here is limited to "+limit+" ms. Check how close it feels with the test note.");
        else caption.setText("Check by ear. The button should light up with the first note. If you see it first, tap Later. If you hear it first, tap Earlier.");
        offset=value;change(0);
        adjust.setVisibility(View.VISIBLE);check.setVisibility(View.VISIBLE);
        check.setEnabled(true);check.setText("Check timing");
        action.setEnabled(true);
        action.setOnClickListener(v->{close();accept.accept(offset);});
    }
    private void cancelTimers(){cue.cancel();handler.removeCallbacksAndMessages(null);}
    void close(){cancelTimers();dialog.setOnDismissListener(null);dialog.dismiss();}
}
