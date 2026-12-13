package uk.smartdev.wave;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.*;
import uk.smartdev.wave.Sonos.Room;
import uk.smartdev.wave.Sonos.Now;

import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.*;

/** A snapshot of what's playing across the house, only while choosing a group.
 * Room selection never waits for a slower speaker's metadata. */
final class GroupPicker {
    interface Read { Now read(String ip) throws IOException; }
    private final MainActivity a;
    private final House h;
    private final Read read;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final List<Card> cards=new ArrayList<>();
    private final AlertDialog dialog;
    private final TextView note;
    private boolean active=true;
    private int changes;

    GroupPicker(MainActivity a,Read read){
        this.a=a;this.h=a.house;this.read=read;
        LinearLayout body=a.col();a.pad(body,16,6,6);
        note=a.label("Tap a group to control it.",14,SUB);a.pad(note,4,0,12);
        body.addView(note);
        for(Room r:h.rooms)if(r.id.equals(r.coordinator)){
            Card card=new Card(body,r);
            cards.add(card);
            a.gap(body,8);
        }
        ScrollView scroll=new ScrollView(a);scroll.addView(body);
        dialog=new AlertDialog.Builder(a).setTitle("Around the house").setView(scroll)
                .setNegativeButton("Done",null).setNeutralButton("Pause all",null).create();
        dialog.setOnDismissListener(d->{active=false;ui.removeCallbacksAndMessages(null);});
        dialog.show();
        View pause=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        pause.setVisibility(cards.size()>1?View.VISIBLE:View.GONE);
        pause.setOnClickListener(v->pauseAll());
        update();
        refresh();
    }
    private void update(){
        boolean any=false;
        for(Card card:cards)if(card.playing()&&card.available())any=true;
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(changes==0&&any);
    }
    private void refresh(){
        if(!active||a.isFinishing())return;
        for(Card card:cards)card.load();
        ui.postDelayed(this::refresh,9000);
    }
    private void pauseAll(){
        Map<Card,Now> targets=new LinkedHashMap<>();
        List<String> names=new ArrayList<>();
        for(Card card:cards)if(card.playing()&&card.available()){
            targets.put(card,card.current);
            names.add(card.name);
        }
        if(targets.isEmpty())return;
        new AlertDialog.Builder(a).setTitle("Pause playing groups?")
            .setMessage(String.join("\n",names)+"\n\nLive radio will stop. Groups that change source are skipped.")
            .setNegativeButton("Cancel",null).setPositiveButton("Pause all",(d,i)->{
                if(active)for(Map.Entry<Card,Now> t:targets.entrySet())t.getKey().change(t.getValue());
            }).show();
    }
    static Map<String,String> members(List<Room> rooms,String coordinator){
        Map<String,String> members=new HashMap<>();
        for(Room r:rooms)if(coordinator.equals(r.coordinator))members.put(r.id,r.ip);
        return members;
    }
    private final class Card {
        final Room room;
        final Map<String,String> group;
        final String name;
        final TextView detail;
        final Icon transport;
        Now current;
        boolean loading,busy;
        int ticket;
        Card(LinearLayout body,Room room){
            this.room=room;
            group=members(h.rooms,room.id);
            List<String> labels=new ArrayList<>();labels.add(room.name);
            for(Room other:h.rooms)if(group.containsKey(other.id)&&!other.id.equals(room.id))labels.add(other.name);
            name=String.join(" + ",labels);
            boolean chosen=h.selected.equals(room.id);
            LinearLayout card=a.row();a.pad(card,8,4,4);
            card.setBackground(a.box(chosen?SELECTED:TILE,chosen?SELECTED_EDGE:BORDER,14));
            LinearLayout target=a.row();
            a.add(target,new Icon(a,chosen?"tick":"group",chosen?MINT:SOFT,20),34,52);a.gap(target,5);
            LinearLayout text=a.col();
            TextView title=a.label(name,16,chosen?MINT:INK);a.ellipsise(title);text.addView(title);
            detail=a.label("Checking…",13,SUB);a.ellipsise(detail);a.gap(text,4);text.addView(detail);
            a.flex(target,text,WRAP_CONTENT);
            a.button(target,"Control "+name,v->select());
            a.flex(card,target,64);
            transport=new Icon(a,"play",MINT,19);
            transport.setBackground(a.touch(0,0,22));
            a.button(transport,"Playback in "+name,v->change(current));
            a.add(card,transport,48,48);
            body.addView(card);
            show();
        }
        void select(){
            if(!h.busy.isEmpty()||changes!=0||StreamService.active!=null)return;
            if(!group.equals(members(h.rooms,room.id))){
                note.setText("The rooms changed. Close this view and refresh.");return;
            }
            h.choose(room.id);dialog.dismiss();
        }
        boolean playing(){return current!=null&&"PLAYING".equals(current.state);}
        boolean available(){
            return current!=null&&!current.uri.startsWith("x-sonos-htastream:")
                &&!"NO_MEDIA_PRESENT".equals(current.state)&&!"TRANSITIONING".equals(current.state)
                &&!current.uri.isEmpty() && !current.uri.contains("/soyes-sync/");
        }
        void show(){
            if(current!=null){
                String title=current.title.isEmpty()?"":(" · "+current.title);
                String detailText=playing()?"Playing":"PAUSED_PLAYBACK".equals(current.state)?"Paused":"Stopped";
                if("NO_MEDIA_PRESENT".equals(current.state))detailText="Nothing playing";
                detail.setText((busy?"Updating…":detailText)+title);
            }
            boolean on=available()&&!busy;
            transport.setEnabled(on);transport.setAlpha(on?1f:.3f);
            boolean stop=playing()&&radio(current);
            transport.set(stop?"stop":playing()?"pause":"play",MINT);
            transport.setContentDescription((stop?"Stop radio in ":playing()?"Pause ":"Play ")+name);
        }
        void load(){
            if(loading||busy||!active)return;
            final int turn=++ticket;
            loading=true;
            h.readers.execute(()->{
                Now data=null;
                try{data=read.read(room.ip);}catch(Exception ignored){}
                Now result=data;
                ui.post(()->{
                    if(!active||turn!=ticket)return;
                    loading=false;
                    current=result;
                    if(result==null)detail.setText("Unavailable");
                    show();update();
                });
            });
        }
        void change(Now expected){
            if(busy||expected==null||!available()||!active)return;
            if(!h.busy.isEmpty()||StreamService.active!=null){note.setText("Wait for the current change to finish.");return;}
            ticket++;loading=false;busy=true;changes++;show();update();
            h.control.execute(()->{
                String message="";
                try{
                    List<Room> rows=Sonos.topology(room.ip);
                    if(!group.equals(members(rows,room.id))||!expected.uri.equals(Sonos.currentUri(room.ip))
                       ||!expected.state.equals(Sonos.state(room.ip)))
                        throw new IOException("This group changed.");
                    if(!"PLAYING".equals(expected.state))Sonos.resume(room.ip);
                    else if(radio(expected))Sonos.stop(room.ip);
                    else Sonos.pause(room.ip);
                }catch(Exception failure){message="Check "+name+" before trying again.";}
                final String status=message;
                ui.post(()->{
                    if(!active)return;
                    busy=false;changes--;current=null;
                    if(!status.isEmpty())note.setText(status);
                    show();update();load();
                });
            });
        }
    }
    static boolean radio(Now n){
        return n.uri.startsWith("x-rincon-mp3radio:")||n.uri.startsWith("x-sonosapi-stream:")||n.uri.startsWith("x-sonosapi-radio:");
    }
}
