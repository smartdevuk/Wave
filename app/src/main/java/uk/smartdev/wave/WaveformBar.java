package uk.smartdev.wave;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Build;
import android.view.MotionEvent;
import android.widget.SeekBar;
import static uk.smartdev.wave.Instruments.*;

/** A full-width timeline with native Android seeking, keyboard and accessibility support. */
final class WaveformBar extends SeekBar {
    // A fixed, repeating SoYes motif. It conveys progress only, never an estimate of audio levels.
    private static final int[] MOTIF={6,10,16,10,22,28,18,34,40,30,20,26,16,10,14,8,
            6,10,18,26,18,12,16,10,6,10,20,14,26,34,24,14};
    private final float dp;
    private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] peaks, bars=new float[0];
    private LinearGradient tint;
    private boolean cancelled, episode;
    private float fraction;

    WaveformBar(Context c){
        super(c);
        dp=c.getResources().getDisplayMetrics().density;
        setThumb(null);setBackground(null);setProgressDrawable(null);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setPadding(px(c,3),0,px(c,3),0);
        setContentDescription("Seek in track");
        pen.setStrokeCap(Paint.Cap.ROUND);
        setFocusable(true);
    }
    void setEpisode(boolean value){
        if(episode==value)return;
        episode=value;
        int inset=px(getContext(),episode?10:3);
        setPadding(inset,0,inset,0);
        setContentDescription(episode?"Episode position":"Seek in track");
        rebuild();
        invalidate();
    }
    boolean measured(){return peaks!=null;}
    boolean cancelled(){return cancelled;}
    void position(int seconds,float partial){
        fraction=partial;
        setProgress(seconds);
        invalidate();
    }
    void setPeaks(float[] levels){
        peaks=levels==null || levels.length==0?null:levels;
        rebuild();
        invalidate();
    }
    void describe(String elapsed,String duration){
        if(Build.VERSION.SDK_INT>=30){
            String state=elapsed+" of "+duration+(episode?"":measured()?", audio waveform":", decorative wave");
            if(!state.contentEquals(String.valueOf(getStateDescription())))setStateDescription(state);
        }
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){
        super.onSizeChanged(w,h,ow,oh);
        rebuild();
    }
    private void rebuild(){
        float l=getPaddingLeft(),r=getWidth()-getPaddingRight(),mid=getHeight()/2f;
        if(r<=l || mid<=0 || episode && !measured())return;
        int count=Math.max(1,Math.round((r-l)/(3.45f*dp)));
        float pitch=(r-l)/count;
        bars=new float[4*count];
        for(int i=0;i<count;i++){
            float amp;
            if(peaks==null)amp=MOTIF[i%MOTIF.length]/44f;
            else{
                int from=i*peaks.length/count,end=Math.max(from+1,(i+1)*peaks.length/count);
                float max=0,sum=0;
                for(int j=from;j<end;j++){max=Math.max(max,peaks[j]);sum+=peaks[j];}
                float level=Math.min(1f,.45f*max+.55f*sum/(end-from));
                amp=level*level;
            }
            float x=l+(i+.5f)*pitch;
            float height=Math.max(.65f*dp,amp*(mid-6*dp));
            bars[4*i]=x; bars[4*i+1]=mid-height;
            bars[4*i+2]=x; bars[4*i+3]=mid+height;
        }
        tint=new LinearGradient(l,0,r,0,0xff1da99a,0xff89ffe9,Shader.TileMode.CLAMP);
    }
    @Override protected synchronized void onDraw(Canvas c){
        float l=getPaddingLeft(),r=getWidth()-getPaddingRight(),h=getHeight();
        if(r<=l)return;
        boolean focus=isPressed() || (isFocused() && !isInTouchMode());
        float ratio=(getProgress()+(isPressed()?0:fraction))/Math.max(1,getMax());
        float x=l+(r-l)*Math.min(1f,ratio);
        // A plain rail makes the whole episode easy to scrub, including
        // before audio is available. Keep real waveforms for local files.
        if(episode && !measured()){
            pen.setShader(null);
            pen.setStrokeWidth(5*dp);
            pen.setColor(0xff455365);
            c.drawLine(l,h/2,r,h/2,pen);
            if(isEnabled()){
                pen.setColor(MINT);
                if(x>l)c.drawLine(l,h/2,x,h/2,pen);
                handle(c,x,h/2,focus);
            }
            return;
        }
        if(bars.length==0)return;
        pen.setStrokeWidth(2.05f*dp);
        int s=c.save();
        c.clipRect(0,0,x-2.4f*dp,h);
        pen.setShader(tint);c.drawLines(bars,pen);
        c.restoreToCount(s);
        s=c.save();
        c.clipRect(x+2.4f*dp,0,getWidth(),h);
        pen.setShader(null);pen.setColor(0xff454f63);c.drawLines(bars,pen);
        c.restoreToCount(s);
        pen.setStrokeWidth((focus?3f:2f)*dp);
        pen.setColor(focus?GREEN:SOFT);
        c.drawLine(x,3*dp,x,h-3*dp,pen);
        if(episode)handle(c,x,h/2,focus);
        else if(focus)c.drawCircle(x,h/2,4*dp,pen);
    }
    private void handle(Canvas c,float x,float y,boolean focus){
        if(focus){
            pen.setColor(0x3242f5cf);
            c.drawCircle(x,y,15*dp,pen);
        }
        pen.setColor(MINT);
        c.drawCircle(x,y,(focus?10:8)*dp,pen);
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        // A vertical scroll cancels Android's seek gesture. Never commit its intermediate value.
        cancelled=event.getActionMasked()==MotionEvent.ACTION_CANCEL;
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN)fraction=0;
        try{return super.onTouchEvent(event);}
        finally{cancelled=false;}
    }
}
