package uk.smartdev.wave;

import android.content.Context;
import android.content.Intent;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.MusicCatalog.Entry;

/** Hold Plex mid-song until a simulated speaker receives audio over the real HTTP relay. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, shadows={PlexSessionTest.FakeStore.class,PlexMusicServiceTest.Lan.class},
        instrumentedPackages="uk.smartdev.wave")
public class PlexProgressiveTest {
    private static final int PREFIX=512*1024;
    private static final String PART="/library/parts/7/111/file.mp3";
    private static final String TRACK="<MediaContainer><Track type='track' librarySectionID='8' "+
            "ratingKey='7' title='Song' duration='240000'><Media><Part key='"+PART+
            "'/></Media></Track></MediaContainer>";
    private final byte[] audio=new byte[4*1024*1024];
    private final CountDownLatch stalled=new CountDownLatch(1),resume=new CountDownLatch(1);
    private final AtomicInteger transfers=new AtomicInteger();

    private final class SlowTrack extends InputStream {
        int pos;
        @Override public int read(byte[] b,int off,int len)throws IOException{
            if(len==0)return 0;
            if(pos==audio.length)return -1;
            if(pos==PREFIX){
                stalled.countDown();
                try{
                    if(!resume.await(30,TimeUnit.SECONDS))throw new IOException("Speaker did not request audio");
                }catch(InterruptedException cancelled){
                    Thread.currentThread().interrupt();throw new InterruptedIOException();
                }
            }
            int count=Math.min(len,(pos<PREFIX?PREFIX:audio.length)-pos);
            System.arraycopy(audio,pos,b,off,count);pos+=count;
            return count;
        }
        @Override public int read()throws IOException{
            byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
        }
    }

    private void install(){
        new Random(8397).nextBytes(audio);
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError();}
            protected URLConnection openConnection(URL u,Proxy proxy){
                String path=u.getPath();
                return new HttpURLConnection(u){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return 200;}
                    public long getContentLengthLong(){return PART.equals(path)?audio.length:-1;}
                    public String getContentType(){return PART.equals(path)?"audio/mpeg":"application/xml";}
                    public InputStream getInputStream(){
                        String xml;
                        if(PART.equals(path)){transfers.incrementAndGet();return new SlowTrack();}
                        if("/identity".equals(path))xml="<MediaContainer machineIdentifier='server'/>";
                        else if("/library/sections".equals(path))
                            xml="<MediaContainer><Directory type='artist' key='8'/></MediaContainer>";
                        else if("/library/sections/8/all".equals(path) || "/library/metadata/7".equals(path))xml=TRACK;
                        else throw new AssertionError(path);
                        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    private static HttpURLConnection speaker(String url)throws IOException{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(3000);c.setReadTimeout(5000);
        return c;
    }

    @Test public void startsAndSeeksBeforePlexFinishes()throws Exception{
        install();
        Context app=RuntimeEnvironment.getApplication();
        PlexConfig.Section library=new PlexConfig.Section(Sonos.parse("<Directory type='artist' key='8'/>").getDocumentElement());
        PlexConfig config=PlexConfig.create("https://8.8.8.8:32400","server","Music","phone","test-grant",
                library,Collections.emptyMap(),true,"10","Listener");
        config.use(app.getSharedPreferences("wave",0));
        Sonos.Room room=new Sonos.Room("RINCON_A","Kitchen","127.0.0.1","RINCON_A");
        List<Entry> songs=new PlexCatalog(config).browse("",MusicCatalog.TRACKS,0,20).items;
        ServiceController<PlexMusicService> c=Robolectric.buildService(PlexMusicService.class).create();
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try{
            c.get().onStartCommand(new Intent(app,PlexMusicService.class),0,1);
            Future<List<Entry>> prepare=worker.submit(()->PlexMusicService.prepare(app,config,room,songs,false));
            assertTrue("Plex should reach the first 512 KiB",stalled.await(10,TimeUnit.SECONDS));
            String url=prepare.get(5,TimeUnit.SECONDS).get(0).uri;
            assertNull("Waveform cache must exclude partial files",PlexMusicService.cached(url));

            HttpURLConnection head=speaker(url);
            try{
                head.setRequestMethod("HEAD");
                assertEquals(200,head.getResponseCode());
                assertEquals(audio.length,head.getContentLengthLong());
                assertEquals("bytes",head.getHeaderField("Accept-Ranges"));
            }finally{head.disconnect();}

            HttpURLConnection play=speaker(url);
            try{
                assertEquals(200,play.getResponseCode());
                assertEquals(audio.length,play.getContentLengthLong());
                try(DataInputStream in=new DataInputStream(play.getInputStream())){
                    byte[] received=new byte[audio.length];
                    in.readFully(received,0,PREFIX);
                    assertArrayEquals(Arrays.copyOf(audio,PREFIX),Arrays.copyOf(received,PREFIX));
                    // A second request can seek within the prefix while the first waits for more.
                    HttpURLConnection seek=speaker(url);
                    try{
                        seek.setRequestProperty("Range","bytes=300001-300099");
                        assertEquals(206,seek.getResponseCode());
                        assertEquals("bytes 300001-300099/"+audio.length,seek.getHeaderField("Content-Range"));
                        byte[] range=new byte[99];
                        try(DataInputStream slice=new DataInputStream(seek.getInputStream())){
                            slice.readFully(range);assertEquals(-1,slice.read());
                        }
                        assertArrayEquals(Arrays.copyOfRange(audio,300001,300100),range);
                    }finally{seek.disconnect();}
                    assertNull(PlexMusicService.cached(url));
                    resume.countDown();
                    in.readFully(received,PREFIX,received.length-PREFIX);
                    assertEquals(-1,in.read());
                    assertArrayEquals(audio,received);
                }
            }finally{play.disconnect();}
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(PlexMusicService.cached(url)==null && System.nanoTime()<deadline)Thread.sleep(10);
            File cached=PlexMusicService.cached(url);
            assertNotNull(cached);
            assertArrayEquals(audio,Files.readAllBytes(cached.toPath()));
            assertEquals("One shared Plex transfer",1,transfers.get());
        }finally{
            resume.countDown();worker.shutdownNow();c.destroy();
        }
    }
}
