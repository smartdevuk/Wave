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
}
