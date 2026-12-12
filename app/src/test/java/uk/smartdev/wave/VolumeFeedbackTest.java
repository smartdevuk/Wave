package uk.smartdev.wave;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class VolumeFeedbackTest {
    private static final int MUSIC=AudioManager.STREAM_MUSIC;
    private void advance(long millis) {
        shadowOf(Looper.getMainLooper()).idleFor(millis,TimeUnit.MILLISECONDS);
    }

    @Test public void latestRoomAndLevelSurviveRepeatedKeys() {
        Context context=RuntimeEnvironment.getApplication();
        House house=House.get(context);
        Sonos.Room main=new Sonos.Room("RINCON_A","Kitchen","192.168.1.35","RINCON_A");
        Sonos.Room other=new Sonos.Room("RINCON_B","Living Room","192.168.1.42","RINCON_A");
        house.rooms=Arrays.asList(main,other);
        house.selected=main.id;
        assertNull(house.listener);
        StreamControls.roomFeedback(context,28);
        assertEquals("Sonos  ·  28%  ·  Kitchen + 1", ShadowToast.getTextOfLatestToast());
        for (int i=30;i<=60;i+=2) StreamControls.roomFeedback(context,i);
        assertEquals(1,ShadowToast.shownToastCount());
        advance(200);
        assertEquals("Sonos  ·  60%  ·  Kitchen + 1", ShadowToast.getTextOfLatestToast());
        house.listener=()->{};
        advance(500);
        StreamControls.roomFeedback(context,new Sonos.Room("RINCON_C","Office","192.168.1.54","RINCON_C"),7);
        assertEquals("Sonos  ·  7%  ·  Office", ShadowToast.getTextOfLatestToast());
        house.listener=null;
        advance(2500);
    }

    @Test public void streamActionTargetsPhoneAndOnlyThisSession() {
        ServiceController<StreamService> controller=Robolectric.buildService(StreamService.class).create();
        StreamService service=controller.get();
        AudioManager audio=service.getSystemService(AudioManager.class);
        NotificationManager manager=service.getSystemService(NotificationManager.class);
        Sonos.Room room=new Sonos.Room("RINCON_A","Kitchen","192.168.1.35","RINCON_A");
        House house=House.get(service);
        house.rooms=Arrays.asList(room);
        house.selected=room.id;
        house.levels.put(room.id,32);
        house.prefs.edit().clear().apply();
        audio.setStreamVolume(MUSIC,5,0);
        StreamService.Session stream=new StreamService.Session(room,"192.168.1.7");
        StreamService.active=stream;
        StreamControls controls=new StreamControls(service,stream,
                ()->ReflectionHelpers.callInstanceMethod(service,"updateNotification"));
        ReflectionHelpers.setField(service,"session",stream);
        ReflectionHelpers.setField(service,"controls",controls);
        try {
            controls.start();
            Notification item=shadowOf(manager).getNotification(42);
            assertTrue(item.extras.getString(Notification.EXTRA_TITLE).contains("Kitchen"));
            assertTrue(item.extras.getString(Notification.EXTRA_TEXT).contains("32%"));
            assertEquals("Mute phone",item.actions[0].title);
            assertEquals("Stop",item.actions[1].title);
            Intent mute=shadowOf(item.actions[0].actionIntent).getSavedIntent();
            service.onStartCommand(new Intent(mute).putExtra("session",stream.started-1),0,2);
            assertFalse(StreamControls.phoneMuted(service));
            service.onStartCommand(mute,0,3);
            service.onStartCommand(mute,0,4);
            assertTrue(StreamControls.phoneMuted(service));
            assertEquals(Integer.valueOf(32),house.levels.get(room.id));
            assertFalse(StreamControls.autoMute(service));
            advance(600);
            item=shadowOf(manager).getNotification(42);
            assertEquals("Unmute phone",item.actions[0].title);
            assertTrue(item.extras.getString(Notification.EXTRA_TEXT).contains("Phone muted"));
            Intent unmute=shadowOf(item.actions[0].actionIntent).getSavedIntent();
            service.onStartCommand(unmute,0,5);
            assertFalse(StreamControls.phoneMuted(service));
            assertEquals(5,audio.getStreamVolume(MUSIC));
            house.levels.put(room.id,48);
            advance(1300);
            item=shadowOf(manager).getNotification(42);
            assertTrue(item.extras.getString(Notification.EXTRA_TEXT).contains("48%"));
            // The asynchronous key handler also publishes a speaker-confirmed
            // update with the activity in the background.
            assertNull(house.listener);
            ReflectionHelpers.callInstanceMethod(controls,"complete",
                    ReflectionHelpers.ClassParameter.from(int.class,50));
            assertEquals("Sonos  ·  50%  ·  Kitchen",ShadowToast.getTextOfLatestToast());
            advance(600);
            item=shadowOf(manager).getNotification(42);
            assertTrue(item.extras.getString(Notification.EXTRA_TEXT).contains("50%"));
            // Some devices mute captured audio too. The protection also
            // applies to a manual mute while the signal is active.
            stream.status="Live";
            stream.signal=SystemClock.elapsedRealtime();
            StreamControls.togglePhoneMute(service);
            assertTrue(StreamControls.phoneMuted(service));
            advance(3200);
            assertFalse(StreamControls.phoneMuted(service));
            // Explicit unmute overrides automatic muting just for this stream.
            stream.signal=SystemClock.elapsedRealtime();
            StreamControls.autoMute(service,true);
            assertTrue(StreamControls.phoneMuted(service));
            StreamControls.togglePhoneMute(service);
            for (int i=0;i<8;i++) {
                stream.signal=SystemClock.elapsedRealtime();
                advance(300);
                assertFalse(StreamControls.phoneMuted(service));
            }
            assertTrue(StreamControls.autoMute(service));
            StreamControls.togglePhoneMute(service);
            assertTrue(StreamControls.phoneMuted(service));
        } finally {
            controller.destroy();
        }
        assertFalse(StreamControls.phoneMuted(service));
        assertEquals(5,audio.getStreamVolume(MUSIC));
        StreamControls.togglePhoneMute(service);
        assertFalse(StreamControls.phoneMuted(service));
    }
}
