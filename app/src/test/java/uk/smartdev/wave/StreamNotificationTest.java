package uk.smartdev.wave;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=StreamNotificationTest.Speaker.class,instrumentedPackages="uk.smartdev.wave")
@LooperMode(LooperMode.Mode.PAUSED)
public class StreamNotificationTest {
    private static volatile String source;
    private static volatile int level=32;
    @Implements(value=Sonos.class,isInAndroidSdk=false)
    public static class Speaker {
        @Implementation protected static String currentUri(String ip){return source;}
        @Implementation protected static int adjustGroup(String ip,int delta){return level+=delta;}
    }

    private static void drain(House house)throws Exception{
        house.writer.submit(()->{}).get(3,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }
    private static Intent tap(View row,int id){
        assertTrue(row.findViewById(id).performClick());
        Intent command=shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull(command);
        return command;
    }

    @Test public void groupedStreamUsesItsOwnSpeakerVolumeAndRejectsOldActions()throws Exception{
        ServiceController<StreamService> controller=Robolectric.buildService(StreamService.class).create();
        StreamService service=controller.get();
        House house=House.get(service);
        AudioManager audio=service.getSystemService(AudioManager.class);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC,5,0);
        Sonos.Room room=new Sonos.Room("A","Kitchen","192.168.1.12","A");
        house.rooms=Arrays.asList(room,new Sonos.Room("B","Dining","192.168.1.13","A"));
        house.selected=room.id;
        house.levels.put(House.GROUP,level);
        StreamService.Session stream=new StreamService.Session(room,"192.168.1.4");
        StreamControls controls=new StreamControls(service,stream,
                ()->ReflectionHelpers.callInstanceMethod(service,"updateNotification"));
        ReflectionHelpers.setField(service,"session",stream);
        ReflectionHelpers.setField(service,"controls",controls);
        StreamService.active=stream;
        try(Relay relay=new Relay("127.0.0.1","127.0.0.1")){
            stream.server=relay;
            source=relay.url();
            controls.start();
            Notification n=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(42);
            assertEquals(2,n.actions.length);
            assertEquals("Mute phone",n.actions[0].title);
            assertEquals("Stop",n.actions[1].title);
            View row=n.bigContentView.apply(service,new FrameLayout(service));
            assertEquals("Kitchen + 1",((TextView)row.findViewById(R.id.stream_room)).getText().toString());
            assertTrue(((TextView)row.findViewById(R.id.stream_level)).getText().toString().contains("Sonos 32%"));
            Intent up=tap(row,R.id.stream_louder),down=tap(row,R.id.stream_quieter);
            service.onStartCommand(new Intent(up).setData(null),0,3);
            drain(house);
            assertEquals(32,level);
            service.onStartCommand(up,0,4);
            drain(house);
            assertEquals(34,level);
            assertEquals(Integer.valueOf(34),house.levels.get(House.GROUP));
            service.onStartCommand(down,0,5);
            drain(house);
            assertEquals(32,level);
            source="x-sonos-htastream:TV";
            service.onStartCommand(down,0,6);
            drain(house);
            assertEquals(32,level);
            assertEquals(5,audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            Intent stop=shadowOf(n.actions[1].actionIntent).getSavedIntent();
            service.onStartCommand(new Intent(stop).setData(null),0,7);
            assertSame(stream,StreamService.active);
            service.onStartCommand(stop,0,8);
            assertNull(StreamService.active);
        }finally{controller.destroy();house.writer.shutdownNow();}
    }
}
