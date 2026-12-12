package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.*;
import org.robolectric.shadows.ShadowAlertDialog;
import java.net.*;
import java.util.*;
import static org.junit.Assert.*;
import android.graphics.*;
import android.os.Looper;
import android.view.*;
import java.io.*;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35, qualifiers="w412dp-h915dp-xxhdpi")
public class ScreenTest {
  static View find(View root, Class type){
      if(type.isInstance(root)) return root;
      if(root instanceof ViewGroup) for(int i=0;i<((ViewGroup)root).getChildCount();i++){
         View child=find(((ViewGroup)root).getChildAt(i),type);
         if(child!=null)return child;
      }
      return null;
  }
  static View action(View root,String name){
      if(name.contentEquals(String.valueOf(root.getContentDescription())))return root;
      if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){
          View child=action(((ViewGroup)root).getChildAt(i),name);
          if(child!=null)return child;
      }
      return null;
  }
  static View awaitView(View root,String desc) throws Exception {
      long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
      while(System.nanoTime()<end){
          Shadows.shadowOf(Looper.getMainLooper()).idle();
          View view=action(root,desc);
          if(view!=null)return view;
          Thread.sleep(12);
      }
      throw new AssertionError("Missing "+desc);
  }
  static Object get(Object o, String name) throws Exception {
    java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(o);
  }
  static void set(Object o, String name, Object value) throws Exception {
    java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
    f.setAccessible(true);
    f.set(o,value);
  }
  static Object call(Object o, String name, Object... args) throws Exception {
    for (java.lang.reflect.Method m : o.getClass().getDeclaredMethods()) {
      if (m.getName().equals(name) && m.getParameterCount()==args.length) {
        m.setAccessible(true);
        try { return m.invoke(o,args); } catch (IllegalArgumentException e) { continue; }
      }
    }
    throw new NoSuchMethodException(name);
  }
  static int spec(int size) { return View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY); }
  static void snapshot(Activity a, String file) throws Exception {
    View v=file.startsWith("sheet")?ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView():a.getWindow().getDecorView();
    float d=a.getResources().getDisplayMetrics().density;
    int w=Math.round(Integer.getInteger("w", 412)*d), h=Math.round(Integer.getInteger("h",915)*d);
    v.measure(spec(w),spec(h));
    v.layout(0,0,w,h);
    WindowInsets.Builder b=new WindowInsets.Builder();
    b.setInsets(WindowInsets.Type.statusBars(),Insets.of(0,Math.round(28*d),0,0));
    b.setInsets(WindowInsets.Type.navigationBars(),Insets.of(0,0,0,Math.round(24*d)));
    b.setVisible(WindowInsets.Type.systemBars(),true);
    v.dispatchApplyWindowInsets(b.build());
    v.measure(spec(w),spec(h));
    v.layout(0,0,w,h);

  }
  // AlertDialog posts button actions to the main queue. Pump it while the worker
  // verifies the queue and commits the command, with a bounded wait.
  static void awaitCommand(List<String> commands, String action, SonosScreen screen) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    do {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (commands.contains(action) && !(Boolean)get(screen,"changing")) return;
      Thread.sleep(10);
    } while (System.nanoTime() < deadline);
    fail("Waiting for " + action + " to finish, saw " + commands);
  }
  private static ListView openFavourites(SonosScreen screen, Class section) throws Exception {
      call(screen,"browse",Enum.valueOf(section,"FAVOURITES"));
      AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
      long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
      do {
          Shadows.shadowOf(Looper.getMainLooper()).idle();
          ListView list=(ListView)find(dialog.getWindow().getDecorView(),ListView.class);
          if (list!=null && list.getAdapter()!=null) return list;
          Thread.sleep(10);
      } while (System.nanoTime()<deadline);
      throw new AssertionError("Favourites did not load");
  }
  @Test public void render() throws Exception {
    RuntimeEnvironment.setQualifiers("w"+Integer.getInteger("w",412)+"dp-h"+Integer.getInteger("h",915)+"dp-xxhdpi");
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
      MainActivity a=c.get();
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS);
      final java.util.List<String> commands =new java.util.concurrent.CopyOnWriteArrayList<>();
      java.util.concurrent.atomic.AtomicInteger queueSize=new java.util.concurrent.atomic.AtomicInteger(8);
      final List<String> seeks=new java.util.concurrent.CopyOnWriteArrayList<>();
      java.util.concurrent.atomic.AtomicReference<String> mode=new java.util.concurrent.atomic.AtomicReference<>("NORMAL");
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
                    String xml="<root><device><modelName>Sonos Beam</modelName></device></root>";
                    if (bytes.size()>0) {
                        String action=bytes.toString("UTF-8").split("<u:")[1].split(" ")[0];
                        commands.add(action);String didl="<DIDL-Lite xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/'>";
                        String request=bytes.toString("UTF-8");
                        boolean favourites=request.contains("<ObjectID>FV:2</ObjectID>");
                        int start=0,count=8,total=favourites?8:queueSize.get();
                        if("Browse".equals(action)){
                            start=Integer.parseInt(request.split("<StartingIndex>")[1].split("<")[0]);
                            count=Math.min(Integer.parseInt(request.split("<RequestedCount>")[1].split("<")[0]),Math.max(0,total-start));
                        }
                        if("Seek".equals(action))seeks.add(request.split("<Target>")[1].split("<")[0]);
                        if(favourites) didl+="<item><dc:title>My podcast</dc:title><upnp:description>Podcast</upnp:description></item>"
                                +"<item><dc:title>Mystery shortcut</dc:title></item>";
                        for(int i=favourites?2:start;i<start+count;i++) didl+="<item><dc:title>Testing "+i+"</dc:title><dc:creator>Subtitle</dc:creator><res>https://example.org/audio.mp3</res></item>";
                        didl+="</DIDL-Lite>";
                        String result="<CurrentLoudness>1</CurrentLoudness><CurrentBass>-2</CurrentBass><CurrentTreble>3</CurrentTreble><CurrentValue>1</CurrentValue><CurrentTransportState>PLAYING</CurrentTransportState>";
                        if(action.equals("GetMediaInfo"))result="<CurrentURI>x-rincon-queue:RINCON_A#0</CurrentURI>";
                        if(action.equals("GetPositionInfo"))result="<Track>2</Track><RelTime>00:01:10</RelTime><TrackDuration>00:05:37</TrackDuration>";
                        if(action.equals("SetPlayMode"))mode.set(request.split("<NewPlayMode>")[1].split("<")[0]);
                        if(action.equals("GetTransportSettings"))result="<PlayMode>"+mode.get()+"</PlayMode>";
                        if(action.equals("Browse")) result="<Result>"+didl.replace("<","&lt;").replace(">","&gt;")+"</Result><TotalMatches>"+total+"</TotalMatches><NumberReturned>"+count+"</NumberReturned><UpdateID>2</UpdateID>";
                        xml="<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+"Response xmlns:u='urn:test'>"+result+"</u:"+action+"Response></s:Body></s:Envelope>";
                    }
                    return new ByteArrayInputStream(xml.getBytes("UTF-8"));
                }
            };
        }
      });
      call(a,"chooseTab",1);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      SonosScreen screen=(SonosScreen)get(a,"sonos");
      snapshot(a,"empty");
      House h=a.house;
      h.problem=h.busy="";
      h.selected="RINCON_A";
      h.rooms=java.util.Arrays.asList(new Sonos.Room("RINCON_A","Living Room","192.168.5.12","RINCON_A"),new Sonos.Room("k","Kitchen","192.168.5.13","RINCON_A"),new Sonos.Room("o","Office","192.168.5.14","o"));
      h.levels.put("RINCON_A",34);h.levels.put("k",22); h.levels.put(House.GROUP,28); h.levels.put("o",16);h.levels.put("b",24);

      set(screen,"polling",true); set(screen,"selected","RINCON_A|192.168.5.12");
      Sonos.Now n=new Sonos.Now(); n.state="PLAYING";n.title="Blue in Green";n.album="Kind of Blue";n.artist="Miles Davis";n.duration=337;n.position=145;n.uri="x-rincon-queue:RINCON_A#0";n.track=2;
      n.queueMode=Sonos.QueueMode.NORMAL;
      set(screen,"now",n);set(screen,"timestamp",android.os.SystemClock.elapsedRealtime());
      screen.refresh(); snapshot(a,"ready");
      assertEquals("Pause",((View)get(screen,"centre")).getContentDescription());
      View window=a.getWindow().getDecorView();
      View prior=awaitView(window,"Play queue track 1, Testing 0");
      assertNotNull(action(window,"Restart Testing 1"));
      assertNotNull(action(window,"Play queue track 3, Testing 2"));
      assertNotNull(action(window,"Play queue track 8, Testing 7"));
      assertEquals("2 of 8",((TextView)get(screen,"queuePosition")).getText().toString());
      snapshot(a,"preview");
      View shuffle=action(window,"Shuffle entire queue");
      assertNotNull(shuffle);
      assertFalse(shuffle.isSelected());
      // Another controller changes repeat after the previous UI poll.
      mode.set("REPEAT_ALL");
      assertTrue(shuffle.performClick());
      awaitCommand(commands,"SetPlayMode",screen);
      assertEquals("SHUFFLE",mode.get());
      assertTrue(shuffle.isSelected());
      snapshot(a,"shuffled");
      assertTrue(action(window,"Turn off queue shuffle").performClick());
      awaitCommand(commands,"SetPlayMode",screen);
      assertFalse(shuffle.isSelected());
      assertEquals("REPEAT_ALL",mode.get());
      assertFalse(commands.contains("SetAVTransportURI"));
      assertFalse(commands.contains("Seek"));
      assertFalse(commands.contains("RemoveAllTracksFromQueue"));
      // A change from a second controller appears on the next poll without
      // writing back or altering playback.
      mode.set("SHUFFLE_NOREPEAT");
      set(screen,"polling",false);
      call(screen,"poll");
      assertTrue(awaitView(window,"Turn off queue shuffle").isSelected());
      assertEquals(2,Collections.frequency(commands,"SetPlayMode"));
      set(screen,"polling",true);set(screen,"now",n);
      mode.set("REPEAT_ALL");
      screen.refresh();
      assertTrue(action(window,"Add or remove rooms").performClick());
      AlertDialog rooms=ShadowAlertDialog.getLatestAlertDialog();
      snapshot(a,"sheetRooms");
      View panel=rooms.getWindow().getDecorView();
      assertNotNull(action(panel,"Add Office to group"));
      assertNotNull(action(panel,"Remove Kitchen from group"));
      assertNotNull(action(panel,"Kitchen volume"));
      assertNotNull(action(panel,"Group volume"));
      assertEquals(1,get(a,"tab"));
      rooms.dismiss();
      assertTrue(prior.performClick());
      awaitCommand(commands,"Seek",screen);
      assertEquals(Collections.singletonList("1"),seeks);
      n.state="STOPPED";n.duration=-1;n.title="";n.artist="";n.album="";n.uri="";
      screen.refresh(); snapshot(a,"idle");
      assertFalse(shuffle.isShown());
      n.state="PLAYING"; n.uri="x-rincon-mp3radio://something";n.artist="Classical live";n.title="BBC Radio 3";
      screen.refresh(); snapshot(a,"radio");
      assertEquals("Stop radio",((View)get(screen,"centre")).getContentDescription());
      PodPlayer player=PodPlayer.get(a);
      PodcastStore.Episode active=new PodcastStore.Episode();
      active.url="https://example.org/sample.mp3";active.title="Episode title";active.show="Example show";
      player.current=active;player.remote=true;player.target=h.leader();
      n.uri=active.url;n.title="Generic speaker label";
      screen.refresh();
      assertEquals("Episode title",((TextView)get(screen,"title")).getText().toString());
      assertEquals("Previous episode",((View)get(screen,"back")).getContentDescription());
      assertEquals(View.VISIBLE,((View)get(screen,"episodeLink")).getVisibility());
      player.current=null;player.remote=false;player.target=null;
      n.uri="x-sonos-htastream:RINCON_A:spdif";
      screen.refresh(); snapshot(a,"tv");
      assertEquals(View.GONE,((View)get(screen,"episodeLink")).getVisibility());
      n.uri="x-rincon-queue:RINCON_A#0";
      call(screen,"settings",h.leader()); Thread.sleep(400); Shadows.shadowOf(Looper.getMainLooper()).idle(); snapshot(a,"sheetSound");
      Class enumClass=Class.forName("uk.smartdev.wave.SonosScreen$Collection");
      queueSize.set(146);
      n.track=132;n.tracks=146;
      screen.refresh();
      awaitView(window,"Restart Testing 131");
      assertNotNull(action(window,"Play queue track 131, Testing 130"));
      assertNotNull(action(window,"Play queue track 140, Testing 139"));
      assertNull(action(window,"Play queue track 130, Testing 129"));
      assertNull(action(window,"Play queue track 141, Testing 140"));
      assertEquals("132 of 146",((TextView)get(screen,"queuePosition")).getText().toString());
      n.track=146;
      screen.refresh();
      awaitView(window,"Restart Testing 145");
      assertNotNull(action(window,"Play queue track 137, Testing 136"));
      assertNull(action(window,"Play queue track 136, Testing 135"));
      assertTrue(action(window,"View full queue").performClick());
      View paged=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
      View jump=awaitView(paged,"Jump to queue position");
      assertEquals("129–146 of 146",((TextView)jump).getText().toString());
      assertTrue(action(paged,"Previous queue page").performClick());
      paged=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
      jump=awaitView(paged,"Jump to queue position");
      assertEquals("65–128 of 146",((TextView)jump).getText().toString());
      assertTrue(jump.performClick());
      AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
      ((EditText)find(prompt.getWindow().getDecorView(),EditText.class)).setText("17");
      prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      paged=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
      jump=awaitView(paged,"Jump to queue position");
      assertEquals("1–64 of 146",((TextView)jump).getText().toString());
      queueSize.set(8);n.track=2;n.tracks=8;
      call(screen,"browse",Enum.valueOf(enumClass,"QUEUE")); Thread.sleep(400); Shadows.shadowOf(Looper.getMainLooper()).idle(); snapshot(a,"sheetQueue");
      AlertDialog latest=ShadowAlertDialog.getLatestAlertDialog();
      assertTrue(latest.isShowing());
      ListView list=(ListView)find(latest.getWindow().getDecorView(),ListView.class);
      assertNotNull(list);
      assertEquals(8,list.getAdapter().getCount());
      View first=list.getAdapter().getView(0,null,list);
      View more=((ViewGroup)first).getChildAt(3);
      assertTrue(more.performClick());
      latest=ShadowAlertDialog.getLatestAlertDialog();
      assertTrue(latest.isShowing());
      assertTrue(latest.getListView().performItemClick(null,0,0));
      awaitCommand(commands,"ReorderTracksInQueue",screen);
      Thread.sleep(250); Shadows.shadowOf(Looper.getMainLooper()).idle();
      latest=ShadowAlertDialog.getLatestAlertDialog();
      assertTrue(latest.getButton(AlertDialog.BUTTON_NEUTRAL).performClick());
      assertFalse(commands.contains("RemoveAllTracksFromQueue"));
      latest=ShadowAlertDialog.getLatestAlertDialog();
      latest.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      awaitCommand(commands,"RemoveAllTracksFromQueue",screen);
      call(screen,"settings",h.leader()); Thread.sleep(250); Shadows.shadowOf(Looper.getMainLooper()).idle();
      latest=ShadowAlertDialog.getLatestAlertDialog();
      Switch sw=(Switch)find(latest.getWindow().getDecorView(),Switch.class);
      assertNotNull(sw); sw.performClick();
      Thread.sleep(250); Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertTrue(commands.contains("SetLoudness"));
      sw=(Switch)find(latest.getWindow().getDecorView(),Switch.class);
      assertFalse(sw.isChecked());
      ((View)get(screen,"centre")).performClick();
      awaitCommand(commands,"Pause",screen);
      list=openFavourites(screen,enumClass);
      assertTrue(list.performItemClick(null,2,2));
      awaitCommand(commands,"Play",screen);
      assertTrue(commands.toString(),commands.contains("SetAVTransportURI"));
      assertTrue(commands.toString(),commands.contains("Play"));
      int beforeBrowse=commands.size();
      // A show favourite opens its saved episode list and keeps the room
      // without changing what is playing. No remote feed or search is needed.
      PodcastStore.Show show=new PodcastStore.Show();
      show.title="My podcast"; show.feed="https://example.org/series.xml";
      PodcastStore.Episode episode=new PodcastStore.Episode();
      episode.show=show.title; episode.feed=show.feed;
      episode.title="A saved episode"; episode.url="https://example.org/audio.mp3";
      show.episodes.add(episode);
      PodcastStore.get(a).subscribe(show);
      list=openFavourites(screen,enumClass);
      assertTrue(list.performItemClick(null,1,1));
      latest=ShadowAlertDialog.getLatestAlertDialog();
      assertEquals("Find episodes", latest.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
      assertEquals(1,get(a,"tab"));
      list=openFavourites(screen,enumClass);
      assertTrue(list.performItemClick(null,0,0));
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertEquals(2,get(a,"tab"));
      Object podcasts=get(a,"podcasts");
      long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
      while(get(podcasts,"series")==null && System.nanoTime()<deadline) {
          Shadows.shadowOf(Looper.getMainLooper()).idle();
          Thread.sleep(10);
      }
      assertEquals("RINCON_A",get(podcasts,"route"));
      assertNotNull(get(podcasts,"series"));
      assertEquals(show.title,((PodcastStore.Show)get(podcasts,"series")).title);
      List<String> browsing=commands.subList(beforeBrowse,commands.size());
      assertFalse(browsing.toString(),browsing.contains("SetAVTransportURI"));
      assertFalse(browsing.toString(),browsing.contains("Play"));
      assertFalse(browsing.toString(),browsing.contains("AddURIToQueue"));
      screen.hide();
      System.out.println(commands);

    }
  }
}
