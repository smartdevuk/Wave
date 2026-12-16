package uk.smartdev.wave;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static uk.smartdev.wave.Instruments.*;

/** One time picker for episode details, the phone player and the room player. */
final class PodcastJump {
    static String time(int seconds) {
        int s=Math.max(0,seconds);
        return s>=3600?String.format(Locale.UK,"%d:%02d:%02d",s/3600,s/60%60,s%60):
                String.format(Locale.UK,"%d:%02d",s/60,s%60);
    }

    static int parse(String hours,String minutes,String seconds,int duration) {
        if(hours.isEmpty() && minutes.isEmpty() && seconds.isEmpty())
            throw new IllegalArgumentException("Enter a time or choose Start.");
        int h=number(hours), m=number(minutes), s=number(seconds);
        if(s>=60)throw new IllegalArgumentException("Use 0 to 59 for seconds.");
        // A car player may display a long episode as 75:20 rather than 1:15:20.
        if(h>0 && m>=60)throw new IllegalArgumentException("Use 0 to 59 for minutes when you enter hours.");
        long total=h*3600L+m*60L+s;
        if(duration>0 && total>=duration)
            throw new IllegalArgumentException("Choose a time before "+time(duration)+".");
        if(total>Integer.MAX_VALUE/1000)throw new IllegalArgumentException("That time is too large.");
        return (int)total;
    }
    private static int number(String value) {
        if(value.isEmpty())return 0;
        if(!value.matches("[0-9]{1,5}"))throw new IllegalArgumentException("Enter a valid time.");
        return Integer.parseInt(value);
    }

    static TextView button(MainActivity a,String text,Runnable action) {
        TextView v=a.label(text,15,MINT);
        v.setGravity(Gravity.CENTER);
        v.setBackground(a.touch(SELECTED,SELECTED_EDGE,14));
        v.setMinimumHeight(a.dp(48));
        a.pad(v,12,6,6);
        a.button(v,text,t->action.run());
        return v;
    }
    private static EditText field(MainActivity a,LinearLayout row,String name,boolean last) {
        LinearLayout column=a.col();
        TextView label=a.label(name,12,SUB);
        label.setGravity(Gravity.CENTER);
        column.addView(label);
        a.gap(column,6);
        EditText value=new EditText(a);
        value.setId(View.generateViewId());
        label.setLabelFor(value.getId());
        value.setSingleLine();
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        value.setImeOptions(last?EditorInfo.IME_ACTION_DONE:EditorInfo.IME_ACTION_NEXT);
        value.setSelectAllOnFocus(true);
        value.setGravity(Gravity.CENTER);
        value.setHint("00");
        value.setTextSize(21);
        value.setTextColor(INK);
        value.setHintTextColor(FAINT);
        a.pad(value,2,7,7);
        value.setMinimumHeight(a.dp(50));
        value.setBackground(a.box(TILE,TILE_EDGE,12));
        value.setOnFocusChangeListener((v,focus)->v.setBackground(a.box(TILE,focus?MINT:TILE_EDGE,12)));
        column.addView(value);
        a.flex(row,column,WRAP_CONTENT);
        return value;
    }

    static void show(MainActivity a,Function<AlertDialog.Builder,AlertDialog> present,
                     boolean start,int position,IntSupplier length,IntConsumer apply) {
        int total=length.getAsInt();
        ScrollView scroll=new ScrollView(a);
        LinearLayout body=a.col();
        a.pad(body,22,10,4);
        scroll.addView(body);
        String info=start && position==0?"":(start?"Saved at ":"At ")+time(position);
        if(total>0)info+=(info.isEmpty()?"":"  ·  ")+time(total)+" total";
        if(!info.isEmpty()) {
            body.addView(a.label(info,14,SOFT));
            a.gap(body,18);
        }
        LinearLayout row=a.row();
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        EditText h=field(a,row,"Hours",false);
        a.gap(row,8);
        EditText m=field(a,row,"Minutes",false);
        a.gap(row,8);
        EditText s=field(a,row,"Seconds",true);
        h.setNextFocusForwardId(m.getId());
        m.setNextFocusForwardId(s.getId());
        body.addView(row);
        a.gap(body,14);
        TextView warning=a.label("",14,0xffffac9e);
        warning.setVisibility(View.GONE);
        warning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        a.pad(warning,0,10,0);
        IntConsumer fill=seconds->{
            h.setText(String.valueOf(seconds/3600));
            m.setText(String.format(Locale.UK,"%02d",seconds/60%60));
            s.setText(String.format(Locale.UK,"%02d",seconds%60));
            warning.setVisibility(View.GONE);
            m.requestFocus();
            m.selectAll();
        };
        LinearLayout presets=a.row();
        TextView beginning=button(a,"Start",()->fill.accept(0));
        beginning.setBackground(a.touch(TILE,TILE_EDGE,14));
        beginning.setTextColor(SOFT);
        a.add(presets,beginning,WRAP_CONTENT,WRAP_CONTENT);
        if(total>1) {
            a.gap(presets,8);
            a.flex(presets,button(a,"Halfway · "+time(total/2),()->fill.accept(total/2)),WRAP_CONTENT);
        }
        body.addView(presets);
        body.addView(warning);
        AlertDialog d=present.apply(new AlertDialog.Builder(a).setTitle(start?"Start at":"Jump to")
                .setView(scroll).setNegativeButton("Cancel",null)
                .setPositiveButton(start?"Play from here":"Jump",null));
        if(!d.isShowing())return;
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int target;
            try {
                target=parse(h.getText().toString(),m.getText().toString(),s.getText().toString(),length.getAsInt());
            } catch(IllegalArgumentException invalid) {
                warning.setText(invalid.getMessage());
                warning.setVisibility(View.VISIBLE);
                scroll.post(()->scroll.smoothScrollTo(0,body.getHeight()));
                return;
            }
            d.dismiss();
            apply.accept(target);
        });
        s.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_DONE)return false;
            d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        m.requestFocus();
    }
}
