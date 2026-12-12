package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** No DNS or external service. The fake HTTPS handler checks the requests before body delivery. */
public class PlexRemoteHttpTest {
    private static final String BASE="https://8.8.8.8:32400",TOKEN="test-owner-secret";
    private static final String PART="/library/parts/29/1769207705/file.flac";
    private static final PlexAudioSink UNTOUCHED=new PlexAudioSink(){
        public void begin(String path,long length){fail("Untrusted audio reached the buffer");}
        public void write(byte[] block,int count){fail("Untrusted audio reached the buffer");}
    };
    @Rule public TemporaryFolder dir=new TemporaryFolder();

    @Test public void onlyApprovedAudioAndSecurePublicServers()throws Exception{
        assertEquals(BASE,PlexHttp.remoteBase(BASE+"/"));
        assertEquals("https://8-8-8-8.abc.plex.direct:443",PlexHttp.remoteBase("HTTPS://8-8-8-8.ABC.plex.direct"));
        assertEquals("https://eu.relay.plex.tv:443",PlexHttp.remoteBase("https://eu.relay.plex.tv/"));
        assertThrows(IOException.class,()->new PlexHttp(BASE,TOKEN,"mobile"));
        for(String url:new String[]{null,"","8.8.8.8","http://8.8.8.8","https://127.0.0.1",
                "https://[::1]","https://0.0.0.0","https://192.168.1.2","https://172.16.1.5",
                "https://10-1-2-3.example.plex.direct","https://169.254.169.254",
                "https://100.64.41.5","https://198.51.100.2","https://224.0.0.2","https://255.255.255.255",
                "https://008.8.8.8","https://127.0.1","https://localhost","https://example.com",
                "https://eu.relay.plex.tv.example.com","https://8-8-8-8.abc.plex.direct.invalid",
                BASE+"/path",BASE+"?X-Plex-Token="+TOKEN,BASE+"#fragment",BASE+"@example.com",
                "https://8.8.8.8:0","https://8.8.8.8:65536","https://8.8.8.256:443"}){
            IOException refused=assertThrows(IOException.class,()->PlexHttp.remoteBase(url));
            assertFalse(refused.getMessage().contains(TOKEN));
        }
        assertTrue(PlexHttp.audioPath(PART));
        assertTrue(PlexHttp.audioPath("/library/parts/23/file.MP3"));
        PlexHttp client=new PlexHttp(BASE,TOKEN,"mobile",true);
        File dest=new File(dir.getRoot(),"track");
        for(String path:new String[]{null,"",PART+"?X-Plex-Token="+TOKEN,BASE+PART,"/"+PART,PART+"#x",
                "/library/parts/44/../file.mp3","/library/parts/33/44/file.mkv","/library/parts/22/file",
                "/library/parts/22/%2e/file.wav","/library/metadata/7","/library/parts/23/file.aac\n"}){
            assertThrows(IOException.class,()->client.download(path,dest));
            assertThrows(IOException.class,()->client.stream(path,UNTOUCHED));
        }
        assertThrows(IOException.class,()->new PlexHttp("192.168.1.20",TOKEN,"mobile").download(PART,dest));
        assertThrows(IOException.class,()->new PlexHttp(BASE,"","mobile",true).download(PART,dest));
        assertThrows(IOException.class,()->new PlexHttp("192.168.1.20",TOKEN,"mobile").stream(PART,UNTOUCHED));
        assertThrows(IOException.class,()->new PlexHttp(BASE,"","mobile",true).stream(PART,UNTOUCHED));
        assertFalse(dest.exists());
    }

    private int code=200;
    private String mime="audio/flac";
    private long length=-1;
    private byte[] body;
    private boolean interrupt;
    private InputStream transfer;
    private String contentRange;
    private final List<HttpURLConnection> calls=new ArrayList<>();
    private void install(){
        URL.setURLStreamHandlerFactory(protocol->!protocol.equals("https")?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL u){throw new AssertionError("Proxy");}
            @Override protected URLConnection openConnection(URL u,Proxy proxy){
                assertSame(Proxy.NO_PROXY,proxy);
                assertEquals("8.8.8.8",u.getHost());
                assertEquals(32400,u.getPort());
                assertNull(u.getQuery());
                HttpURLConnection c=new HttpURLConnection(u){
                    public void disconnect(){}
                    public void connect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return code;}
                    public String getContentType(){return mime;}
                    public long getContentLengthLong(){return length;}
                    public String getHeaderField(String header){
                        if("Content-Range".equals(header))return contentRange;
                        return "Location".equals(header)?"https://untrusted.invalid/":null;
                    }
                    public InputStream getInputStream()throws IOException{
                        if(body==null)throw new IOException("simulated failure "+TOKEN);
                        if(interrupt)Thread.currentThread().interrupt();
                        return transfer==null?new ByteArrayInputStream(body):transfer;
                    }
                };
                calls.add(c);
                return c;
            }
        });
    }

    @Test public void retriesNeverExposePartialAudioOrCredentials()throws Exception{
        install();
        PlexHttp client=new PlexHttp(BASE,TOKEN,"mobile",true);
        body="<MediaContainer machineIdentifier='server-1'/>".getBytes(StandardCharsets.UTF_8);
        assertEquals("server-1",client.identity());
        assertNull(calls.get(0).getRequestProperty("X-Plex-Token"));
        File target=new File(dir.getRoot(),"first.flac");
        byte[] track=new byte[200007];new Random(1337).nextBytes(track);
        body=track;length=track.length;
        client.download(PART,target);
        assertArrayEquals(track,Files.readAllBytes(target.toPath()));
        HttpURLConnection first=calls.get(1);
        assertEquals(PART,first.getURL().getPath());
        assertEquals(TOKEN,first.getRequestProperty("X-Plex-Token"));
        assertEquals("identity",first.getRequestProperty("Accept-Encoding"));
        assertFalse(first.getInstanceFollowRedirects());
        assertFalse(first.getUseCaches());
        assertTrue(first.getReadTimeout()>0 && first.getConnectTimeout()>0);
        body=new byte[]{3,4,5};
        assertThrows(PlexHttp.Unavailable.class,()->client.download(PART,target));
        length=Long.MAX_VALUE;
        assertThrows(IOException.class,()->client.download(PART,target));
        length=-1;
        for(int status:new int[]{401,403,498}){
            code=status;assertThrows(PlexHttp.AuthException.class,()->client.download(PART,target));
        }
        code=503;assertThrows(PlexHttp.Unavailable.class,()->client.download(PART,target));
        code=509;assertThrows(PlexHttp.ReplyError.class,()->client.download(PART,target));
        int before=calls.size();
        code=302;assertThrows(IOException.class,()->client.download(PART,target));
        assertEquals(before+1,calls.size());
        code=200;mime="text/html";
        assertThrows(IOException.class,()->client.download(PART,target));
        mime="application/octet-stream";body=null;
        IOException safe=assertThrows(PlexHttp.Unavailable.class,()->client.download(PART,target));
        assertFalse(safe.getMessage().contains(TOKEN));
        body=new byte[]{8,7,6};interrupt=true;
        try{assertThrows(InterruptedIOException.class,()->client.download(PART,target));}
        finally{Thread.interrupted();interrupt=false;}
        assertArrayEquals(track,Files.readAllBytes(target.toPath()));
        client.download(PART,target);
        assertArrayEquals(body,Files.readAllBytes(target.toPath()));
        assertArrayEquals(new String[]{target.getName()},dir.getRoot().list());
        verifyStreaming(client,track);
    }

    // Shares one JVM-wide HTTPS handler with the atomic file download checks.
    private void verifyStreaming(PlexHttp client,byte[] track)throws Exception{
        body=track;
        for(long reported:new long[]{track.length,-1}){
            length=reported;
            ByteArrayOutputStream received=new ByteArrayOutputStream();
            boolean[] begun={false},closed={false};
            transfer=new ByteArrayInputStream(track){
                public synchronized int read(byte[] block,int start,int count){
                    assertTrue("Read before headers",begun[0]);
                    assertEquals("Delivery deferred until EOF",pos,received.size());
                    return super.read(block,start,Math.min(count,2048));
                }
                public void close(){closed[0]=true;}
            };
            client.stream(PART,new PlexAudioSink(){
                public void begin(String part,long size){
                    assertFalse(begun[0]);assertEquals(PART,part);assertEquals(reported,size);
                    begun[0]=true;
                }
                public void write(byte[] block,int count){
                    assertFalse(closed[0]);received.write(block,0,count);
                }
            });
            assertTrue(closed[0]);assertArrayEquals(track,received.toByteArray());
        }
        transfer=null;
        length=track.length;
        mime="text/html";
        assertThrows(PlexHttp.ReplyError.class,()->client.stream(PART,UNTOUCHED));
        mime="audio/flac";contentRange="bytes 0-1/2";
        assertThrows(PlexHttp.ReplyError.class,()->client.stream(PART,UNTOUCHED));
        contentRange=null;
        for(int status:new int[]{206,302,401,403,503}){
            code=status;assertThrows(IOException.class,()->client.stream(PART,UNTOUCHED));
        }
        code=200;length=Long.MAX_VALUE;
        assertThrows(PlexHttp.ReplyError.class,()->client.stream(PART,UNTOUCHED));
        PlexAudioSink discard=new PlexAudioSink(){
            public void begin(String part,long total){}
            public void write(byte[] block,int count){}
        };
        length=track.length+1;
        assertThrows(PlexHttp.Unavailable.class,()->client.stream(PART,discard));
        length=track.length-1;
        assertThrows(PlexHttp.Unavailable.class,()->client.stream(PART,discard));
        length=track.length;
        IOException local=new IOException("disk");
        for(boolean rejectHeaders:new boolean[]{true,false}){
            IOException error=assertThrows(IOException.class,()->client.stream(PART,new PlexAudioSink(){
                public void begin(String part,long size)throws IOException{if(rejectHeaders)throw local;}
                public void write(byte[] block,int count)throws IOException{throw local;}
            }));
            assertSame(local,error);
        }
    }
}
