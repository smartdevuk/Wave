package uk.smartdev.wave;

import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class YouTubeTest {
    @Test public void probesOverlapAndKeepStreamErrors()throws Exception{
        YouTube.Track v=new YouTube.Track("","video/mp4",8000,30000);
        YouTube.Track a=new YouTube.Track("","audio/mp4",4000,30000);
        CountDownLatch started=new CountDownLatch(2);
        TrackSource.probe(v,a,(track,first,n)->{
            started.countDown();
            try{
                if(!started.await(3,TimeUnit.SECONDS))throw new IOException("Probes ran sequentially");
            }catch(InterruptedException e){throw new IOException(e);}
            assertEquals(track.size/2,first);
            assertEquals(1024,n);
            return new byte[n];
        });
        try{
            TrackSource.probe(v,a,(track,first,n)->{
                if(track==a)throw new YouTube.Problem(YouTube.STREAM_ERROR);
                return new byte[n];
            });
            fail("Required both tracks");
        }catch(YouTube.Problem e){assertTrue(YouTube.canRetry(e));}
        AtomicInteger requests=new AtomicInteger();
        TrackSource.probe(v,v,(track,first,n)->{requests.incrementAndGet();return new byte[n];});
        assertEquals(1,requests.get());
    }
    @Test public void retryOnlyForStreamAndTransportFailures(){
        assertTrue(YouTube.canRetry(new IOException("transport")));
        assertTrue(YouTube.canRetry(new YouTube.Problem(YouTube.STREAM_ERROR)));
        assertFalse(YouTube.canRetry(new YouTube.Problem(YouTube.UNSUPPORTED)));
        assertFalse(YouTube.canRetry(new YouTube.Problem("Sign-in required")));
        assertFalse(YouTube.canRetry(new YouTube.Problem("Try again later")));
    }
    private static final String ID="aqz-KE-bpKQ",HOST="https://r1.example.googlevideo.com/videoplayback?";
    private static JSONObject text(String s)throws Exception {
        return new JSONObject().put("runs",new JSONArray().put(new JSONObject().put("text",s)));
    }
    private static JSONObject hit(String id,String title,boolean recorded)throws Exception{
        JSONObject item=new JSONObject().put("videoId",id).put("title",text(title)).put("ownerText",text("Artist"));
        if(recorded)item.put("lengthText",new JSONObject().put("simpleText","1:03"));
        return new JSONObject().put("videoRenderer",item);
    }
    @Test public void ordinaryResultsOnlyInSourceOrder()throws Exception{
        JSONArray row=new JSONArray().put(hit(ID,"First",true))
                .put(new JSONObject().put("adSlotRenderer",hit("12312312312","Ad",true)))
                .put(hit(ID,"Duplicate",true)).put(hit("ABCDEFGHIJK","Live",false))
                .put(hit("../bad?q=10","Bad",true)).put(hit("ABCDEFGHIJ1","Second",true));
        List<YouTube.Hit> hits=YouTube.hits(new JSONObject().put("contents",new JSONObject().put("sectionListRenderer",
                new JSONObject().put("contents",new JSONArray().put(new JSONObject().put("itemSectionRenderer",new JSONObject().put("contents",row)))))));
        assertEquals(2,hits.size());
        assertEquals("First",hits.get(0).title);assertEquals("1:03",hits.get(0).duration);
        assertEquals("Second",hits.get(1).title);assertEquals("Artist",hits.get(1).author);
    }
    @Test public void restrictStreamingDestinations(){
        assertTrue(YouTube.trusted(HOST+"sig=test"));
        for(String raw:new String[]{null,"http://a.googlevideo.com/videoplayback","https://googlevideo.com/videoplayback",
                "https://a.googlevideo.com.example/videoplayback","https://a.googlevideo.com:443/videoplayback",
                "https://a.googlevideo.com@127.0.0.1/videoplayback","https://guest@a.googlevideo.com/videoplayback",
                "https://a.googlevideo.com/redirect","file:///videoplayback","https://localhost/videoplayback",
                "https://foo.googlevideo.com/videoplayback#other"}) assertFalse(raw,YouTube.trusted(raw));
    }
    private JSONObject format(int height,String key)throws Exception{
        String type=height==0?"audio/mp4; codecs=\"mp4a.40.2\"":"video/mp4; codecs=\"avc1.64002A\"";
        return new JSONObject().put("url",HOST+key).put("mimeType",type).put("height",height)
                .put("width",height*16/9).put("qualityLabel",height+"p").put("bitrate",128000)
                .put("contentLength","88888").put("approxDurationMs","100000");
    }
    private JSONObject response(JSONArray formats)throws Exception{
        return new JSONObject().put("playabilityStatus",new JSONObject().put("status","OK"))
                .put("videoDetails",new JSONObject().put("videoId",ID).put("title","Public test"))
                .put("streamingData",new JSONObject().put("adaptiveFormats",formats));
    }
    @Test public void choosesDefaultTrackAndFitsDevice()throws Exception{
        VideoLinks link=VideoLinks.parse(VideoLinks.WATCH+ID+"?t=31");
        JSONObject data=response(new JSONArray().put(format(0,"a").put("audioTrack",new JSONObject().put("audioIsDefault",true)))
                .put(format(0,"b").put("bitrate",192000)).put(format(480,"sd")).put(format(1080,"hd")).put(format(720,"mobile"))
                .put(format(2160,"too-large")).put(format(1080,"other").put("url","https://example.org/file")));
        YouTube.Movie m=YouTube.select(data,link,720);
        assertEquals(HOST+"a",m.audio.url);assertEquals(HOST+"mobile",m.video.url);
        assertEquals(31000,m.offset);assertEquals("720p",m.quality);
        assertEquals("1080p",YouTube.select(data,link,1080).quality);
        assertEquals(0,YouTube.select(data,VideoLinks.parse(VideoLinks.WATCH+ID+"?t=120"),720).offset);
    }
    @Test public void unsupportedStreamsFailBeforeRoomChange()throws Exception{
        VideoLinks link=VideoLinks.parse(VideoLinks.WATCH+ID);
        JSONObject restricted=response(new JSONArray());
        restricted.getJSONObject("playabilityStatus").put("status","LOGIN_REQUIRED");
        assertThrows(YouTube.Problem.class,()->YouTube.select(restricted,link,720));
        for(JSONObject v:new JSONObject[]{format(720,"bad").put("drmFamilies",new JSONArray().put("protected")),
                format(720,"stale").put("approxDurationMs","8000"),format(720,"wrong").put("url","file:///etc/passwd"),
                format(720,"signed").put("url","").put("signatureCipher","unavailable"),
                format(720,"unsupported").put("mimeType","video/webm")}){
            JSONObject m=response(new JSONArray().put(v).put(format(0,"sound")));
            assertThrows(YouTube.Problem.class,()->YouTube.select(m,link,720));
        }
    }
    @Test public void boundedSeekAcrossCacheBoundaryAndTail()throws Exception{
        int block=TrackSource.BLOCK;
        AtomicInteger reads=new AtomicInteger();
        YouTube.Track t=new YouTube.Track("","video/mp4",block*4+40,30000);
        TrackSource src=new TrackSource(t,(track,offset,size)->{
            assertTrue(size>0&&size<=block&&offset+size<=track.size);
            reads.incrementAndGet();
            byte[] data=new byte[size];
            Arrays.fill(data,(byte)(offset/block+1));return data;
        });
        byte[] buf=new byte[96];
        assertEquals(41,src.readAt(block-18,buf,1,41));
        assertEquals(1,buf[18]);assertEquals(2,buf[19]);
        assertEquals(2,reads.get());
        assertEquals(25,src.readAt(block-11,buf,0,25));assertEquals(2,reads.get());
        assertEquals(40,src.readAt(4L*block,buf,0,96));assertEquals(5,buf[0]);
        assertEquals(-1,src.readAt(src.getSize(),buf,0,1));assertFalse(src.failed());
        assertThrows(IOException.class,()->src.readAt(-1,buf,0,10));
        src.close();src.close();assertEquals(-1,src.readAt(0,buf,0,2));
    }
}
