package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.widget.*;
import org.json.*;
import java.io.IOException;
import java.util.*;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Instruments.*;

/** Stable RINCON IDs, never cached IPs. The lead is always the first member. */
final class Presets {
    final House h;
    final MainActivity a;
    Presets(MainActivity a) { this.a=a; h=a.house; }
    static ArrayList<String> members(House h) {
        ArrayList<String> ids=new ArrayList<>();
        if(h.leader()==null) return ids;
        ids.add(h.selected);
        for(Room r:h.rooms) if(r.coordinator.equals(h.selected) && !r.id.equals(h.selected)) ids.add(r.id);
        return ids;
    }
    static void remember(House h) {
        List<String> ids=members(h);
        if (ids.isEmpty())return;
        String next=new JSONArray(ids).toString();
        String prior=h.prefs.getString("lastGroup","[]");
        if (!prior.equals(next)) h.prefs.edit().putString("previousGroup",prior).putString("lastGroup",next).apply();
    }
    private List<String> last() {
        try {
            List<String> last=ids(new JSONArray(h.prefs.getString("lastGroup","[]")));
            return last.equals(members(h)) ? ids(new JSONArray(h.prefs.getString("previousGroup","[]"))) : last;
        }
        catch (JSONException e) { return new ArrayList<>(); }
    }
    private ArrayList<String> ids(JSONArray list) {
        ArrayList<String> ids=new ArrayList<>();
        if(list!=null) for(int i=0;i<list.length();i++) {
            String id=list.optString(i,""); if(!id.isEmpty() && !ids.contains(id))ids.add(id);
        }
        return ids;
    }
    private JSONObject saved() {
        try { return new JSONObject(h.prefs.getString("presets","{}")); }
        catch(JSONException e) { return new JSONObject(); }
    }
    private void write(JSONObject collection) {
        h.prefs.edit().putString("presets",collection.toString()).apply();
    }
    private String names(List<String> ids) {
        List<String> rooms=new ArrayList<>();
        for(String id:ids) { Room r=h.find(id); rooms.add(r==null?"Unavailable room":r.name); }
        return android.text.TextUtils.join(", ",rooms);
    }
    void open() {
        if(h.leader()==null) { a.info("Room presets","Find your speakers first. Then group the rooms you want to save.");return; }
        JSONObject all=saved();
        List<String> keys=new ArrayList<>();
        Iterator<String> cursor=all.keys(); while(cursor.hasNext())keys.add(cursor.next());
        keys.sort(String.CASE_INSENSITIVE_ORDER);
        List<String> choices=new ArrayList<>();
        choices.add("Save current rooms…");
        List<String> last=last();
        boolean restore=!last.isEmpty() && !last.equals(members(h));
        if(restore) choices.add("Restore last  ·  "+names(last));
        for(String name:keys)choices.add(name+"  ·  "+names(ids(all.optJSONArray(name))));
        new AlertDialog.Builder(a).setTitle("Room presets").setItems(choices.toArray(new String[0]),(d,i)->{
            if(i==0) save();
            else if (restore && i==1) apply("Last selection",last,false);
            else {
                String name=keys.get(i-(restore?2:1));
                apply(name,ids(all.optJSONArray(name)),true);
            }
        }).setNegativeButton("Done",null).show();
    }
    private void save() {
        List<String> selected=members(h);
        EditText input=new EditText(a);
        input.setSingleLine();input.setHint("Downstairs");input.setHintTextColor(FAINT);
        input.setTextColor(INK);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(34)});
        LinearLayout body=a.col(); a.pad(body,22,8,4);body.addView(input);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("Save room preset")
                .setMessage(names(selected)).setView(body).setNegativeButton("Cancel",null).setPositiveButton("Save",null).show();
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String key=input.getText().toString().trim();
            if(key.isEmpty()){input.setError("Give this preset a name");return;}
            JSONObject obj=saved();
            if(obj.has(key)){input.setError("That name is already saved");return;}
            try {
                obj.put(key,new JSONArray(selected)); write(obj); d.dismiss();
                Toast.makeText(a,"Preset saved",Toast.LENGTH_SHORT).show();
            } catch(JSONException ignored){input.setError("Choose another name");}
        });
    }
    private void apply(String name,List<String> target,boolean canDelete) {
        AlertDialog.Builder ask=new AlertDialog.Builder(a).setTitle(name)
                .setMessage(names(target)+"\n\nApply these rooms in Sonos? Their current volume levels will stay unchanged.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Apply",(d,i)->h.applyRooms(target));
        if(canDelete)ask.setNeutralButton("Delete",(d,i)->new AlertDialog.Builder(a)
                .setTitle("Delete "+name+"?").setNegativeButton("Cancel",null)
                .setPositiveButton("Delete",(d2,k)->{JSONObject all=saved();all.remove(name);write(all);}).show());
        ask.show();
    }

    /** Validate the whole edit before moving a single room. Never dissolve an unrelated group. */
    static List<Room> restore(String seed,List<String> wanted) throws Exception {
        List<Room> rows=Sonos.topology(seed);
        validate(rows,wanted);
        return restoreChecked(seed,wanted,rows);
    }
    static void validate(List<Room> rows,List<String> wanted) throws IOException {
        if(wanted.isEmpty()||new HashSet<>(wanted).size()!=wanted.size()) throw new IOException("Invalid saved group.");
        String lead=wanted.get(0);
        for(String id:wanted) {
            Room room=House.find(rows,id);
            if(room==null)throw new IOException("A saved room is offline. No changes made.");
            if(!id.equals(lead) && room.coordinator.equals(id))
                for(Room r:rows)if(r.coordinator.equals(id) && !wanted.contains(r.id))
                    throw new IOException(room.name+" leads a different group. Ungroup it first.");
        }
    }
    static List<Room> restoreChecked(String seed,List<String> wanted,List<Room> rows) throws Exception {
        String lead=wanted.get(0);
        Room anchor=House.find(rows,lead);
        if(!anchor.coordinator.equals(lead))rows=move(seed,anchor,lead,true);
        // Free any subgroups before moving their coordinator.
        for(Room r:new ArrayList<>(rows)) {
            boolean extra=r.coordinator.equals(lead) && !wanted.contains(r.id);
            boolean inside=wanted.contains(r.coordinator) && !r.coordinator.equals(lead) && !r.id.equals(r.coordinator);
            if(extra || inside)rows=move(seed,r,r.id,true);
        }
        for(String id:wanted) {
            Room room=House.find(rows,id);
            if(room==null) throw new IOException("A room went offline. Check the group.");
            if(!room.coordinator.equals(lead)) rows=move(seed,room,lead,false);
        }
        Set<String> actual=new HashSet<>();
        for(Room r:rows)if(r.coordinator.equals(lead))actual.add(r.id);
        if(!actual.equals(new HashSet<>(wanted)))throw new IOException("Sonos changed the group while applying the preset. Check the rooms.");
        return rows;
    }
    private static List<Room> move(String seed, Room r, String lead,boolean remove) throws Exception {
        if(remove)Sonos.leave(r.ip);else Sonos.join(r.ip,lead);
        for(int attempt=0;attempt<7;attempt++){
            Thread.sleep(185+attempt*75L);
            List<Room> rows=Sonos.topology(seed);
            Room updated=House.find(rows,r.id);
            if(updated!=null && updated.coordinator.equals(lead))return rows;
        }
        throw new IOException("Sonos hasn’t confirmed "+r.name+". Check the group before retrying.");
    }
}
