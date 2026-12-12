package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.widget.Toast;
import uk.smartdev.wave.Sonos.Room;

/** Scope a timer to the selected output. For direct playback the speaker itself keeps time. */
final class Sleep {
    private final MainActivity a;
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final int[] choices={15,30,45,60,0};
    private static long streamUntil,localUntil;
    private static StreamService.Session owner;
    private static Runnable streamStop,phoneStop;
    Sleep(MainActivity view) { a=view; }
    private Room room(int tab) {
        PodPlayer p=PodPlayer.get(a);
        return tab==2 && p.remote ? p.target : a.house.leader();
    }
    private int output(int tab) {
        PodPlayer p=PodPlayer.get(a);
        if (tab==2 && p.remote)return 2;
        if (StreamService.active!=null)return 0;
        if (tab==2 && p.current!=null)return 1;
        return 2;
    }
    String remaining(int tab) {
        int out=output(tab);
        Room r=room(tab);
        long until=out==0?streamUntil:out==1?localUntil:r==null?0:a.house.prefs.getLong("timer:"+r.id,0);
        long left=until-(out==2?System.currentTimeMillis():SystemClock.elapsedRealtime());
        return left<=0?"":(1+(left-1)/60000)+"m";
    }
    void dialog(int tab) {
        int out=output(tab);
        Room r=room(tab);
        StreamService.Session live=StreamService.active;
        if(out==2 && r==null) {a.info("Sleep timer","Choose a room or start a podcast first.");return;}
        String name=out==0?"phone stream":out==1?"phone podcast":r.name;
        String left=remaining(tab);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("Sleep timer · "+name)
                .setItems(new String[]{"15 minutes","30 minutes","45 minutes","60 minutes","Turn timer off"},(v,index)->{
                    int seconds=choices[index]*60;
                    if(out==2)speaker(r,seconds);
                    else {
                        if(out==0 && live!=StreamService.active){message("The stream ended");return;}
                        schedule(a.getApplicationContext(),out==0?live:null,seconds);
                        message(seconds==0?"Timer off":"Timer set for "+choices[index]+" minutes");
                    }
                }).setNegativeButton("Cancel",null).show();
        if(!left.isEmpty())d.setTitle(name+"  ·  "+left+" left");
        if(out==2) a.house.control.execute(()->{
            try {
                int sec=Sonos.sleep(r.ip);
                main.post(()->{
                    if(!d.isShowing())return;
                    remember(r,sec);
                    if(sec>0)d.setTitle(name+"  ·  "+((sec+59)/60)+"m left");
                    else d.setTitle("Sleep timer · "+name);
                });
            } catch(Exception ignored) {}
        });
    }
    private void remember(Room r,int seconds){
        a.house.prefs.edit().putLong("timer:"+r.id,seconds==0?0:System.currentTimeMillis()+seconds*1000L).apply();
    }
    private void message(String text){Toast.makeText(a.getApplicationContext(),text,Toast.LENGTH_SHORT).show();}
    private void speaker(Room r,int seconds) {
        a.house.control.execute(()->{
            try {
                Sonos.sleep(r.ip,seconds);
                main.post(()->{remember(r,seconds);message(seconds==0?"Timer off":r.name+" will stop in "+seconds/60+" minutes");});
            } catch(Exception e) {main.post(()->message("Sonos could not set this timer. Check the selected room."));}
        });
    }
    static void ended(StreamService.Session s) {
        if(owner!=s)return;
        if(streamStop!=null)main.removeCallbacks(streamStop);
        streamStop=null;owner=null;streamUntil=0;
    }
    static void schedule(Context c,StreamService.Session s,int seconds){
        long duration=seconds*1000L;
        if(s!=null){
            if(owner!=null)ended(owner);
            if(seconds==0)return;
            owner=s;
            streamUntil=SystemClock.elapsedRealtime()+duration;
            streamStop=()->{
                if(owner==s && StreamService.active==s) {
                    PodPlayer p=PodPlayer.get(c);
                    if(!p.remote && p.playing)p.pause();
                    c.stopService(new Intent(c,StreamService.class));
                }
                ended(s);
            };
            main.postDelayed(streamStop,duration);
        } else {
            if(phoneStop!=null)main.removeCallbacks(phoneStop);
            phoneStop=null;localUntil=0;
            if(seconds==0)return;
            localUntil=SystemClock.elapsedRealtime()+duration;
            phoneStop=()->{
                PodPlayer p=PodPlayer.get(c);
                if(!p.remote && (p.playing||p.busy))p.pause();
                localUntil=0;phoneStop=null;
            };
            main.postDelayed(phoneStop,duration);
        }
    }
}
