package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.LinearLayout;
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
    private final TextView caption,action;
    private final AlertDialog dialog;
    private final Runnable expired=()->reset("No tap received. Check the volume and try again.");

    DelayTest(Activity a,SyncClock.Cue cue,BooleanSupplier connected,IntConsumer accept){
        this.cue=cue;this.activity=a;this.connected=connected;this.accept=accept;
        LinearLayout panel=new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(a,24),px(a,10),px(a,24),0);
        caption=new TextView(a);caption.setTextSize(16);caption.setTextColor(SOFT);
        caption.setLineSpacing(px(a,3),1);
        caption.setText("Pause other audio and check your volume. Listen for a soft double note from Sonos. Tap as soon as you hear it, three times. No microphone is used.");
        panel.addView(caption);
        action=new TextView(a);action.setTextSize(17);action.setTextColor(MINT);action.setGravity(Gravity.CENTER);
        action.setBackgroundColor(SELECTED);
        action.setText("Play first cue");
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,px(a,76));params.topMargin=px(a,18);
        panel.addView(action,params);
        dialog=new AlertDialog.Builder(a).setTitle("Measure speaker delay").setView(panel).setNegativeButton("Cancel",null).create();
        dialog.setOnDismissListener(d->{cue.cancel();handler.removeCallbacksAndMessages(null);});
        action.setOnClickListener(v->tap());
        dialog.show();
    }
    private void reset(String note){
        n=0;waiting=false;cue.cancel();handler.removeCallbacksAndMessages(null);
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
        caption.setText("About "+value+" ms, allowing for reaction time. Speaker buffering can change. Adjust by ear if needed.");
        action.setText("Use "+value+" ms");
        action.setEnabled(true);
        action.setOnClickListener(v->{dialog.dismiss();accept.accept(value);});
    }
    void close(){dialog.dismiss();}
}
