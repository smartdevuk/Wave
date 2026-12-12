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
import static uk.smartdev.wave.PlexLinkTest.*;

/** No real network, profile secrets or server. URL handlers are scoped to this test JVM. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PlexHomeTest {
    private static final String CLIENT="family-phone",ACCOUNT="account-fixture",PERSON="profile-fixture";
    private static final String GRANT="server-only",MACHINE="music-7",PIN="0423";
    private static final String PUBLIC="8.8.8.8",MOVED="1.1.1.1";
    private static final String USERS="<MediaContainer><User id='5' title='Account' protected='1'/>"+
            "<User id='6' title='Family' protected='1'/></MediaContainer>";
    private int homeCode=200,resourcesCode=200,switchCalls;
    private String profile="6",catalogue;
    private final List<String> probes=new CopyOnWriteArrayList<>();
    private final List<String> errors=new CopyOnWriteArrayList<>();

    private static JSONObject remote(String address,String protocol)throws Exception{
        return new JSONObject().put("address",address).put("port",32400)
                .put("uri",protocol+"://"+address+":32400").put("local",false);
    }
    private static JSONObject target(JSONArray items)throws Exception{
        return server(7).put("owned",false).put("name","Home")
                .put("accessToken",GRANT).put("connections",items);
    }
    private void network(){
        URL.setURLStreamHandlerFactory(protocol->!protocol.matches("https?")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError("Proxy permitted");}
            protected URLConnection openConnection(URL u,Proxy proxy){
                assertEquals(Proxy.NO_PROXY,proxy);
                return new HttpURLConnection(u){
                    final ByteArrayOutputStream sent=new ByteArrayOutputStream();
                    String response;
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public OutputStream getOutputStream(){return sent;}
                    public int getResponseCode()throws IOException{
                        for(String secret:new String[]{ACCOUNT,PERSON,GRANT,"pin="})
                            if(url.toString().contains(secret))errors.add("URL contained a credential");
                        assertFalse(getInstanceFollowRedirects());
                        assertEquals(CLIENT,getRequestProperty("X-Plex-Client-Identifier"));
                        String token=getRequestProperty("X-Plex-Token");
                        switch(url.getHost()+url.getPath()){
                            case "clients.plex.tv/api/v2/pins":
                                response="{\"id\":123,\"code\":\"codeFixture\"}";break;
                            case "clients.plex.tv/api/v2/pins/123":
                                response="{\"id\":123,\"authToken\":\""+ACCOUNT+"\"}";break;
                            case "plex.tv/api/v2/user":
                                assertEquals(ACCOUNT,token);
                                response="{\"id\":5,\"title\":\"Account\"}";break;
                            case "plex.tv/api/home/users":
                                assertEquals(ACCOUNT,token);assertEquals("application/xml",getRequestProperty("Accept"));
                                response=USERS;return homeCode;
                            case "plex.tv/api/home/users/6/switch":
                                assertEquals(ACCOUNT,token);switchCalls++;
                                assertEquals("POST",getRequestMethod());
                                assertEquals("application/x-www-form-urlencoded",getRequestProperty("Content-Type"));
                                if(!("pin="+PIN).equals(sent.toString("UTF-8")))return 403;
                                response="<User id='"+profile+"' authenticationToken='"+PERSON+"'/>";break;
                            case "clients.plex.tv/api/v2/resources":
                                assertEquals(PERSON,token);
                                response=catalogue;return resourcesCode;
                            default:
                                // A failed probe runs in another thread. Record violations here too.
                                if(token!=null || !"/identity".equals(url.getPath()) ||
                                        !"https".equals(url.getProtocol()))errors.add("Unexpected server probe");
                                probes.add(url.getHost());
                                response="<MediaContainer machineIdentifier='music-7'/>";
                        }
                        return 200;
                    }
                    public InputStream getInputStream(){return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));}
                };
            }
        });
    }

    @Test public void approvalSelectsOneProfileAndOnlyItsSavedServerAfterRestart()throws Exception{
        network();
        PlexLink.Pin auth=PlexLink.begin(CLIENT);
        PlexLink.Login login=PlexLink.login(CLIENT,auth);
        assertEquals(2,login.profiles.size());
        PlexLink.Profile family=login.profiles.get(1);
        assertEquals("Family",family.name);assertTrue(family.protectedByPin);
        assertThrows(PlexLink.PinRejected.class,()->PlexLink.servers(login,family,""));
        assertThrows(PlexLink.PinRejected.class,()->PlexLink.servers(login,family,"42"));
        assertEquals(0,switchCalls);
        assertThrows(PlexLink.PinRejected.class,()->PlexLink.servers(login,family,"1111"));
        profile="5";
        assertThrows(IOException.class,()->PlexLink.servers(login,family,PIN));
        assertTrue(probes.isEmpty());
        profile="6";
        catalogue=new JSONArray().put(target(new JSONArray()
                .put(remote("192.168.2.7","https")).put(remote(MOVED,"http"))
                .put(connection(7,"https")).put(remote(PUBLIC,"https")))).toString();
        List<PlexLink.Server> options=PlexLink.servers(login,family,PIN);
        assertEquals(2,options.size());
        assertFalse(options.get(0).remote);
        PlexLink.Server saved=options.get(1);
        assertTrue(saved.remote);assertEquals(MACHINE,saved.machine);assertEquals("6",saved.profileId);
        assertEquals("Family",saved.profileName);
        assertEquals(GRANT,saved.token);assertEquals("account:"+PERSON,saved.renewal);
        assertEquals(2,probes.size());assertTrue(probes.contains(PUBLIC));
        probes.clear();
        // While Plex is rebooting, never substitute another server, a same-name local
        // machine or a plaintext endpoint. The existing profile authorisation survives.
        catalogue=new JSONArray().put(server(8).put("name","Home")
                .put("connections",new JSONArray().put(remote(PUBLIC,"https"))))
                .put(target(new JSONArray().put(connection(7,"https")).put(remote(MOVED,"http")))).toString();
        IOException waiting=assertThrows(IOException.class,()->PlexLink.renew(CLIENT,saved.renewal,MACHINE,true,true));
        assertFalse(waiting instanceof PlexLink.SignInRequired);assertTrue(probes.isEmpty());
        catalogue=new JSONArray().put(target(new JSONArray().put(connection(7,"https"))
                .put(remote(MOVED,"https"))).put("accessToken","new-grant")).toString();
        PlexLink.Server fresh=PlexLink.renew(CLIENT,saved.renewal,MACHINE,true,true);
        assertTrue(fresh.remote);assertEquals("https://"+MOVED+":32400",fresh.base);
        assertEquals("new-grant",fresh.token);
        assertEquals(Collections.singletonList(MOVED),probes);
        assertEquals(3,switchCalls);
        resourcesCode=401;
        assertThrows(PlexLink.SignInRequired.class,()->PlexLink.renew(CLIENT,saved.renewal,MACHINE,true,true));
        // A standalone account with no Plex Home can still select its own identity.
        homeCode=403;
        PlexLink.Login solo=PlexLink.login(CLIENT,auth);
        assertEquals(1,solo.profiles.size());assertEquals("5",solo.profiles.get(0).id);
        assertTrue(errors.toString(),errors.isEmpty());
    }
}
