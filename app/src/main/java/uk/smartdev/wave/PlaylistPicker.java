package uk.smartdev.wave;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import uk.smartdev.wave.WaveLists.Listing;
import static uk.smartdev.wave.Instruments.*;

/** One playlist chooser shared by library and player, each retaining its own navigation. */
final class PlaylistPicker {
    private final MainActivity a;
    private final WaveLists lists;
    private final Function<AlertDialog.Builder,AlertDialog> show;

    PlaylistPicker(MainActivity a,Function<AlertDialog.Builder,AlertDialog> show){
        this.a=a;this.show=show;lists=WaveLists.get(a);
    }
    void create(Consumer<String> then){
        EditText name=new EditText(a);name.setHint("Playlist name");name.setSingleLine();
        name.setTextColor(INK);name.setHintTextColor(FAINT);
        name.setImeOptions(EditorInfo.IME_ACTION_DONE);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(WaveLists.NAME_LIMIT)});
        LinearLayout body=a.col();a.pad(body,21,11,0);body.addView(name);
        AlertDialog dialog=show.apply(new AlertDialog.Builder(a).setTitle("New playlist").setView(body)
                .setNegativeButton("Cancel",null).setPositiveButton("Create",null));
        View create=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        create.setOnClickListener(v->{
            try{
                Listing l=lists.create(name.getText().toString());
                dialog.dismiss();
                then.accept(l.id);
            } catch(IllegalArgumentException invalid){name.setError(invalid.getMessage());}
            catch(android.database.SQLException failure){name.setError("Couldn’t save a playlist on this phone.");}
        });
        name.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_DONE)return false;
            create.performClick();return true;
        });
        name.requestFocus();dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }

    void choose(String exclude,String trackUri,Consumer<String> next){
        List<Listing> all=lists.all();
        if(!exclude.isEmpty())all.removeIf(item->item.id.equals(exclude));
        if(all.isEmpty()){create(next);return;}
        String[] names=new String[all.size()+1];
        for(int i=0;i<all.size();i++){
            Listing l=all.get(i);
            boolean saved=!trackUri.isEmpty() && l.tracks.stream().anyMatch(t->trackUri.equals(t.uri));
            names[i]=l.name+(saved?"   ✓":"");
        }
        names[all.size()]="+  New playlist";
        show.apply(new AlertDialog.Builder(a).setTitle("Add to playlist").setItems(names,(d,i)->{
            if(i==all.size())create(next);else next.accept(all.get(i).id);
        }).setNegativeButton("Cancel",null));
    }
    static String confirmation(int count,String name){
        return count<0?"Couldn’t save these tracks.":count==0?"Already in "+name:
                "Added "+(count==1?"1 track":count+" tracks")+" to "+name;
    }
}
