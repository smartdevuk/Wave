package uk.smartdev.wave;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import uk.smartdev.wave.MusicCatalog.Entry;

/** Real phone HTTP server and private cache. Only Plex, network address and hardware key are simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, shadows={PlexSessionTest.FakeStore.class,PlexMusicServiceTest.Lan.class},
        instrumentedPackages="uk.smartdev.wave")
public class PlexMusicServiceTest {
    @Implements(value=House.class,isInAndroidSdk=false)
    public static class Lan {
        @Implementation protected static String local(Context c){return "127.0.0.1";}
    }
    private static final String TOKEN="test-secret-media",PROFILE="1701";
    private final AtomicInteger files=new AtomicInteger();
    private final CountDownLatch offlineRequest=new CountDownLatch(1);
    private volatile boolean reboot;
    private String track(int n){
        return "<Track type='track' librarySectionID='8' ratingKey='"+n+"' title='Song "+n+
                "' grandparentTitle='A &amp; B' duration='240000'><Media><Part key='/library/parts/"+n+
                "/111/file.mp3'/></Media></Track>";
    }
    private static byte[] bytes(int n){return ("song-"+n+"-bytes").getBytes(StandardCharsets.US_ASCII);}
    private void plex(){
        URL.setURLStreamHandlerFactory(proto->!"https".equals(proto)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError();}
            protected URLConnection openConnection(URL u,Proxy proxy){
                return new HttpURLConnection(u){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){
                        if(!reboot)return 200;
                        offlineRequest.countDown();return 503;
                    }
                    public String getContentType(){return "audio/mpeg";}
                    public InputStream getInputStream(){
                        assertEquals("8.8.8.8",u.getHost());
                        String path=u.getPath(),token=getRequestProperty("X-Plex-Token"),xml;
                        if(path.equals("/identity")){
                            assertNull(token);xml="<MediaContainer machineIdentifier='server'/>";
                        }else{
                            assertEquals(TOKEN,token);
                            if(path.startsWith("/library/parts/")){
                                files.incrementAndGet();
                                return new ByteArrayInputStream(bytes(Integer.parseInt(path.split("/")[3])));
                            }
                            if(path.equals("/library/sections"))xml="<MediaContainer><Directory type='artist' key='8'/></MediaContainer>";
                            else if(path.equals("/library/sections/8/all"))xml="<MediaContainer>"+track(1)+track(2)+track(3)+track(4)+"</MediaContainer>";
                            else if(path.startsWith("/library/metadata/"))
                                xml="<MediaContainer>"+track(Integer.parseInt(path.split("/")[3]))+"</MediaContainer>";
                            else throw new AssertionError(path);
                        }
                        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    private void read(Entry queued,int n)throws IOException{
        HttpURLConnection speaker=(HttpURLConnection)new URL(queued.uri).openConnection(Proxy.NO_PROXY);
        speaker.setReadTimeout(5000);speaker.setRequestProperty("Range","bytes=3-");
        try {
            assertEquals(206,speaker.getResponseCode());
            assertEquals("audio/mpeg",speaker.getContentType());
            byte[] expected=bytes(n),actual=new byte[expected.length-3];
            try(DataInputStream in=new DataInputStream(speaker.getInputStream())){
                in.readFully(actual);assertEquals(-1,in.read());
            }
            assertArrayEquals(Arrays.copyOfRange(expected,3,expected.length),actual);
        }finally{speaker.disconnect();}
    }

    @Test public void firstSongAndTwoMorePlayThroughAnOutage()throws Exception{
        plex();
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences prefs=app.getSharedPreferences("wave",0);
        PlexConfig.Section library=new PlexConfig.Section(Sonos.parse("<Directory type='artist' key='8'/>").getDocumentElement());
        PlexConfig config=PlexConfig.create("https://8.8.8.8:32400","server","Family","phone",TOKEN,
                library,Collections.emptyMap(),true,PROFILE,"Family");
        config.use(prefs);
        Sonos.Room room=new Sonos.Room("RINCON_A","Kitchen","127.0.0.1","RINCON_A");
        List<Entry> songs=new PlexCatalog(config).browse("",MusicCatalog.TRACKS,0,20).items;
        ServiceController<PlexMusicService> c=Robolectric.buildService(PlexMusicService.class).create();
        try{
            PlexMusicService service=c.get();
            service.onStartCommand(new Intent(app,PlexMusicService.class),0,1);
            List<Entry> queue=PlexMusicService.prepare(app,config,room,songs,false);
            assertEquals(4,queue.size());
            for(int i=0;i<queue.size();i++){
                Entry item=queue.get(i);
                assertTrue(item.uri.matches("http://127[.]0[.]0[.]1:[0-9]+/[a-f0-9]{48}[.]mp3"));
                assertTrue(item.meta.contains("http-get:*:audio/mpeg:*"));
                assertTrue(item.meta.contains("A &amp; B"));
                for(String denied:new String[]{TOKEN,"wave-plex:","8.8.8.8","/library/",config.key})
                    assertFalse((item.meta+item.uri).contains(denied));
                assertEquals(songs.get(i).uri,PlexMusicService.original(item.uri).uri);
            }
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(PlexMusicService.cached(queue.get(2).uri)==null && System.nanoTime()<deadline)Thread.sleep(20);
            assertEquals(3,files.get());
            reboot=true;
            for(int i=0;i<3;i++)read(queue.get(i),i+1);
            assertTrue("Next song should be attempted during the outage",offlineRequest.await(5,TimeUnit.SECONDS));
            assertEquals(3,files.get());
            reboot=false;
            // The network worker runs on a real executor. Advance Android's
            // virtual clock across each retry until the next song is ready.
            deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(PlexMusicService.cached(queue.get(3).uri)==null && System.nanoTime()<deadline){
                SystemClock.sleep(1000);Thread.sleep(25);
            }
            assertNotNull("Fourth song should recover without a play command",PlexMusicService.cached(queue.get(3).uri));
            read(queue.get(3),4);
            assertEquals(4,files.get());
            File cached=PlexMusicService.cached(queue.get(0).uri);
            assertNotNull(cached);
            PlexMusicService.end(service);
            assertNull(PlexMusicService.original(queue.get(0).uri));
            assertFalse(cached.exists());
        }finally{c.destroy();}
    }
}
