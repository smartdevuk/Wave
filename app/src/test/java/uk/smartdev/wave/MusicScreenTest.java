package uk.smartdev.wave;

import android.os.Looper;
import android.view.*;
import android.widget.*;
import android.app.AlertDialog;
import java.net.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

/** Emulates an indexed speaker that sends short pages. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, qualifiers="w342dp-h740dp-xxhdpi")
public class MusicScreenTest {
    private final List<String> log=new CopyOnWriteArrayList<>();
    private final AtomicReference<String> lastBrowse=new AtomicReference<>("");
    private static String tag(String xml,String field) {
        return xml.split("<"+field+">",2)[1].split("</"+field+">",2)[0];
    }
    private String result(String action, String xml) {
        if ("Browse".equals(action)) {
            String id=tag(xml,"ObjectID"); lastBrowse.set(id);
            if(id.equals("Q:0"))return "<TotalMatches>14</TotalMatches><NumberReturned>1</NumberReturned>";
            int start=Integer.parseInt(tag(xml,"StartingIndex"));
            boolean meta=xml.contains("BrowseMetadata"), albums=meta || id.startsWith("A:ALBUM") && !id.contains("/");
            int total=meta?1:albums?9:4, count=Math.min(3,total-start);
            StringBuilder didl=new StringBuilder("<DIDL-Lite xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/'>");
            for(int i=start;i<start+count;i++) didl.append(albums?
                    "<container id='A:ALBUM/"+i+"' parentID='A:ALBUM'><dc:title>Record "+i+"</dc:title><dc:creator>Test band</dc:creator><upnp:class>object.container.album.musicAlbum</upnp:class><res>x-rincon-playlist:RINCON_A#A:ALBUM/"+i+"</res></container>":
                    "<item id='S:/file"+i+"'><dc:title>Track "+i+"</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class><res>x-file-cifs://media/music/"+i+".mp3</res></item>");
            didl.append("</DIDL-Lite>");
            return "<Result>"+Sonos.escaped(didl.toString())+"</Result><NumberReturned>"+count+"</NumberReturned><TotalMatches>"+total+"</TotalMatches>";
        }
        if ("GetZoneGroupState".equals(action)) return "<ZoneGroupState>"+Sonos.escaped(
                "<ZoneGroups><ZoneGroup Coordinator='RINCON_A'><ZoneGroupMember UUID='RINCON_A' Location='http://192.168.5.12:1400/abc' ZoneName='Kitchen'/></ZoneGroup></ZoneGroups>")+"</ZoneGroupState>";
        if ("GetMediaInfo".equals(action))return "<CurrentURI>x-rincon-queue:RINCON_A#0</CurrentURI>";
        if ("AddMultipleURIsToQueue".equals(action))
            return "<FirstTrackNumberEnqueued>11</FirstTrackNumberEnqueued><NumTracksAdded>4</NumTracksAdded>";
        if ("AddURIToQueue".equals(action))
            return "<FirstTrackNumberEnqueued>7</FirstTrackNumberEnqueued><NumTracksAdded>4</NumTracksAdded>";
        return "";
    }
    private void install() {
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler() {
            public URLConnection openConnection(URL u,Proxy p){return openConnection(u);}
            protected URLConnection openConnection(URL u) {
                return new HttpURLConnection(u) {
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return out;}
                    public InputStream getInputStream()throws IOException{
                        String xml=out.toString("UTF-8");
                        String action=xml.split("<u:")[1].split(" ")[0];
                        log.add(action);
                        String full="<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+result(action,xml)+"</u:"+action+"Response></s:Body></s:Envelope>";
                        return new ByteArrayInputStream(full.getBytes("UTF-8"));
                    }
                };
            }
        });
    }
    private static View find(View root,String desc,Class<?> cls) {
        if ((cls!=null && cls.isInstance(root)) || (desc!=null && desc.contentEquals(String.valueOf(root.getContentDescription())))) return root;
        if(root instanceof ViewGroup) for(int i=0;i<((ViewGroup)root).getChildCount();i++) {
            View v=find(((ViewGroup)root).getChildAt(i),desc,cls); if(v!=null)return v;
        }
        return null;
    }
    private static void await(BooleanSupplier ready) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        do {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if(ready.getAsBoolean())return;
            Thread.sleep(10);
        } while(System.nanoTime()<until);
        fail("Timed out waiting for music UI");
    }
    private static void click(View root,String desc) throws Exception {
        await(()->find(root,desc,null)!=null);
        assertTrue(desc,find(root,desc,null).performClick());
    }
    private static int tab(MainActivity a){
        try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("tab");f.setAccessible(true);return f.getInt(a);}
        catch(Exception e){throw new AssertionError(e);}
    }
    @Test public void browseSearchPlayAndQueue() throws Exception {
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            install();
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            View root=a.getWindow().getDecorView();
            click(root,"Music");
            click(root,"Albums");
            click(root,"Next page");
            await(()->find(root,"Record 3 Test band",null)!=null);
            click(root,"Previous page");
            click(root,"Record 0 Test band");
            click(root,"Add to queue");
            await(()->log.contains("AddURIToQueue"));
            assertFalse(log.contains("SetAVTransportURI"));
            await(()->{try {
                java.lang.reflect.Field field=MainActivity.class.getDeclaredField("music");field.setAccessible(true);
                java.lang.reflect.Field changing=MusicScreen.class.getDeclaredField("changing");changing.setAccessible(true);
                return !(Boolean)changing.get(field.get(a));
            }catch(Exception e){throw new AssertionError(e);}});
            assertEquals(3,tab(a));
            click(root,"Play now");
            await(()->log.contains("Play"));
            assertTrue(log.contains("Seek"));
            assertFalse(log.contains("RemoveAllTracksFromQueue"));
            await(()->tab(a)==1);
            a.onBackPressed();
            assertEquals(3,tab(a));
            click(root,"Back");
            click(root,"Search music library");
            AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
            View panel=d.getWindow().getDecorView();
            EditText field=(EditText)find(panel,null,EditText.class);
            assertTrue(find(panel,"Search All",null).isSelected());
            field.setText("Trac");
            field.setText("Track 2");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(160,TimeUnit.MILLISECONDS);
            await(()->find(panel,"Result Track Track 2",null)!=null);
            assertNull(find(panel,"Result Track Track 0",null));
            click(panel,"Search Albums");
            field.setText("Record 4");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(200,TimeUnit.MILLISECONDS);
            click(panel,"Result Album Record 4");
            await(()->find(root,"Add Record 4 to playlist",null)!=null);
            a.onBackPressed();
            await(()->ShadowAlertDialog.getLatestAlertDialog()!=d);
            AlertDialog res=ShadowAlertDialog.getLatestAlertDialog();
            View reopened=res.getWindow().getDecorView();
            assertEquals("Record 4",((EditText)find(reopened,null,EditText.class)).getText().toString());
            click(reopened,"Close music search");
            a.openMusic("Favourite","A:ALBUM/0");
            click(root,"Play Track 0 ");
            await(()->Collections.frequency(log,"Play")>1);
            await(()->tab(a)==1);
            a.onBackPressed();
            assertEquals(3,tab(a));
            WaveLists lists=WaveLists.get(a);
            String id=lists.create("Road trip").id;
            assertTrue(find(root,"Play Track 0 ",null).performLongClick());
            AlertDialog add=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(add.getListView().performItemClick(null,0,0));
            await(()->lists.find(id).tracks.size()==1);
            click(root,"Back");
            click(root,"Open playlist Road trip");
            click(root,"Add tracks");
            click(root,"Albums");
            await(()->find(root,"Record 0 Test band",null)!=null);
            assertTrue(find(root,"Record 0 Test band",null).performLongClick());
            await(()->lists.find(id).tracks.size()==4);
            click(root,"Finish adding tracks");
            String other=lists.create("Another mix").id;
            click(root,"Options for Track 0");
            AlertDialog actions=ShadowAlertDialog.getLatestAlertDialog();
            int copy=actions.getListView().getCount()-2;
            assertTrue(actions.getListView().performItemClick(null,copy,copy));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog target=ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("Another mix",target.getListView().getAdapter().getItem(0));
            assertTrue(target.getListView().performItemClick(null,0,0));
            await(()->lists.find(other).tracks.size()==1);
            click(root,"Back to music");
            assertTrue(find(root,"Shuffle All songs",null).performLongClick());
            await(()->find(root,"Save selection to playlist",null)!=null);
            click(root,"Back to music");
            click(root,"UK hits");
            await(()->find(root,"Change period",null)!=null);
            click(root,"Most played");
            click(root,"Choose ranking period");
            AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(choices.getListView().performItemClick(null,2,2));
            assertEquals(2,a.house.prefs.getInt("historyWindow",-1));
            click(root,"Shuffle All songs");
            await(()->tab(a)==1);
            assertTrue(log.contains("AddMultipleURIsToQueue"));
            assertEquals(3,Collections.frequency(log,"Play"));
            System.out.println(log);
        }
    }
}
