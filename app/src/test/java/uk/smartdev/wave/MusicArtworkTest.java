package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** A speaker with cover art only on the second track of a two-track album. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35,qualifiers="w400dp-h900dp-xxhdpi")
public class MusicArtworkTest {
    private final List<String> urls=new CopyOnWriteArrayList<>();
    private static final String ROOT="http://192.168.5.12:1400/getaa?img=";
    private static final String FILE="x-file-cifs://media/music/0.mp3";
    private void emulate(){
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,bytes);
        URL.setURLStreamHandlerFactory(protocol->!protocol.startsWith("http")?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL u,Proxy p){return openConnection(u);}
            @Override protected URLConnection openConnection(URL u){
                boolean soap=u.getPath().endsWith("/Control");
                if(!soap)urls.add(u.toString());
                return new HttpURLConnection(u){
                    final ByteArrayOutputStream payload=new ByteArrayOutputStream();
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public int getResponseCode(){return u.toString().endsWith("bad")?404:200;}
                    public OutputStream getOutputStream(){return payload;}
                    public InputStream getInputStream()throws IOException{
                        String text;
                        if(soap){
                            String xml=payload.toString("UTF-8"),action=xml.split("<u:")[1].split(" ")[0];
                            String body=result(action,xml);
                            if("Browse".equals(action) && MusicCatalog.TRACKS.equals(tag(xml,"ObjectID"))){
                                String tags=Sonos.escaped("</dc:title><dc:creator>Artist</dc:creator><upnp:album>Lake</upnp:album>");
                                body=body.replace("Track 0"+Sonos.escaped("</dc:title>"),"Track 0"+tags)
                                        .replace("Track 1"+Sonos.escaped("</dc:title>"),"Track 1"+tags+
                                            Sonos.escaped("<upnp:albumArtURI>/getaa?img=other</upnp:albumArtURI>"));
                            }
                            text="<s:Envelope xmlns:s='urn:soap'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+body+"</u:"+action+"Response></s:Body></s:Envelope>";
                        }else if(u.getHost().equals("musicbrainz.org")){
                            text="{\"release-groups\":[{\"id\":\"11111111-1111-1111-1111-111111111111\",\"title\":\"Ocean\","
                                    +"\"artist-credit\":[{\"name\":\"Artist\"}]}]}";
                        }else return new ByteArrayInputStream(bytes.toByteArray());
                        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private static void toggle(View decor)throws Exception {
        click(decor,"Settings and help");
        ListView menu=ShadowAlertDialog.getLatestAlertDialog().getListView();
        for(int i=0;i<menu.getCount();i++){
            if(menu.getItemAtPosition(i).toString().startsWith("Online album artwork")){
                menu.performItemClick(null,i,i);
                AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
                confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                return;
            }
        }
        fail("Missing online artwork option");
    }
    @Test public void onlineByDefaultAndHonoursOptOut()throws Exception{
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            emulate();
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            View decor=a.getWindow().getDecorView();
            assertFalse(a.house.prefs.contains(Artwork.ONLINE));
            assertTrue(Artwork.onlineEnabled(a.house.prefs));
            toggle(decor);
            assertFalse(Artwork.onlineEnabled(a.house.prefs));
            boolean packed=a.getAssets().list("picks").length==100;
            click(decor,"Music");
            await(()->a.musicIndex().state().tracksComplete);
            assertEquals("Lake",a.musicIndex().trackFor(FILE).album);
            LinearLayout strip=a.row();
            PopularAlbums catalog=PopularAlbums.read(a);
            ImageView[] row=new ImageView[9];
            for(int i=0;i<row.length;i++)strip.addView(row[i]=new ImageView(a),120,120);
            a.addContentView(strip,new ViewGroup.LayoutParams(1080,300));
            Artwork.music(row[0],"","Artist","Lake","",40);
            Artwork.music(row[1],ROOT+"bad","","",FILE,40);
            Artwork.music(row[2],"","Artist","Ocean","",40);
            Artwork.music(row[3],ROOT+"original","The Weeknd","Starboy","",40);
            Artwork.music(row[4],"","Artist","Hidden","",40);
            row[4].setVisibility(View.GONE);
            Artwork.music(row[5],"","Ed Sheeran","÷ (Deluxe)","",40);
            Artwork.music(row[6],ROOT+"bad","Dua Lipa","Turnê Radical Optimism Brasil","",40);
            Artwork.music(row[7],"","Fleetwood Mac","Rumours (2004 Remaster)","",40);
            Artwork.music(row[8],"","Adele","21","",40);
            row[8].setVisibility(View.GONE);
            await(()->{ArtworkTest.draw(decor);return row[0].getDrawable()!=null &&
                    row[1].getDrawable()!=null && row[3].getDrawable()!=null;});
            assertTrue(urls.toString(),urls.contains(ROOT+"bad") && urls.contains(ROOT+"original"));
            assertEquals(1,Collections.frequency(urls,ROOT+"other"));
            assertNull(row[2].getDrawable());
            if(packed)await(()->{ArtworkTest.draw(decor);return row[5].getDrawable()!=null &&
                    row[6].getDrawable()!=null && row[7].getDrawable()!=null;});
            else assertNull(row[5].getDrawable());
            assertFalse(urls.stream().anyMatch(url->url.startsWith("https:")));
            toggle(decor);
            assertTrue(a.house.prefs.getBoolean(Artwork.ONLINE,false));
            await(()->{ArtworkTest.draw(decor);return row[2].getDrawable()!=null &&
                    row[5].getDrawable()!=null && row[6].getDrawable()!=null && row[7].getDrawable()!=null;});
            assertEquals(!packed,urls.contains(catalog.cover("÷","Ed Sheeran").thumbnail));
            assertEquals(!packed,urls.contains(catalog.cover("Turnê Radical Optimism Brasil","Dua Lipa").thumbnail));
            assertEquals(!packed,urls.contains(catalog.cover("Rumours","Fleetwood Mac").thumbnail));
            assertFalse(urls.contains(catalog.cover("Starboy","The Weeknd").thumbnail));
            assertFalse(urls.contains(catalog.cover("21","Adele").thumbnail));
            assertEquals(1,urls.stream().filter(url->url.contains("musicbrainz.org")).count());
            assertTrue(urls.stream().filter(url->url.startsWith("https:")).noneMatch(url->
                    url.contains("file-cifs") || url.contains("Hidden") || url.contains("Lake")));
            toggle(decor);
            assertFalse(a.house.prefs.getBoolean(Artwork.ONLINE,true));
            assertNull(row[2].getDrawable());
            if(packed)await(()->{ArtworkTest.draw(decor);return row[5].getDrawable()!=null &&
                    row[6].getDrawable()!=null && row[7].getDrawable()!=null;});
            else assertNull(row[5].getDrawable());
            assertNotNull(row[3].getDrawable());
        }
    }
}
