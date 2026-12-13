package uk.smartdev.wave;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoLinksTest {
    @Test public void searchIsEncodedAndLinksAreCanonical(){
        assertEquals(VideoLinks.HOME,VideoLinks.address("  "));
        assertEquals(VideoLinks.HOME+"results?search_query=a+%26+b",VideoLinks.address("a & b"));
        String id="AbC41_d-j6l";
        for(String link:new String[]{"https://youtu.be/"+id+"?si=hint","m.youtube.com/shorts/"+id,
                "www.youtube.com/watch?t=80&v="+id,"https://youtube.com/live/"+id})
            assertEquals(VideoLinks.WATCH+id,VideoLinks.address(link));
        for(String input:new String[]{"https://notyoutube.com/watch?v="+id,"file:///etc/a",
                "https://youtu.be/a","https://user@youtube.com/watch?v="+id,"https://youtube.com:123/watch?v="+id,
                "https://youtu.be/"+id+"/bad","//youtube.com/","a\nb"})
            assertNull(input,VideoLinks.address(input));
    }

    @Test public void onlyPlaybackOriginsGetAPort(){
        assertEquals("https://m.youtube.com",VideoLinks.origin(VideoLinks.HOME+"results?search_query=music"));
        assertEquals("https://www.youtube.com",VideoLinks.origin("https://www.youtube.com/watch?v=aaaaaaaaaaa"));
        for(String host:new String[]{"consent.google.com","consent.youtube.com"}){
            String page="https://"+host+"/m";
            assertTrue(VideoLinks.canOpen(page));assertNull(VideoLinks.origin(page));
        }
        for(String url:new String[]{null,"about:blank","//m.youtube.com","http://www.youtube.com/watch",
                "https://m.youtube.com.fake.test/","https://a@m.youtube.com/","https://youtube.com:8443/",
                "https://youtube.com@other.test/","file:///etc/hosts","javascript:alert(1)","intent://youtube.com",
                "https://accounts.google.com","https://consent.google.com.example/","https://m.youtube.com\\@elsewhere.org/"}){
            assertNull(VideoLinks.origin(url));assertFalse(VideoLinks.canOpen(url));
        }
    }
    @Test public void sharedTextOnlyPrefillsCanonicalVideoAddresses(){
        String expected=VideoLinks.WATCH+"AbC41_d-j6l";
        assertEquals(expected,VideoLinks.shared("A title\nhttps://youtu.be/AbC41_d-j6l?si=abc"));
        assertEquals(expected,VideoLinks.shared("https://www.youtube.com/watch?v=AbC41_d-j6l&t=3"));
        assertNull(VideoLinks.shared("A search query"));
        assertNull(VideoLinks.shared("https://another.test/AbC41_d-j6l"));
        assertNull(VideoLinks.shared("https://youtu.be/bad"));
        assertNull(VideoLinks.shared(null));
    }
}
