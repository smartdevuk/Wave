package uk.smartdev.wave;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoLinksTest {
    private static final String ID="AbC41_d-j6l";
    @Test public void typedSearchOrPastedLink(){
        assertNull(VideoLinks.parse("  "));
        assertEquals("a & b",VideoLinks.parse("  a & b ").query);
        for(String link:new String[]{"https://youtu.be/"+ID+"?si=hint","m.youtube.com/shorts/"+ID,
                "www.youtube.com/watch?t=80&v="+ID,"https://youtube.com/live/"+ID,
                "music.youtube.com/watch?v="+ID,"https://www.youtube-nocookie.com/embed/"+ID})
            assertEquals(ID,VideoLinks.parse(link).id);
        for(String input:new String[]{"https://notyoutube.com/watch?v="+ID,"file:///etc/a",
                "https://youtu.be/a","https://user@youtube.com/watch?v="+ID,"https://youtube.com:123/watch?v="+ID,
                "https://youtu.be/"+ID+"/bad","//youtube.com/","a\nb","javascript:alert(1)","intent://abc",
                "https://youtube.com.example/watch?v="+ID,"https://youtube.com\\@example.org/"+ID})
            assertNull(input,VideoLinks.parse(input));
    }
    @Test public void sharedTextKeepsOnlyIdentityAndTime(){
        String expected=VideoLinks.WATCH+ID;
        assertEquals(expected,VideoLinks.shared("A title\nhttps://youtu.be/"+ID+"?si=abc"));
        assertEquals(expected+"?t=3",VideoLinks.shared("https://www.youtube.com/watch?v="+ID+"&t=3&list=example"));
        assertEquals(expected+"?t=3723",VideoLinks.shared("https://youtu.be/"+ID+"#t=1h2m3s"));
        assertEquals(expected+"?t=81",VideoLinks.shared("https://youtu.be/"+ID+"?start=81"));
        assertEquals(expected,VideoLinks.shared("https://youtu.be/"+ID+"?t=bad"));
        assertNull(VideoLinks.shared("A search query"));
        assertNull(VideoLinks.shared("https://another.test/"+ID));
        assertNull(VideoLinks.shared("https://youtu.be/bad"));
        assertNull(VideoLinks.shared(null));
    }
}
