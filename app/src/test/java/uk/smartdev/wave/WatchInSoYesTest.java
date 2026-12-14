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
    private void checkNative(View v){
        assertFalse(v instanceof android.webkit.WebView);
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)checkNative(group.getChildAt(i));
        }
    }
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
    @Test public void rotatingWithAnEditedLinkKeepsTheTimeAndDoesNotPlay(){
        House h=House.get(RuntimeEnvironment.getApplication());
        h.busy="Test";
        Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT,VideoLinks.WATCH+"AbC41_d-j6l?t=3");
        String edited=VideoLinks.WATCH+"AbC41_d-j6l?t=38";
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class,share).setup()){
            EditText field=controller.get().findViewById(R.id.video_query);
            field.setText(edited);field.setSelection(edited.length()-1);
            controller.recreate();
            MainActivity app=controller.get();
            field=app.findViewById(R.id.video_query);
            assertEquals(edited,field.getText().toString());
            assertEquals(edited.length()-1,field.getSelectionStart());
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
            field.setText("");
            controller.recreate();
            EditText empty=controller.get().findViewById(R.id.video_query);
            assertEquals("",empty.getText().toString());
        }finally{h.busy="";}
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
            View action=find(root,"Open video");
            assertNotNull(action);
            assertNotNull(find(root,"Paste"));
            assertNotNull(find(root,"Clear"));
            checkNative(root);
            for(String text:new String[]{"https://youtu.be/AbC41_d-j6l","https://youtube.com/shorts/AbC41_d-j6l?t=3m4s"}){
                query.setText(text);assertTrue(action.performClick());
                Intent start=Shadows.shadowOf(app).getNextStartedActivity();
                assertNotNull(start);
                assertEquals(VideoActivity.class.getName(),start.getComponent().getClassName());
                assertNull(start.getData());
                assertEquals(VideoLinks.parse(text).link(),start.getStringExtra("youtube"));
                assertEquals("RINCON_A",start.getStringExtra("room"));
                assertTrue(start.getStringArrayListExtra("members").containsAll(Arrays.asList("RINCON_A","RINCON_B")));
            }
            query.setText("A band on stage");
            assertNotNull(find(root,"Search YouTube"));
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
            find(root,"Clear").performClick();
            assertEquals("",query.getText().toString());
            query.setText("https://unrelated.invalid/path");action.performClick();
            assertNotNull(query.getError());
            assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        }
    }
    @Test public void onlineTimingIsCappedAndDoesNotOverwriteLocalFilmDelay(){
        assertEquals(0,YouTube.clamp(-1000));
        assertEquals(1250,YouTube.clamp(1250));
        assertEquals(5400,YouTube.clamp(5400));
        assertEquals(7000,YouTube.clamp(8000));
        assertNotEquals(VideoActivity.setting("lab"),YouTube.setting("lab"));
        assertNotEquals(YouTube.setting("lab"),YouTube.setting("other"));
    }
}
