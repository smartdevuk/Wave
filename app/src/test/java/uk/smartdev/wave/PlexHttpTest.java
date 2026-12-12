package uk.smartdev.wave;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.*;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import static org.junit.Assert.*;

/** No real server or credentials. Verify which requests carry a token before parsing any metadata. */
public class PlexHttpTest {
    private static final String TOKEN="fakegrant_ab-c.d/xyz=",CLIENT="wave-test";
    private static final String THUMB="/library/metadata/123/thumb/456";
    private static final String ALBUM="/library/metadata/123/children";

    @Test public void localServersOnly()throws Exception{
        assertEquals("http://192.168.4.4:32400",PlexHttp.normalise(" 192.168.4.4 "));
        assertEquals("http://172.18.0.8:8081",PlexHttp.normalise("HTTP://172.18.0.8:8081/"));
        assertEquals("https://10.0.0.8:32400",PlexHttp.normalise("https://10.0.0.8/"));
        String secure="https://10-12-1-2.abcde123.plex.direct:32400";
        assertEquals(secure,PlexHttp.normalise(secure));
        for(String value:new String[]{null,"","http://","localhost","172.32.1.4","127.0.0.1","192.168.1.256",
                "192.168.01.7","8.8.8.8","192.168.0.2:0","10.0.0.1:65536","http://user@10.1.1.1",
                "http://10.0.1.2?X-Plex-Token="+TOKEN,"10.0.1.2/app","10.0.1.2#q","10.0.1.2\\evil",
                "10.0.0.1:\r\n8080","file:///10.1.2.3","https://8-8-8-8.test.plex.direct",
                "http://192-168-0-2.test.plex.direct","https://10-0-1-2.test.plex.direct.example.org"}){
            IOException refused=assertThrows(IOException.class,()->PlexHttp.normalise(value));
            assertFalse(refused.getMessage().contains(TOKEN));
        }
        assertThrows(IOException.class,()->new PlexHttp("10.0.0.1","bad\nheader",CLIENT));
        assertThrows(IOException.class,()->new PlexHttp("10.0.0.1",TOKEN,"client\r\nInjected"));
    }

    private final List<HttpURLConnection> requests=new ArrayList<>();
    private int code=200;
    private long length=-1;
    private byte[] body;
    private void xml(String xml){body=xml.getBytes(StandardCharsets.UTF_8);}
    private void mock(){
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL u){throw new AssertionError("Expected no proxy");}
            @Override protected URLConnection openConnection(URL u,Proxy p){
                assertSame(Proxy.NO_PROXY,p);
                HttpURLConnection connection=new HttpURLConnection(u){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return code;}
                    public long getContentLengthLong(){return length;}
                    public String getHeaderField(String name){
                        return "Location".equals(name)?"https://example.org/redirect":null;
                    }
                    public InputStream getInputStream()throws IOException{
                        if(body==null)throw new IOException("Simulated private server error "+TOKEN);
                        return new ByteArrayInputStream(body);
                    }
                };
                requests.add(connection);
                return connection;
            }
        });
    }

    @Test public void credentialsStayOnPlexOnly()throws Exception{
        mock();
        PlexHttp plex=new PlexHttp("192.168.1.9",TOKEN,CLIENT);
        for(String bad:new String[]{"http://10.0.1.8/identity","//host/foo","/library/sections/1/../all",
                "/library/sections/1/%2e%2e","/library/metadata/1/thumb/1","/playlists/3/items?X-Plex-Token="+TOKEN,
                "/identity?user=1",ALBUM+"?X-Plex-Container-Start=12:34",ALBUM+"?q=bad\nheader",
                ALBUM+"?q=bad%XX","/library/sections#anything","/library/parts/1/file.flac"}){
            assertThrows(IOException.class,()->plex.get(bad));
        }
        assertThrows(IOException.class,()->plex.image(ALBUM));
        assertThrows(IOException.class,()->plex.image(THUMB+"?url=https://example.org"));
        assertTrue(requests.isEmpty());
        xml("<MediaContainer machineIdentifier='abc-123'/>");
        assertEquals("abc-123",plex.identity());
        assertNull(requests.get(0).getRequestProperty("X-Plex-Token"));
        xml("<MediaContainer totalSize='85000'><Track title='Song'/></MediaContainer>");
        String path="/library/sections/7/all?type=10&title=AC%2FDC%20%2B%20Rock&X-Plex-Container-Start=84000&X-Plex-Container-Size=500";
        assertEquals("85000",plex.get(path).getAttribute("totalSize"));
        HttpURLConnection request=requests.get(1);
        assertEquals(path,request.getURL().getFile());
        assertEquals(TOKEN,request.getRequestProperty("X-Plex-Token"));
        assertEquals(CLIENT,request.getRequestProperty("X-Plex-Client-Identifier"));
        assertEquals("84000",request.getRequestProperty("X-Plex-Container-Start"));
        assertEquals("500",request.getRequestProperty("X-Plex-Container-Size"));
        assertFalse(request.getInstanceFollowRedirects());
        assertFalse(request.getUseCaches());
        assertTrue(request.getConnectTimeout()>0 && request.getReadTimeout()>0);
        new PlexHttp("192.168.1.9","",CLIENT).get("/library/sections");
        assertNull(requests.get(2).getRequestProperty("X-Plex-Token"));
        body=new byte[]{1,2,3,4};
        assertArrayEquals(body,plex.image(THUMB));
        assertArrayEquals(body,plex.image("/playlists/18/composite/42"));
        assertEquals(TOKEN,requests.get(3).getRequestProperty("X-Plex-Token"));

        code=302;
        assertThrows(IOException.class,()->plex.image(THUMB));
        assertEquals(6,requests.size());
        code=401;
        assertThrows(PlexHttp.AuthException.class,()->plex.get(ALBUM));
        code=200;
        xml("<!DOCTYPE root [<!ENTITY msg 'no'>]><MediaContainer>&msg;</MediaContainer>");
        assertThrows(IOException.class,()->plex.get(ALBUM));
        xml("<html/>");
        assertThrows(IOException.class,()->plex.get(ALBUM));
        body=null;
        IOException safe=assertThrows(IOException.class,()->plex.get(ALBUM));
        assertFalse(safe.getMessage().contains(TOKEN));
        length=Long.MAX_VALUE;
        assertThrows(IOException.class,()->plex.image(THUMB));
        length=-1;
        body=new byte[6*1024*1024+1];
        assertThrows(IOException.class,()->plex.image(THUMB));
        int calls=requests.size();
        try{
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class,()->plex.get(ALBUM));
        }finally{Thread.interrupted();}
        assertEquals(calls,requests.size());
        for(HttpURLConnection connection:requests)assertFalse(connection.getURL().toString().contains(TOKEN));
    }

    @Test public void ciphertextIsRandomAndAuthenticated()throws Exception{
        assertEquals("",PlexSecrets.seal(""));
        assertEquals("",PlexSecrets.open(""));
        KeyGenerator aes=KeyGenerator.getInstance("AES");
        aes.init(256);
        SecretKey key=aes.generateKey();
        String stored=PlexSecrets.encrypt(TOKEN,key);
        assertFalse(stored.contains(TOKEN));
        assertNotEquals(stored,PlexSecrets.encrypt(TOKEN,key));
        assertEquals(TOKEN,PlexSecrets.decrypt(stored,key));
        byte[] altered=Base64.getDecoder().decode(stored);
        altered[0]^=1;
        assertThrows(GeneralSecurityException.class,()->PlexSecrets.decrypt(Base64.getEncoder().encodeToString(altered),key));
        assertThrows(GeneralSecurityException.class,()->PlexSecrets.decrypt(stored,aes.generateKey()));
    }
}
