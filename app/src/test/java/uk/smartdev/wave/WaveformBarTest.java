package uk.smartdev.wave;

import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.widget.TextView;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static uk.smartdev.wave.ScreenTest.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35,qualifiers="w342dp-h725dp-xxhdpi")
public class WaveformBarTest {
    private static void touch(WaveformBar bar,int action,float where){
        long t=SystemClock.uptimeMillis();
        MotionEvent e=MotionEvent.obtain(t,t,action,bar.getWidth()*where,bar.getHeight()/2f,0);
        try{assertTrue(bar.dispatchTouchEvent(e));}finally{e.recycle();}
    }
    private static void drag(WaveformBar bar){
        touch(bar,MotionEvent.ACTION_DOWN,.2f);
        touch(bar,MotionEvent.ACTION_MOVE,.6f);
        assertTrue(bar.isPressed());
    }
    @Test public void onlySeekOnReleaseOfSameTrack()throws Exception {
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS);
            List<String> sent=new CopyOnWriteArrayList<>();
            URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler(){
                @Override protected URLConnection openConnection(URL url,Proxy p){return openConnection(url);}
                @Override protected URLConnection openConnection(URL url){
                    return new HttpURLConnection(url){
                        final ByteArrayOutputStream request=new ByteArrayOutputStream();
                        public void connect(){}
                        public void disconnect(){}
                        public boolean usingProxy(){return false;}
                        public int getResponseCode(){return 200;}
                        public OutputStream getOutputStream(){return request;}
                        public InputStream getInputStream() throws IOException{
                            String xml=request.toString("UTF-8");
                            if(xml.contains("<u:Seek "))sent.add("Seek");
                            return new ByteArrayInputStream("<root/>".getBytes("UTF-8"));
                        }
                    };
                }
            });
            call(a,"chooseTab",1);
            SonosScreen screen=(SonosScreen)get(a,"sonos");
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            set(screen,"polling",true);set(screen,"selected","RINCON_A|192.168.5.12");
            Sonos.Now now=new Sonos.Now();
            now.title="Episode";now.state="PAUSED_PLAYBACK";now.duration=7974;now.position=4040;
            now.uri="https://example.org/a.mp3";now.track=1;
            set(screen,"now",now);
            screen.refresh();
            View root=a.getWindow().getDecorView();
            int w=a.dp(342),h=a.dp(725);
            root.measure(spec(w),spec(h));root.layout(0,0,w,h);
            WaveformBar bar=(WaveformBar)get(screen,"scrub");
            assertTrue(bar.getWidth()>a.dp(200));assertEquals(4040,bar.getProgress());
            assertNotNull(action(root,"Add or remove rooms"));
            assertNotNull(action(root,"Show room mixer"));
            for(String name:new String[]{"elapsed","duration"}){
                TextView label=(TextView)get(screen,name);
                assertEquals(7,label.getText().length());
                assertTrue(label.getPaint().measureText(label.getText().toString())<=label.getWidth()+1);
            }
            assertFalse(bar.measured());
            bar.setPeaks(new float[]{.35f,1,.85f,.1f});
            assertTrue(bar.measured());
            drag(bar);
            assertTrue(bar.getProgress()>4500);
            touch(bar,MotionEvent.ACTION_CANCEL,.6f);
            assertEquals(4040,bar.getProgress());assertFalse((Boolean)get(screen,"changing"));
            drag(bar);
            now.track=2;now.uri="https://example.org/b.mp3";now.position=3;now.duration=120;
            call(screen,"draw");
            touch(bar,MotionEvent.ACTION_UP,.65f);
            assertEquals(3,bar.getProgress());assertEquals(120,bar.getMax());assertFalse(bar.measured());
            assertTrue(sent.isEmpty());assertFalse((Boolean)get(screen,"changing"));
            drag(bar);assertFalse((Boolean)get(screen,"changing"));
            touch(bar,MotionEvent.ACTION_UP,.5f);
            assertEquals(60,now.position);
            awaitCommand(sent,"Seek",screen);
            assertEquals(1,sent.size());
            touch(bar,MotionEvent.ACTION_DOWN,.25f);
            touch(bar,MotionEvent.ACTION_UP,.25f);
            assertEquals(30,now.position,1);
            awaitCommand(sent,"Seek",screen);
            assertEquals(2,sent.size());
            now.uri="x-rincon-mp3radio://radio";call(screen,"draw");
            assertEquals(View.GONE,((View)get(screen,"timeline")).getVisibility());
            now.uri="x-sonos-htastream:RINCON_A:spdif";call(screen,"draw");
            assertEquals(View.GONE,((View)get(screen,"timeline")).getVisibility());
        }
    }
}
