package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static uk.smartdev.wave.PlexLinkTest.*;

/** Exercise browser approval, then a second session with only the saved device proof. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PlexRenewalTest {
    private static final String CLIENT="wave-test-42",MACHINE="music-7";
    private static final String ACCOUNT="account-one",FRESH="account-two",GRANT="rotated-grant";
    private static final String API="https://clients.plex.tv/api/v2/";
    private static final String OLD="https://192.168.2.7:32400",NEW="https://192.168.2.88:32400";
    private static final String IDENTITY="<MediaContainer machineIdentifier='music-7'/>";
    private final Queue<Exchange> pending=new ConcurrentLinkedQueue<>();
    private final Queue<String> unexpected=new ConcurrentLinkedQueue<>();
    private JSONObject key;
    private String saved;

    private static class Exchange {
        final int code;
        final String response;
        final ByteArrayOutputStream sent=new ByteArrayOutputStream();
        HttpURLConnection request;
        Exchange(int code,String response){this.code=code;this.response=response;}
        JSONObject body()throws Exception{return new JSONObject(sent.toString("UTF-8"));}
    }
    private Exchange reply(int status,String text){
        Exchange e=new Exchange(status,text);
        pending.add(e);
        return e;
    }
    private void install(){
        URL.setURLStreamHandlerFactory(scheme->!scheme.matches("https?")?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url){throw new AssertionError("Expected no proxy");}
            @Override protected URLConnection openConnection(URL url,Proxy proxy)throws IOException{
                Exchange e=pending.poll();
                if(e==null || proxy!=Proxy.NO_PROXY){
                    unexpected.add(url.getHost()+url.getPath());
                    throw new IOException();
                }
                return e.request=new HttpURLConnection(url){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public OutputStream getOutputStream(){return e.sent;}
                    public int getResponseCode(){return e.code;}
                    public InputStream getInputStream(){
                        return new ByteArrayInputStream(e.response.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private void check(Exchange e,String method,String endpoint,String token){
        assertTrue(unexpected.toString(),unexpected.isEmpty());
        assertTrue(pending.isEmpty());
        HttpURLConnection h=e.request;
        assertEquals(method,h.getRequestMethod());
        assertEquals(endpoint,h.getURL().getProtocol()+"://"+h.getURL().getAuthority()+h.getURL().getPath());
        assertEquals(CLIENT,h.getRequestProperty("X-Plex-Client-Identifier"));
        assertEquals(token,h.getRequestProperty("X-Plex-Token"));
        assertFalse(h.getInstanceFollowRedirects());
        if(method.equals("GET"))assertEquals(0,e.sent.size());
        String wire=h.getURL().toString()+e.sent;
        for(String secret:new String[]{ACCOUNT,FRESH,GRANT,"server-fixture"})assertFalse(wire.contains(secret));
    }
    private void approve()throws Exception{
        Exchange start=reply(201,"{\"id\":12,\"code\":\"confirmMe\"}");
        PlexLink.Pin pin=PlexLink.begin(CLIENT);
        check(start,"POST",API+"pins",null);
        assertTrue(start.body().getBoolean("strong"));
        key=start.body().getJSONObject("jwk");
        assertEquals(2,start.body().length());
        assertFalse(pin.url.contains("JWT"));
        Exchange poll=reply(200,"{\"id\":12,\"code\":\"confirmMe\",\"authToken\":\""+ACCOUNT+"\"}");
        Exchange list=reply(200,new JSONArray().put(server(7)
                .put("connections",new JSONArray().put(connection(7,"https")))).toString());
        Exchange probe=reply(200,IDENTITY);
        List<PlexLink.Server> servers=PlexLink.servers(CLIENT,pin);
        check(poll,"GET",API+"pins/12",null);
        String query=poll.request.getURL().getQuery();
        assertTrue(query.startsWith("deviceJWT="));
        PlexDeviceTest.verify(key,query.substring("deviceJWT=".length()),CLIENT,null);
        check(list,"GET",API+"resources",ACCOUNT);
        check(probe,"GET",OLD+"/identity",null);
        assertEquals(1,servers.size());
        assertEquals(MACHINE,servers.get(0).machine);
        saved=servers.get(0).renewal;
        assertTrue(saved.startsWith("device:"));
        assertFalse(saved.contains(ACCOUNT));
    }

    private void refresh(String nonce,int status)throws Exception{
        Exchange challenge=reply(200,"{\"nonce\":\""+nonce+"\"}");
        Exchange token=reply(status,"{\"auth_token\":\""+FRESH+"\"}");
        if(status==200){
            JSONObject target=server(7).put("accessToken",GRANT)
                    .put("connections",new JSONArray().put(connection(88,"http")).put(connection(88,"https")));
            // A different owned server is listed first. Only probe the saved server, over HTTPS.
            Exchange list=reply(200,new JSONArray().put(server(9).put("connections",
                    new JSONArray().put(connection(9,"https")))).put(target).toString());
            Exchange probe=reply(200,IDENTITY);
            PlexLink.Server result=PlexLink.renew(CLIENT,saved,MACHINE,false);
            check(list,"GET",API+"resources",FRESH);
            check(probe,"GET",NEW+"/identity",null);
            assertEquals(NEW,result.base);
            assertEquals(MACHINE,result.machine);
            assertEquals(GRANT,result.token);
        }else{
            IOException failed=assertThrows(IOException.class,()->PlexLink.renew(CLIENT,saved,MACHINE,false));
            assertEquals(status==401,failed instanceof PlexLink.SignInRequired);
            assertFalse(failed.getMessage().contains(FRESH));
        }
        check(challenge,"GET",API+"auth/nonce",null);
        check(token,"POST",API+"auth/token",null);
        assertEquals(1,token.body().length());
        PlexDeviceTest.verify(key,token.body().getString("jwt"),CLIENT,nonce);
    }

    @Test public void movedServerAndRotatedGrantAfterRestart()throws Exception{
        install();
        approve();
        refresh("first-challenge",503);
        refresh("second-challenge",200);
        refresh("third-challenge",401);
        // Manual grants must never be sent to the Plex account API.
        assertThrows(IOException.class,()->PlexLink.renew(CLIENT,GRANT,MACHINE,false));
        assertTrue(unexpected.isEmpty());
    }
}
