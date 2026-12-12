package uk.smartdev.wave;

import android.app.Application;
import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.Looper;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import org.robolectric.android.controller.ServiceController;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import uk.smartdev.wave.Sonos.Now;
import uk.smartdev.wave.Sonos.Room;
import uk.smartdev.wave.MusicCatalog.Entry;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class MusicHistoryTest {
    private static final Room ROOM=new Room("RINCON_99","Kitchen","192.168.5.10","RINCON_99");
    private static final String SONG="x-file-cifs://vault/Albums/Test%20song.mp3";
    private static final String QUEUE="x-rincon-queue:RINCON_99#0";
    private static final String TV="x-sonos-htastream:RINCON_99:spdif";

    static Entry track(String title,String uri) {
        return new Entry("Q:0/2",title,"Local artist","The album","",uri,"track",false,215,4,"","Pop",1998);
    }
    @Test public void countsRollAcrossTimeWindows() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        MusicHistory history=MusicHistory.get(app);
        long day=86400000L,now=20200*day;
        assertTrue(history.enabled());
        history.clear();
        Entry a=track("A & B",SONG);
        Entry b=track("B",SONG+"2");
        history.record(b,now-420*day,history.version());
        history.record(a,now-365*day,history.version());
        history.record(b,now-69*day,history.version());
        history.record(b,now-30*day-1,history.version());
        history.record(a,now-22*day,history.version());
        history.record(a,now-day,history.version());
        history.record(b,now,history.version());
        assertEquals("B",history.top(0,1,now).get(0).entry.title);
        assertEquals(4,history.top(0,1,now).get(0).plays);
        assertEquals(3,history.top(365,1,now).get(0).plays);
        assertEquals(2,history.top(30,1,now).get(0).plays);
        Entry top=history.top(30,1,now).get(0).entry;
        assertEquals("A & B",top.title);assertEquals(1998,top.year);assertEquals("Pop",top.genre);
        assertEquals(SONG,top.uri);assertTrue(top.playable);
        assertEquals(top.title,Sonos.optional(Sonos.parse(top.meta).getDocumentElement(),"title"));
        assertEquals(2,history.top(30,50,now).size());
        assertTrue(history.top(0,0,now).isEmpty());
        long stale=history.version();
        history.enabled(false);
        history.record(a,now,history.version());
        assertEquals(2,history.top(30,2,now).get(0).plays);
        MusicWatch.start(app,ROOM);
        assertNotNull("Media controls work without play counts",shadowOf(app).getNextStartedService());
        history.clear();history.enabled(true);
        history.record(a,now,stale);
        assertTrue(history.top(0,2,now).isEmpty());
        for (String bad:new String[]{TV,"x-rincon-mp3radio://192.168.0.1/radio","https://audio.example/podcast.mp3",
                "x-file-cifs://user:password@vault/song.flac","x-file-cifs://vault/song.mp3?token=x","file:///media"}) {
            history.record(track("Ignore",bad),now,history.version());
            assertTrue(history.top(0,20,now).isEmpty());
        }
    }
    @Test public void noCreditForSeekingPausingOrStaleSamples() {
        MusicHistory.Counter counter=new MusicHistory.Counter();
        Now n=new Now(); n.state="PLAYING";n.track=1;n.trackUri=SONG;n.position=0;n.duration=183;
        assertFalse(counter.sample(n,0));
        n.position=80;assertFalse(counter.sample(n,7000));
        n.position=90;assertFalse(counter.sample(n,17000));
        n.state="PAUSED_PLAYBACK";assertFalse(counter.sample(n,28000));
        n.state="PLAYING";assertFalse(counter.sample(n,157000));
        n.position=110;assertTrue(counter.sample(n,177000));
        n.track=7; // queue reordered without changing the current song
        n.position=140;assertFalse(counter.sample(n,207000));
        n.position=179;assertFalse(counter.sample(n,246000));
        n.position=3;assertFalse(counter.sample(n,253000)); // repeat one
        n.position=34;assertTrue(counter.sample(n,284000));
        n.track=2;n.position=1;n.duration=16;
        assertFalse(counter.sample(n,285000));
        n.position=9; assertTrue(counter.sample(n,293000));
        n.track=3;n.position=0;n.duration=95;
        assertFalse(counter.sample(n,302000));
        n.position=55;assertFalse(counter.sample(n,357000)); // stale
        assertFalse(counter.sample(null,365000));
        n.position=70;assertFalse(counter.sample(n,372000));
        n.trackUri="https://publisher.invalid/audio.mp3";n.position=10;
        assertFalse(counter.sample(n,383000));
    }

    private volatile String source=QUEUE;
    private volatile int position;
    private volatile int index=2;
    private String reply(String action) throws IOException {
        String body;
        switch(action) {
            case "GetTransportInfo": body="<CurrentTransportState>PLAYING</CurrentTransportState>";break;
            case "GetMediaInfo": body="<CurrentURI>"+source+"</CurrentURI>";break;
            case "GetPositionInfo":
                String tag="<DIDL-Lite xmlns:dc='urn:dc'><item><dc:title>Local music</dc:title></item></DIDL-Lite>";
                body="<Track>"+index+"</Track><TrackDuration>00:03:00</TrackDuration><TrackURI>"+SONG+index+
                        "</TrackURI><TrackMetaData>"+Sonos.escaped(tag)+"</TrackMetaData><RelTime>00:00:"+
                        String.format(Locale.ROOT,"%02d",position)+"</RelTime>";break;
            case "Browse": body="<NumberReturned>0</NumberReturned><TotalMatches>0</TotalMatches>";break;
            default:throw new IOException("Unexpected command "+action);
        }
        return "<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action
                +"Response xmlns:u='urn:test'>"+body+"</u:"+action+"Response></s:Body></s:Envelope>";
    }
    private void install() {
        URL.setURLStreamHandlerFactory(p->!"http".equals(p)?null:new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL u,java.net.Proxy p) {return openConnection(u);}
            @Override protected URLConnection openConnection(URL u) {
                return new HttpURLConnection(u) {
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public void disconnect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return out;}
                    public InputStream getInputStream() throws IOException {
                        String action=out.toString("UTF-8").split("<u:")[1].split(" ")[0];
                        return new ByteArrayInputStream(reply(action).getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private void wifi(Context app) throws Exception {
        ConnectivityManager manager=app.getSystemService(ConnectivityManager.class);
        ShadowConnectivityManager network=shadowOf(manager);
        network.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        Network active=manager.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        network.setNetworkCapabilities(active,caps);
        LinkProperties props=new LinkProperties();
        props.setLinkAddresses(Collections.singletonList(LinkAddress.class.getConstructor(String.class)
                .newInstance("192.168.5.5/24")));
        network.setLinkProperties(active,props);
    }
    private void waitFor(ExecutorService worker,long ms) throws Exception {
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
        worker.submit(()->{}).get(3,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void observeUntilTvTakesOver() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        install();wifi(app);
        MusicHistory history=MusicHistory.get(app);
        history.clear();
        MusicWatch.start(app,ROOM);
        Intent start=shadowOf(app).getNextStartedService();
        assertNotNull(start);
        ServiceController<MusicWatch> ctrl=Robolectric.buildService(MusicWatch.class).create();
        try {
            MusicWatch svc=ctrl.get();
            svc.onStartCommand(start,0,1);
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,svc.getForegroundServiceType());
            Notification notification=shadowOf(svc).getLastForegroundNotification();
            assertEquals(Notification.CATEGORY_TRANSPORT,notification.category);
            assertNotNull(notification.contentIntent);
            java.lang.reflect.Field field=MusicWatch.class.getDeclaredField("worker");
            field.setAccessible(true);
            ExecutorService worker=(ExecutorService)field.get(svc);
            waitFor(worker,800);
            for(int i=1;i<=4;i++){
                position=10*i;waitFor(worker,10600);
            }
            assertEquals(1,history.top(30,5).size());
            assertEquals(1,history.top(30,5).get(0).plays);
            index=3;position=0;
            waitFor(worker,22000);
            for(int i=1;i<=4;i++){
                position=10*i;waitFor(worker,10600);
            }
            assertEquals(2,history.top(30,5).size());
            assertEquals(SONG+index,history.top(30,5).get(0).entry.uri);
            source=TV;
            waitFor(worker,22000);
            assertTrue(shadowOf(svc).isStoppedBySelf());
        } finally {ctrl.destroy();
        }
    }
}
