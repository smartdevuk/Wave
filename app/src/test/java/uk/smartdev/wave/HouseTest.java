package uk.smartdev.wave;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Looper;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * Run in a separate JVM since URLStreamHandlerFactory is process-wide.
 * All HTTP stays in memory. Manual scan avoids multicast.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class HouseTest {
    private static final String A="RINCON_A01400", B="RINCON_B01400";
    private static final String IP1="192.168.27.10", IP2="192.168.27.11";
    private static final String PHONE="192.168.27.12";
    private boolean joined, muted;
    private int a=12, b=18, group=15;
    private List<String> edits = new ArrayList<>();
    private int reads;
    private String currentUri;
    private int resumeCount, stopCount;
    private House house;
    private Context context;
    private ShadowConnectivityManager scm;

    private String member(String id,String name,String ip) {
        return "<ZoneGroupMember UUID='"+id+"' ZoneName='"+name+"' Location='http://"+ip+":1400/xml/device_description.xml'/>";
    }

    private synchronized String reply(URL url,String req) throws IOException {
        String action=req.split("<u:")[1].split(" ")[0], ip=url.getHost();
        if (!ip.equals(IP1) && !ip.equals(IP2)) throw new IOException("Unexpected host");
        String result="";
        boolean isA=IP1.equals(ip);
        int level=req.contains("<DesiredVolume>") ? Integer.parseInt(req.split("<DesiredVolume>")[1].split("<")[0]) : 0;
        switch (action) {
            case "GetMediaInfo": result="<CurrentURI>"+currentUri+"</CurrentURI>"; break;
            case "GetTransportInfo": result="<CurrentTransportState>STOPPED</CurrentTransportState>"; break;
            case "Play": resumeCount++; break;
            case "Stop": stopCount++; break;
            case "GetZoneGroupState":
                reads++;
                String state="<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator='"+A+"'>"+member(A,"Kitchen",IP1)
                        +(joined?"":"</ZoneGroup><ZoneGroup Coordinator='"+B+"'>")
                        +member(B,"Lounge",IP2)+"</ZoneGroup></ZoneGroups></ZoneGroupState>";
                result="<ZoneGroupState>"+state.replace("<","&lt;").replace(">","&gt;")+"</ZoneGroupState>";
                break;
            case "GetMute": result="<CurrentMute>"+(muted && !isA?1:0)+"</CurrentMute>";break;
            case "SetMute": if(isA) throw new IOException("Wrong mute target");muted=req.contains("<DesiredMute>1</DesiredMute>");break;
            case "GetVolume": result="<CurrentVolume>"+(isA?a:b)+"</CurrentVolume>";break;
            case "GetGroupVolume": result="<CurrentVolume>"+group+"</CurrentVolume>";break;
            case "SetAVTransportURI":
                if (isA || !req.contains("<CurrentURI>x-rincon:"+A+"</CurrentURI>")) throw new IOException("Wrong join target");
                joined=true;edits.add("join");break;
            case "BecomeCoordinatorOfStandaloneGroup":
                if (isA) throw new IOException("Wrong leave target");
                joined=false;edits.add("leave");break;
            case "SnapshotGroupVolume": edits.add("snapshot:"+ip);break;
            case "SetGroupVolume":
                group=level;a=level-3;b=level+3;
                edits.add("group:"+ip+":"+level);break;
            case "SetVolume":
                if (isA) a=level;else b=level;
                group=(a+b)/2;
                edits.add("room:"+ip+":"+level);break;
            default: throw new IOException("Unexpected method "+action);
        }
        return "<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action
                +"Response xmlns:u='urn:test'>"+result+"</u:"+action+"Response></s:Body></s:Envelope>";
    }

    private void mockHttp() {
        URL.setURLStreamHandlerFactory(protocol -> !"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url,Proxy proxy) { return openConnection(url); }
            @Override protected URLConnection openConnection(URL url) {
                return new HttpURLConnection(url) {
                    final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    public boolean usingProxy(){return false;}
                    public void disconnect(){}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return bytes;}
                    public InputStream getInputStream() throws IOException {
                        return new ByteArrayInputStream(reply(url,bytes.toString("UTF-8")).getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    private void wifi() throws Exception {
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
        scm=shadowOf(cm);
        scm.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        Network n=cm.getActiveNetwork();
        assertNotNull(n);
        NetworkCapabilities cap=ShadowNetworkCapabilities.newInstance();
        shadowOf(cap).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        scm.setNetworkCapabilities(n,cap);
        LinkProperties props=new LinkProperties();
        props.setLinkAddresses(Collections.singletonList(LinkAddress.class.getConstructor(String.class).newInstance(PHONE+"/24")));
        scm.setLinkProperties(n,props);
        assertEquals(PHONE, House.local(context));
    }

    private void drain() throws Exception {
        house.writer.submit(()->{}).get(3,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
        shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
        house.control.submit(()->{}).get(4,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(house.busy,house.busy.isEmpty());
    }

    private void checkWatchdog(boolean sourceChanged) throws Exception {
        org.robolectric.android.controller.ServiceController<StreamService> controller =
                     Robolectric.buildService(StreamService.class).create(); try {
            StreamService service=controller.get();
            StreamService.Session session=new StreamService.Session(house.leader(),PHONE);
            java.lang.reflect.Field field=StreamService.class.getDeclaredField("session");
            field.setAccessible(true);
            field.set(service,session);
            StreamService.active=session;
            try (Relay relay=new Relay("127.0.0.1","127.0.0.1")) {
                session.server=relay;
                String ours="x-rincon-mp3radio:"+relay.url().substring(5);
                currentUri=ours;
                assertTrue(session.owns(ours));
                assertFalse(session.owns(ours+"x"));
                session.nextRetry=0;
                java.lang.reflect.Method watch=StreamService.class.getDeclaredMethod("watch",StreamService.Session.class);
                watch.setAccessible(true);
                int resumes=resumeCount, stops=stopCount;
                watch.invoke(service,session);
                assertEquals(resumes+1,resumeCount);
                if (sourceChanged) {
                    session.nextRetry=0;
                    currentUri="x-sonos-htastream:"+A+":spdif";
                    watch.invoke(service,session);
                    shadowOf(Looper.getMainLooper()).idle();
                } else {
                    service.onStartCommand(new android.content.Intent(StreamService.STOP),0,1);
                }
                assertTrue(session.ended);
                assertNull(StreamService.active);
                assertTrue(session.transport.awaitTermination(3,TimeUnit.SECONDS));
                assertEquals(stops+(sourceChanged?0:1),stopCount);
                assertEquals(resumes+1,resumeCount);
            }
        } finally { controller.destroy(); }
    }

    @Test public void manageRooms() throws Exception {
        context=RuntimeEnvironment.getApplication();
        mockHttp();
        wifi();
        house=House.get(context);
        house.listener=()->{};
        try {
            house.scan(IP1);
            drain();
            assertTrue(house.problem,house.problem.isEmpty());
            assertEquals(A,house.selected);
            assertEquals(2,house.rooms.size());
            assertEquals(12,(int)house.levels.get(A));
            assertEquals(18,(int)house.levels.get(B));
            assertFalse(house.levels.containsKey(House.GROUP));
            // An in-flight poll must not lose the subsequent edit.
            house.poll();
            house.change(house.find(B));
            drain();
            assertEquals(2,house.size(A));
            assertEquals("Kitchen + 1",house.label(A));
            assertEquals(15,(int)house.levels.get(House.GROUP));
            house.setVolume(House.GROUP,19,false);
            house.setVolume(House.GROUP,22,false);
            house.setVolume(House.GROUP,24,true);
            drain();
            assertEquals(21,(int)house.levels.get(A));
            assertEquals(27,(int)house.levels.get(B));
            assertEquals(24,(int)house.levels.get(House.GROUP));
            house.setVolume(B,29,true);
            drain();
            assertEquals(29,(int)house.levels.get(B));
            assertEquals(25,(int)house.levels.get(House.GROUP));
            house.change(house.find(B));
            drain();
            assertEquals(1,house.size(A));
            assertEquals(B,house.find(B).coordinator);
            assertFalse(house.levels.containsKey(House.GROUP));
            assertEquals(Arrays.asList("join","snapshot:"+IP1,"group:"+IP1+":24","room:"+IP2+":29","leave"),edits);
            int old=reads;
            scm.setActiveNetworkInfo(null);
            assertEquals("", House.local(context));
            house.poll();
            drain();
            assertTrue(house.problem,house.problem.contains("Wi-Fi"));
            assertEquals(old,reads);
            assertEquals(2,house.rooms.size());
            wifi();
            b=9;
            house.poll();
            drain();
            assertTrue(house.problem,house.problem.isEmpty());
            assertEquals(9,(int)house.levels.get(B));
            assertEquals(Integer.valueOf(0),house.levels.get(House.MUTE+B));
            house.toggleMute(B);drain();assertTrue(muted);
            assertEquals(Integer.valueOf(1),house.levels.get(House.MUTE+B));
            house.toggleMute(B);drain();assertFalse(muted);
            house.applyRooms(Arrays.asList(A,B));drain();
            assertEquals(2,house.size(A));
            assertEquals(Arrays.asList(A,B),Presets.members(house));
            assertTrue(house.prefs.getString("lastGroup","").contains(B));
            house.applyRooms(Collections.singletonList(A));drain();
            assertEquals(1,house.size(A));
            assertEquals(A,house.selected);
            checkWatchdog(true);
            checkWatchdog(false);
            System.out.println("Confirmed reconnect, stop and TV takeover. Confirmed "+edits+" and Wi-Fi loss + recovery. Topology reads: "+reads);
        } finally {
            house.control.shutdownNow();house.readers.shutdownNow();house.writer.shutdownNow();
        }
    }
}
