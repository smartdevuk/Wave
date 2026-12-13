package uk.smartdev.wave;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.widget.SeekBar;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Explicit emulator-only smoke test. The fake receiver binds to the emulator's
 * own Wi-Fi interface. No discovery and no external speaker connections. */
public final class MovieSmoke extends Instrumentation {
    private static final String ID="RINCON_ABCDE01400";
    private volatile String source="";
    private volatile boolean stopped;
    private volatile int roomVolume=23;
    private boolean builtIn,landscape,online,search;
    private int timing=-1;
    private final ByteArrayOutputStream radio=new ByteArrayOutputStream();
    private final AtomicInteger bytes=new AtomicInteger();
    private Activity player;
    private VideoAudio audio;
    private String ip;
    private volatile Throwable error;
    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        builtIn=args!=null&&"true".equals(args.getString("builtIn"));
        landscape=args!=null&&"true".equals(args.getString("landscape"));
        online=args!=null&&"true".equals(args.getString("online"));
        search=args!=null&&"true".equals(args.getString("search"));
        if(args!=null&&args.containsKey("timing"))
            timing=WebVideoActivity.clamp(Integer.parseInt(args.getString("timing")));
        start();
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        Context context=getTargetContext();
        Uri document=null;
        try {
            if(!Build.FINGERPRINT.contains("emulator")&&!Build.MODEL.contains("sdk_gphone"))
                throw new IOException("Use the disposable Android Studio emulator.");
            ip=House.local(context);
            if(!"10.0.2.16".equals(ip))throw new IOException("Expected the emulator Wi-Fi interface.");
            if(timing>=0){
                runOnMainSync(()->House.get(context).busy="Timing test");
                player=startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                result.putString("stream",new TimedWebSmoke(this,player,timing).check());
                return;
            }
            try(ServerSocket receiver=new ServerSocket(1400,4,InetAddress.getByName(ip))){
                Thread fake=new Thread(()->{
                    try { while(!receiver.isClosed())try(Socket peer=receiver.accept()){serve(peer);} }
                    catch(Exception e){if(!receiver.isClosed())error=e;}
                });
                fake.setDaemon(true);fake.start();
                if(online){
                    runOnMainSync(()->{
                        House h=House.get(context);
                        h.rooms=Collections.singletonList(new Sonos.Room(ID,"Lab",ip,ID));h.selected=ID;
                        h.prefs.edit().putInt(WebVideoActivity.setting(ID),750).apply();
                    });
                    String requested=search?VideoLinks.address("Big Buck Bunny Blender Foundation"):
                            VideoLinks.WATCH+"aqz-KE-bpKQ";
                    player=startActivitySync(new Intent(context,WebVideoActivity.class).setData(Uri.parse(requested))
                            .putExtra("room",ID).putStringArrayListExtra("members",new ArrayList<>(Collections.singletonList(ID)))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    WebMovieSmoke check=new WebMovieSmoke(this,player);
                    String playback=check.exercise(search,landscape,()->!source.isEmpty(),()->roomVolume);
                    runOnMainSync(player::finish);
                    await(()->stopped,"stop web radio");
                    if(bytes.get()<64000)throw new AssertionError("No stream");
                    int peak=WebMovieSmoke.decodePeak(radio.toByteArray());
                    if(peak<70)throw new AssertionError("Silent MP3");
                    result.putString("stream","PASS online "+playback+" received="+bytes.get()+" bytes, decoded peak="+peak+", stopped");
                    return;
                }
                ContentValues info=new ContentValues();
                info.put(MediaStore.MediaColumns.DISPLAY_NAME,"SoYes-generated-test.mp4");
                info.put(MediaStore.MediaColumns.MIME_TYPE,"video/mp4");
                ContentResolver resolver=context.getContentResolver();
                document=resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,info);
                try(InputStream input=getContext().getAssets().open("sample.mp4");OutputStream output=resolver.openOutputStream(document)){
                    byte[] b=new byte[8192];
                    for(int n;(n=input.read(b))!=-1;)output.write(b,0,n);
                }
                runOnMainSync(()->{
                    House h=House.get(context);
                    h.rooms=Collections.singletonList(new Sonos.Room(ID,"Lab",ip,ID));h.selected=ID;
                    h.prefs.edit().putInt(VideoActivity.setting(ID),600).apply();
                });
                player=startActivitySync(new Intent(context,VideoActivity.class).setData(builtIn?VideoActivity.testClip(context):document).putExtra("room",ID)
                    .putStringArrayListExtra("members",new ArrayList<>(Collections.singletonList(ID)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                java.lang.reflect.Field field=VideoActivity.class.getDeclaredField("audio");
                field.setAccessible(true);
                await(()->{try{audio=(VideoAudio)field.get(player);return audio!=null&&audio.ready;}catch(Exception ignored){return false;}},"connect");
                if(landscape){
                    runOnMainSync(()->player.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
                    await(()->player.getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE,"rotate tablet");
                    Thread.sleep(500);
                }
                if(builtIn&&Math.abs(audio.duration-20000)>300)throw new AssertionError("Built-in clip missing");
                runOnMainSync(()->{
                    player.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.KEYCODE_VOLUME_UP));
                    player.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,android.view.KeyEvent.KEYCODE_VOLUME_UP));
                });
                await(()->roomVolume==25,"room volume");
                audio.cue.arm();
                await(()->audio.cue.start()>=0,"cue");
                Thread.sleep(250);
                audio.playing=true;
                long start=SystemClock.elapsedRealtime();
                await(()->point().ms>1100&&point().moving,"play");
                audio.playing=false;
                result.putLong("playTime",SystemClock.elapsedRealtime()-start);
                // A stalled decoder can briefly hold the picture. Wait for
                // the queued audio to drain before testing a deliberate pause.
                Thread.sleep(680);
                await(()->!point().moving,"pause");
                int paused=point().ms;
                Thread.sleep(400);
                if(point().ms!=paused)throw new AssertionError("Pause drift "+paused+" to "+point().ms);
                audio.jump(5200);
                await(()->Math.abs(point().ms-5200)<40,"seek");
                audio.playing=true;
                await(()->point().ms>6300&&point().moving,"resume");
                java.lang.reflect.Field picture=VideoActivity.class.getDeclaredField("screen");picture.setAccessible(true);
                VideoFrames screen=(VideoFrames)picture.get(player);
                int startFrames=screen.rendered();
                // Sample both cursors on the same thread at the same instant.
                // Include a sustained interval after the discontinuity.
                int[] errors=new int[20];
                for(int n=0;n<errors.length;n++) {
                    int i=n;
                    runOnMainSync(()->{
                        try{
                            int shown=screen.displayedMillis();
                            errors[i]=shown-point().ms;
                        } catch(Exception e){error=e;}
                    });
                    if(error!=null)throw new AssertionError(error);
                    Thread.sleep(110);
                }
                int frames=screen.rendered()-startFrames;
                result.putInt("renderedFrames",frames);
                result.putString("cursorDeltaMs",Arrays.toString(errors));
                if(frames<25)throw new AssertionError("Too few frames presented "+frames);
                for(int n=0;n<errors.length;n++)errors[n]=Math.abs(errors[n]);
                Arrays.sort(errors);
                int drift=errors[errors.length/2],worst=errors[errors.length-1];
                if(drift>80||worst>210)throw new AssertionError("Player drift median "+drift+", peak "+worst);
                // The new frame is visible before Sonos has drained its
                // old buffer. It must stay put until the new sound is due.
                long jumpAt=SystemClock.elapsedRealtime();
                audio.jump(1200);
                if(point().moving||point().ms!=1200)throw new AssertionError("Seek did not pin preview");
                await(()->Math.abs(screen.displayedMillis()-1200)<100,"seek back");
                long jumpTime=SystemClock.elapsedRealtime()-jumpAt;
                result.putLong("seekMillis",jumpTime);
                if(jumpTime>=600)throw new AssertionError("Slow seek "+jumpTime);
                while(SystemClock.elapsedRealtime()-jumpAt<500){
                    if(Math.abs(screen.displayedMillis()-1200)>100||point().moving)throw new AssertionError("Stale frame after seek");
                    Thread.sleep(20);
                }
                await(()->point().moving&&point().ms>1300&&Math.abs(screen.displayedMillis()-point().ms)<100,"seek resume");
                audio.playing=false;
                Thread.sleep(850);
                await(()->!point().moving,"paused frame");
                int held=screen.displayedMillis();
                Thread.sleep(310);
                if(held!=screen.displayedMillis()||Math.abs(held-point().ms)>65)
                    throw new AssertionError("Picture failed to hold at paused time "+held+" vs "+point().ms);
                java.lang.reflect.Field seek=VideoActivity.class.getDeclaredField("progress");seek.setAccessible(true);
                SeekBar bar=(SeekBar)seek.get(player);
                if(!bar.isShown()){
                    long tap=SystemClock.uptimeMillis();
                    touch(tap,MotionEvent.ACTION_DOWN,screen.getWidth()/2f,screen.getHeight()/4f);
                    touch(tap,MotionEvent.ACTION_UP,screen.getWidth()/2f,screen.getHeight()/4f);
                    await(bar::isShown,"tap to show controls");
                }
                long version=audio.timeline.version();
                long press=SystemClock.uptimeMillis();
                drag(bar,press,MotionEvent.ACTION_DOWN,.12f);
                drag(bar,press,MotionEvent.ACTION_MOVE,.63f);
                await(()->screen.displayedMillis()>6000,"keyframe preview");
                if(audio.timeline.version()!=version||point().ms>3500)throw new AssertionError("Preview moved soundtrack");
                drag(bar,press,MotionEvent.ACTION_CANCEL,.63f);
                await(()->Math.abs(screen.displayedMillis()-held)<65,"cancelled scrub");
                if(audio.timeline.version()!=version)throw new AssertionError("Cancelled drag moved soundtrack");
                press=SystemClock.uptimeMillis();
                drag(bar,press,MotionEvent.ACTION_DOWN,.15f);
                for(int i=1;i<=12;i++)drag(bar,press,MotionEvent.ACTION_MOVE,.15f+i*.05f);
                drag(bar,press,MotionEvent.ACTION_MOVE,.42f);
                int release=bar.getProgress();
                if(Math.abs(release-audio.duration*.42)>130)throw new AssertionError("Seek thumb at "+release);
                drag(bar,press,MotionEvent.ACTION_UP,.42f);
                await(()->Math.abs(screen.displayedMillis()-release)<60,"accurate release");
                if(audio.timeline.version()!=version+1)throw new AssertionError("Multiple seek commits");
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_F);
                await(()->immersive(),"full screen");
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_7);
                int seventh=(int)(audio.duration*.7);
                await(()->Math.abs(screen.displayedMillis()-seventh)<80,"seek in full screen");
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
                await(()->!immersive(),"return from full screen");
                if(player.isFinishing()||Math.abs(screen.displayedMillis()-seventh)>80)
                    throw new AssertionError("Lost video on fullscreen exit");
                runOnMainSync(player::finish);
                await(()->stopped,"stop");
                if(bytes.get()<64000)throw new AssertionError("No stream");
                android.content.res.Configuration screenSize=player.getResources().getConfiguration();
                result.putString("stream","PASS connection, volume, cue, play, pause, seek, preview, fullscreen, resume, video and stop. "+
                    screenSize.screenWidthDp+"x"+screenSize.screenHeightDp+"dp, "+(builtIn?"timing clip":"local MP4")+". Received "+bytes.get()+" bytes. Seek "+jumpTime+" ms. Median player cursor difference "+drift+" ms, peak "+worst+" ms.");
            }
        }catch(Throwable e){result.putString("failure",android.util.Log.getStackTraceString(e));}
        finally{
            if(player!=null&&!player.isFinishing())runOnMainSync(player::finish);
            if(document!=null)context.getContentResolver().delete(document,null,null);
            finish(result.containsKey("failure")?Activity.RESULT_CANCELED:Activity.RESULT_OK,result);
        }
    }
    private void drag(SeekBar bar,long start,int action,float fraction){
        int[] pos=new int[2];runOnMainSync(()->bar.getLocationInWindow(pos));
        float x=bar.getPaddingLeft()+fraction*(bar.getWidth()-bar.getPaddingLeft()-bar.getPaddingRight());
        touch(start,action,pos[0]+x,pos[1]+bar.getHeight()/2f);
    }
    private void touch(long start,int action,float x,float y){
        runOnMainSync(()->{
            MotionEvent e=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x,y,0);
            try{player.dispatchTouchEvent(e);}finally{e.recycle();}
        });
    }
    private boolean immersive(){
        try{
            java.lang.reflect.Field field=VideoActivity.class.getDeclaredField("immersive");
            field.setAccessible(true);return field.getBoolean(player);
        }catch(Exception e){throw new AssertionError(e);}
    }
    private SyncClock.Picture point(){return audio.timeline.at(SystemClock.elapsedRealtime(),600);}
    private void await(BooleanSupplier check,String task)throws Exception{
        for(int i=0;i<320;i++){
            if(error!=null)throw new AssertionError(error);
            if(audio!=null&&!audio.error.isEmpty())throw new IOException(audio.error+" @ "+task);
            if(check.getAsBoolean())return;
            Thread.sleep(50);
        }
        throw new IOException("Timeout on "+task+", bytes="+bytes.get());
    }
    private void serve(Socket peer)throws Exception{
        peer.setSoTimeout(3000);
        BufferedReader reader=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.UTF_8));
        int length=0;String line;
        while((line=reader.readLine())!=null&&!line.isEmpty())if(line.toLowerCase(Locale.US).startsWith("content-length:"))
            length=Integer.parseInt(line.split(":")[1].trim());
        if(length<=0||length>8192)throw new IOException("Unknown request");
        char[] buf=new char[length];
        for(int n=0;n<length;){int count=reader.read(buf,n,length-n);if(count<=0)throw new EOFException();n+=count;}
        String xml=new String(buf),action=xml.split("<u:")[1].split(" ")[0],fields="";
        switch(action){
            case "GetZoneGroupState":
                String group="<ZoneGroups><ZoneGroup Coordinator='"+ID+"'><ZoneGroupMember UUID='"+ID+"' ZoneName='Lab' Location='http://"+ip+":1400/xml/device_description.xml'/></ZoneGroup></ZoneGroups>";
                fields="<ZoneGroupState>"+group.replace("<","&lt;").replace(">","&gt;")+"</ZoneGroupState>";break;
            case "SetAVTransportURI":source=xml.split("<CurrentURI>")[1].split("<")[0];break;
            case "Play":new Thread(this::consume).start();break;
            case "SnapshotGroupVolume":break;
            case "SetRelativeGroupVolume":
                roomVolume+=Integer.parseInt(xml.split("<Adjustment>")[1].split("<")[0]);
                fields="<NewVolume>"+roomVolume+"</NewVolume>";break;
            case "GetMediaInfo":fields="<CurrentURI>"+source+"</CurrentURI>";break;
            case "Stop":stopped=true;break;
            default:throw new IOException("Unexpected speaker call: "+action);
        }
        String response="<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+fields+"</u:"+action+"Response></s:Body></s:Envelope>";
        OutputStream out=peer.getOutputStream();
        out.write(("HTTP/1.1 200 OK\r\nContent-Length: "+response.length()+"\r\nConnection: close\r\n\r\n"+response).getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }
    private void consume(){
        try{
            URL url=new URL(source.replace("x-rincon-mp3radio:","http:"));
            if(!url.getHost().equals(ip))throw new IOException("Expected the local test stream");
            if(online){
                // The online playback test retains no media files.
                try(InputStream in=url.openStream()){
                    byte[] block=new byte[4096];
                    for(int n;(n=in.read(block))>=0;){
                        if(radio.size()+n<1600000)radio.write(block,0,n);
                        bytes.addAndGet(n);
                    }
                }
                return;
            }
            try(InputStream in=url.openStream();OutputStream out=new FileOutputStream(new File(getTargetContext().getCacheDir(),"received.mp3"))){
                byte[] b=new byte[2048];
                for(int n;(n=in.read(b))>=0;){out.write(b,0,n);bytes.addAndGet(n);}
            }
        }catch(Exception e){if(bytes.get()<64000)error=e;}
    }
}
