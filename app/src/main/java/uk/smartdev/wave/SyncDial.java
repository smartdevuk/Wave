package uk.smartdev.wave;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import static uk.smartdev.wave.Instruments.*;

/** A small, non-interactive readout. Its only time source is the same
 * monotonic clock that drives the picture. No per-frame layout or timers. */
final class SyncDial extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader background=new LinearGradient(0,0,171,0,0xf5123539,0xf50a161f,Shader.TileMode.CLAMP);
    private final char[] digits={'0','.','0','0','0'};
    private final Typeface face;
    private final boolean motion;
    private long startsAt;
    private int delay;
    private String label="";
    SyncDial(Context context){
        super(context);
        face=SoYesArt.display(context);
        motion=ValueAnimator.areAnimatorsEnabled();
        paint.setFontFeatureSettings("tnum");
        paint.setStrokeCap(Paint.Cap.ROUND);
        setVisibility(INVISIBLE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    }
    void show(String phase,long due,int ms){
        String next=due>0?"Syncing with Sonos":phase;
        if(next==null||next.isEmpty()){hide();return;}
        if(getVisibility()==VISIBLE&&startsAt==due&&delay==ms&&next.equals(label))return;
        startsAt=due;delay=ms;
        if(!next.equals(label)){
            label=next;
            setContentDescription(label);
        }
        setVisibility(VISIBLE);
        invalidate();
    }
    void hide(){
        if(getVisibility()!=INVISIBLE)setVisibility(INVISIBLE);
        startsAt=0;
    }
    long remaining(){return Math.max(0,startsAt-SystemClock.elapsedRealtime());}

    @Override protected void onMeasure(int width,int height){
        setMeasuredDimension(resolveSize(px(getContext(),246),width),resolveSize(px(getContext(),88),height));
    }
    @Override protected void onDraw(Canvas c){
        boolean counting=startsAt>0;
        long now=SystemClock.elapsedRealtime();
        int left=(int)(startsAt-now);
        if(counting&&left<=0)return;
        float scale=Math.min(getWidth()/246f,getHeight()/88f);
        c.save();
        c.translate((getWidth()-246*scale)/2,(getHeight()-88*scale)/2);
        c.scale(scale,scale);
        final float pad=counting?1:11;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(background);
        c.drawRoundRect(1,pad,245,88-pad,23,23,paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        paint.setColor(0x42a1edef);
        c.drawRoundRect(1,pad,245,88-pad,23,23,paint);
        float x=counting?47:36,r=counting?26:18;
        paint.setStrokeWidth(counting?3.5f:2.6f);
        paint.setColor(0x2e66f5e5);
        c.drawCircle(x,44,r,paint);
        paint.setColor(MINT);
        float start=motion&&!counting?(now%1200)*.3f-90:-90;
        float sweep=counting?Math.min(360,360f*left/Math.max(1,delay)):90;
        c.drawArc(x-r,44-r,x+r,44+r,start,sweep,false,paint);
        for(int i=-2;i<=2;i++){
            float h=(i==0?13:Math.abs(i)==2?3:i<0?9:7)*r/28;
            c.drawLine(x+i*r*.22f,44-h,x+i*r*.22f,44+h,paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffb6fff1);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(counting?14:15);
        c.drawText(label,counting?90:67,counting?31:49,paint);
        if(counting){
            digits[0]=(char)('0'+left/1000);
            digits[2]=(char)('0'+left/100%10);
            digits[3]=(char)('0'+left/10%10);
            digits[4]=(char)('0'+left%10);
            paint.setColor(INK);paint.setTextSize(38);paint.setTypeface(face);
            c.drawText(digits,0,5,89,68,paint);
            float unit=95+paint.measureText(digits,0,5);
            paint.setTextSize(20);paint.setColor(MINT);
            c.drawText("s",unit,68,paint);
        }
        c.restore();
        if(motion||counting)postInvalidateDelayed(motion?24:160);
    }
}
