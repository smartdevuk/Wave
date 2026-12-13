package uk.smartdev.wave;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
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
    private final AtomicInteger bytes=new AtomicInteger();
    private Activity player;
    private VideoAudio audio;
    private String ip;
    private volatile Throwable error;
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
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
                player=startActivitySync(new Intent(context,VideoActivity.class).setData(document).putExtra("room",ID)
                    .putStringArrayListExtra("members",new ArrayList<>(Collections.singletonList(ID)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                java.lang.reflect.Field field=VideoActivity.class.getDeclaredField("audio");
                field.setAccessible(true);
                await(()->{try{audio=(VideoAudio)field.get(player);return audio!=null&&audio.ready;}catch(Exception ignored){return false;}},"connect");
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
                // A backwards seek while playing should change the screen
                // only when the queued sound reaches that earlier point.
                audio.jump(1200);
                Thread.sleep(180);
                if(screen.displayedMillis()<6000)throw new AssertionError("Picture jumped ahead of the buffer");
                await(()->point().ms<3000&&Math.abs(screen.displayedMillis()-point().ms)<100,"seek back");
                audio.playing=false;
                Thread.sleep(850);
                await(()->!point().moving,"paused frame");
                int held=screen.displayedMillis();
                Thread.sleep(310);
                if(held!=screen.displayedMillis()||Math.abs(held-point().ms)>65)
                    throw new AssertionError("Picture failed to hold at paused time "+held+" vs "+point().ms);
                runOnMainSync(player::finish);
                await(()->stopped,"stop");
                if(bytes.get()<64000)throw new AssertionError("No stream");
                result.putString("stream","PASS connection, cue, play, pause, seek, resume, video and stop. Received "+bytes.get()+" bytes. Median player cursor difference "+drift+" ms, peak "+worst+" ms.");
            }
        }catch(Throwable e){result.putString("failure",android.util.Log.getStackTraceString(e));}
        finally{
            if(player!=null&&!player.isFinishing())runOnMainSync(player::finish);
            if(document!=null)context.getContentResolver().delete(document,null,null);
            finish(result.containsKey("failure")?Activity.RESULT_CANCELED:Activity.RESULT_OK,result);
        }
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
            try(InputStream in=url.openStream();OutputStream out=new FileOutputStream(new File(getTargetContext().getCacheDir(),"received.mp3"))){
                byte[] b=new byte[2048];
                for(int n;(n=in.read(b))>=0;){out.write(b,0,n);bytes.addAndGet(n);}
            }
        }catch(Exception e){if(bytes.get()<64000)error=e;}
    }
}
