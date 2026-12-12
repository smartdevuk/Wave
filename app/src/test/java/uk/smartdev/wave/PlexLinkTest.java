package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PlexLinkTest {
    private static final String CLIENT="wave-test-42";
    private static final String ACCOUNT="account-fixture",GRANT="server-fixture";
    static JSONObject connection(int id,String scheme)throws Exception{
        String address="192.168.2."+id;
        return new JSONObject().put("uri",scheme+"://"+address+":32400").put("address",address)
                .put("port",32400).put("relay",false).put("local",true);
    }
    static JSONObject server(int id)throws Exception{
        return new JSONObject().put("owned",true).put("name","Server "+id)
                .put("clientIdentifier","music-"+id).put("accessToken",GRANT)
                .put("provides","server").put("httpsRequired",false)
                .put("connections",new JSONArray().put(connection(id,"http")));
    }
    @Test public void browserAndLanHandoff()throws Exception{
        List<String> urls=new CopyOnWriteArrayList<>();
        List<String> probes=new CopyOnWriteArrayList<>();
        String[] status={"{\"id\":123,\"authToken\":null}"};
        int[] resourcesCode={200};
        JSONArray data=new JSONArray()
                .put(server(1).put("connections",new JSONArray().put(connection(1,"http")).put(connection(1,"https"))))
                .put(server(2).put("owned",false))
                .put(server(3).put("connections",new JSONArray().put(connection(3,"http").put("relay",true))))
                .put(server(4).put("connections",new JSONArray().put(connection(4,"https").put("local",false))))
                .put(server(5).put("connections",new JSONArray().put(connection(5,"http")
                        .put("uri","http://192.168.2.5:32400@host.invalid"))))
                .put(server(6).put("provides","player"))
                .put(server(7).put("httpsRequired",true))
                .put(server(8).put("accessToken",JSONObject.NULL))
                .put(server(9))
                .put(server(10));
        URL.setURLStreamHandlerFactory(scheme->!(scheme.equals("http") || scheme.equals("https"))?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy proxy){return openConnection(url);}
            @Override protected URLConnection openConnection(URL url){
                urls.add(url.toString());
                return new HttpURLConnection(url){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public OutputStream getOutputStream(){return new ByteArrayOutputStream();}
                    boolean resources(){return url.getHost().equals("clients.plex.tv") &&
                            url.getPath().equals("/api/v2/resources");}
                    public int getResponseCode(){
                        assertFalse(getInstanceFollowRedirects());
                        assertEquals(CLIENT,getRequestProperty("X-Plex-Client-Identifier"));
                        assertEquals("SoYes",getRequestProperty("X-Plex-Product"));
                        assertEquals(resources()?ACCOUNT:null,getRequestProperty("X-Plex-Token"));
                        // This simulated Plex deployment only supports the traditional PIN flow.
                        if(url.toString().equals("https://clients.plex.tv/api/v2/pins")){
                            assertEquals("POST",getRequestMethod());
                            return 422;
                        }
                        if(resources()){
                            assertEquals("https",url.getProtocol());
                            assertEquals("/api/v2/resources",url.getPath());
                            return resourcesCode[0];
                        }
                        if(url.getHost().equals("192.168.2.11")){
                            probes.add(url.toString());
                            return 503;
                        }
                        return "POST".equals(getRequestMethod())?201:200;
                    }
                    public InputStream getInputStream(){
                        String body;
                        if(resources())body=data.toString();
                        else if("plex.tv".equals(url.getHost())){
                            assertEquals("https",url.getProtocol());
                            if("POST".equals(getRequestMethod())){
                                assertEquals("/api/v2/pins?strong=true",url.getFile());
                                body="{\"id\":123,\"code\":\"authorizeMe\"}";
                            }else{
                                assertEquals("/api/v2/pins/123",url.getFile());
                                body=status[0];
                            }
                        }else{
                            probes.add(url.toString());
                            assertEquals("/identity",url.getFile());
                            String host=url.getHost(),id=host.substring(host.lastIndexOf('.')+1);
                            body="<MediaContainer machineIdentifier='music-"+(id.equals("9")?"changed":id)+"'/>";
                        }
                        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
        PlexLink.Pin pin=PlexLink.begin(CLIENT);
        assertEquals("authorizeMe",pin.code);
        assertTrue(pin.url.startsWith("https://app.plex.tv/auth#?clientID="+CLIENT+"&code=authorizeMe&"));
        try{PlexLink.servers("different",pin);fail();}catch(IOException expected){}
        assertEquals(2,urls.size());
        try{PlexLink.servers(CLIENT,pin);fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("browser"));}
        assertEquals(3,urls.size());
        status[0]="{\"id\":123,\"authToken\":\""+ACCOUNT+"\"}";
        resourcesCode[0]=302;
        try{PlexLink.servers(CLIENT,pin);fail();}catch(IOException expected){assertFalse(expected.getMessage().contains(ACCOUNT));}
        assertTrue(probes.isEmpty());
        resourcesCode[0]=200;
        List<PlexLink.Server> choices=PlexLink.servers(CLIENT,pin);
        assertEquals(2,choices.size());
        PlexLink.Server secure=choices.get(0);
        assertEquals("https://192.168.2.1:32400",secure.base);
        assertEquals("Server 1",secure.name);
        assertEquals("music-1",secure.machine);
        assertEquals(GRANT,secure.token);
        assertEquals("http://192.168.2.10:32400",choices.get(1).base);
        assertEquals(4,probes.size());
        assertEquals("account:"+ACCOUNT,secure.renewal);
        probes.clear();
        PlexLink.Server renewed=PlexLink.renew(CLIENT,secure.renewal,secure.machine,false);
        assertEquals(secure.base,renewed.base);
        assertEquals(GRANT,renewed.token);
        assertEquals(Collections.singletonList(secure.base+"/identity"),probes);
        // During a reboot the HTTPS identity probe can fail. Do not silently try
        // plaintext, switch to another owned server, or report an account failure.
        data.getJSONObject(0).put("connections",new JSONArray().put(connection(11,"https"))
                .put(connection(11,"http")));
        probes.clear();
        IOException offline=assertThrows(IOException.class,()->PlexLink.renew(CLIENT,secure.renewal,secure.machine,false));
        assertFalse(offline instanceof PlexLink.SignInRequired);
        assertEquals(Collections.singletonList("https://192.168.2.11:32400/identity"),probes);
        resourcesCode[0]=401;
        assertThrows(PlexLink.SignInRequired.class,()->PlexLink.renew(CLIENT,secure.renewal,secure.machine,false));
        for(String url:urls){
            assertFalse(url.contains(GRANT));
            assertFalse(url.contains(ACCOUNT));
        }
    }
}
