package uk.smartdev.wave;

import android.content.Context;
import android.media.*;
import android.os.*;
import java.util.concurrent.TimeUnit;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class ControlKeysTest {
   String current;
   int volume=40;
   boolean failRelative;
   List<String> calls=new ArrayList<>();
   void mock() {
       URL.setURLStreamHandlerFactory(proto->!proto.equals("http")?null:new URLStreamHandler(){
           protected URLConnection openConnection(URL u,Proxy p){return openConnection(u);}
           protected URLConnection openConnection(URL url){
               return new HttpURLConnection(url) {
                   final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                   String action,req;
                   public boolean usingProxy(){return false;}
                   public void disconnect(){}
                   public void connect(){}
                   public int getResponseCode()throws IOException{
                       req=bytes.toString("UTF-8"); action=req.split("<u:")[1].split(" ")[0];
                       calls.add(action);
                       return failRelative && action.equals("SetRelativeGroupVolume")?500:200;
                   }
                   public OutputStream getOutputStream(){return bytes;}
                   public InputStream getErrorStream(){return new ByteArrayInputStream("<error><errorCode>401</errorCode></error>".getBytes(StandardCharsets.UTF_8));}
                   public InputStream getInputStream() throws IOException {
                       String result="";
                       switch(action) {
                       case "GetMediaInfo": result="<CurrentURI>"+current+"</CurrentURI>";break;
                       case "SnapshotGroupVolume":break;
                       case "GetGroupVolume":result="<CurrentVolume>"+volume+"</CurrentVolume>";break;
                       case "SetRelativeGroupVolume":
                           volume=Math.max(0,Math.min(100,volume+Integer.parseInt(req.split("<Adjustment>")[1].split("<")[0])));
                           result="<NewVolume>"+volume+"</NewVolume>"; break;
                       case "SetGroupVolume":volume=Integer.parseInt(req.split("<DesiredVolume>")[1].split("<")[0]);break;
                       default: throw new IOException("Unexpected "+action);
                       }
                       return new ByteArrayInputStream(("<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+result+"</u:"+action+"Response></s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8));
                   }
               };
           }
       });
   }
   void drain(House house) throws Exception {
       for(int i=0;i<3;i++) {
           shadowOf(Looper.getMainLooper()).idle();
           house.writer.submit(()->{}).get(3,TimeUnit.SECONDS);
       }
       shadowOf(Looper.getMainLooper()).idle();
   }
   @Test public void volumeKeys()throws Exception {
       mock();
       Context c=RuntimeEnvironment.getApplication();
       House house=House.get(c);
       Sonos.Room r=new Sonos.Room("RINCON_A","Lounge","192.168.1.2","RINCON_A");
       Sonos.Room kitchen=new Sonos.Room("RINCON_B","Kitchen","192.168.1.3","RINCON_A");
       house.selected=r.id;
       house.rooms=Arrays.asList(r);
       house.levels.put(r.id,volume);
       StreamService.Session s=new StreamService.Session(r,"192.168.1.1");
       StreamControls ctrl=new StreamControls(c,s);
       StreamService.active=s;
       try(Relay relay=new Relay("127.0.0.1","127.0.0.1")) {
           s.server=relay;
           current=relay.url();
           s.status="Live";
           ctrl.start();
           assertTrue(StreamControls.volumeKey(c,1));
           assertTrue(StreamControls.volumeKey(c,1));
           drain(house);
           assertEquals(44,volume);
           assertEquals(44,(int)house.levels.get(r.id));
           house.rooms=Arrays.asList(r,kitchen);
           java.lang.reflect.Field field=StreamControls.class.getDeclaredField("volume");
           field.setAccessible(true);
           VolumeProvider provider=(VolumeProvider)field.get(ctrl);
           assertNotNull(provider);
           provider.onAdjustVolume(-1);
           drain(house);
           assertEquals(42,volume);
           assertEquals(42,provider.getCurrentVolume());
           assertEquals(42,(int)house.levels.get(House.GROUP));
           failRelative=true;
           assertTrue(StreamControls.volumeKey(c,-1));
           drain(house);
           assertEquals(40,volume);
           assertTrue(calls.contains("SetGroupVolume"));
           current="x-sonos-htastream:test";
           assertTrue(StreamControls.volumeKey(c,-1));
           drain(house);
           assertEquals(40,volume);
           assertEquals("GetMediaInfo",calls.get(calls.size()-1));
           ctrl.close();
           assertFalse(StreamControls.volumeKey(c,-1));
           System.out.println("Controls called: "+calls);
       } finally {
           ctrl.close();s.transport.shutdownNow();house.writer.shutdownNow();StreamService.active=null;
       }
   }
}
