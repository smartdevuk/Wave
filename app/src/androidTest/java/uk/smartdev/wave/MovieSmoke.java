package uk.smartdev.wave;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.media.*;
import java.nio.*;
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
    private boolean builtIn,landscape,online,search,showcase;
    private int delay=600;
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
        showcase=args!=null&&"true".equals(args.getString("showcase"));
        search=args!=null&&"true".equals(args.getString("search"));
        if(args!=null&&args.containsKey("delay"))
            delay=Math.min(online?YouTube.MAX_DELAY:SyncClock.MAX_DELAY,Math.max(0,Integer.parseInt(args.getString("delay"))));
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
                        h.busy="Video test";h.problem="";
                        h.prefs.edit().putInt(YouTube.setting(ID),delay).apply();
                    });
                    if(showcase){
                        exerciseSearch(context);
                        result.putString("stream","PASS search results, timestamp, clear and no speaker change");
                        return;
                    }
                    if(search)player=selectSearchResult(context);
                    else player=startActivitySync(new Intent(context,VideoActivity.class)
                            .putExtra("youtube",VideoLinks.WATCH+"aqz-KE-bpKQ?t=31")
                            .putExtra("room",ID).putStringArrayListExtra("members",new ArrayList<>(Collections.singletonList(ID)))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    String playback=exerciseMovie();
                    runOnMainSync(player::finish);
                    await(()->stopped,"stop online movie");
                    if(bytes.get()<64000)throw new AssertionError("No stream");
                    int peak=decodePeak(radio.toByteArray());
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
                    h.prefs.edit().putInt(VideoActivity.setting(ID),delay).apply();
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
                if(delay>=3000){
                    sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_K);
                    String timing=exerciseCountdown();
                    runOnMainSync(player::finish);
                    await(()->stopped,"end countdown session");
                    result.putString("stream","PASS local "+timing);
                    return;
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
                // Start away from the current thumb. Android preserves
                // the grab offset for a finger placed on the thumb, so
                // the same finger position can otherwise mean two times.
                drag(bar,press,MotionEvent.ACTION_DOWN,.85f);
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
    private android.view.View find(android.view.View v,String name){
        if(v.getContentDescription()!=null&&v.getContentDescription().toString().startsWith(name))return v;
        if(v instanceof android.view.ViewGroup){
            android.view.ViewGroup container=(android.view.ViewGroup)v;
            for(int i=0;i<container.getChildCount();i++){
                android.view.View match=find(container.getChildAt(i),name);
                if(match!=null)return match;
            }
        }
        return null;
    }
    private void snapshot(String name)throws Exception{
        Thread.sleep(440);
        android.graphics.Bitmap picture=getUiAutomation().takeScreenshot();
        try(FileOutputStream f=getTargetContext().openFileOutput(name+".png",Context.MODE_PRIVATE)){
            if(picture==null||!picture.compress(android.graphics.Bitmap.CompressFormat.PNG,100,f))throw new IOException("No emulator screenshot");
        }finally{if(picture!=null)picture.recycle();}
    }
    private void exerciseSearch(Context context)throws Exception{
        player=startActivitySync(new Intent(context,MainActivity.class).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT,"https://youtu.be/aqz-KE-bpKQ?t=31&si=none").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        android.view.View root=player.getWindow().getDecorView();
        android.widget.EditText q=(android.widget.EditText)find(root,"Search or paste a YouTube link");
        if(q==null||!"https://youtu.be/aqz-KE-bpKQ?t=31".contentEquals(q.getText()))throw new AssertionError("Shared link");
        runOnMainSync(()->find(root,"Clear").performClick());
        snapshot("video-tab");
        runOnMainSync(()->{
            q.setText("Big Buck Bunny Blender");
            find(root,"Search YouTube").performClick();
        });
        await(()->find(root,"Watch Big Buck Bunny")!=null,"native search");
        Thread.sleep(1250);
        snapshot("video-grid");
        if(!source.isEmpty())throw new AssertionError("Browsing started the room");
        runOnMainSync(()->find(root,"Clear").performClick());
        if(!q.getText().toString().isEmpty()||find(root,"Watch Big Buck Bunny")!=null)throw new AssertionError("Clear");
        runOnMainSync(player::finish);
    }
    private Activity selectSearchResult(Context context)throws Exception{
        Activity main=startActivitySync(new Intent(context,MainActivity.class).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT,"https://youtu.be/aqz-KE-bpKQ").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ActivityMonitor monitor=addMonitor(VideoActivity.class.getName(),null,false);
        try {
            android.view.View root=main.getWindow().getDecorView();
            runOnMainSync(()->{
                ((android.widget.EditText)find(root,"Search or paste a YouTube link")).setText("Big Buck Bunny Blender");
                find(root,"Search YouTube").performClick();
            });
            String label="Watch Big Buck Bunny 60fps 4K - Official Blender Foundation";
            await(()->find(root,label)!=null,"search for public clip");
            if(!source.isEmpty())throw new AssertionError("Search changed the speaker");
            runOnMainSync(()->find(root,label).performClick());
            Activity video=monitor.waitForActivityWithTimeout(6000);
            if(video==null||!video.getIntent().getStringExtra("youtube").endsWith("aqz-KE-bpKQ"))
                throw new AssertionError("Expected in-app video from the selected result");
            return video;
        }finally{removeMonitor(monitor);runOnMainSync(main::finish);}
    }
    private Object field(String key){
        try{
            java.lang.reflect.Field value=VideoActivity.class.getDeclaredField(key);
            value.setAccessible(true);return value.get(player);
        }catch(Exception e){throw new AssertionError(e);}
    }
    private String exerciseMovie()throws Exception{
        await(()->field("startOnline")!=null&&((android.view.View)field("startOnline")).isEnabled(),"load first online frame");
        if(!source.isEmpty()||field("audio")!=null)throw new AssertionError("Room changed before confirmation");
        if(landscape){
            runOnMainSync(()->player.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            await(()->player.getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE,"rotate");
            Thread.sleep(600);
        }
        runOnMainSync(()->((android.view.View)field("startOnline")).performClick());
        await(()->{audio=(VideoAudio)field("audio");return audio!=null&&audio.ready;},"connect online");
        if(delay>=3000)return ((YouTube.Movie)field("movie")).quality+" "+exerciseCountdown();
        VideoFrames frames=(VideoFrames)field("screen");
        await(()->audio.playing&&point().moving&&point().ms>=(search?1200:32200),"play from link or search");
        await(()->Math.abs(frames.displayedMillis()-point().ms)<140,"video near audio clock");
        int before=frames.rendered();
        Thread.sleep(1800);
        int count=frames.rendered()-before;
        if(count<10)throw new AssertionError("Insufficient picture frames "+count);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_K);
        await(()->!audio.playing&&!point().moving,"hold picture");
        int held=frames.displayedMillis();
        long start=SystemClock.elapsedRealtime();
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_5);
        int target=audio.duration/2;
        await(()->Math.abs(frames.displayedMillis()-target)<115,"seek to half");
        long took=SystemClock.elapsedRealtime()-start;
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_F);
        await(this::immersive,"fullscreen");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
        await(()->!immersive(),"close fullscreen");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_K);
        await(()->point().moving&&point().ms>target+900&&Math.abs(frames.displayedMillis()-point().ms)<130,"resume after seek");
        // Seeking while already playing must keep sound behind the frame gate
        // and continue without a second play command.
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_2);
        int movingTarget=audio.duration/5;
        await(()->audio.playing&&point().moving&&point().ms>movingTarget+700&&point().ms<movingTarget+9000&&
                Math.abs(frames.displayedMillis()-point().ms)<150,"seek while playing");
        android.view.View measure=(android.view.View)field("measure");
        if(!measure.isEnabled())throw new AssertionError("No Measure");
        runOnMainSync(measure::performClick);
        await(()->field("test")!=null&&!audio.playing,"Measure");
        int measured=measureAfter(625);
        if(measured<390||measured>575||House.get(player).prefs.getInt(YouTube.setting(ID),-1)!=measured)
            throw new AssertionError("Online delay "+measured);
        return ((YouTube.Movie)field("movie")).quality+" frames="+count+" held="+held+" target="+target+" seek="+took+"ms measured="+measured+"ms";
    }
    private int measureAfter(int tapDelay)throws Exception{
        DelayTest calibration=(DelayTest)field("test");
        java.lang.reflect.Field command=DelayTest.class.getDeclaredField("action");
        command.setAccessible(true);
        android.widget.TextView action=(android.widget.TextView)command.get(calibration);
        runOnMainSync(action::performClick);
        for(int i=0;i<3;i++){
            await(()->"I hear it".contentEquals(action.getText())&&audio.cue.start()>=0,"cue "+i);
            Thread.sleep(Math.max(0,audio.cue.start()+tapDelay-SystemClock.elapsedRealtime()));
            runOnMainSync(action::performClick);
        }
        await(()->action.getText().toString().startsWith("Use "),"calibration accepted");
        runOnMainSync(action::performClick);
        return (int)field("delay");
    }
    private long nextPicture(String stage)throws Exception{
        SyncDial dial=(SyncDial)field("dial");
        await(()->dial.getVisibility()==android.view.View.VISIBLE&&dial.remaining()>0,stage+" countdown");
        long now=SystemClock.elapsedRealtime(),left=dial.remaining();
        if(left<delay-900||left>delay||point().moving)throw new AssertionError(stage+" left "+left);
        Thread.sleep(400);
        if(dial.remaining()>=left-300)throw new AssertionError("Timer did not advance");
        await(()->point().moving,stage+" picture");
        long difference=SystemClock.elapsedRealtime()-now-left;
        if(Math.abs(difference)>220)throw new AssertionError(stage+" timer error "+difference);
        await(()->dial.getVisibility()!=android.view.View.VISIBLE,stage+" timer hidden");
        return difference;
    }
    private String exerciseCountdown()throws Exception{
        if((int)field("delay")!=delay)throw new AssertionError("Unexpected delay");
        VideoFrames frames=(VideoFrames)field("screen");
        long playError=nextPicture("Play");
        await(()->Math.abs(frames.displayedMillis()-point().ms)<160,"picture follows timing");
        Thread.sleep(1100);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_F);
        await(this::immersive,"enter fullscreen");
        long seekFrom=SystemClock.elapsedRealtime();
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_5);
        int half=audio.duration/2;
        await(()->Math.abs(frames.displayedMillis()-half)<125,"new frame");
        long seekTime=SystemClock.elapsedRealtime()-seekFrom;
        long seekError=nextPicture("Seek");
        if(Math.abs(frames.displayedMillis()-point().ms)>180)throw new AssertionError("Picture after seek");
        Thread.sleep(850);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
        await(()->!immersive(),"exit fullscreen");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_2);
        SyncDial dial=(SyncDial)field("dial");
        await(()->dial.remaining()>0,"second seek");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_K);
        await(()->dial.remaining()==0&&!audio.playing,"cancel on pause");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_3);
        await(()->!audio.waitingForFrame()&&Math.abs(frames.displayedMillis()-audio.duration*.3)<135,"paused frame");
        Thread.sleep(300);
        if(audio.playing||point().moving||dial.remaining()>0)throw new AssertionError("Paused seek started");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_K);
        await(()->dial.remaining()>0,"resume");
        runOnMainSync(()->((android.view.View)field("measure")).performClick());
        await(()->field("test")!=null&&!audio.playing&&dial.remaining()==0,"Measure cancels timer");
        String result="delay="+delay+"ms countdown differences="+playError+"/"+seekError+"ms seekFrame="+seekTime+"ms pause, resume and Measure";
        if(online){
            int expected=delay==7000?7000:5400;
            int measured=measureAfter(expected==7000?7350:5580);
            if(Math.abs(measured-expected)>80||measured>7000||House.get(player).prefs.getInt(YouTube.setting(ID),-1)!=measured)
                throw new AssertionError("Long YouTube delay "+measured);
            result+=" measured="+measured+"ms";
        }
        return result;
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
    private SyncClock.Picture point(){return audio.timeline.at(SystemClock.elapsedRealtime(),delay);}
    private void await(BooleanSupplier check,String task)throws Exception{
        for(int i=0;i<320;i++){
            if(online&&!showcase&&player!=null&&Boolean.TRUE.equals(field("failed")))throw new AssertionError("Playback failed at "+task+": "+field("problem"));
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
