package uk.smartdev.wave;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import android.widget.SeekBar;
import java.util.Locale;

/** Small vector controls and the audio monitor. All positions here are device-independent. */
final class Instruments {
    static final int INK=0xfff3f6fa, SOFT=0xffdae3ef, SUB=0xffa5b1c1, FAINT=0xff91a0b4,
            MINT=0xff42f5cf, GREEN=0xff71fce0, DEEP=0xff03211d,
            DARK=0xff090c11, PANEL=0xff10161e, BORDER=0xff25303d,
            TILE=0xff1b242f, TILE_EDGE=0xff354351,
            SELECTED=0xff11332f, SELECTED_EDGE=0xff206255;
    static int px(Context c, float n) { return Math.round(n*c.getResources().getDisplayMetrics().density); }
    static class Icon extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        String symbol;
        int colour, dp;
        Icon(Context context,String type,int c,int size) {
            super(context);
            symbol=type; colour=c; dp=size;
            p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void set(String type,int c) {
            if (symbol.equals(type) && c==colour) return;
            symbol=type; colour=c; invalidate();
        }
        void lines(Canvas c,float... pts) {
            path.reset();
            path.moveTo(pts[0],pts[1]);
            for(int i=2;i<pts.length;i+=2) path.lineTo(pts[i],pts[i+1]);
            c.drawPath(path,p);
        }
        @Override protected void onDraw(Canvas c) {
            float dimension=px(getContext(),dp);
            c.translate((getWidth()-dimension)/2f,(getHeight()-dimension)/2f);
            c.scale(dimension/24f,dimension/24f);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(colour); p.setStrokeWidth(1.75f);
            switch(symbol) {
                case "bolt":
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    lines(c,13,2,3,14,11,14,10,22,21,9,13,9,13,2);break;
                case "queue":
                    lines(c,3,5,21,5); lines(c,3,12,13,12); lines(c,3,19,10,19);
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    lines(c,17,11,22,15,17,19,17,11);break;
                case "timer":
                    c.drawCircle(12,13.3f,8.2f,p); lines(c,9.6f,2,14.4f,2);
                    lines(c,12,8.5f,12,13.2f,15.4f,15.1f); lines(c,18.3f,7.5f,20,5.6f);break;
                case "preset":
                    path.reset();path.moveTo(5,21);path.lineTo(5,5);path.quadTo(5,3,7,3);
                    path.lineTo(17,3);path.quadTo(19,3,19,5);path.lineTo(19,21);
                    path.lineTo(12,16);path.close();c.drawPath(path,p);break;
                case "muted":
                    lines(c,2,9,6,9,11,5,11,19,6,15,2,15,2,9);
                    lines(c,16,10,21,15);lines(c,16,15,21,10);break;
                case "wave":
                    p.setStrokeWidth(2.2f);
                    for(int i=0;i<5;i++){
                        float amp=i==2?9:i%2==1?5:2;
                        lines(c,3+i*4.5f,12-amp,3+i*4.5f,12+amp);
                    }break;
                case "fullscreen":
                    lines(c,4,9,4,4,9,4);lines(c,15,4,20,4,20,9);
                    lines(c,4,15,4,20,9,20);lines(c,15,20,20,20,20,15);break;
                case "exitfull":
                    lines(c,4,9,9,9,9,4);lines(c,15,4,15,9,20,9);
                    lines(c,4,15,9,15,9,20);lines(c,15,20,15,15,20,15);break;
                case "close":
                    lines(c,5,5,19,19);lines(c,5,19,19,5);break;
                case "video":
                    c.drawRoundRect(2,4,22,20,3,3,p);
                    p.setStyle(Paint.Style.FILL);
                    path.reset();path.moveTo(10,8);path.lineTo(16,12);path.lineTo(10,16);path.close();
                    c.drawPath(path,p);break;
                case "music":
                    lines(c,8,17.5f,8,5,20,2.8f,20,15);
                    lines(c,8,8.7f,20,6.5f);
                    c.drawOval(1.8f,15.4f,8,20.8f,p);
                    c.drawOval(13.8f,13,20,18.3f,p); break;
                case "podcast":
                    c.drawArc(2.5f,1.5f,21.5f,20.5f,126,288,false,p);
                    c.drawArc(6.5f,5.5f,17.5f,16.5f,139,262,false,p);
                    p.setStyle(Paint.Style.FILL);c.drawCircle(12,11,2,p);
                    c.drawRoundRect(10.2f,14.5f,13.8f,22,2,2,p); break;
                case "signal1":case "signal2":case "signal3":
                    p.setStrokeWidth(4);
                    for(int i=0;i<3;i++){
                        p.setAlpha(i<symbol.charAt(6)-'0'?255:65);
                        lines(c,4+i*7.5f,19,4+i*7.5f,15-i*6);
                    }p.setAlpha(255); break;
                case "refresh":
                    c.drawArc(3.5f,3.5f,20.5f,20.5f,10,317,false,p);
                    lines(c,20.5f,3,20.5f,8,15.5f,8); break;
                case "settings":
                    lines(c,3,7,7,7); lines(c,12,7,21,7); c.drawCircle(9.5f,7,2.5f,p);
                    lines(c,3,17,12,17); lines(c,17,17,21,17); c.drawCircle(14.5f,17,2.5f,p); break;
                case "right": lines(c,9,5,16,12,9,19); break;
                case "chevron": lines(c,6.6f,9,12,14.4f,17.4f,9); break;
                case "cast":
                    path.reset(); path.moveTo(2,8); path.lineTo(2,5); path.quadTo(2,3.5f,4,3.5f);
                    path.lineTo(20,3.5f); path.quadTo(22,3.5f,22,5); path.lineTo(22,18.5f);
                    path.quadTo(22,20,20,20); path.lineTo(14,20); c.drawPath(path,p);
                    c.drawArc(-7,11,11,29,-90,90,false,p); c.drawArc(-3,15,7,25,-90,90,false,p);
                    p.setStyle(Paint.Style.FILL); c.drawCircle(2.5f,19.5f,1.4f,p); break;
                case "play":
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                    lines(c,6.8f,4.5f,19,12,6.8f,19.5f,6.8f,4.5f); break;
                case "pause":
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5,4,10,20,1.5f,1.5f,p);
                    c.drawRoundRect(14,4,19,20,1.5f,1.5f,p); break;
                case "stop":
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(4.5f,4.5f,19.5f,19.5f,3,3,p); break;
                case "volume":
                    lines(c,2,9,6,9,11,5,11,19,6,15,2,15,2,9);
                    c.drawArc(5,6,17,18,-44,88,false,p);
                    c.drawArc(1,2,21,22,-44,88,false,p); break;
                case "group":
                    c.drawRoundRect(3,4,10,20,2,2,p); c.drawRoundRect(14,4,21,20,2,2,p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(6.5f,15,1.5f,p); c.drawCircle(17.5f,15,1.5f,p); break;
                case "speaker":
                    c.drawRoundRect(5,2,19,22,3,3,p); c.drawCircle(12,14.5f,3.5f,p);
                    p.setStyle(Paint.Style.FILL); c.drawCircle(12,6.6f,1.25f,p); break;
                case "tick":
                    p.setStrokeWidth(2.6f); lines(c,5,12,10,17,19,7); break;
                case "plus": lines(c,5,12,19,12); lines(c,12,5,12,19); break;
                case "search":
                    c.drawCircle(10.5f,10.5f,7,p); lines(c,16,16,21,21); break;
                case "dot":
                    p.setStyle(Paint.Style.FILL); c.drawCircle(12,12,10,p); break;
                case "radio":
                    p.setStrokeWidth(1.4f); c.drawRoundRect(8,5,16,19,2,2,p); c.drawCircle(12,14.5f,1.7f,p);
                    lines(c,11.8f,8.8f,12.2f,8.8f);
                    c.drawArc(0.5f,0.5f,23.5f,23.5f,-23,46,false,p); c.drawArc(0.5f,0.5f,23.5f,23.5f,157,46,false,p);
                    c.drawArc(4,4,20,20,-23,46,false,p); c.drawArc(4,4,20,20,157,46,false,p); break;
            }
        }
    }
    static final class Level extends SeekBar {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float d;
        final boolean master;
        boolean linked=true;
        private boolean cancelled;
        boolean cancelled() { return cancelled; }
        // Only observe cancellation while Android's SeekBar dispatches the
        // listener callbacks. Touch, keyboard and accessibility stay native.
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            cancelled=event.getActionMasked()==MotionEvent.ACTION_CANCEL;
            try { return super.dispatchTouchEvent(event); }
            finally { cancelled=false; }
        }
        Level(Context c, boolean master) {
            super(c);
            this.master=master;
            d=c.getResources().getDisplayMetrics().density;
            setMax(100); setThumb(null); setBackground(null);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            setPadding(px(c,10),0,px(c,10),0);
            setKeyProgressIncrement(1);
        }
        @Override protected synchronized void onDraw(Canvas c) {
            float left=getPaddingLeft(), right=getWidth()-getPaddingRight(), y=getHeight()/2f;
            float x=left+(right-left)*(getProgress()-getMin())/Math.max(1f,getMax()-getMin());
            p.setColor(master?0xff34545a:0xff293540); p.setStrokeWidth(d*(master?5f:4));
            p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(left,y,right,y,p);
            if (!isEnabled()) return;
            p.setColor(linked?MINT:SUB);
            if (x>left) c.drawLine(left,y,x,y,p);
            if (isPressed() || isFocused() && !isInTouchMode()) {
                p.setColor(0x3242f5cf); c.drawCircle(x,y,15*d,p);
            }
            p.setColor(linked?MINT:SOFT); c.drawCircle(x,y,(master?7:6)*d,p);
        }
    }

    static final class Monitor extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final float[] samples=new float[84], bands=new float[Spectrum.BANDS];
        boolean spectrum;
        final float d;
        Shader gradient;
        Monitor(Context c) {
            super(c);
            d=c.getResources().getDisplayMetrics().density;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            if (w>0) gradient=new LinearGradient(0,0,w,0,
                    new int[]{0xff39a9dc,0xff42f5cf,0xff48d7ee,0xff89ffe9},
                    new float[]{0,.42f,.69f,1},Shader.TileMode.CLAMP);
        }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(), h=getHeight(), cy=h*.5f;
            p.setStyle(Paint.Style.STROKE); p.setShader(null);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(Math.max(1f,d*.45f)); p.setColor(0x426e95bb);
            for (int row=0;row<5;row++) {
                float y=h*(.04f+.23f*row);
                for(float x=0;x<w;x+=3.4f*d) c.drawLine(x,y,x+d,y,p);
            }
            for(int col=1;col<8;col++) {
                float x=w*col/8f;
                for(float y=h*.04f;y<h*.97f;y+=3.4f*d) c.drawLine(x,y,x,y+d,p);
            }
            p.setShader(gradient); p.setStrokeCap(Paint.Cap.ROUND);
            StreamService.Session s=StreamService.active;
            if (s==null) {
                // Static contour illustration. Only the live mode draws measured samples.
                for(int j=0;j<13;j++) {
                    path.reset();
                    for (int i=0;i<=225;i++) {
                        double t=i/225.0;
                        double envelope=Math.sin(Math.PI*t);
                        double wave=.68*Math.sin(18*t-1+j*.155)+.32*Math.sin(30*t+j*.39);
                        float y=cy+(float)(wave*envelope*(.31+.010*j)*h);
                        if(i==0) path.moveTo(0,y); else path.lineTo((float)(w*t),y);
                    }
                    p.setAlpha(j==0||j==12?212:90); p.setStrokeWidth((j==0||j==12?1.28f:.72f)*d);
                    c.drawPath(path,p);
                }
            } else if (spectrum) {
                synchronized (s) {System.arraycopy(s.fft.levels,0,bands,0,bands.length);}
                float step=w/bands.length,base=h*.94f;
                p.setStrokeWidth(step*.58f);
                for(int i=0;i<bands.length;i++){
                    float x=(i+.5f)*step;
                    p.setAlpha(bands[i]<.01f?105:255);
                    c.drawLine(x,base,x,base-Math.max(.5f*d,bands[i]*h*.87f),p);
                }
            } else {
                s.copy(samples);
                float step=w/samples.length;
                p.setStrokeWidth(step*.58f);
                for (int i=0;i<samples.length;i++) {
                    float x=(i+.5f)*step, amp=Math.max(.45f*d,samples[i]*h*.455f);
                    p.setAlpha(samples[i]<.01?120:255);
                    c.drawLine(x,cy-amp,x,cy+amp,p);
                }
            }
            p.setShader(null); p.setAlpha(255);
        }
    }
    static String timer(long ms) {
        long seconds=ms/1000;
        return String.format(Locale.UK,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }
}
