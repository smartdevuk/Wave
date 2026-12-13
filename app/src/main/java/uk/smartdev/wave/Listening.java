package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.*;

/** Room shortcuts. Preferences store stable room IDs, never IPs or music service credentials. */
final class Listening {
    final MainActivity a;
    final House h;
    private LinearLayout shelf;
    private String lastShelf;
    private static final String KEY="listeningScenes1";

    Listening(MainActivity a){this.a=a; h=a.house;}
    private TextView chip(String text,Runnable action){
        TextView t=a.label(text,14,MINT);
        t.setGravity(Gravity.CENTER);
        t.setBackground(a.touch(SELECTED,SELECTED_EDGE,12));
        a.button(t,text,v->action.run());
        return t;
    }
    TextView actions(LinearLayout panel,Runnable close){
        LinearLayout row=a.row();
        a.pad(row,0,8,10);
        TextView quiet=chip("Quiet for a moment",()->{if(close!=null)close.run();quiet();});
        a.flex(row,quiet,46); a.gap(row,9);
        a.add(row,chip("Scenes",()->{if(close!=null)close.run();open();}),96,46);
        panel.addView(row);
        update(quiet);
        return quiet;
    }
    void shelf(LinearLayout parent){
        shelf=a.col(); parent.addView(shelf); refreshShelf();
    }
    void update(TextView quiet){
        ((View)quiet.getParent()).setVisibility(h.leader()==null?View.GONE:View.VISIBLE);
        String label=h.quiet.containsKey(h.selected)?"Restore volume":"Quiet for a moment";
        if(!label.contentEquals(quiet.getText())){quiet.setText(label);quiet.setContentDescription(label);}
        quiet.setEnabled(h.busy.isEmpty());
        refreshShelf();
    }

    static boolean restorable(int saved,int now){
        return saved>1 && saved<=100 && now==saved/3;
    }
    void quiet(){
        Room lead=h.leader();
        if(lead==null)return;
        Map<String,Integer> before=h.quiet.get(lead.id);
        List<String> members=Presets.members(h);
        Runnable go=()->h.listen(before==null?"Turning down":"Restoring",lead.id,()->{
            List<Room> rooms=Sonos.topology(lead.ip);
            Set<String> current=new HashSet<>();
            for(Room r:rooms)if(lead.id.equals(r.coordinator))current.add(r.id);
            if(!current.equals(new HashSet<>(members)))throw new IOException("Group changed. Check the rooms.");
            Map<String,Integer> restore=before==null?new LinkedHashMap<>():new LinkedHashMap<>(before);
            int changes=0;
            try {
                for(String id:members){
                    Room r=House.find(rooms,id);
                    if(before!=null&&!before.containsKey(id))continue;
                    if(Sonos.muted(r.ip))continue;
                    int level=Sonos.volume(r.ip);
                    if(before==null){
                        if(level<2)continue;
                        Sonos.volume(r.ip,level/3);
                        restore.put(id,level);
                    } else {
                        if(!restorable(before.get(id),level))continue;
                        Sonos.volume(r.ip,before.get(id));
                        restore.remove(id);
                    }
                    changes++;
                }
                // A deliberate change in another controller cancels that room's undo.
                if(before!=null)restore.clear();
            } finally {
                if(restore.isEmpty())h.quiet.remove(lead.id);else h.quiet.put(lead.id,restore);
            }
            if(changes==0)h.main.post(()->toast(before==null?"No audible rooms to turn down":"Levels have changed. Left them as they are."));
            return rooms;
        });
        if(before!=null&&Collections.max(before.values())>40)
            new AlertDialog.Builder(a).setTitle("Restore louder rooms?")
                .setMessage("Unchanged rooms will return to their earlier levels, up to "+Collections.max(before.values())+"%.")
                .setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,i)->go.run()).show();
        else go.run();
    }

    private void toast(String msg){Toast.makeText(h.context,msg,Toast.LENGTH_LONG).show();}
    private JSONObject scenes(){
        try{return new JSONObject(h.prefs.getString(KEY,"{}"));}catch(JSONException e){return new JSONObject();}
    }
    private void save(JSONObject all){
        h.prefs.edit().putString(KEY,all.toString()).apply();
        refreshShelf();
    }
    private ArrayList<String> names(JSONObject all){
        ArrayList<String> keys=new ArrayList<>();
        Iterator<String> it=all.keys();
        while(it.hasNext()){String k=it.next();if(all.optJSONObject(k)!=null)keys.add(k);}
        keys.sort(String.CASE_INSENSITIVE_ORDER);
        return keys;
    }
    private void refreshShelf(){
        if(shelf==null)return;
        String value=h.prefs.getString(KEY,"{}");
        if(value.equals(lastShelf))return;
        lastShelf=value;
        shelf.removeAllViews();
        JSONObject all=scenes();
        if(all.length()==0)return;
        TextView t=a.title("Saved scenes",18);a.pad(t,0,10,12);shelf.addView(t);
        for(String key:names(all)){
            JSONObject scene=all.optJSONObject(key);
            TextView run=chip(key,()->review(key,scene));
            a.ellipsise(run);a.add(shelf,run,MATCH_PARENT,46);a.gap(shelf,7);
        }
    }
    void open(){
        JSONObject all=scenes();
        ArrayList<String> keys=names(all);
        ArrayList<String> labels=new ArrayList<>();
        labels.add("Save current group as a scene…");
        for(String name:keys){
            JSONObject scene=all.optJSONObject(name);
            int timer=scene.optInt("minutes");
            labels.add(name+(timer>0?"  ·  "+timer+" min":""));
        }
        new AlertDialog.Builder(a).setTitle("Scenes")
            .setItems(labels.toArray(new String[0]),(d,n)->{
                if(n==0)edit(null,null);
                else{String k=keys.get(n-1);review(k,all.optJSONObject(k));}
            }).setNegativeButton("Done",null).show();
    }
    static List<String> members(JSONObject scene){
        JSONArray ids=scene.optJSONArray("rooms");
        ArrayList<String> result=new ArrayList<>();
        if(ids!=null)for(int i=0;i<ids.length();i++)result.add(ids.optString(i));
        return result;
    }
    private void review(String name,JSONObject scene){
        StringBuilder summary=new StringBuilder();
        for(String id:members(scene)){
            Room r=h.find(id);
            summary.append(r==null?"Unavailable room":r.name).append("   ").append(scene.optInt("v:"+id)).append("%\n");
        }
        if(scene.has("Bass"))summary.append("\nBass ").append(scene.optInt("Bass")).append("   Treble ").append(scene.optInt("Treble")).append('\n');
        if(scene.optInt("minutes")>0)summary.append("Sleep in ").append(scene.optInt("minutes")).append(" minutes\n");
        if(scene.has("track"))summary.append("Play ").append(scene.optString("title")).append('\n');
        summary.append("\nThis restores grouping and levels. Extra rooms leave the group. Mutes stay as they are.");
        new AlertDialog.Builder(a).setTitle(name).setMessage(summary)
            .setNegativeButton("Cancel",null).setPositiveButton("Run scene",(d,i)->run(scene))
            .setNeutralButton("Edit",(d,i)->edit(name,scene)).show();
    }

    private SeekBar level(LinearLayout panel,String label,int initial,int min,int max){
        LinearLayout bar=a.row();
        TextView name=a.label(label,14,INK);a.ellipsise(name);
        a.flex(bar,name,44);
        TextView value=a.mono(String.valueOf(initial),14,MINT);value.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        a.add(bar,value,39,44);
        panel.addView(bar);
        Level slider=new Level(a,true);
        slider.setMin(min);slider.setMax(max);slider.setProgress(initial);
        slider.setContentDescription(label+" level");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){value.setText(String.valueOf(p));}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        a.add(panel,slider,MATCH_PARENT,40);
        return slider;
    }
    private void edit(String oldName,JSONObject original){
        List<String> ids=original==null?Presets.members(h):members(original);
        if(ids.isEmpty()){toast("Choose a room first.");return;}
        ScrollView scroll=new ScrollView(a);
        LinearLayout panel=a.col();a.pad(panel,21,6,12);scroll.addView(panel);
        EditText name=new EditText(a); name.setSingleLine();name.setTextColor(INK);name.setHintTextColor(FAINT);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(38)});
        name.setContentDescription("Scene name"); name.setHint("Scene name");if(oldName!=null)name.setText(oldName);
        panel.addView(name);
        Map<String,SeekBar> sliders=new LinkedHashMap<>();
        for(String id:ids){
            Room r=h.find(id);
            Integer volume=original==null?h.levels.get(id):Integer.valueOf(original.optInt("v:"+id,-1));
            if(volume==null||volume<0){toast("Refresh the room levels first.");return;}
            sliders.put("v:"+id,level(panel,r==null?"Unavailable room":r.name,volume,0,100));
        }
        final String[] track={original==null?"":original.optString("track"),original==null?"":original.optString("title")};
        LinearLayout source=a.row();
        source.setBackground(a.touch(SELECTED,SELECTED_EDGE,12));
        a.pad(source,12,0,0);
        a.add(source,new Icon(a,"music",MINT,20),24,48);a.gap(source,9);
        TextView choose=a.label(track[0].isEmpty()?"Keep current source":track[1],15,INK);
        choose.setMaxLines(1);choose.setEllipsize(android.text.TextUtils.TruncateAt.END);
        a.flex(source,choose,48);
        a.add(source,new Icon(a,"chevron",MINT,16),24,48);
        a.button(source,"Choose a Sonos favourite",v->favourite(ids.get(0),track,choose,source));
        a.gap(panel,8);a.add(panel,source,MATCH_PARENT,48);
        Spinner timer=new Spinner(a);
        int[] minutes={0,10,15,20,30,45,60,90,120};
        List<String> labels=new ArrayList<>();int selection=0;
        for(int i=0;i<minutes.length;i++){
            if(original!=null&&minutes[i]==original.optInt("minutes"))selection=i;
            labels.add(i==0?"Leave timer unchanged":"Sleep in "+minutes[i]+" min");
        }
        timer.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_spinner_dropdown_item,labels));
        timer.setSelection(selection);timer.setContentDescription("Scene sleep timer");
        a.add(panel,timer,MATCH_PARENT,52);
        CheckBox eq=new CheckBox(a);eq.setText("Set bass and treble");eq.setTextColor(INK);panel.addView(eq);
        LinearLayout tones=a.col();panel.addView(tones);
        for(String k:new String[]{"Bass","Treble"})sliders.put(k,level(tones,k,original==null?0:original.optInt(k),-10,10));
        eq.setChecked(original!=null&&original.has("Bass"));
        tones.setVisibility(eq.isChecked()?View.VISIBLE:View.GONE);
        eq.setOnCheckedChangeListener((b,on)->tones.setVisibility(on?View.VISIBLE:View.GONE));
        AlertDialog.Builder builder=new AlertDialog.Builder(a).setTitle(original==null?"New scene":"Edit scene")
            .setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null);
        if(original!=null)builder.setNeutralButton("Delete",null);
        AlertDialog dialog=builder.show();
        if(original!=null)dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->
            new AlertDialog.Builder(a).setTitle("Delete "+oldName+"?").setNegativeButton("Cancel",null)
            .setPositiveButton("Delete",(d,i)->{JSONObject all=scenes();all.remove(oldName);save(all);dialog.dismiss();}).show());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            JSONObject all=scenes(), scene=new JSONObject();
            String key=name.getText().toString().trim();
            if(key.isEmpty()||(!key.equals(oldName)&&all.has(key))){name.setError("Choose a unique name");return;}
            try{
                scene.put("rooms",new JSONArray(ids));scene.put("minutes",minutes[timer.getSelectedItemPosition()]);
                for(String k:sliders.keySet())if(k.startsWith("v:")||eq.isChecked())scene.put(k,sliders.get(k).getProgress());
                if(!track[0].isEmpty()){scene.put("track",track[0]);scene.put("title",track[1]);}
                if(oldName!=null)all.remove(oldName);
                all.put(key,scene);save(all);dialog.dismiss();toast("Scene saved.");
            }catch(JSONException e){toast("Could not save this scene.");}
        });
    }
    private static String hash(String uri)throws Exception{
        return android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(uri.getBytes(StandardCharsets.UTF_8)),android.util.Base64.NO_WRAP);
    }
    private void favourite(String id,String[] track,TextView choose,View source){
        Room room=h.find(id);
        if(room==null){toast("This room is offline.");return;}
        source.setEnabled(false);
        h.readers.execute(()->{
            List<String> titles=new ArrayList<>(),ids=new ArrayList<>();
            titles.add("Keep current source");ids.add("");
            try{
                for(Sonos.Item item:Sonos.favourites(room.ip))
                    if(!item.uri.isEmpty()){titles.add(item.title);ids.add(hash(item.uri));}
            }catch(Exception ignored){}
            h.main.post(()->{
                if(!choose.isAttachedToWindow())return;
                source.setEnabled(true);
                new AlertDialog.Builder(a).setTitle(ids.size()==1?"No playable favourites":"Sonos favourites")
                    .setItems(titles.toArray(new String[0]),(d,i)->{
                        track[0]=ids.get(i);track[1]=titles.get(i);choose.setText(track[1]);source.setContentDescription("Source, "+track[1]);
                    }).setNegativeButton("Cancel",null).show();
            });
        });
    }

    private void run(JSONObject s){
        List<String> wanted=members(s);
        Room lead=wanted.isEmpty()?null:h.find(wanted.get(0));
        if(lead==null){toast("The saved main room is offline.");return;}
        if(StreamService.active!=null){toast("Stop phone streaming before running a scene.");return;}
        h.listen("Applying scene",lead.id,()->{
            List<Room> rooms=Sonos.topology(lead.ip);
            Presets.validate(rooms,wanted);
            Map<String,Integer> levels=new LinkedHashMap<>();
            for(String id:wanted){
                int v=s.optInt("v:"+id,-1);
                if(v<0||v>100)throw new IOException("Check the saved volumes.");
                levels.put(id,Sonos.volume(House.find(rooms,id).ip));
            }
            Sonos.Item source=null;
            if(s.has("track")){
                for(Sonos.Item item:Sonos.favourites(lead.ip))
                    if(!item.uri.isEmpty()&&hash(item.uri).equals(s.optString("track"))){source=item;break;}
                if(source==null)throw new IOException("The saved favourite is unavailable. Edit the scene.");
            }
            for(String id:wanted)if(s.getInt("v:"+id)<levels.get(id))
                Sonos.volume(House.find(rooms,id).ip,s.getInt("v:"+id));
            rooms=Presets.restoreChecked(lead.ip,wanted,rooms);
            for(String id:wanted){
                Room r=House.find(rooms,id);
                if(Sonos.volume(r.ip)!=s.getInt("v:"+id))Sonos.volume(r.ip,s.getInt("v:"+id));
                if(s.has("Bass"))for(String tone:new String[]{"Bass","Treble"})Sonos.tone(r.ip,tone,s.getInt(tone));
            }
            if(source!=null){
                Sonos.playItem(lead.ip,lead.id,source);
                final String uri=Sonos.queues(source)?"":source.uri;
                h.main.post(()->{if(a.hasWindowFocus())MusicWatch.start(a,lead,uri);});
            }
            if(s.optInt("minutes")>0)Sonos.sleep(lead.ip,s.getInt("minutes")*60);
            return rooms;
        });
    }
}
