package uk.smartdev.wave;

import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class YouTubeSessionTest {
    private static final String ID="aqz-KE-bpKQ",OTHER="abcdefghijk";
    private static final String HOST="https://unit.example.googlevideo.com/videoplayback?";
    private static JSONObject track(String id,boolean audio)throws JSONException{
        return new JSONObject().put("mimeType",audio?"audio/mp4; codecs=\"mp4a.40.2\"":"video/mp4; codecs=\"avc1.4D\"")
            .put("contentLength","8000000").put("approxDurationMs","80000").put("height",720).put("width",1280)
            .put("url",HOST+id+(audio?"-audio":"-video"));
    }
    private static final class Fake implements YouTube.Endpoint,TrackSource.Fetch {
        final List<String> guests=new ArrayList<>(),videos=new ArrayList<>();
        final List<String> probes=Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger reconnects=new AtomicInteger();
        int starts;
        long time;
        final YouTube.Playback playback=new YouTube.Playback(this,this,()->time);
        String status="OK",fixed,refuse="",limit="";
        boolean offline,duplicate;
        @Override public JSONObject post(String method,JSONObject params,String visitor)throws JSONException{
            if(method.equals("visitor_id")){
                assertEquals("",visitor);
                starts++;
                String id=fixed!=null?fixed:duplicate?"same":"guest"+starts;
                return new JSONObject().put("responseContext",new JSONObject().put("visitorData",id));
            }
            assertEquals("player",method);
            assertFalse(visitor.isEmpty());
            guests.add(visitor);
            String video=params.getString("videoId");
            videos.add(video);
            return new JSONObject().put("playabilityStatus",new JSONObject().put("status",status))
                .put("videoDetails",new JSONObject().put("videoId",video))
                .put("streamingData",new JSONObject().put("adaptiveFormats",
                    new JSONArray().put(track(visitor,false)).put(track(visitor,true))));
        }
        @Override public byte[] get(YouTube.Track track,long start,int size)throws IOException{
            String key=track.url.substring(HOST.length());
            probes.add(key);
            assertEquals(4000000,start);assertEquals(1024,size);
            if(key.equals(limit))throw new YouTube.Problem("Rate limit");
            if(key.equals(refuse)||refuse.equals("*"))throw new YouTube.StreamRefused();
            if(offline)throw new IOException("offline");
            return new byte[size];
        }
        YouTube.Movie open(String id)throws Exception{
            return playback.open(new VideoLinks(id,null,31),720,reconnects::incrementAndGet);
        }
    }
    @Test public void replacesBothTracksOnEitherRefusalAndReusesOnlyVerifiedSession()throws Exception{
        for(String failed:new String[]{"video","audio"}){
            Fake f=new Fake();
            f.refuse="guest1-"+failed;
            YouTube.Movie result=f.open(ID);
            assertEquals(31000,result.offset);assertEquals("720p",result.quality);
            assertEquals(HOST+"guest2-video",result.video.url);
            assertEquals(HOST+"guest2-audio",result.audio.url);
            assertEquals(4,f.probes.size());
            assertTrue(f.probes.containsAll(Arrays.asList("guest1-audio","guest1-video","guest2-audio","guest2-video")));
            f.open(OTHER);
            assertEquals(Arrays.asList(ID,ID,OTHER),f.videos);
            assertEquals(Arrays.asList("guest1","guest2","guest2"),f.guests);
            assertEquals(1,f.reconnects.get());
        }
    }
    @Test public void aBadSessionCannotPoisonRetryOrAnotherVideo()throws Exception{
        Fake f=new Fake();
        f.open(ID);
        f.refuse="*";
        assertThrows(YouTube.StreamRefused.class,()->f.open(OTHER));
        assertEquals(1,f.reconnects.get());
        assertEquals(Arrays.asList("guest1","guest1","guest2"),f.guests);
        f.refuse="";
        assertEquals(HOST+"guest3-audio",f.open(OTHER).audio.url);
        assertEquals(3,f.starts);
    }
    @Test public void stopsIfServiceHandsBackTheSameSession(){
        Fake f=new Fake();f.duplicate=true;f.refuse="*";
        assertThrows(YouTube.StreamRefused.class,()->f.open(ID));
        assertEquals(2,f.starts);assertEquals(1,f.guests.size());
    }
    @Test public void metadataRestrictionsAreFinal(){
        for(String status:new String[]{"LOGIN_REQUIRED","UNPLAYABLE","ERROR"}){
            Fake f=new Fake();f.status=status;
            YouTube.Problem p=assertThrows(YouTube.Problem.class,()->f.open(ID));
            assertFalse(YouTube.canRetry(p));
            assertEquals(1,f.guests.size());assertEquals(0,f.reconnects.get());assertTrue(f.probes.isEmpty());
        }
    }
    @Test public void doesNotRenewOnNetworkFailureOrRateLimit(){
        Fake f=new Fake();f.offline=true;
        assertThrows(IOException.class,()->f.open(ID));
        assertEquals(1,f.starts);assertEquals(0,f.reconnects.get());
        Fake limited=new Fake();limited.refuse="guest1-video";limited.limit="guest1-audio";
        YouTube.Problem error=assertThrows(YouTube.Problem.class,()->limited.open(ID));
        assertEquals("Rate limit",error.getMessage());
        assertEquals(1,limited.starts);assertEquals(0,limited.reconnects.get());
    }
    @Test public void onlyTheMatchingPlaybackCanDiscardItsSession()throws Exception{
        Fake f=new Fake();
        YouTube.Movie first=f.open(ID);
        first.video.refused();
        f.open(OTHER);
        first.audio.refused();
        f.open(ID);
        f.time=YouTube.Playback.LIFETIME;
        f.open(OTHER);
        assertEquals(Arrays.asList("guest1","guest2","guest2","guest3"),f.guests);
    }
    @Test public void cancellingBlocksAnyFurtherEndpointCalls()throws Exception{
        Fake f=new Fake();f.refuse="guest1-audio";
        try{
            assertThrows(InterruptedIOException.class,()->f.playback.open(new VideoLinks(ID,null,0),720,()->Thread.currentThread().interrupt()));
        }finally{Thread.interrupted();}
        assertEquals(1,f.starts);
        assertEquals(HOST+"guest2-video",f.open(OTHER).video.url);
    }
    @Test public void playbackSendsPaddedSessionIdsWithoutFormDecoding()throws Exception{
        for(String id:new String[]{"a+b%3D","a+b%3d","a+b=","ab%3D%3d","ab==","abcd"}){
            Fake f=new Fake();f.fixed=id;
            f.open(ID);f.open(OTHER);
            String expected=id.startsWith("a+b")?"a+b=":id.equals("abcd")?id:"ab==";
            assertEquals(Arrays.asList(expected,expected),f.guests);
            assertEquals(1,f.starts);
        }
    }
    @Test public void malformedVisitorDataNeverReachesHeaders(){
        for(String value:new String[]{"","a b","bad\r\nbad","\u007f",new String(new char[4100]).replace('\0','x')}){
            Fake f=new Fake();f.fixed=value;
            assertThrows(IOException.class,()->f.open(ID));
            assertTrue(f.guests.isEmpty());
        }
    }
}
