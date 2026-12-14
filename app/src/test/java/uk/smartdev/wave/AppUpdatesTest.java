package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.TextView;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h765dp-xxhdpi")
public final class AppUpdatesTest {
    private static final String JSON="{\"tag_name\":\"v3.12.0\",\"draft\":false,\"prerelease\":false,\"html_url\":\"https://example.invalid\"}";
    @Test public void ignoresUnpublishedReleasesAndComparesNumbers()throws Exception{
        assertEquals("3.12.0",AppUpdates.parse(JSON));
        assertTrue(AppUpdates.newer("3.10.0","3.2.9"));
        assertTrue(AppUpdates.newer("4.0.0","3.99.22"));
        assertFalse(AppUpdates.newer("3.2.10","3.10.0"));
        assertFalse(AppUpdates.newer("3.2.0","3.2.0"));
        assertFalse(AppUpdates.newer("3.2.1","local build"));
        for(String invalid:new String[]{JSON.replace("false","true"),"{}","[]",JSON+"x",
                JSON.replace("v3.12.0","v3.12.0-rc"),JSON.replace("v3.12.0","v03.2.0"),JSON.replace("v3.12.0","v3.2.0/x")})
            assertThrows(IOException.class,()->AppUpdates.parse(invalid));
        assertEquals(0,AppUpdates.remaining(4000,5000));
        assertEquals(0,AppUpdates.remaining(AppUpdates.DAY+5000,5000));
        assertEquals(123,AppUpdates.remaining(AppUpdates.DAY+5000-123,5000));
    }
    private static TextView text(View v,String start){
        if(v instanceof TextView&&((TextView)v).getText().toString().startsWith(start))return (TextView)v;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){
                TextView child=text(g.getChildAt(i),start);
                if(child!=null)return child;
            }
        }
        return null;
    }
    private static void idle(int ms){Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}
    @Test public void manualDailyAndOfflineChecksStaySeparate()throws Exception{
        House.get(RuntimeEnvironment.getApplication()).busy="Test";
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            AtomicInteger calls=new AtomicInteger();
            AppUpdates updates=new AppUpdates(a,Runnable::run,()->{
                if(calls.incrementAndGet()>1)throw new IOException("offline");
                return AppUpdates.parse(JSON);
            });
            assertEquals("3.5.0",updates.installed);
            updates.start();idle(3000);
            assertEquals(0,calls.get());
            updates.enable(true);
            updates.stop();idle(3100);
            assertEquals(0,calls.get());
            updates.start();idle(3000);
            assertEquals(1,calls.get());
            assertTrue(updates.available());
            updates.stop();updates.start();idle(3500);
            assertEquals(1,calls.get());
            updates.show();idle(20);
            AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
            View v=d.getWindow().getDecorView();
            assertNotNull(text(v,"SoYes 3.12.0 is available"));
            text(v,"View release on GitHub").performClick();idle(10);
            Intent intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(AppUpdates.PAGE+"/tag/v3.12.0",intent.getDataString());
            text(v,"Check for updates").performClick();idle(10);
            assertEquals(2,calls.get());
            assertTrue(updates.available());
            assertNotNull(text(v,"Couldn’t check GitHub"));
            CheckBox toggle=(CheckBox)text(v,"Check daily");
            assertTrue(toggle.isChecked());
            toggle.performClick();
            assertFalse(a.house.prefs.getBoolean(AppUpdates.AUTO,true));
            updates.destroy();
        }
    }
    @Test public void updatesAreEasyToFindAndOpeningSettingsMakesNoRequest(){
        House.get(RuntimeEnvironment.getApplication()).busy="Test";
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            ScreenTest.action(a.getWindow().getDecorView(),"Settings and help").performClick();
            idle(20);
            ListView list=ShadowAlertDialog.getLatestAlertDialog().getListView();
            assertTrue(list.getItemAtPosition(2).toString().startsWith("Updates"));
            list.performItemClick(null,2,2);idle(30);
            View box=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertNotNull(text(box,"Check for updates"));
            assertFalse(((CheckBox)text(box,"Check daily")).isChecked());
            assertFalse(a.house.prefs.contains(AppUpdates.LAST));
        }
    }
}
