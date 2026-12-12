package uk.smartdev.wave;

import java.io.IOException;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlexPathsTest {
    private static final String SHARE="\\\\nas\\music";
    private static final String PREFIX="x-file-cifs://nas/music/";
    private static PlexPaths route(String root)throws IOException{
        return new PlexPaths(Collections.singletonMap(root,SHARE));
    }

    @Test public void preserveLiteralFileNames()throws Exception{
        PlexPaths p=route("/srv/plex/music/");
        String relative="Café/Live + hits/01 #1? & 50% 'ok'%20 🎹.flac";
        String uri=p.uri("/srv/plex/music/"+relative);
        assertEquals(PREFIX+"Caf%C3%A9/Live%20%2B%20hits/01%20%231%3F%20%26%2050%25%20%27ok%27%2520%20%F0%9F%8E%B9.flac",uri);
        assertArrayEquals(relative.split("/"),WaveFolder.path(uri));
        assertTrue(MusicHistory.library(uri));
        assertEquals(PREFIX+"song.mp3",route("/").uri("/song.mp3"));
        assertEquals("",route("/").uri("//foreign/music/song.mp3"));
    }

    @Test public void drivesUncAndNestedShares()throws Exception{
        assertEquals(SHARE,PlexPaths.validate("//nas/music/"));
        assertEquals(SHARE,PlexPaths.share(SHARE));
        assertEquals("",PlexPaths.share("M:\\Music"));
        assertEquals(PREFIX+"Rock/Song.mp3",route("M:\\").uri("m:/Rock/Song.mp3"));
        assertEquals(PREFIX+"Rock/Song.mp3",route("M:\\Music").uri("m:\\music\\Rock\\Song.mp3"));
        assertEquals(PREFIX+"Track.mp3",route("//Nas/Music").uri("\\\\NAS\\music\\Track.mp3"));
        PlexPaths p=new PlexPaths(Collections.singletonMap("/mnt/media","\\\\192.168.5.2\\Media Share\\My Albums"));
        assertEquals("x-file-cifs://192.168.5.2/Media%20Share/My%20Albums/Artist/Track.mp3",
                p.uri("/mnt/media/Artist/Track.mp3"));
    }

    @Test public void chooseMostSpecificAndSkipUnmappedFolders()throws Exception{
        Map<String,String> paths=new LinkedHashMap<>();
        paths.put("/media",SHARE);
        paths.put("/media/Archive","//second/archive");
        paths.put("/media/Archive/Other","");
        PlexPaths p=new PlexPaths(paths);
        assertEquals("x-file-cifs://second/archive/track",p.uri("/media/Archive/track"));
        assertEquals(PREFIX+"Archive2/track",p.uri("/media/Archive2/track"));
        assertEquals("",p.uri("/media/Archive/Other/track"));
        assertEquals("",p.uri("/media/Archive"));
        assertEquals("",p.uri("/media2/test"));
        assertEquals("",p.uri("/Media/test"));
        paths.put("/media/",SHARE);
        assertThrows(IOException.class,()->new PlexPaths(paths));
    }

    @Test public void rejectUnsafePathsAndServers()throws Exception{
        for(String target:new String[]{"",null,"//", "share","//nas","//host/../x","smb://user:password@host/music",
                "//user@host/music","//host:32400/share","//host/share//folder","//nas/music?token=abc",
                "//example%40host/path","//nas/music\n","//8.8.8.8/music","//127.0.0.1/music","//10.10.0.999/music"}){
            assertThrows(target,IOException.class,()->PlexPaths.validate(target));
            assertEquals("",PlexPaths.share(target));
        }
        PlexPaths p=route("/music");
        for(String file:new String[]{null,"","/music","/music/","/music/../intro","/music/./song","/music/.. /song",
                "/music//song","/music/file\nname","/music/..\\track","/music/\udc00","/music/\ud801",
                "/music/"+new String(new char[3000]).replace('\0','€'),"http://plex/music/track","music/track"}){
            assertEquals("",p.uri(file));
        }
        assertThrows(IOException.class,()->route("../music"));
        assertThrows(IOException.class,()->route("//user:pass@nas/music"));
    }

    @Test public void suggestionsDecodeOnceAndAvoidAmbiguousOrUnsafeShares(){
        String one=PREFIX+"A%20%2B%20B/Artist/record.flac";
        assertEquals(SHARE,PlexPaths.suggest("/mnt/Music",Collections.singletonList(one)));
        assertEquals(SHARE+"\\A + B",PlexPaths.suggest("P:\\Music\\A + B",Collections.singletonList(one)));
        assertEquals(SHARE,PlexPaths.suggest(SHARE,Collections.emptyList()));
        assertEquals("",PlexPaths.suggest("/mnt/Music",Arrays.asList(one,"x-file-cifs://other/music/song")));
        assertEquals("",PlexPaths.suggest("/mnt/Albums",Collections.singletonList(one)));
        assertEquals("",PlexPaths.suggest("/mnt/Music",Arrays.asList("x-file-cifs://user@host/music/song",
                "x-file-cifs://host/music/%2froot/song","x-file-cifs://host/music/%2e%2e/song",
                "x-file-cifs://host/music/song?token","x-file-cifs://host/music/song#token",
                "x-file-cifs://host/music/%ff", "x-file-cifs://host/music/100%")));
    }
}
