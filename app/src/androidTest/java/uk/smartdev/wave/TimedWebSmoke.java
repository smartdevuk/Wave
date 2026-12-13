package uk.smartdev.wave;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Base64;
import android.webkit.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Offline control experiment. A generated 30 fps movie has a white picture
 * and a tone at the exact same timestamps. Exercise the actual WebView script,
 * message channels and input queue against an isolated, reserved test origin.
 * No Internet, no hardware speaker and no change to the app's allowlist. */
final class TimedWebSmoke {
    private final Instrumentation test;
    private final Activity activity;
    private static final String ORIGIN="https://soyes.test";
    private final List<Long> bright=new CopyOnWriteArrayList<>(),tones=new CopyOnWriteArrayList<>();
    private final AtomicLong packets=new AtomicLong();
    private volatile boolean running;
    private volatile String status="";
    private WebMessagePort port,readings;
    private WebView page;
    private final int delay;
    private final WebPcm audio;
    TimedWebSmoke(Instrumentation test,Activity player,int ms){
        this.test=test;activity=player;delay=ms;
        audio=new WebPcm(stamp->{
            long time=System.currentTimeMillis();
            activity.runOnUiThread(()->{if(running)send("sent:"+stamp+":"+time);});
        });
    }
    private static byte[] load(InputStream stream)throws IOException{
        try(InputStream in=stream;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] block=new byte[8192];
            for(int n;(n=in.read(block))>=0;)out.write(block,0,n);
            return out.toByteArray();
        }
    }
    private void send(String s){port.postMessage(new WebMessage(s));}
    private WebMessagePort transfer(String name,WebMessagePort.WebMessageCallback callback){
        WebMessagePort[] pair=page.createWebMessageChannel();
        pair[0].setWebMessageCallback(callback);
        page.postWebMessage(new WebMessage(name,new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
        return pair[0];
    }
    private void bind(String script){
        String observer="window.addEventListener('message',function read(e){if(e.data!=='test-pixels')return;"+
                "window.removeEventListener('message',read);let p=e.ports[0],light=false;"+
                "function check(){let c=document.querySelector('canvas');if(c&&c.width){"+
                "let on=c.getContext('2d').getImageData(8,8,1,1).data[0]>160;"+
                "if(on&&!light)p.postMessage('flash');light=on}requestAnimationFrame(check)}check()});";
        page.evaluateJavascript(observer+script+"('test-output')",ok->{
            readings=transfer("test-pixels",new WebMessagePort.WebMessageCallback(){
                public void onMessage(WebMessagePort p,WebMessage m){
                    if("flash".equals(m.getData()))bright.add(SystemClock.elapsedRealtime());
                }
            });
            port=transfer("test-output",new WebMessagePort.WebMessageCallback(){
                public void onMessage(WebMessagePort p,WebMessage m){
                    if(p!=port)return;
                    String msg=m.getData();
                    if(msg==null)return;
                    if(msg.startsWith("A")){
                        if(audio.offer(msg))packets.incrementAndGet();
                        send("ok");return;
                    }
                    if(msg.startsWith("frame:"))return;
                    status=msg;
                    switch(msg){
                        case "selected":send("delay:"+delay);send("prepare");break;
                        case "prepared":running=true;send("start");break;
                    }
                }
            });
        });
    }
    String check()throws Exception{
        String script=new String(load(activity.getAssets().open("room-video.js")),StandardCharsets.UTF_8);
        byte[] media=load(test.getContext().getAssets().open("flashes.mp4"));
        String html="<!doctype html><meta name=viewport content='width=device-width'><style>"+
                "body{background:#10161e;margin:0}div{position:relative;width:100%;aspect-ratio:16/9}"+
                "video{position:absolute;inset:0;width:100%;height:100%}</style>"+
                "<div><video playsinline preload=auto src='data:video/mp4;base64,"+
                Base64.encodeToString(media,Base64.NO_WRAP)+"'></video></div>";
        test.runOnMainSync(()->{
            page=new WebView(activity);
            page.getSettings().setJavaScriptEnabled(true);
            page.getSettings().setMediaPlaybackRequiresUserGesture(false);
            page.getSettings().setBlockNetworkLoads(true);
            page.setWebViewClient(new WebViewClient(){
                public void onPageFinished(WebView v,String url){if(port==null)bind(script);}
            });
            activity.setContentView(page);
            page.loadDataWithBaseURL(ORIGIN+"/watch?v=timingcheck",html,"text/html","utf-8",null);
        });
        try{
            long end=SystemClock.elapsedRealtime()+26000,next=System.nanoTime();
            short[] pcm=new short[WebPcm.SAMPLES];
            boolean on=false;
            while(bright.size()<7&&SystemClock.elapsedRealtime()<end){
                long remaining=next-System.nanoTime();
                if(remaining>0)Thread.sleep(remaining/1000000,(int)(remaining%1000000));
                next+=1000000000L*SyncClock.FRAME/SyncClock.RATE;
                if(next<System.nanoTime()-120000000L)next=System.nanoTime();
                if(!running)continue;
                long stamp=audio.read(pcm);
                audio.sent(stamp);
                int peak=0;
                for(short sample:pcm)peak=Math.max(peak,Math.abs((int)sample));
                boolean tone=peak>1600;
                long now=SystemClock.elapsedRealtime();
                if(tone&&!on&&(tones.isEmpty()||now-tones.get(tones.size()-1)>500))tones.add(now);
                on=tone;
            }
        }finally{
            running=false;
            test.runOnMainSync(()->{
                if(port!=null){send("close");port.close();port=null;}
                if(readings!=null)readings.close();
                page.destroy();
            });
            audio.close();
        }
        if(tones.size()<6||bright.size()<6)throw new AssertionError(status+" flashes="+bright+" tones="+tones+" packets="+packets.get());
        ArrayList<Long> errors=new ArrayList<>();
        for(int i=0;i<Math.min(bright.size(),tones.size());i++)errors.add(bright.get(i)-tones.get(i)-delay);
        String detail="Requested "+delay+" ms. Visible flash minus audio submission minus target in ms "+errors+" packets="+packets.get();
        Collections.sort(errors);
        if(Math.abs(errors.get(errors.size()/2))>65||errors.get(0)<-120||errors.get(errors.size()-1)>120)
            throw new AssertionError(detail);
        return "PASS timing "+detail;
    }
}
