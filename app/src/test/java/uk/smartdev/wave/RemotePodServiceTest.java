package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.VolumeProvider;
import android.os.Looper;
import android.os.PowerManager;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.net.*;
import java.io.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** A remote podcast must never open phone audio, or adjust the TV after a takeover. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class RemotePodServiceTest {
    private volatile String source="https://public.test/example.mp3";
    private volatile int changes;
    private static Object get(Object obj,String field) throws Exception {
        java.lang.reflect.Field f=obj.getClass().getDeclaredField(field);
        f.setAccessible(true);
        return f.get(obj);
    }
    private void transport() {
        URL.setURLStreamHandlerFactory(protocol -> !"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy proxy) { return openConnection(url); }
            @Override protected URLConnection openConnection(URL url) {
                return new HttpURLConnection(url) {
                    final ByteArrayOutputStream out=new ByteArrayOutputStream();
                    public boolean usingProxy(){return false;}
                    public void disconnect(){}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return out;}
                    public InputStream getInputStream() throws IOException {
                        String req=out.toString("UTF-8");
                        String action=req.split("<u:")[1].split(" ")[0];
                        String value="";
                        if ("GetMediaInfo".equals(action)) value="<CurrentURI>"+source+"</CurrentURI>";
                        else if ("SetRelativeGroupVolume".equals(action)) {
                            if (!req.contains("<Adjustment>2</Adjustment>")) throw new IOException();
                            changes++;
                            value="<NewVolume>27</NewVolume>";
                        } else if (!"SnapshotGroupVolume".equals(action)) throw new IOException();
                        String xml="<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+
                                "Response xmlns:u='urn:test'>"+value+"</u:"+action+"Response></s:Body></s:Envelope>";
                        return new ByteArrayInputStream(xml.getBytes("UTF-8"));
                    }
                };
            }
        });
    }
    private void drain(House h) throws Exception {
        shadowOf(Looper.getMainLooper()).idle();
        h.writer.submit(()->{}).get(4,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void remoteOnly() throws Exception {
        transport();
        Application app=RuntimeEnvironment.getApplication();
        House h=House.get(app);
        Sonos.Room room=new Sonos.Room("RINCON_TEST","Office","192.168.5.10","RINCON_TEST");
        h.rooms=Collections.singletonList(room);
        h.selected=room.id; h.levels.put(room.id,25);
        PodPlayer p=PodPlayer.get(app);
        PodcastStore.Episode e=new PodcastStore.Episode();
        e.title="New episode"; e.show="Example"; e.url=source;
        p.current=e; p.target=room;
        p.busy=p.remote=true;
        p.playing=p.bridging=false;
        p.stage="Checking episode link…";
        RemotePodService.start(app);
        Intent start=shadowOf(app).getNextStartedService();
        assertNotNull(start);
        assertEquals(RemotePodService.class.getName(),start.getComponent().getClassName());
        org.robolectric.android.controller.ServiceController<RemotePodService> controller=Robolectric.buildService(RemotePodService.class).create();
        RemotePodService service=controller.get();
        try {
            service.onStartCommand(start,0,1);
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,service.getForegroundServiceType());
            assertNull(get(service,"lock"));
            Notification first=shadowOf(service).getLastForegroundNotification();
            assertNotNull(first);
            assertEquals("New episode",first.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertEquals("Stop",first.actions[0].title);
            assertTrue(first.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(p.stage));
            int id=shadowOf(service).getLastForegroundNotificationId();
            p.stage="";
            p.busy=false;
            p.playing=true;
            shadowOf(Looper.getMainLooper()).idleFor(700,TimeUnit.MILLISECONDS);
            Notification started=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(id);
            assertTrue(started.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Direct to Sonos"));
            assertEquals("Pause",started.actions[0].title);
            assertEquals("Stop",started.actions[1].title);
            VolumeProvider volume=(VolumeProvider)get(service,"volume");
            assertNotNull(volume);
            volume.onAdjustVolume(1);
            drain(h);
            assertEquals(1,changes);
            assertEquals(27,volume.getCurrentVolume());
            Notification updated=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(id);
            String text=updated.extras.getCharSequence(Notification.EXTRA_TEXT).toString();
            assertTrue(text,text.contains("27%") && text.contains("Office"));
            p.bridging=p.busy=true;
            p.playing=false;
            p.stage="Preparing local relay · 37%";
            shadowOf(Looper.getMainLooper()).idleFor(1500,TimeUnit.MILLISECONDS);
            Notification loading=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(id);
            assertTrue(loading.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(p.stage));
            p.stage="";
            p.busy=false;
            p.playing=true;
            shadowOf(Looper.getMainLooper()).idleFor(700,TimeUnit.MILLISECONDS);
            Notification bridged=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(id);
            assertTrue(bridged.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Local relay"));
            PowerManager.WakeLock lock=(PowerManager.WakeLock)get(service,"lock");
            assertTrue(lock.isHeld());
            source="x-sonos-htastream:TV";
            volume.onAdjustVolume(1);
            drain(h);
            assertEquals(1,changes);
            p.playing=false;
            shadowOf(Looper.getMainLooper()).idleFor(1500,TimeUnit.MILLISECONDS);
            assertFalse(lock.isHeld());
            RemotePodService.end(app);
            volume.onAdjustVolume(1);
            drain(h);
            assertEquals(1,changes);
            assertNull(shadowOf(app).getNextStartedService());
        } finally {
            controller.destroy();h.writer.shutdownNow();
        }
    }
}
