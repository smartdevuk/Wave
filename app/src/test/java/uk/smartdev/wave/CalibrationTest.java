package uk.smartdev.wave;

import android.app.Activity;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.TextView;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static uk.smartdev.wave.ScreenTest.get;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class CalibrationTest {
    private void advance(int millis){
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(millis,TimeUnit.MILLISECONDS);
    }

    @Test public void checkUsesActualCueTimeAndRequiresConfirmation() throws Exception {
        try(org.robolectric.android.controller.ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            AtomicInteger chosen=new AtomicInteger(-1);
            SyncClock.Cue cue=new SyncClock.Cue();
            short[] buffer=new short[SyncClock.FRAME*2];
            DelayTest test=new DelayTest(c.get(),cue,()->true,chosen::set);
            TextView use=(TextView)get(test,"action");
            TextView verify=(TextView)get(test,"check");
            use.performClick();
            for(int n=0;n<3;n++){
                if(n!=0)advance(850);
                assertEquals("I hear it",use.getText());
                cue.mix(buffer,SystemClock.elapsedRealtime());
                advance(980);
                use.performClick();
            }
            assertEquals("Use 800 ms",use.getText());
            verify.performClick();
            assertFalse(use.isEnabled());
            advance(96);
            cue.mix(buffer,SystemClock.elapsedRealtime());
            advance(770);
            assertEquals("Listen…",verify.getText());
            advance(40);
            assertEquals("Now",verify.getText());
            advance(560);
            assertTrue(use.isEnabled());
            ((TextView)get(test,"later")).performClick();
            assertEquals("Use 850 ms",use.getText());
            assertEquals(-1,chosen.get());
            use.performClick();
            assertEquals(850,chosen.get());
            assertEquals(-1,cue.start());
        }
    }

    @Test public void leavingTheScreenCancelsPendingCues() throws Exception {
        try(org.robolectric.android.controller.ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            SyncClock.Cue cue=new SyncClock.Cue();
            DelayTest test=new DelayTest(c.get(),cue,()->true,n->fail("Should not be accepted"));
            ((TextView)get(test,"action")).performClick();
            test.close();
            advance(9500);
            cue.mix(new short[SyncClock.FRAME*2],SystemClock.elapsedRealtime());
            assertEquals(-1,cue.start());
        }
    }
}
