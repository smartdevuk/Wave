package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.View;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows={PlexSessionTest.FakeStore.class,PlexRemoteQueueTest.Relay.class},
        instrumentedPackages="uk.smartdev.wave")
public class PlexRemoteQueueTest {
    private static final String URL="http://192.168.2.14:32132/1234567890abcdef1234567890abcdef1234567890abcdef.flac";
    @Implements(value=PlexMusicService.class,isInAndroidSdk=false)
    public static class Relay {
        static volatile Entry song;
        @Implementation protected static java.io.File cached(String uri){return null;}
        @Implementation protected static Entry original(String uri){return URL.equals(uri)?song:null;}
    }

    private static PlexConfig profile(String user)throws Exception{
        PlexConfig.Section music=new PlexConfig.Section(Sonos.parse(
                "<Directory type='artist' key='8' title='Music'/>").getDocumentElement());
        return PlexConfig.create("https://8-8-8-8.example.plex.direct:32400","machine","Home","client",
                "grant",music,Collections.emptyMap(),true,user,"Profile");
    }
    private static Entry track(PlexConfig config,int key){
        return new Entry("plex:track:"+key,"Song","Artist","Album",config.art("/library/metadata/8/thumb/123"),
                "wave-plex:"+config.key+"/"+key+".flac","track",false,180,2,"","Pop",1997);
    }
    private static void assertSong(Entry expected,Entry song){
        assertTrue(song.playable);
        assertEquals(expected.uri,song.uri);
        assertEquals(expected.id,song.id);
        assertEquals(expected.art,song.art);
        assertEquals(expected.title,song.title);
        assertEquals(expected.year,song.year);
        assertEquals("",song.meta);
    }

    @Test public void queueAndRankingsSurviveRelayRestartAndStayWithTheirProfile()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences prefs=app.getSharedPreferences("wave",0);
        String local=WaveLists.get(app).create("Local").id;
        PlexConfig first=profile("one"),other=profile("two");
        first.use(prefs);
        Relay.song=track(first,44);
        Sonos.Item row=new Sonos.Item("Unknown","",URL,URL,"private",1);
        Entry original=WaveLists.fromQueue(row,null);
        assertSong(Relay.song,original);
        WaveLists lists=WaveLists.get(app);
        assertTrue(lists.all().isEmpty());
        String id=lists.create("Favourite").id;
        Entry temporary=new Entry("Q:0/1","Unknown","","",URL,URL,"track",false,0,0,URL);
        assertEquals(1,lists.add(id,Arrays.asList(temporary,original,track(other,44))));
        MusicHistory history=MusicHistory.get(app);
        history.record(original,1,history.version());
        history.record(temporary,2,history.version());
        history.record(track(other,44),3,history.version());
        assertEquals(1,history.top(0,10).size());
        Relay.song=null;
        assertNull(WaveLists.fromQueue(row,null));
        assertEquals(0,lists.add(id,Collections.singletonList(temporary)));
        other.use(prefs);
        assertTrue(WaveLists.get(app).all().isEmpty());
        assertTrue(MusicHistory.get(app).top(0,10).isEmpty());
        // A picker or an observation that was already in flight cannot write after switching.
        assertEquals(0,lists.add(id,Collections.singletonList(track(first,45))));
        history.record(original,4,history.version());
        assertFalse(history.current());
        PlexConfig.disable(prefs,false);
        assertNotNull(WaveLists.get(app).find(local));
        Entry radio=new Entry("stream","Song","","","","http://example.invalid/stream.mp3","track",false,0,0);
        assertEquals(1,WaveLists.get(app).add(local,Arrays.asList(temporary,original,radio)));
        assertEquals(radio.uri,WaveLists.get(app).find(local).tracks.get(0).uri);
        assertTrue(MusicHistory.get(app).top(0,10).isEmpty());

        profile("one").use(prefs);
        WaveLists.Listing saved=WaveLists.get(app).find(id);
        assertEquals(1,saved.tracks.size());
        assertSong(original,saved.tracks.get(0));
        MusicHistory reopened=MusicHistory.get(app);
        assertEquals(1,reopened.top(0,10).size());
        MusicHistory.Hit hit=reopened.top(0,10).get(0);
        assertSong(original,hit.entry);
        assertEquals(1,hit.plays);
    }

    @Test public void onlyStableTrackReferencesCanBeSaved()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        PlexConfig config=profile("test");
        config.use(app.getSharedPreferences("wave",0));
        String uri=track(config,44).uri;
        assertTrue(MusicHistory.library(uri));
        for(String bad:Arrays.asList(URL,uri+"?token=private",uri.replace("44.flac","1/44.flac"),
                uri.replace("44.flac","44"),uri.replace("44.flac","45.mp3#fragment"),
                uri.replace(config.key,"other")))assertFalse(bad,MusicHistory.library(bad));

        Entry temporary=new Entry(URL,"Song","Artist","Album",URL,uri,"track",false,180,2,URL);
        WaveLists lists=WaveLists.get(app);
        String id=lists.create("Drives").id;
        assertEquals(1,lists.add(id,Collections.singletonList(temporary)));
        lists.close();
        Entry saved=lists.find(id).tracks.get(0);
        assertEquals("plex:track:44",saved.id);
        assertEquals("",saved.meta);
        assertEquals("",saved.art);
        MusicHistory h=MusicHistory.get(app);
        h.record(temporary,1,h.version());
        assertEquals("",h.top(0,1).get(0).entry.art);
    }

    @Test public void playerAndQueueResolveTheSongBeforeOpeningThePlaylistPicker()throws Exception{
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            PlexConfig config=profile("player");
            config.use(a.house.prefs);
            a.house.prefs.edit().putBoolean(Artwork.ONLINE,false).apply();
            Relay.song=new Entry("plex:track:44","Song","Artist","Album","",track(config,44).uri,
                    "track",false,180,2,"","Pop",1997);
            String metadata=Sonos.escaped("<DIDL-Lite xmlns:dc='http://purl.org/dc/elements/1.1/'>"+
                    "<item id='Q:0/1'><dc:title>Untitled</dc:title><res>"+URL+"</res></item></DIDL-Lite>");
            install((action,xml)->{
                if("GetTransportInfo".equals(action))return "<CurrentTransportState>PLAYING</CurrentTransportState>";
                if("GetTransportSettings".equals(action))return "<PlayMode>NORMAL</PlayMode>";
                if("GetMediaInfo".equals(action))return "<CurrentURI>x-rincon-queue:RINCON_A#0</CurrentURI><NrTracks>1</NrTracks>";
                if("GetPositionInfo".equals(action))return "<Track>1</Track><TrackDuration>0:03:00</TrackDuration>"+
                        "<RelTime>0:01:05</RelTime><TrackURI>"+URL+"</TrackURI><TrackMetaData>"+metadata+"</TrackMetaData>";
                if("Browse".equals(action) && "Q:0".equals(tag(xml,"ObjectID")))
                    return "<TotalMatches>1</TotalMatches><NumberReturned>1</NumberReturned><Result>"+
                            metadata+"</Result><UpdateID>1</UpdateID>";
                return result(action,xml);
            });
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            WaveLists lists=WaveLists.get(a);
            String id=lists.create("My music").id;
            a.showSonos();
            View root=a.getWindow().getDecorView();
            await(()->find(root,"Restart Song",null)!=null);
            assertTrue(find(root,"Album cover, Song",null).isLongClickable());
            assertTrue(find(root,"Restart Song",null).performLongClick());
            AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
            Entry expected=Relay.song;
            Relay.song=null; // Expired before the user selected a playlist.
            assertTrue(picker.getListView().performItemClick(null,0,0));
            await(()->lists.find(id).tracks.size()==1);
            assertSong(expected,lists.find(id).tracks.get(0));
        }
    }
}
