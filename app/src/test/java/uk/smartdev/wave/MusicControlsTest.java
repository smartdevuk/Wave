package uk.smartdev.wave;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.*;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import uk.smartdev.wave.Sonos.Room;

/** Real Android pending intents and Sonos SOAP requests against a simulated household. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=MusicControlsTest.MediaHost.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class MusicControlsTest {
    // Robolectric's platform does not have a real media-session binder. Capture
    // the state Android 13+ uses for its controls and drive Wave's callbacks.
    @Implements(MediaSession.class)
    public static class MediaHost {
        static MediaHost latest;
        MediaSession.Callback callback;
        VolumeProvider volume;
        PlaybackState state;
        MediaMetadata metadata;
        boolean active;
        @Implementation protected void __constructor__(Context context,String name){latest=this;}
        @Implementation protected void setSessionActivity(PendingIntent open){}
        @Implementation protected void setCallback(MediaSession.Callback cb,Handler h){callback=cb;}
        @Implementation protected void setPlaybackToRemote(VolumeProvider provider){volume=provider;}
        @Implementation protected void setMetadata(MediaMetadata data){metadata=data;}
        @Implementation protected void setPlaybackState(PlaybackState value){state=value;}
        @Implementation protected void setActive(boolean enabled){active=enabled;}
        @Implementation protected void release(){active=false;}
        @Implementation protected MediaSession.Token getSessionToken(){
            Parcel p=Parcel.obtain();
            try{
                p.writeInt(10001);p.writeStrongBinder(null);p.setDataPosition(0);
                return MediaSession.Token.CREATOR.createFromParcel(p);
            }finally{p.recycle();}
        }
    }
    private static final Room KITCHEN=new Room("RINCON_1","Kitchen","192.168.5.10","RINCON_1");
    private static final Room DINING=new Room("RINCON_2","Dining","192.168.5.11",KITCHEN.id);
    private static final Room OFFICE=new Room("RINCON_3","Office","192.168.5.12","RINCON_3");
    private final List<String> writes=new CopyOnWriteArrayList<>();
    private volatile boolean paused,tv,radio;
    private static final String STATION="x-sonosapi-stream:s123?sid=254";
    private volatile int level=24,index=3,position;
    private Application app;
    private MusicWatch service;
    private ExecutorService worker;
    private int requestId;

    private String reply(String host,String xml)throws IOException{
        String action=xml.split("<u:")[1].split(" ")[0],value="";
        String id=host.equals(KITCHEN.ip)?KITCHEN.id:OFFICE.id;
        switch(action){
            case "GetTransportInfo":
                value="<CurrentTransportState>"+(paused?"PAUSED_PLAYBACK":"PLAYING")+"</CurrentTransportState>";break;
            case "GetMediaInfo":
                String uri=tv?"x-sonos-htastream:"+id+":spdif":radio?STATION:"x-rincon-queue:"+id+"#0";
                value="<CurrentURI>"+uri+"</CurrentURI><NrTracks>7</NrTracks>";break;
            case "GetPositionInfo":
                String meta="<DIDL-Lite xmlns:dc='urn:dc'><item><dc:title>Song "+index+
                        "</dc:title><dc:creator>Artist</dc:creator></item></DIDL-Lite>";
                value="<Track>"+index+"</Track><TrackDuration>00:03:00</TrackDuration>"+
                        "<TrackURI>x-file-cifs://library/Music/"+index+".mp3</TrackURI>"+
                        "<TrackMetaData>"+Sonos.escaped(meta)+"</TrackMetaData><RelTime>"+
                        String.format(Locale.ROOT,"00:00:%02d",position)+"</RelTime>";break;
            case "GetGroupVolume":case "GetVolume":
                value="<CurrentVolume>"+level+"</CurrentVolume>";break;
            case "SnapshotGroupVolume":break;
            case "Browse":value="<NumberReturned>0</NumberReturned><TotalMatches>0</TotalMatches>";break;
            default:
                writes.add(host+":"+action);
                switch(action){
                    case "Play":paused=false;break;
                    case "Pause":paused=true;break;
                    case "Next":index++;break;
                    case "Previous":index--;break;
                    case "Seek":
                        position=Sonos.seconds(xml.split("<Target>")[1].split("<")[0]);break;
                    case "SetRelativeGroupVolume":
                        level+=Integer.parseInt(xml.split("<Adjustment>")[1].split("<")[0]);
                        value="<NewVolume>"+level+"</NewVolume>";break;
                    default:throw new IOException("Unexpected write "+action);
                }
        }
        return "<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action
                +"Response xmlns:u='urn:test'>"+value+"</u:"+action+"Response></s:Body></s:Envelope>";
    }

    private void setup()throws Exception{
        URL.setURLStreamHandlerFactory(proto->!"http".equals(proto)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u,java.net.Proxy proxy){return openConnection(u);}
            protected URLConnection openConnection(URL u){
                return new HttpURLConnection(u){
                    private final ByteArrayOutputStream body=new ByteArrayOutputStream();
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public void disconnect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return body;}
                    public InputStream getInputStream()throws IOException{
                        String response=reply(u.getHost(),body.toString("UTF-8"));
                        return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
        app=RuntimeEnvironment.getApplication();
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
        House house=House.get(app);
        house.rooms=Arrays.asList(KITCHEN,DINING,OFFICE);
        house.levels.put(House.GROUP,level);
        house.levels.put(OFFICE.id,level);
    }
    private void advance(long ms)throws Exception{
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
        for(int i=0;i<2;i++){
            worker.submit(()->{}).get(4,TimeUnit.SECONDS);
            House.get(app).writer.submit(()->{}).get(4,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
        }
    }
    private void begin(Room room)throws Exception{
        House.get(app).selected=room.id;
        MusicWatch.start(app,room);
        Intent intent=shadowOf(app).getNextStartedService();
        assertNotNull(intent);
        service.onStartCommand(intent,0,++requestId);
        advance(900);
    }
    private Notification card(){
        Notification n=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(67);
        assertNotNull(n);
        assertEquals(Notification.CATEGORY_TRANSPORT,n.category);
        assertNotNull(n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION));
        assertEquals(5,n.actions.length);
        return n;
    }
    private void press(Notification n,int button)throws Exception{
        Intent action=shadowOf(n.actions[button].actionIntent).getSavedIntent();
        service.onStartCommand(action,0,++requestId);
        advance(0);
        advance(750);
    }
    @Test public void quickControlsFollowThePlayingQueueWithHistoryDisabled()throws Exception{
        setup();
        MusicHistory history=MusicHistory.get(app);
        history.clear();history.enabled(false);
        ServiceController<MusicWatch> controller=Robolectric.buildService(MusicWatch.class).create();
        service=controller.get();
        try{
            java.lang.reflect.Field field=MusicWatch.class.getDeclaredField("worker");
            field.setAccessible(true);
            worker=(ExecutorService)field.get(service);
            begin(KITCHEN);
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,service.getForegroundServiceType());
            Notification first=card();
            assertTrue(shadowOf(first.contentIntent).getSavedIntent().getBooleanExtra("sonos",false));
            assertEquals("Song 3",first.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertTrue(first.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Kitchen"));
            assertEquals("Pause",first.actions[1].title);
            MediaHost host=MediaHost.latest;
            assertTrue(host.active);
            assertEquals("Song 3",host.metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
            assertEquals(180000,host.metadata.getLong(MediaMetadata.METADATA_KEY_DURATION));
            long mask=PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS|
                    PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_SEEK_TO;
            assertEquals(mask,host.state.getActions()&mask);
            assertEquals(2,host.state.getCustomActions().size());
            for(int i=1;i<=8;i++){position=5*i;advance(5000);}
            assertTrue(history.top(30,5).isEmpty());
            press(card(),1);
            assertTrue(paused);
            assertEquals("Play",card().actions[1].title);
            assertEquals(PlaybackState.STATE_PAUSED,host.state.getState());
            press(card(),1);assertFalse(paused);
            press(card(),2);assertEquals(4,index);
            assertEquals("Song 4",card().extras.getCharSequence(Notification.EXTRA_TITLE));
            press(card(),0);assertEquals(3,index);
            press(card(),3);assertEquals(22,level);
            assertEquals(Integer.valueOf(22),House.get(app).levels.get(House.GROUP));
            assertTrue(card().extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("22%"));
            press(card(),4);assertEquals(24,level);
            assertEquals(Arrays.asList(KITCHEN.ip+":Pause",KITCHEN.ip+":Play",KITCHEN.ip+":Next",
                    KITCHEN.ip+":Previous",KITCHEN.ip+":SetRelativeGroupVolume",
                    KITCHEN.ip+":SetRelativeGroupVolume"),writes);
            // Seeking is track-specific. Another controller skipped before our seek arrived.
            index=5;host.callback.onSeekTo(17000);advance(0);assertEquals(40,position);
            index=3;host.callback.onSeekTo(17000);advance(0);advance(750);assertEquals(17,position);
            host.callback.onCustomAction(host.state.getCustomActions().get(0).getAction(),null);
            advance(0);advance(750);assertEquals(22,level);
            host.volume.onAdjustVolume(1);advance(0);advance(750);assertEquals(24,level);

            begin(OFFICE);
            assertFalse(host.active);
            host.callback.onSkipToNext();host.volume.onAdjustVolume(1);
            press(first,1);press(first,4);
            assertEquals("The old card must not write to either room",9,writes.size());
            Notification office=card();
            assertTrue(office.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Office"));
            // Change sources between the last poll and a user tapping the old control.
            tv=true;
            press(office,4);press(office,2);
            advance(12000);
            assertEquals("Never command the TV input",9,writes.size());
            assertTrue(shadowOf(service).isStoppedBySelf());
            assertFalse(MediaHost.latest.active);
            // A newly selected station can take a moment to replace a queue.
            // Do not expose controls for the old queue while waiting.
            tv=false;
            MusicWatch.start(app,OFFICE,STATION);
            Intent radioStart=shadowOf(app).getNextStartedService();
            assertNotNull(radioStart);
            service.onStartCommand(radioStart,0,++requestId);
            advance(600);
            assertEquals(PlaybackState.STATE_BUFFERING,MediaHost.latest.state.getState());
            radio=true;advance(1300);
            assertEquals(PlaybackState.STATE_PLAYING,MediaHost.latest.state.getState());
            assertEquals(0L,MediaHost.latest.state.getActions() &
                    (PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SEEK_TO|PlaybackState.ACTION_SKIP_TO_PREVIOUS));
            assertEquals(2,MediaHost.latest.state.getCustomActions().size());
            assertEquals(9,writes.size());
        }finally{
            controller.destroy();
            House.get(app).writer.shutdownNow();
        }
    }
}
