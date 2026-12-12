package uk.smartdev.wave;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Looper;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * Run in a separate JVM since URLStreamHandlerFactory is process-wide.
 * MediaPlayer, Wi-Fi and the Sonos speaker are simulated. No external HTTP.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=PodTest.FakeServer.class,instrumentedPackages="uk.smartdev.wave")
@LooperMode(LooperMode.Mode.PAUSED)
public class PodTest {
    private static final String A="RINCON_A01400";
    private static final String IP1="192.168.27.10";
    private static final String PHONE="192.168.27.12";
    private boolean refuseDirect=false;
    private static final String LOCAL="http://"+PHONE+":32343/0123456789abcdef0123456789abcdef.mp3";
    // Host tests exercise the real socket. The Android test network has a synthetic address.
    @Implements(value=EpisodeRelay.class,isInAndroidSdk=false)
    public static class FakeServer {
        static volatile boolean closed;
        static volatile File opened;
        @Implementation protected void __constructor__(String ip,String speaker,File source,String url) {
            assertEquals(PHONE,ip);
            assertEquals(IP1,speaker);
            assertTrue(source.length()>0);
            opened=source;
            closed=false;
        }
        @Implementation protected String url(){return LOCAL;}
        @Implementation protected String mime(){return "audio/mpeg";}
        @Implementation protected void close(){closed=true;}
    }
    private final List<String> probes=new java.util.concurrent.CopyOnWriteArrayList<>();
    private String currentUri=""; private String state="STOPPED"; private int sec=0;
    private Context context;
    private ShadowConnectivityManager scm;

    private String member(String id,String name,String ip) {
        return "<ZoneGroupMember UUID='"+id+"' ZoneName='"+name+"' Location='http://"+ip+":1400/xml/device_description.xml'/>";
    }

    private synchronized String reply(URL url,String req) throws IOException {
        String action=req.split("<u:")[1].split(" ")[0], ip=url.getHost();
        if (!ip.equals(IP1)) throw new IOException("Unexpected host");
        String result="";
        switch (action) {
            case "GetMediaInfo": result="<CurrentURI>"+currentUri+"</CurrentURI>"; break;
            case "GetTransportInfo": result="<CurrentTransportState>"+state+"</CurrentTransportState>"; break;
            case "GetPositionInfo": result="<RelTime>00:00:"+String.format(Locale.UK,"%02d",sec)+"</RelTime><TrackDuration>00:09:00</TrackDuration><Track>1</Track>"; break;
            case "Seek": sec=Integer.valueOf(req.split("<Target>")[1].split("</Target>")[0].split(":")[2]);break;
            case "Pause": state="PAUSED_PLAYBACK"; break;
            case "Stop": state="STOPPED";break;
            case "Play":
                if(refuseDirect && !currentUri.equals(LOCAL)) throw new IOException("Simulated direct rejection");
                state="PLAYING"; break;
            case "GetZoneGroupState":
                String state="<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator='"+A+"'>"+member(A,"Kitchen",IP1)
                        +"</ZoneGroup></ZoneGroups></ZoneGroupState>";
                result="<ZoneGroupState>"+state.replace("<","&lt;").replace(">","&gt;")+"</ZoneGroupState>";
                break;
            case "SetAVTransportURI":
                currentUri=req.split("<CurrentURI>")[1].split("</CurrentURI>")[0];sec=0;
                break;
            default: throw new IOException("Unexpected method "+action);
        }
        return "<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action
                +"Response xmlns:u='urn:test'>"+result+"</u:"+action+"Response></s:Body></s:Envelope>";
    }

    private void mockHttp() {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol)?new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url) {
                probes.add(url.getPath());
                int hop=url.getPath().startsWith("/hop")?Integer.parseInt(url.getPath().substring(4)):0;
                return new HttpURLConnection(url){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode() {
                        boolean range=getRequestProperty("Range")!=null;
                        if(range)assertEquals("bytes=0-4095",getRequestProperty("Range"));
                        return hop==9?(range?206:200):302;
                    }
                    public long getContentLengthLong(){return 22000;}
                    public InputStream getInputStream() {
                        return new ByteArrayInputStream(new byte[22000]);
                    }
                    public String getHeaderField(String key) {
                        return key.equals("Location") && hop<9?"/hop"+(hop+1):null;
                    }
                    public String getContentType() {return "audio/mpeg";}
                };
            }
        }:!"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy proxy) { return openConnection(url); }
            @Override protected URLConnection openConnection(URL url) {
                return new HttpURLConnection(url) {
                    final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    public boolean usingProxy(){return false;}
                    public void disconnect(){}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return bytes;}
                    public InputStream getInputStream() throws IOException {
                        return new ByteArrayInputStream(reply(url,bytes.toString("UTF-8")).getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    private void wifi() throws Exception {
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
        scm=shadowOf(cm);
        scm.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        Network n=cm.getActiveNetwork();
        assertNotNull(n);
        NetworkCapabilities cap=ShadowNetworkCapabilities.newInstance();
        shadowOf(cap).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        scm.setNetworkCapabilities(n,cap);
        LinkProperties props=new LinkProperties();
        props.setLinkAddresses(Collections.singletonList(LinkAddress.class.getConstructor(String.class).newInstance(PHONE+"/24")));
        scm.setLinkProperties(n,props);
        assertEquals(PHONE, House.local(context));
    }


    PodPlayer player; java.util.concurrent.ExecutorService worker;
    private void drain(long time) throws Exception {
        for (int i=0;i<4;i++) {
            worker.submit(()->{}).get(3,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idleFor(i==1?time:50,TimeUnit.MILLISECONDS);
        }
    }
    private static android.view.View button(android.view.View v,String name) {
        if(v.getVisibility()!=android.view.View.VISIBLE)return null;
        if(name.equals(v.getContentDescription()))return v;
        if(v instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent=(android.view.ViewGroup)v;
            for(int i=0;i<parent.getChildCount();i++){
                android.view.View child=button(parent.getChildAt(i),name);
                if(child!=null)return child;
            }
        }
        return null;
    }
    @Test public void handoff() throws Exception {
        context=RuntimeEnvironment.getApplication();
        mockHttp();
        wifi();
        player=PodPlayer.get(context);
        PodcastStore lib=PodcastStore.get(context);
        player.visible(true);
        java.lang.reflect.Field field=PodPlayer.class.getDeclaredField("worker");
        field.setAccessible(true);
        worker=(java.util.concurrent.ExecutorService)field.get(player);
        PodcastStore.Episode e=new PodcastStore.Episode();
        e.title="Test 1";e.url="https://192.0.2.10/test1.mp3";e.show="Wave";e.duration=540;
        lib.progress(e,27);lib.enqueue(e);
        Sonos.Room room=new Sonos.Room(A,"Kitchen",IP1,A);
        player.play(e,room);
        drain(1200);
        assertTrue(player.error,player.playing);
        assertTrue(player.remote);
        assertEquals(10,probes.size());
        assertEquals("https://192.0.2.10/hop9",currentUri);
        assertTrue(player.ownsRemote(currentUri));
        assertEquals(27,player.position);
        assertEquals(27,sec);
        assertTrue(lib.queue().isEmpty());
        player.seek(31);drain(900);
        assertEquals(31,sec);
        player.pause();drain(950);
        assertFalse(player.playing);
        assertEquals("PAUSED_PLAYBACK",state);
        player.toggle();drain(950); assertTrue(player.playing);
        player.visible(false);sec=42;drain(4400);assertEquals(42,player.position);
        player.visible(true);drain(200);assertEquals(42,player.position);
        sec=49;
        ShadowMediaPlayer.addMediaInfo(org.robolectric.shadows.util.DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(540000,10));
        player.play(e,null);
        android.content.Intent request=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull(request);
        assertEquals(RemotePodService.class.getName(),request.getComponent().getClassName());
        request=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertEquals(PodService.class.getName(),request.getComponent().getClassName());
        org.robolectric.android.controller.ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
        PodService service=ctrl.get();
        service.onStartCommand(request,0,1);
        drain(600);
        assertEquals("PAUSED_PLAYBACK",state);
        assertFalse(player.remote);
        assertTrue(player.error,player.playing);
        assertEquals(49,player.position);
        player.seek(53);
        drain(100);
        player.pause();assertFalse(player.playing);
        assertEquals(53,lib.position(e));
        player.toggle();drain(350);assertTrue(player.playing);
        player.play(e,room);drain(1100);
        assertEquals(53,sec);
        assertTrue(player.playing);
        currentUri="x-sonos-htastream:"+A+":spdif";
        player.pause();drain(1200);
        assertEquals("PLAYING",state);
        assertFalse(player.remote);
        assertFalse(player.playing);
        assertTrue(player.error,player.error.contains("another source"));
        assertEquals(A,player.retryTarget.id);
        request=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertEquals(RemotePodService.class.getName(),request.getComponent().getClassName());
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
        System.out.println("Direct URL, phone, seek, pause, resume, stale progress, handoff, queue and source guard checks passed");
        ctrl.destroy();
        PodcastStore.Episode second=new PodcastStore.Episode();
        second.title="Test 2";second.url="https://192.0.2.10/test2.mp3";second.show="Wave";second.duration=540;
        ShadowMediaPlayer.addMediaInfo(org.robolectric.shadows.util.DataSource.toDataSource(second.url),new ShadowMediaPlayer.MediaInfo(540000,10));
        lib.enqueue(second);
        player.play(e,null);
        player.seek(104);
        request=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull(request);
        ctrl=Robolectric.buildService(PodService.class).create();
        service=ctrl.get();
        service.onStartCommand(request,0,2);
        drain(500);
        assertTrue(player.error,player.playing);
        assertEquals(104,player.position);
        player.finished();
        drain(500);
        assertTrue(player.error,player.playing);
        assertTrue(lib.played(e));
        assertEquals(0,lib.position(e));
        assertEquals(second.url,player.current.url);
        assertTrue(lib.queue().isEmpty());
        player.stopAfter(true);
        lib.enqueue(e);
        player.finished();
        drain(500);
        assertFalse(player.playing);
        assertTrue(lib.played(second));
        assertEquals(1,lib.queue().size());
        assertFalse(player.stopAfter());
        ctrl.destroy();
        System.out.println("Immediate chapter seek, completion state, background queue continuation, stop-after checks passed");
        lib.wifiOnly(false);
        refuseDirect=true;
        player.play(e,room);
        drain(500);
        java.lang.reflect.Field files=PodPlayer.class.getDeclaredField("files");
        files.setAccessible(true);
        java.util.concurrent.ExecutorService io=(java.util.concurrent.ExecutorService)files.get(player);
        io.submit(()->{}).get(5,TimeUnit.SECONDS);
        drain(1300);
        assertTrue(player.error,player.remote);
        assertTrue(player.error,player.bridging);
        assertTrue(player.error,player.playing);
        assertEquals(LOCAL,currentUri);
        assertTrue(player.ownsRemote(LOCAL));
        assertNotNull(FakeServer.opened);
        assertFalse("Temporary file was left on disk",FakeServer.opened.exists());
        request=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertEquals(RemotePodService.class.getName(),request.getComponent().getClassName());
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
        player.seek(12);drain(800);
        assertEquals(12,sec);
        player.endRemote();
        drain(150);
        assertTrue(FakeServer.closed);
        assertEquals("STOPPED",state);
        assertFalse(player.playing);
        assertEquals(A,player.retryTarget.id);
        System.out.println("Direct rejection, Wi-Fi relay, cleanup and remote-only audio passed");
        // A successful Play response alone is insufficient. A speaker may reject
        // the URL after inspecting the file. Only navigate once it is progressing.
        refuseDirect=false;currentUri="";
        lib.enqueue(second);
        House h=House.get(context);
        h.rooms=Collections.singletonList(room);h.selected=A;h.busy=h.problem="";
        h.prefs.edit().putBoolean("notified",true).apply();
        try(org.robolectric.android.controller.ActivityController<MainActivity> ac=
                Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity=ac.get();
            android.view.View decor=activity.getWindow().getDecorView();
            button(decor,"Podcasts").performClick();button(decor,"Up next").performClick();
            button(decor,"Play Test 2").performClick();
            java.lang.reflect.Field tab=MainActivity.class.getDeclaredField("tab");
            tab.setAccessible(true);
            assertEquals(2,tab.getInt(activity));
            drain(400);
            assertEquals(2,tab.getInt(activity));
            assertEquals(1,lib.queue().size());
            sec=4;drain(1900);drain(950);
            assertTrue(player.error,player.confirmed());
            assertEquals(1,tab.getInt(activity));
            assertTrue(lib.queue().isEmpty());
            button(decor,"Podcasts").performClick();drain(1800);
            assertEquals(2,tab.getInt(activity));
            player.endRemote();drain(100);
        }
        io.shutdownNow();
        worker.shutdownNow();
    }
}
