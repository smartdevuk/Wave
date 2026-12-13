package uk.smartdev.wave;

import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h765dp-xxhdpi")
public class WatchInSoYesTest {
    private View find(View v,String name){
        if(name.equals(String.valueOf(v.getContentDescription()))||
                v instanceof TextView&&name.contentEquals(((TextView)v).getText()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View item=find(group.getChildAt(i),name);
                if(item!=null)return item;
            }
        }
        return null;
    }
    @Test public void shareOnlyPrefillsAndBothActionsStayInsideSoYes(){
        House h=House.get(RuntimeEnvironment.getApplication());h.busy="Test";h.selected="RINCON_A";
        h.rooms=Arrays.asList(new Sonos.Room("RINCON_A","Lab","192.168.5.10","RINCON_A"),
                new Sonos.Room("RINCON_B","Studio","192.168.5.11","RINCON_A"));
        Intent fromPlayer=new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT,"https://youtu.be/AbC41_d-j6l?si=example");
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class,fromPlayer).setup()){
            MainActivity app=controller.get();
            View root=app.getWindow().getDecorView();
            EditText query=(EditText)find(root,"Search or paste a YouTube link");
            assertNotNull(query);
            assertEquals(VideoLinks.WATCH+"AbC41_d-j6l",query.getText().toString());
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
            assertNull(find(root,"Open YouTube"));assertNull(find(root,"Open ADiOS"));
            View action=find(root,"Watch in SoYes");
            for(String text:new String[]{"https://youtu.be/AbC41_d-j6l","a song & a film",""}){
                query.setText(text);assertTrue(action.performClick());
                Intent start=Shadows.shadowOf(app).getNextStartedActivity();
                assertNotNull(start);
                assertEquals(WebVideoActivity.class.getName(),start.getComponent().getClassName());
                assertEquals(VideoLinks.address(text),start.getDataString());
                assertEquals("RINCON_A",start.getStringExtra("room"));
                assertTrue(start.getStringArrayListExtra("members").containsAll(Arrays.asList("RINCON_A","RINCON_B")));
            }
            query.setText("https://unrelated.invalid/path");action.performClick();
            assertNotNull(query.getError());
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        }
    }
    @Test public void webTimingIsCappedAndDoesNotOverwriteLocalFilmDelay(){
        assertEquals(0,WebVideoActivity.clamp(-1000));
        assertEquals(1250,WebVideoActivity.clamp(1250));
        assertEquals(3000,WebVideoActivity.clamp(8000));
        assertNotEquals(VideoActivity.setting("lab"),WebVideoActivity.setting("lab"));
        assertNotEquals(WebVideoActivity.setting("lab"),WebVideoActivity.setting("other"));
    }
}
