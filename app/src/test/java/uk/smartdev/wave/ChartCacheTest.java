package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ChartCacheTest {
    @Test public void oneResponseServesThreeFiltersAndOfflineCopyIsLabelled()throws Exception{
        AtomicInteger calls=new AtomicInteger();
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u) {
                return new HttpURLConnection(u){
                    public void disconnect(){}
                    public void connect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return calls.incrementAndGet()==1?200:503;}
                    public InputStream getInputStream(){
                        String data="{feed:{results:[{name:'New',artistName:'First',releaseDate:'"+
                            java.time.LocalDate.now()+"'},{name:'Old',artistName:'Second',releaseDate:'1991-06-25'}]}}";
                        return new ByteArrayInputStream(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                };
            }
        });
        android.content.Context app=RuntimeEnvironment.getApplication();
        assertEquals(2,HitCharts.read(app,HitCharts.LIVE,true).songs.size());
        assertEquals(1,HitCharts.read(app,HitCharts.LIVE+1).songs.size());
        assertEquals(1,HitCharts.read(app,HitCharts.LIVE+2).songs.size());
        assertEquals(1,calls.get());
        File cached=new File(app.getCacheDir(),"gb-top-songs.json");
        assertTrue(cached.setLastModified(System.currentTimeMillis()-86400000L));
        assertTrue(HitCharts.read(app,HitCharts.LIVE).note.contains("Saved chart"));
        assertEquals(2,calls.get());
        assertTrue(cached.setLastModified(System.currentTimeMillis()-9L*86400000));
        assertThrows(IOException.class,()->HitCharts.read(app,HitCharts.LIVE));
    }
}
