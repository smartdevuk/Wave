package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Looper;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import uk.smartdev.wave.MusicCatalog.Entry;

/** No Activity or visible list row is required for a media session cover. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35,shadows=PlexSessionTest.FakeStore.class,instrumentedPackages="uk.smartdev.wave")
public class MediaCoverTest {
    private static void await(BooleanSupplier done)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(!done.getAsBoolean() && System.nanoTime()<end){
            Shadows.shadowOf(Looper.getMainLooper()).idle();Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    @Test public void sharesValidatedImagesAcrossMediaSessions()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences prefs=app.getSharedPreferences("wave",0);
        prefs.edit().putBoolean(Artwork.ONLINE,false).apply();
        Bitmap input=Bitmap.createBitmap(1024,512,Bitmap.Config.ARGB_8888);
        input.eraseColor(Color.MAGENTA);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        input.compress(Bitmap.CompressFormat.PNG,100,out);
        byte[] png=out.toByteArray();
        input.recycle();

        List<String> calls=new CopyOnWriteArrayList<>();
        URL.setURLStreamHandlerFactory(protocol->!protocol.startsWith("http")?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL u){throw new AssertionError();}
            @Override protected URLConnection openConnection(URL u,Proxy proxy){
                calls.add(u.toString());
                return new HttpURLConnection(u){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return 200;}
                    public InputStream getInputStream(){
                        if(u.getPath().equals("/identity")){
                            assertNull(getRequestProperty("X-Plex-Token"));
                            return new ByteArrayInputStream("<MediaContainer machineIdentifier='home'/>".getBytes());
                        }
                        assertEquals(u.getPath().startsWith("/library/")?"test-grant":null,
                                getRequestProperty("X-Plex-Token"));
                        return new ByteArrayInputStream(png);
                    }
                };
            }
        });
        List<Bitmap> images=new ArrayList<>();
        Consumer<Bitmap> ready=b->{
            assertSame(Looper.getMainLooper(),Looper.myLooper());
            assertNotNull(b);assertEquals(256,b.getWidth());assertEquals(128,b.getHeight());
            images.add(b);
        };
        String ep="https://8.8.8.8/episode.png",local="http://192.168.1.8:1400/getaa?cover=7";
        for(String bad:new String[]{local,"file:///etc/hosts","https://user@8.8.8.8/private",
                "https://8.8.8.8/image?X-Plex-Token=secret","wave-plex-art:secret/library/metadata/1/thumb"})
            MediaCover.load(app,bad,b->fail("Untrusted artwork"));
        MediaCover.load(app,ep,ready);
        MediaCover.load(app,local,ep,ready); // Rejected episode art falls back to the show.
        await(()->images.size()==2);
        assertEquals(Collections.singletonList(ep),calls);

        String uri="x-file-cifs://nas/library/a.mp3";
        LibraryIndex index=new LibraryIndex(app,null,(ip,id,offset,limit)->{
            boolean track=MusicCatalog.TRACKS.equals(id);
            if(!track && !MusicCatalog.ALBUMS.equals(id))return new MusicCatalog.Page(Collections.emptyList(),0,"0");
            Entry e=new Entry("entry",track?"Song":"Album","Band","Album",track?"":local,
                    track?uri:"",track?"track":"album",!track,90,1);
            return new MusicCatalog.Page(Collections.singletonList(e),1,"0");
        });
        try{
            index.start(new Sonos.Room("A","Office","192.168.1.8","A"),true);
            await(()->index.state().complete);
            MediaCover.music(app,"","","",uri,ready);
            await(()->images.size()==3);
            assertEquals(Arrays.asList(ep,local),calls);
        }finally{index.close();}
        assertNull(LibraryIndex.forMedia(null));
        MediaCover.music(app,local,"Band","Album",uri,ready);
        await(()->images.size()==4);
        assertEquals(2,calls.size());

        PlexConfig.Section library=new PlexConfig.Section(Sonos.parse("<Directory type='artist' key='8'/>").getDocumentElement());
        PlexConfig plex=PlexConfig.create("https://8.8.8.8:32400","home","Home","mobile","test-grant",
                library,Collections.emptyMap(),true,"10","Listener");
        plex.use(prefs);
        String ref=plex.art("/library/metadata/7/thumb"),song="wave-plex:"+plex.key+"/7.mp3";
        MediaCover.music(app,ref,"Band","Album",song,ready);
        await(()->images.size()==5);
        assertEquals(4,calls.size());
        assertEquals("https://8.8.8.8:32400/library/metadata/7/thumb",calls.get(3));
        MediaCover.music(app,ref,"Band","Album",song,b->fail("Artwork arrived after sign-out"));
        PlexConfig.disable(prefs,true);
        MediaCover.music(app,ref,"Band","Album",song,b->fail("Forgotten profile"));
        MediaCover.speaker(app,local,ready);
        await(()->images.size()==6);
        assertEquals(4,calls.size());
    }
}
