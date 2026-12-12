package uk.smartdev.wave;

import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35)
public class CoverLookupTest {
    @Test public void gatedMatchingAndCache()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        String id="12345678-1234-1234-1234-123456789012";
        String json="{\"release-groups\":[{\"id\":\""+id+"\",\"title\":\"Islands\",\"primary-type\":\"Album\","
                +"\"artist-credit\":[{\"artist\":{\"name\":\"North Wind\"}}]}]}";
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        Bitmap.createBitmap(500,500,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,80,bytes);
        List<URL> requests=new ArrayList<>();
        String[] redirect={"https://ia123.us.archive.org/art.jpg"};
        URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy p){return openConnection(url);}
            @Override protected URLConnection openConnection(URL url){
                requests.add(url);
                boolean search="musicbrainz.org".equals(url.getHost());
                boolean archive="coverartarchive.org".equals(url.getHost());
                return new HttpURLConnection(url){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){
                        assertFalse(getInstanceFollowRedirects());
                        assertTrue(getRequestProperty("User-Agent").contains("github.com/smartdevuk/Wave"));
                        return archive || url.getHost().endsWith("spotifycdn.com")?307:200;
                    }
                    public String getHeaderField(String name){return name.equals("Location")?redirect[0]:null;}
                    public InputStream getInputStream(){
                        return new ByteArrayInputStream(search?json.getBytes(StandardCharsets.UTF_8):bytes.toByteArray());
                    }
                };
            }
        });
        assertNull(CoverLookup.find(app,"North Wind","Islands",()->false));
        assertNull(CoverLookup.find(app,"North Wind","x-file-cifs://private/share/album",()->true));
        assertNull(CoverLookup.find(app,"North Wind","Unknown album",()->true));
        assertTrue(requests.isEmpty());
        assertEquals(500,CoverLookup.find(app,"North Wind","Islands",()->true).getWidth());
        assertEquals(3,requests.size());
        assertTrue(URLDecoder.decode(requests.get(0).getQuery(),"UTF-8")
                .contains("releasegroup:\"Islands\" AND artist:\"North Wind\""));
        assertEquals("/release-group/"+id+"/front-500",requests.get(1).getPath());
        assertNotNull(CoverLookup.find(app,"North Wind","ISLANDS",()->true));
        assertNull(CoverLookup.find(app,"North Wind","Islands",()->false));
        assertEquals(3,requests.size());
        assertNull(CoverLookup.find(app,"South Wind","Islands",()->true));
        assertNull(CoverLookup.find(app,"South Wind","Islands",()->true));
        assertNull(CoverLookup.find(app,"North Wind","Islands Live",()->true));
        assertEquals(5,requests.size());
        File dir=new File(app.getCacheDir(),"album-covers");
        for(File f:dir.listFiles())assertTrue(f.setLastModified(1));
        redirect[0]="https://archive.org.example.org/redirect.jpg";
        assertNull(CoverLookup.find(app,"North Wind","Islands",()->true));
        assertEquals(7,requests.size());
        assertEquals("coverartarchive.org",requests.get(6).getHost());
        PopularAlbums chart=PopularAlbums.read(app);
        PopularAlbums.Cover cover=chart.cover("Rumours","Fleetwood Mac");
        assertNull(CoverLookup.thumbnail(app,cover,()->false));
        assertEquals(7,requests.size());
        assertNotNull(CoverLookup.thumbnail(app,cover,()->true));
        assertEquals(cover.thumbnail,requests.get(7).toString());
        assertNotNull(CoverLookup.thumbnail(app,cover,()->true));
        assertEquals(8,requests.size());
        // Chart thumbnails never follow a redirect, even when the new host is a valid archive.
        redirect[0]="https://archive.org/another.jpg";
        assertNull(CoverLookup.thumbnail(app,chart.cover("Junior H Tour","Junior H"),()->true));
        assertEquals(9,requests.size());
    }
}
