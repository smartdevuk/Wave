package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.database.SQLException;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.WaveLists.Listing;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static uk.smartdev.wave.Instruments.*;

/** A local playlist is editable even if the room or music share is offline. */
final class PlaylistScreen {
    interface Host {
        void back();
        void play(List<Entry> tracks,int start,boolean shuffle);
        void browse();
        void copy(Entry song);
        void changed();
    }

    private static final int PAGE=30;
    private final MainActivity a;
    private final LinearLayout root;
    private final WaveLists lists;
    private final Host host;
    private AlertDialog dialog;
    private String id;
    private int first;
    private int reveal=-1;
    private boolean closed;
    private TextView roomLabel;

    PlaylistScreen(MainActivity a,LinearLayout root,WaveLists lists,Host host) {
        this.a=a; this.root=root; this.lists=lists; this.host=host;
    }
    void open(String playlistId) {
        hide();
        id=playlistId;
        first=0;
        reveal=-1;
        redraw();
        a.scrollTop();
    }
    void hide() {
        if (dialog!=null) dialog.dismiss();
        dialog=null;
    }
    void destroy() { hide(); closed=true; }
    void refresh() {
        if (roomLabel!=null && !closed) roomLabel.setText(a.house.leader()==null?"Choose room":a.destinationName());
    }

    void redraw() {
        if (closed || id==null) return;
        Listing page=lists.find(id);
        if (page==null) {host.back(); return;}
        root.removeAllViews();
        int count=page.tracks.size();
        first=Math.min(first,Math.max(0,count-1)/PAGE*PAGE);
        LinearLayout top=a.row();
        icon(top,"left","Back to music",host::back);
        a.flex(top,a.title("Playlist",21),WRAP_CONTENT);
        icon(top,"plus","Add tracks",host::browse);
        icon(top,"more","Playlist options",()->options(page));
        root.addView(top);
        a.gap(root,10);

        LinearLayout info=a.row();
        a.add(info,cover(a,page.tracks,94),94,94);
        a.gap(info,15);
        LinearLayout copy=a.col();
        TextView title=a.title(page.name,21);
        title.setMaxLines(3); title.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(title); a.gap(copy,6);
        copy.addView(a.label(summary(page.tracks),14,SUB));
        LinearLayout room=a.row();
        room.setMinimumHeight(a.dp(40)); room.setBackground(a.touch(0,0,12));
        a.add(room,new Icon(a,"cast",MINT,17),18,21); a.gap(room,6);
        roomLabel=a.label("",14,SOFT); a.ellipsise(roomLabel); refresh();
        LinearLayout.LayoutParams roomWidth=a.lp(WRAP_CONTENT,WRAP_CONTENT);roomWidth.weight=1;
        room.addView(roomLabel,roomWidth); a.gap(room,4);
        a.add(room,new Icon(a,"chevron",MINT,16),17,20);
        a.button(room,"Choose playback room",v->a.choose());
        a.add(copy,room,WRAP_CONTENT,WRAP_CONTENT);
        a.flex(info,copy,WRAP_CONTENT);root.addView(info); a.gap(root,16);

        if (count==0) {
            LinearLayout blank=a.col();
            blank.setBackground(a.box(PANEL,BORDER,16));a.pad(blank,16,17,16);
            blank.addView(a.title("Add your first song",17));
            a.gap(blank,7);
            TextView hint=a.text("Browse your library, then tap a track or hold an album to add it.",14,SUB,"sans-serif");
            hint.setLineSpacing(a.dp(3),1);
            blank.addView(hint);
            a.gap(blank,15);
            blank.addView(action("plus","Browse music","Browse music",true,host::browse));
            root.addView(blank);
            return;
        }
        LinearLayout controls=a.row();
        a.flex(controls,action("play","Play","Play from start",true,()->host.play(page.tracks,0,false)),WRAP_CONTENT);
        a.gap(controls,10);
        a.flex(controls,action("shuffle","Shuffle","Shuffle playlist",false,()->host.play(page.tracks,0,true)),WRAP_CONTENT);
        root.addView(controls);
        a.gap(root,17);
        if (count>PAGE) {pager(count);a.gap(root,7);}
        LinearLayout panel=a.col();
        panel.setBackground(a.box(PANEL,BORDER,16));
        for(int i=first;i<Math.min(first+PAGE,count);i++){
            if (i!=first) a.divider(panel);
            track(panel,page,i);
        }
        root.addView(panel);
        if (count>PAGE && count-first>4) {a.gap(root,7);pager(count);}
    }

    private String summary(List<Entry> entries) {
        String text=entries.size()+(entries.size()==1?" track":" tracks");
        long total=0;
        for (Entry e:entries) {
            if(e.duration<=0)return text;
            total+=e.duration;
        }
        if (total==0) return text;
        if (total<60) return text+" · "+total+" sec";
        long minutes=(total+30)/60;
        return text+" · "+(minutes<60?minutes+" min":minutes/60+" hr"+(minutes%60==0?"":" "+minutes%60+" min"));
    }

    private void track(LinearLayout panel,Listing list,int index) {
        Entry item=list.tracks.get(index);
        LinearLayout row=a.row(),target=a.row();
        a.pad(target,10,10,10);
        target.setMinimumHeight(a.dp(62));
        target.setBackground(a.touch(0,0,14));
        TextView number=a.mono(Integer.toString(index+1),12,SUB);
        number.setGravity(Gravity.CENTER);
        a.add(target,number,list.tracks.size()>=1000?36:25,35);
        a.gap(target,8);
        a.add(target,tile(a,item,42),42,42);a.gap(target,12);
        LinearLayout labels=a.col();
        TextView name=a.label(item.title,15,INK);
        name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(name);
        String sub=item.artist.isEmpty()?item.album:item.artist;
        if (!sub.isEmpty()) {
            a.gap(labels,4);
            TextView artist=a.label(sub,13,SUB);a.ellipsise(artist);labels.addView(artist);
        }
        a.flex(target,labels,WRAP_CONTENT);
        if (item.duration>0 && a.getResources().getConfiguration().screenWidthDp>=374) {
            a.gap(target,6);
            target.addView(a.mono(String.format(Locale.UK,"%d:%02d",item.duration/60,item.duration%60),12,SUB));
        }
        a.button(target,"Play from "+item.title,v->host.play(list.tracks,index,false));
        target.setOnLongClickListener(v->{trackOptions(list,index); return true;});
        a.flex(row,target,WRAP_CONTENT);
        icon(row,"more","Options for "+item.title,()->trackOptions(list,index));
        panel.addView(row);
        // A jump or a long move should reveal the exact song, even on the current page.
        if (reveal==index) {
            reveal=-1;
            row.post(()->{
                if (closed || !row.isAttachedToWindow()) return;
                row.requestRectangleOnScreen(new Rect(0,0,row.getWidth(),row.getHeight()),true);
                row.announceForAccessibility("Track "+(index+1)+", "+item.title);
            });
        }
    }

    private void pager(int count) {
        LinearLayout nav=a.row();
        View back=icon(nav,"left","Previous page",()->go(first-PAGE));
        TextView span=a.label((first+1)+"–"+Math.min(first+PAGE,count)+" of "+count,14,SOFT);
        span.setGravity(Gravity.CENTER);span.setBackground(a.touch(0,0,12));
        a.button(span,"Jump to track",v->askPosition("Go to track",count,0,index->{reveal=index;go(index);}));
        a.flex(nav,span,44);
        View next=icon(nav,"right","Next page",()->go(first+PAGE));
        if(first==0){back.setEnabled(false);back.setAlpha(.3f);}
        if(first+PAGE>=count){next.setEnabled(false);next.setAlpha(.3f);}
        root.addView(nav);
    }

    private void go(int position) {
        first=Math.max(0,position)/PAGE*PAGE;
        redraw();a.scrollTop();
    }
    private void saved() {
        redraw();host.changed();
    }
    private void safely(Runnable change) {
        try {change.run();}
        catch(SQLException unavailable) {
            Toast.makeText(a,"Couldn’t save the change. Check free space on your phone.",Toast.LENGTH_LONG).show();
        }
    }
    private void move(Entry track,int index) {
        safely(()->{
            if (lists.move(id,track.uri,index)) {
                if (index/PAGE!=first/PAGE) a.scrollTop();
                first=index/PAGE*PAGE;
                reveal=index;
            }
            saved();
        });
    }
    private void trackOptions(Listing list,int index) {
        Entry track=list.tracks.get(index);
        int count=list.tracks.size();
        ArrayList<String> labels=new ArrayList<>();
        ArrayList<Runnable> jobs=new ArrayList<>();
        labels.add("Play from here");jobs.add(()->host.play(list.tracks,index,false));
        if(index>0) {labels.add("Move up");jobs.add(()->move(track,index-1));}
        if(index+1<count) {labels.add("Move down");jobs.add(()->move(track,index+1));}
        if(index>1) {labels.add("Move to top");jobs.add(()->move(track,0));}
        if(index+2<count) {labels.add("Move to bottom");jobs.add(()->move(track,count-1));}
        if(count>3) {
            labels.add("Move to position…");
            jobs.add(()->askPosition("Move to position",count,index+1,target->move(track,target)));
        }
        labels.add("Add to another playlist");jobs.add(()->host.copy(track));
        labels.add("Remove from playlist");
        jobs.add(()->show(new AlertDialog.Builder(a).setTitle("Remove track?")
                .setMessage("Remove “"+track.title+"” from "+list.name+"? Your music file will stay in the library.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Remove",(d,i)->safely(()->{lists.remove(id,track.uri); saved();}))));
        show(new AlertDialog.Builder(a).setTitle(track.title)
                .setItems(labels.toArray(new String[0]),(d,i)->jobs.get(i).run())
                .setNegativeButton("Cancel",null));
    }

    private void options(Listing list) {
        String[] actions={"Add tracks","Rename playlist","Delete playlist"};
        show(new AlertDialog.Builder(a).setTitle(list.name).setNegativeButton("Cancel",null)
                .setItems(actions,(dialog,i)->{
                    if(i==0)host.browse();
                    if(i==1)rename(list);
                    if(i==2)show(new AlertDialog.Builder(a).setTitle("Delete playlist?")
                            .setMessage("Delete “"+list.name+"” from SoYes? Your music files and Sonos queue will stay as they are.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Delete",(d,n)->safely(()->{
                                lists.delete(id);id=null;host.changed();host.back();
                            })));
                }));
    }
    private void rename(Listing list) {
        EditText field=field("Playlist name",false);
        field.setText(list.name);field.selectAll();
        input(field,"Rename playlist","Save",()->safely(()->{
            try {
                lists.rename(id,field.getText().toString());
                hide();saved();
            } catch(IllegalArgumentException invalid) {field.setError(invalid.getMessage());}
        }));
    }
    private void askPosition(String title,int count,int current,java.util.function.IntConsumer callback) {
        EditText field=field("1–"+count,true);
        if(current>0) {field.setText(String.valueOf(current));field.selectAll();}
        input(field,title,current>0?"Move":"Go",()->{
            int target=0;
            try {target=Integer.parseInt(field.getText().toString());} catch(NumberFormatException ignored) {}
            if (target<1 || target>count) {field.setError("Enter a number from 1 to "+count);return;}
            hide();
            callback.accept(target-1);
        });
    }
    private EditText field(String hint,boolean numeric) {
        EditText field=new EditText(a); field.setSingleLine();
        field.setTextColor(INK);field.setHintTextColor(FAINT);field.setHint(hint);
        field.setContentDescription(hint);
        field.setInputType(numeric?InputType.TYPE_CLASS_NUMBER:
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(numeric?8:WaveLists.NAME_LIMIT)});
        return field;
    }
    private void input(EditText field,String title,String submit,Runnable fn) {
        LinearLayout box=a.col();a.pad(box,22,12,4);box.addView(field);
        AlertDialog d=show(new AlertDialog.Builder(a).setTitle(title).setView(box)
                .setPositiveButton(submit,null).setNegativeButton("Cancel",null));
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->fn.run());
        field.setOnEditorActionListener((v,action,key)->{
            if (action!=EditorInfo.IME_ACTION_DONE) return false;
            fn.run();return true;
        });
        field.requestFocus();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE|
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    private AlertDialog show(AlertDialog.Builder builder) {
        hide();
        dialog=builder.show();
        dialog.setOnDismissListener(d->{if(dialog==d)dialog=null;});
        return dialog;
    }

    private LinearLayout action(String symbol,String title,String hint,boolean primary,Runnable fn) {
        LinearLayout line=a.row();line.setMinimumHeight(a.dp(48));line.setGravity(Gravity.CENTER);
        line.setBackground(a.touch(primary?MINT:TILE,primary?0:BORDER,12));
        int color=primary?DEEP:SOFT;
        a.add(line,new Glyph(symbol,color,19),21,22);a.gap(line,6);
        line.addView(a.label(title,15,color));
        a.button(line,hint,v->fn.run());
        return line;
    }

    private View icon(LinearLayout row,String symbol,String label,Runnable fn) {
        Icon icon=new Glyph(symbol,SOFT,22);icon.setBackground(a.touch(0,0,22));
        a.add(row,icon,46,46);a.button(icon,label,v->fn.run());
        return icon;
    }
    private final class Glyph extends Icon {
        Glyph(String symbol,int c,int size){super(a,symbol,c,size);}
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            switch(symbol){
                case "left":lines(c,15,5,8,12,15,19);break;
                case "right":lines(c,9,5,16,12,9,19);break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    for(int x=5;x<=19;x+=7)c.drawCircle(x,12,1.8f,p);break;
                case "shuffle":
                    path.reset();path.moveTo(3,6);path.cubicTo(11,6,12,18,20,18);
                    c.drawPath(path,p);lines(c,17,15,20,18,17,21);
                    path.reset();path.moveTo(3,18);path.quadTo(7,18,9.5f,14.6f);
                    path.moveTo(13.5f,9.4f);path.quadTo(16.5f,6,20,6);
                    c.drawPath(path,p);lines(c,17,3,20,6,17,9); break;
            }
        }
    }

    /** First four distinct covers make a compact, stable playlist thumbnail. */
    static View cover(MainActivity a,List<Entry> tracks,int sizeDp) {
        List<Entry> entries=new ArrayList<>();
        Set<String> albums=new HashSet<>();
        for (Entry t:tracks) {
            String key=!t.art.isEmpty()?t.art:t.artist+"\n"+(t.album.isEmpty()?t.title:t.album);
            if (albums.add(key))entries.add(t);
            if (entries.size()==4)break;
        }
        if(entries.size()<4)return tile(a,entries.isEmpty()?null:entries.get(0),sizeDp);
        int radius=Math.max(7,sizeDp/8);
        FrameLayout group=new SoYesArt.Cover(a,radius);
        group.setBackground(a.box(PANEL,0,radius));
        LinearLayout grid=a.col();
        group.addView(grid,MATCH_PARENT,MATCH_PARENT);
        for (int i=0;i<4;i+=2) {
            LinearLayout row=a.row();
            for(int j=0;j<2;j++) {
                FrameLayout tile=tile(a,entries.get(i+j),sizeDp/2);
                tile.setClipToOutline(false); a.flex(row,tile,MATCH_PARENT);
            }
            grid.addView(row,new LinearLayout.LayoutParams(MATCH_PARENT,0,1f));
        }
        return group;
    }
    private static FrameLayout tile(MainActivity a,Entry item,int sizeDp) {
        int radius=Math.max(6,sizeDp/7);
        FrameLayout box=new SoYesArt.Cover(a,radius);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        box.setBackground(a.box(TILE,0,radius));
        box.addView(item==null?new Icon(a,"plus",MINT,24):new MusicScreen.Sleeve(a,item),MATCH_PARENT,MATCH_PARENT);
        if (item!=null) {
            ImageView image=new ImageView(a);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(image,MATCH_PARENT,MATCH_PARENT);
            Artwork.music(image,item,sizeDp);
        }
        return box;
    }
}
