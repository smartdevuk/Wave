package uk.smartdev.wave;

import android.content.res.AssetManager;
import java.util.zip.*;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** Drive the actual Music shelf, including previously clipped tiles, without internet access. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35,qualifiers="w400dp-h640dp-xxhdpi")
public class AlbumShelfTest {
    private static final String[][] ALBUMS={{"21","Adele"},{"AM","Arctic Monkeys"},
            {"÷ (Deluxe)","Ed Sheeran"},{"1989","Taylor Swift"},{"Rumours","Fleetwood Mac"}};
    private static final int SPEAKER=0xff33cc55;
    private final List<String> requests=new CopyOnWriteArrayList<>();

    private static byte[] image(int color){
        Bitmap b=Bitmap.createBitmap(180,180,Bitmap.Config.ARGB_8888);
        b.eraseColor(color);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG,100,out);
        return out.toByteArray();
    }

    // Offline source checkouts can exercise exactly the same asset-loading path with solid colours.
    private static void fixtures(MainActivity a)throws Exception{
        if(a.getAssets().list("picks").length>0)return;
        File zip=new File(a.getCacheDir(),"covers.apk");
        PopularAlbums catalog=PopularAlbums.read(a);
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(zip))){
            for(int i=0;i<ALBUMS.length;i++){
                PopularAlbums.Cover art=catalog.cover(ALBUMS[i][0],ALBUMS[i][1]);
                out.putNextEntry(new ZipEntry("assets/"+art.file()));
                out.write(image(0xff331188+0x291100*i));
                out.closeEntry();
            }
        }
        for(AssetManager assets:new HashSet<>(Arrays.asList(a.getAssets(),a.getApplicationContext().getAssets())))
            AssetManager.class.getMethod("addAssetPath",String.class).invoke(assets,zip.getAbsolutePath());
        assertEquals(ALBUMS.length,a.getAssets().list("picks").length);
    }
    private static String reply(String xml){
        String action=xml.split("<u:")[1].split(" ")[0];
        String body=result(action,xml);
        if("Browse".equals(action) && MusicCatalog.ALBUMS.equals(tag(xml,"ObjectID"))){
            StringBuilder data=new StringBuilder("<DIDL-Lite xmlns:dc='urn:dc' xmlns:upnp='urn:upnp'>");
            for(int i=0;i<ALBUMS.length;i++){
                data.append("<container id='A:ALBUM/").append(i).append("'><dc:title>").append(ALBUMS[i][0])
                    .append("</dc:title><dc:creator>").append(ALBUMS[i][1]).append("</dc:creator>");
                if(i<2)data.append("<upnp:albumArtURI>/getaa?img=").append(i).append("</upnp:albumArtURI>");
                data.append("<upnp:class>object.container.album.musicAlbum</upnp:class></container>");
            }
            body="<Result>"+Sonos.escaped(data.append("</DIDL-Lite>").toString())+"</Result><NumberReturned>"+
                    ALBUMS.length+"</NumberReturned><TotalMatches>"+ALBUMS.length+"</TotalMatches>";
        }
        return "<s:Envelope xmlns:s='urn:soap'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+
                body+"</u:"+action+"Response></s:Body></s:Envelope>";
    }
    private void speaker(){
        byte[] local=image(SPEAKER);
        URL.setURLStreamHandlerFactory(protocol->!protocol.startsWith("http")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u,Proxy p){return openConnection(u);}
            protected URLConnection openConnection(URL u){
                boolean soap=u.getPath().endsWith("/Control");
                if(!soap)requests.add(u.toString());
                return new HttpURLConnection(u){
                    final ByteArrayOutputStream payload=new ByteArrayOutputStream();
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public int getResponseCode(){return soap || "img=0".equals(u.getQuery())?200:404;}
                    public OutputStream getOutputStream(){return payload;}
                    public InputStream getInputStream()throws IOException{
                        return new ByteArrayInputStream(soap?reply(payload.toString("UTF-8")).getBytes("UTF-8"):local);
                    }
                };
            }
        });
    }

    private static void draw(View root){
        root.measure(View.MeasureSpec.makeMeasureSpec(1200,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY));
        root.layout(0,0,1200,1920);
        root.getViewTreeObserver().dispatchOnPreDraw();
    }

    private void checkShelf(MainActivity a,View root)throws Exception{
        draw(root);
        View first=find(root,"21 Adele",null);
        HorizontalScrollView shelf=(HorizontalScrollView)first.getParent().getParent();
        ScrollView page=(ScrollView)find(root,null,ScrollView.class);
        Rect area=new Rect();
        page.offsetDescendantRectToMyCoords(shelf,area);
        page.scrollTo(0,area.top-170);
        assertTrue(page.getScrollY()>0);
        assertTrue(shelf.getChildAt(0).getWidth()>shelf.getWidth());
        int furthest=0;
        for(int i=0;i<ALBUMS.length;i++){
            String[] item=ALBUMS[i];
            View card=find(root,item[0]+" "+item[1],null);
            ImageView image=(ImageView)find(card,null,ImageView.class);
            assertNotNull(item[0],image);
            shelf.scrollTo(card.getLeft(),0);
            furthest=Math.max(furthest,shelf.getScrollX());
            boolean speakerImage=i==0;
            await(()->{
                draw(root);
                if(!image.getGlobalVisibleRect(area) || image.getDrawable()==null)return false;
                // A bundled cover can appear before the speaker responds.
                return !speakerImage || ((BitmapDrawable)image.getDrawable()).getBitmap().getPixel(20,20)==SPEAKER;
            });
            if(i==1)await(()->requests.contains("http://192.168.5.12:1400/getaa?img=1"));
            if(!speakerImage){
                Bitmap actual=((BitmapDrawable)image.getDrawable()).getBitmap();
                PopularAlbums.Cover ref=PopularAlbums.read(a).cover(item[0],item[1]);
                try(InputStream in=a.getAssets().open(ref.file())){
                    Bitmap expected=BitmapFactory.decodeStream(in);
                    assertTrue(item[0],expected.sameAs(actual));
                }
            }
        }
        assertTrue(furthest>0);
    }

    @Test public void offlineCarouselAndReshuffle()throws Exception{
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            fixtures(a);speaker();
            a.house.prefs.edit().putBoolean(Artwork.ONLINE,false).apply();
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            View root=a.getWindow().getDecorView();
            click(root,"Music");
            await(()->a.musicIndex().state().complete && find(root,"Show other albums",null)!=null);
            checkShelf(a,root);
            click(root,"Show other albums");
            checkShelf(a,root);
            assertTrue(requests.stream().allMatch(u->u.startsWith("http://192.168.5.12:1400/")));
        }
    }
}
