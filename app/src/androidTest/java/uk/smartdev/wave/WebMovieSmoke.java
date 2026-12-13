package uk.smartdev.wave;

import android.app.Activity;
import android.app.Instrumentation;
import android.media.*;
import android.os.SystemClock;
import android.view.*;
import android.webkit.WebView;
import android.widget.TextView;

import java.io.IOException;
import java.nio.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/** Optional live, signed-out playback check, invoked only by MovieSmoke
 * against the emulator receiver. Never persists audio, pictures or web data. */
final class WebMovieSmoke {
    private final Instrumentation test;
    private final Activity player;
    private final WebView page;
    WebMovieSmoke(Instrumentation test,Activity player){
        this.test=test;this.player=player;
        page=(WebView)get("web");
    }
    private Object get(String name){
        try{
            java.lang.reflect.Field f=WebVideoActivity.class.getDeclaredField(name);f.setAccessible(true);return f.get(player);
        }catch(Exception ex){throw new AssertionError(ex);}
    }
    private String js(String code)throws Exception{
        ArrayBlockingQueue<String> result=new ArrayBlockingQueue<>(1);
        test.runOnMainSync(()->page.evaluateJavascript(code,result::offer));
        String value=result.poll(4,TimeUnit.SECONDS);
        if(value==null)throw new IOException("Browser timeout");
        return value;
    }
    private void click(String name){
        test.runOnMainSync(()->{
            View button=(View)get(name);
            if(!button.isShown()||!button.isEnabled())throw new AssertionError(name+" unavailable");
            button.performClick();
        });
    }
    private String info()throws Exception{
        WebPcm pcm=(WebPcm)get("input");
        return "page "+js("(()=>{let v=document.querySelector('video');return [location.origin,location.pathname,v?.readyState,v?.currentTime,v?.paused,v?.muted,v?.videoWidth,v?.parentElement?.querySelector('canvas')?.width,document.visibilityState]})()")+
                " port="+get("hasPort")+" phase="+get("phase")+" view="+get("selected")+" error="+get("problem")+
                " attached="+get("connected")+" delay="+get("frameDelay")+" blocks="+(pcm==null?0:pcm.audibleBlocks());
    }
    private void waitFor(String stage,BooleanSupplier ok)throws Exception{
        for(int i=0;i<160;i++){
            if(ok.getAsBoolean())return;
            if(!"".equals(get("problem")))break;
            Thread.sleep(125);
        }
        throw new AssertionError(stage+" failed. "+info());
    }
    private void touchElement(String selector,double fx,double fy)throws Exception{
        String position=js("(()=>{const b="+selector+";if(!b)return null;let r=b.getBoundingClientRect();return [(r.x+r.width*"+fx+")/innerWidth,(r.y+r.height*"+fy+")/innerHeight]})()");
        if(position.equals("null"))throw new AssertionError("No clickable control "+info());
        org.json.JSONArray coords=new org.json.JSONArray(position);
        float x=(float)coords.getDouble(0),y=(float)coords.getDouble(1);
        if(x<=0||x>=1||y<=0||y>=1)throw new AssertionError("Outside viewport "+position);
        long at=SystemClock.uptimeMillis();
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            test.runOnMainSync(()->{
                MotionEvent e=MotionEvent.obtain(at,SystemClock.uptimeMillis(),action,x*page.getWidth(),y*page.getHeight(),0);
                e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                page.dispatchTouchEvent(e);e.recycle();
            });
            Thread.sleep(62);
        }
    }
    private void screenTest()throws Exception{
        String button="Array.from(document.querySelectorAll('button[aria-label], [role=button]')).find(x=>/full.?screen/i.test(x.getAttribute('aria-label')||'')&&x.offsetWidth>0)";
        touchElement("document.querySelector('video')",.34,.42);
        Thread.sleep(640);
        if(js("!!("+button+")").equals("false")){
            throw new AssertionError("No full screen control: "+js("Array.from(document.querySelectorAll('button[aria-label]')).filter(e=>e.offsetWidth).slice(0,14).map(e=>e.getAttribute('aria-label').slice(0,34))"));
        }
        String before=js("(()=>{let b="+button+",r=b.getBoundingClientRect();return [b.getAttribute('aria-label'),document.fullscreenEnabled,innerWidth,innerHeight,devicePixelRatio,r.x,r.y,r.width,r.height,document.elementFromPoint(r.x+r.width/2,r.y+r.height/2)?.outerHTML.slice(0,70)]})()");
        touchElement(button,.5,.5);
        Thread.sleep(1900);
        if(get("full")==null)throw new AssertionError("Fullscreen failed "+before+" after "+js("[document.fullscreenElement?.tagName,innerWidth,innerHeight,document.querySelector('video')?.getBoundingClientRect().toJSON(),("+button+")?.getAttribute('aria-label')]")+" "+info());
        if(!"true".equals(js("(()=>{let c=document.querySelector('video')?.parentElement?.querySelector('canvas');return !!c&&!!document.fullscreenElement&&document.fullscreenElement.contains(c)&&c.getBoundingClientRect().width>innerWidth*.55})()")))
            throw new AssertionError("Fullscreen did not retain delayed image "+info());
        test.runOnMainSync(player::onBackPressed);
        waitFor("exit fullscreen",()->get("full")==null);
    }
    String exercise(boolean search,boolean landscape,BooleanSupplier changed,IntSupplier volume)throws Exception{
        waitFor("channel",()->(boolean)get("hasPort"));
        if(search){
            boolean found=false;
            for(int i=0;i<80;i++){
                if(js("!!document.querySelector('a[href*=\"watch?v=aqz-KE-bpKQ\"]')").equals("true")){found=true;break;}
                Thread.sleep(200);
            }
            if(!found||changed.getAsBoolean())throw new AssertionError("Expected film in YouTube results with no room changes. "+info());
            js("document.querySelector('a[href*=\"watch?v=aqz-KE-bpKQ\"]').click()");
        }
        waitFor("video selection",()->(boolean)get("selected"));
        Thread.sleep(1100);
        if(changed.getAsBoolean())throw new AssertionError("Changed the room without consent");
        click("action");
        waitFor("speaker",()->(boolean)get("connected"));
        if(landscape){
            test.runOnMainSync(()->player.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            Thread.sleep(900);
        }
        waitFor("frames and sound",()->get("input")!=null&&((WebPcm)get("input")).audibleBlocks()>35&&(int)get("frameDelay")>0);
        String first=info();
        StringBuilder readings=new StringBuilder();
        for(int i=0;i<3;i++){
            Thread.sleep(1030);
            readings.append(get("frameDelay")).append("/");
            if(get("input")==null)throw new AssertionError("Lost stream "+info());
            readings.append(((WebPcm)get("input")).audibleBlocks()).append(" ");
        }
        first+=" samples "+readings;
        int delay=(int)get("frameDelay");
        if(delay<600||delay>1100)throw new AssertionError("Unexpected presentation time "+first);
        test.runOnMainSync(()->{
            player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_VOLUME_UP));
            player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_VOLUME_UP));
        });
        waitFor("volume",()->volume.getAsInt()==25);
        click("play");waitFor("pause",()->"paused".equals(get("phase")));
        Thread.sleep(500);
        click("play");waitFor("play",()->"playing".equals(get("phase")));
        Thread.sleep(1500);
        if(!"true".equals(js("(()=>{const v=document.querySelector('video');const c=v.parentElement.querySelector('canvas');return !v.paused&&!!c&&c.width>100&&c.offsetWidth>100&&v.currentTime>1})()")))
            throw new AssertionError("No advancing picture "+info());
        js("document.querySelector('video').currentTime+=15");
        Thread.sleep(1800);
        if(!"true".equals(js("document.querySelector('video').currentTime>15")))
            throw new AssertionError("Seek failed "+info());
        screenTest();
        return "seek and fullscreen. "+first+"; "+info();
    }
    static int decodePeak(byte[] data)throws Exception{
        MediaDataSource input=new MediaDataSource(){
            public long getSize(){return data.length;}
            public int readAt(long offset,byte[] buffer,int at,int length){
                if(offset>=data.length)return -1;
                int n=(int)Math.min(length,data.length-offset);
                System.arraycopy(data,(int)offset,buffer,at,n);
                return n;
            }
            public void close(){}
        };
        MediaExtractor extractor=new MediaExtractor();
        MediaCodec codec=null;
        try{
            extractor.setDataSource(input);
            extractor.selectTrack(0);
            MediaFormat f=extractor.getTrackFormat(0);
            if(!"audio/mpeg".equals(f.getString(MediaFormat.KEY_MIME)))throw new AssertionError("Expected MP3");
            codec=MediaCodec.createDecoderByType("audio/mpeg");codec.configure(f,null,null,0);codec.start();
            int peak=0;
            boolean done=false;
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long deadline=SystemClock.elapsedRealtime()+9000;
            while(SystemClock.elapsedRealtime()<deadline){
                if(!done){
                    int i=codec.dequeueInputBuffer(2000);
                    if(i>=0){
                        ByteBuffer b=codec.getInputBuffer(i);b.clear();
                        int count=extractor.readSampleData(b,0);
                        if(count<0){codec.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);done=true;}
                        else{codec.queueInputBuffer(i,0,count,extractor.getSampleTime(),0);extractor.advance();}
                    }
                }
                int i=codec.dequeueOutputBuffer(info,2000);
                if(i<0)continue;
                if(info.size>0){
                    ByteBuffer buf=codec.getOutputBuffer(i);
                    buf.position(info.offset);buf.limit(info.offset+info.size);
                    ShortBuffer s=buf.order(ByteOrder.nativeOrder()).asShortBuffer();
                    while(s.hasRemaining())peak=Math.max(peak,Math.abs((int)s.get()));
                }
                codec.releaseOutputBuffer(i,false);
                if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
            }
            return peak;
        }finally{
            extractor.release();
            if(codec!=null)codec.release();
        }
    }
}
