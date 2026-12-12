package uk.smartdev.wave;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Collections;
import org.junit.Test;
import org.w3c.dom.Element;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicCatalog.*;

public class PlexCatalogTest {
    private static final String TRACK="<Track title='Day &amp; Night' ratingKey='120' type='track' originalTitle='Ada' "+
            "grandparentTitle='Various Artists' parentTitle='City' duration='215351' index='3' parentYear='1998' "+
            "parentThumb='/library/metadata/33/thumb/54321'><Genre tag='Indie'/><Genre tag='Rock'/>"+
            "<Media><Part file='/other/omitted.mp3'/></Media><Media><Part key='/library/parts/5/file.flac?X-Plex-Token=IGNORED' "+
            "file='/srv/audio/City/Day + Night.flac'/></Media></Track>";
    private static final String ALBUM="<Directory type='album' ratingKey='33' title='City' parentTitle='Ada' "+
            "thumb='/library/metadata/33/thumb/54321'/>";
    private static final class Server extends PlexConfig {
        String request,xml;
        Server()throws IOException{
            super("7","rev3",new PlexPaths(Collections.singletonMap("/srv/audio","//nas/audio")));
        }
        @Override Element get(String path)throws IOException{
            request=path;
            return Sonos.parse("<MediaContainer "+xml+"</MediaContainer>").getDocumentElement();
        }
    }

    @Test public void latePageAndTrackCredit()throws Exception{
        Server server=new Server();
        PlexCatalog catalog=new PlexCatalog(server);
        server.xml="size='1' totalSize='85000' offset='84999'>"+TRACK;
        Page page=catalog.browse("",TRACKS,84999,300);
        assertTrue(server.request.startsWith("/library/sections/7/all?type=10&"));
        assertTrue(server.request.contains("X-Plex-Container-Start=84999"));
        assertTrue(server.request.contains("X-Plex-Container-Size=300"));
        assertEquals(85000,page.total);assertEquals("rev3",page.updateId);
        Entry t=page.items.get(0);
        assertEquals("Ada",t.artist);assertEquals("City",t.album);assertEquals(1998,t.year);
        assertEquals(215,t.duration);assertEquals(3,t.track);assertEquals("Indie, Rock",t.genre);
        assertEquals(server.art("/library/metadata/33/thumb/54321"),t.art);assertFalse(t.art.isEmpty());
        assertEquals("x-file-cifs://nas/audio/City/Day%20%2B%20Night.flac",t.uri);
        assertTrue(t.playable);assertFalse(t.folder);
        assertFalse(t.meta.contains("plex:"));assertFalse(t.meta.contains("IGNORED"));
        assertFalse(t.meta.contains("/srv/"));assertFalse(t.meta.contains("http://nas"));
        Element didl=Sonos.parse(t.meta).getDocumentElement();
        assertEquals(t.uri,Sonos.optional(didl,"res"));
        assertEquals("Day & Night",Sonos.optional(didl,"title"));
    }

    @Test public void browseAndSearch()throws Exception{
        Server server=new Server();
        PlexCatalog catalog=new PlexCatalog(server);
        server.xml="size='1'><Directory title='Ada' type='artist' ratingKey='5'/>";
        Entry artist=catalog.search("",ARTISTS,"AC/DC + B & C",0,12).items.get(0);
        assertTrue(server.request.contains("type=8&title=AC%2FDC%20%2B%20B%20%26%20C&"));
        assertTrue(artist.folder);assertFalse(artist.playable);
        server.xml="size='1'>"+ALBUM;
        Entry album=catalog.browse("",artist.id,0,20).items.get(0);
        assertTrue(server.request.startsWith("/library/metadata/5/children?"));
        assertTrue(album.playable);assertTrue(album.folder);assertEquals("Ada",album.artist);
        assertEquals("plex:album:33",album.uri);
        server.xml="size='1'>"+TRACK;
        assertEquals("Day & Night",catalog.browse("",album.id,0,20).items.get(0).title);
        assertTrue(server.request.startsWith("/library/metadata/33/children?"));
        server.xml="size='3'><Directory key='10' title='Soul'/><Directory key='2' title='Indie Rock'/>"+
                "<Directory key='78' title='Rock'/>";
        Page genre=catalog.search("",GENRES,"rock",1,1);
        assertEquals(2,genre.total);assertEquals("Rock",genre.items.get(0).title);
        server.xml="size='1'>"+ALBUM;
        catalog.browse("",genre.items.get(0).id,0,24);
        assertTrue(server.request.startsWith("/library/sections/7/all?type=9&genre=78&"));
        server.xml="size='1'><Playlist playlistType='audio' type='playlist' ratingKey='22' title='Weekend'/>";
        Entry playlist=catalog.browse("",PLAYLISTS,0,20).items.get(0);
        assertTrue(server.request.startsWith("/playlists?playlistType=audio&sectionID=7&"));
        assertTrue(playlist.playable);assertEquals("playlist",playlist.kind);
        // Some servers ignore pagination on playlist and album children.
        server.xml="size='2'>"+TRACK+TRACK.replace("120","321");
        Page second=catalog.browse("",playlist.id,1,1);
        assertTrue(server.request.startsWith("/playlists/22/items?"));
        assertEquals(2,second.total);assertEquals(1,second.items.size());
        assertEquals("plex:track:321",second.items.get(0).id);
    }

    @Test public void missingPathsAndInvalidResponses()throws Exception{
        Server server=new Server();
        PlexCatalog catalog=new PlexCatalog(server);
        server.xml="size='3'>"+TRACK.replace("/srv/audio/","/private/")+
                TRACK.replace("<Track ","<Track librarySectionID='2' ")+
                TRACK.replace("/srv/audio/City/Day + Night.flac","https://example.org/file.mp3");
        Page unavailable=catalog.browse("",TRACKS,0,20);
        assertEquals(3,unavailable.items.size());
        for(Entry e:unavailable.items){
            assertFalse(e.playable);assertEquals("",e.uri);assertEquals("",e.meta);
        }
        for(String response:new String[]{"size='1'>","size='0' totalSize='5'>",
                "size='1' totalSize='4' offset='2'>"+TRACK,"size='1'>"+ALBUM}){
            server.xml=response;
            assertThrows(IOException.class,()->catalog.browse("",TRACKS,0,5));
        }
        server.request=null;
        assertThrows(IOException.class,()->catalog.browse("","plex:album:33?x=1",0,20));
        try{
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class,()->catalog.browse("",TRACKS,0,24));
        }finally{Thread.interrupted();}
        assertNull(server.request);
    }
}
