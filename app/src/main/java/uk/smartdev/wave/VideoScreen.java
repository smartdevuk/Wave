package uk.smartdev.wave;

import android.graphics.*;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.inputmethod.InputMethodManager;
import java.util.List;
import java.util.concurrent.*;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import static android.view.ViewGroup.LayoutParams.*;
import static uk.smartdev.wave.Instruments.*;

/** Video is a permanent destination. Choosing a movie never starts a
 * device-audio capture, and looking for a video never changes a room. */
final class VideoScreen {
    private final MainActivity a;
    private final LinearLayout outputRow;
    private final TextView output,open,clip;
    private final EditText query;
    private final LinearLayout results;
    private final TextView run,clear;
    private final ExecutorService requests=Executors.newFixedThreadPool(2);
    private final ExecutorService art=Executors.newFixedThreadPool(3);
    private Future<?> search;
    private volatile int version;
    private volatile boolean disposed;
    private boolean connected,streaming;

    VideoScreen(MainActivity activity,LinearLayout page){
        a=activity;
        outputRow=a.row();
        a.add(outputRow,new Icon(a,"cast",MINT,19),24,28);
        a.gap(outputRow,8);
        output=a.label("",14,INK);
        output.setSingleLine();output.setEllipsize(TextUtils.TruncateAt.END);
        a.flex(outputRow,output,WRAP_CONTENT);
        a.add(outputRow,new Icon(a,"right",SUB,17),26,32);
        outputRow.setBackground(a.touch(0,BORDER,14));a.pad(outputRow,12,0,0);
        a.button(outputRow,"Choose a room",v->a.choose());
        a.add(page,outputRow,MATCH_PARENT,50);
        a.gap(page,14);
        LinearLayout online=a.col();online.setBackground(a.box(PANEL,BORDER,19));a.pad(online,16,10,10);
        LinearLayout title=a.row();
        a.add(title,new Icon(a,"video",MINT,21),25,28);a.gap(title,8);
        a.flex(title,a.title("YouTube",20),WRAP_CONTENT);
        clear=mini("Clear",this::reset);
        clear.setVisibility(View.INVISIBLE);
        a.add(title,clear,68,48);
        online.addView(title);
        hint(online,"Watch here with sound on Sonos. Use Measure in the player to sync the picture.");
        query=new EditText(a);
        // Let Android restore this field and its selection on rotation.
        // Restoring a link must never start a search or change a room.
        query.setId(R.id.video_query);
        query.setSingleLine();query.setTextSize(15);query.setTextColor(INK);query.setHintTextColor(SUB);
        query.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setHint("Search or paste a YouTube link");
        query.setContentDescription("Search or paste a YouTube link");
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2048)});
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        query.setBackground(a.box(DARK,BORDER,12));a.pad(query,12,0,0);
        query.setOnEditorActionListener((v,id,e)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH&&(e==null||e.getKeyCode()!=KeyEvent.KEYCODE_ENTER||e.getAction()!=KeyEvent.ACTION_DOWN))return false;
            launch();return true;
        });
        boolean horizontal=a.getResources().getConfiguration().screenWidthDp>=960;
        LinearLayout row=a.row();
        if(horizontal){
            a.flex(row,query,48);a.gap(row,10);
        }else{
            a.add(online,query,MATCH_PARENT,52);a.gap(online,10);
        }
        a.add(row,mini("Paste",this::paste),78,48);a.gap(row,10);
        run=a.label("Search YouTube",15,DEEP);
        run.setGravity(Gravity.CENTER);run.setBackground(a.touch(MINT,0,13));
        a.button(run,"Search YouTube",v->launch());
        if(horizontal)a.add(row,run,155,48);
        else a.flex(row,run,48);
        online.addView(row);a.gap(online,6);
        results=a.col();
        online.addView(results);
        page.addView(online);
        a.gap(page,16);
        query.addTextChangedListener(new TextWatcher(){
            public void onTextChanged(CharSequence s,int start,int before,int count){
                boolean link=VideoLinks.isLink(s.toString());
                String action=link?"Open video":"Search YouTube";
                run.setText(action);run.setContentDescription(action);
                clear.setVisibility(s.length()==0?View.INVISIBLE:View.VISIBLE);
                if(search!=null||results.getChildCount()>0)cancelSearch();
            }
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void afterTextChanged(Editable e){}
        });
        LinearLayout movie=a.col();movie.setBackground(a.box(PANEL,BORDER,19));a.pad(movie,16,16,10);
        Scenery scenery=new Scenery(a);
        a.add(movie,scenery,MATCH_PARENT,a.wide?150:105);
        a.gap(movie,14);movie.addView(a.title("Watch with Sonos",24));
        hint(movie,"Play a video from this device. Adjust the picture to match the sound in your rooms.");
        open=action(movie,"Open video",true,()->{
            if(streaming)a.showMixer();
            else if(!connected)a.choose();
            else a.chooseVideo(false);
        });
        scenery.setOnClickListener(v->open.performClick());
        clip=action(movie,"Try the 20s clip",false,()->a.chooseVideo(true));
        page.addView(movie);
        a.gap(page,16);
    }
    private TextView mini(String name,Runnable task){
        TextView b=a.label(name,14,INK);
        b.setGravity(Gravity.CENTER);
        b.setBackground(a.touch(TILE,0,12));
        a.button(b,name,v->task.run());
        return b;
    }
    private void paste(){
        ClipboardManager clipboard=a.getSystemService(ClipboardManager.class);
        ClipData data=clipboard==null?null:clipboard.getPrimaryClip();
        if(data==null||data.getItemCount()==0||data.getItemAt(0).getText()==null){
            query.setError("Copy a video link or search first.");return;
        }
        String text=data.getItemAt(0).getText().toString().trim();
        String link=VideoLinks.shared(text);
        if(link==null&&VideoLinks.parse(text)==null){query.setError("Copy a YouTube video link or search.");return;}
        shared(link!=null?link:text);
    }

    private void hint(LinearLayout parent,String text){
        TextView t=a.text(text,14,SUB,"sans-serif");
        t.setLineSpacing(a.dp(3),1);a.pad(t,0,6,14);
        parent.addView(t);
    }
    private TextView action(LinearLayout parent,String label,boolean primary,Runnable task){
        TextView button=a.label(label,15,primary?DEEP:MINT);
        button.setGravity(Gravity.CENTER);
        button.setBackground(a.touch(primary?MINT:0,0,13));
        a.button(button,label,v->task.run());
        a.add(parent,button,MATCH_PARENT,50);
        return button;
    }
    void refresh(boolean ready,boolean active){
        connected=ready;streaming=active;
        String name=ready?"Sound on "+a.destinationName():"Choose a Sonos room";
        String label=active?"Manage phone stream":ready?"Open video":"Choose room";
        if(!name.contentEquals(output.getText())){
            output.setText(name);outputRow.setContentDescription(name+". Choose rooms");
        }
        if(!label.contentEquals(open.getText())){
            open.setText(label);open.setContentDescription(label);
        }
        clip.setVisibility(ready&&!active?View.VISIBLE:View.GONE);
    }
    void shared(String address){
        cancelSearch();
        query.setText(address);query.setSelection(address.length());
        query.post(()->query.requestRectangleOnScreen(new Rect(0,0,query.getWidth(),query.getHeight()+a.dp(68)),true));
    }
    private void hideKeyboard(){
        InputMethodManager ime=a.getSystemService(InputMethodManager.class);
        if(ime!=null)ime.hideSoftInputFromWindow(query.getWindowToken(),0);
        query.clearFocus();
    }
    private void cancelSearch(){
        version++;
        if(search!=null)search.cancel(true);
        search=null;results.removeAllViews();
        run.setEnabled(true);
    }
    private void reset(){
        cancelSearch();query.setText("");hideKeyboard();a.scrollTop();
    }
    boolean back(){
        if(results.getChildCount()==0)return false;
        reset();return true;
    }
    void destroy(){
        disposed=true;cancelSearch();requests.shutdownNow();art.shutdownNow();
    }
    private void select(String url){
        if(streaming){a.info("Phone audio is active","Stop streaming in Stream before starting a video.");return;}
        if(!connected){a.choose();return;}
        a.watchOnline(url);
    }
    private void launch(){
        VideoLinks target=VideoLinks.parse(query.getText().toString());
        if(target==null){query.setError("Enter a search or a YouTube video link.");return;}
        hideKeyboard();
        if(target.id!=null){select(target.link());return;}
        cancelSearch();
        run.setEnabled(false);
        final int id=version;
        ProgressBar busy=new ProgressBar(a);
        a.add(results,busy,MATCH_PARENT,40);
        search=requests.submit(()->{
            try{
                List<YouTube.Hit> hits=YouTube.search(target.query);
                a.runOnUiThread(()->show(id,hits,null));
            }catch(Exception e){
                String message=YouTube.explain(e);
                a.runOnUiThread(()->show(id,null,message));
            }
        });
    }
    private void show(int id,List<YouTube.Hit> hits,String error){
        if(disposed||id!=version)return;
        run.setEnabled(true);search=null;results.removeAllViews();
        if(error!=null||hits==null||hits.isEmpty()){
            hint(results,error!=null?error:"No recorded videos found. Try a different search.");
            return;
        }
        int columns=a.wide&&a.getResources().getConfiguration().screenWidthDp>=960?2:1;
        LinearLayout row=null;
        for(int i=0;i<hits.size();i++){
            if(i%columns==0){row=a.row();results.addView(row);}
            if(i%columns>0)a.gap(row,12);
            a.flex(row,card(hits.get(i),id),WRAP_CONTENT);
        }
        if(row!=null&&hits.size()%columns!=0)a.flex(row,new Space(a),WRAP_CONTENT);
    }
    private LinearLayout card(YouTube.Hit item,int id){
        LinearLayout row=a.row();row.setBackground(a.touch(0,0,12));a.pad(row,0,8,8);
        FrameLayout preview=new FrameLayout(a);
        preview.setBackground(a.box(TILE,0,10));preview.setClipToOutline(true);
        ImageView image=new ImageView(a);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.addView(image,MATCH_PARENT,MATCH_PARENT);
        TextView duration=a.label(item.duration,11,INK);
        duration.setBackground(a.box(0xe204090e,0,5));a.pad(duration,4,2,2);
        FrameLayout.LayoutParams box=new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.BOTTOM|Gravity.END);
        box.setMargins(0,0,a.dp(4),a.dp(4));preview.addView(duration,box);
        int w=a.getResources().getConfiguration().screenWidthDp<=360?98:120;
        a.add(row,preview,w,w*9/16);a.gap(row,11);
        LinearLayout labels=a.col();
        TextView title=a.label(item.title,14,INK);
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);labels.addView(title);
        TextView by=a.text(item.author,12,SUB,"sans-serif");by.setSingleLine();by.setEllipsize(TextUtils.TruncateAt.END);
        a.pad(by,0,4,0);labels.addView(by);a.flex(row,labels,WRAP_CONTENT);
        a.button(row,"Watch "+item.title+", "+item.author+", "+item.duration,v->select(VideoLinks.WATCH+item.id));
        art.execute(()->{
            if(disposed||version!=id)return;
            try{
                Bitmap b=YouTube.cover(item.id);
                if(b!=null)a.runOnUiThread(()->{if(!disposed&&id==version)image.setImageBitmap(b);});
            }catch(Exception ignored){/* A missing cover does not prevent playback. */}
        });
        return row;
    }

    // Match the desktop landscape without bitmap scaling or a network image.
    static final class Scenery extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape=new Path();
        private Shader sky;
        Scenery(android.content.Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            super.onSizeChanged(w,h,oldW,oldH);
            sky=new LinearGradient(0,0,0,Math.max(1,h),0xff123044,0xff57d9c0,Shader.TileMode.CLAMP);
        }
        private void ridge(Canvas c,int colour,float... points){
            shape.reset();shape.moveTo(0,100);
            for(int i=0;i<points.length;i+=2)shape.lineTo(points[i],points[i+1]);
            shape.lineTo(300,100);shape.close();
            paint.setColor(colour);c.drawPath(shape,paint);
        }
        @Override protected void onDraw(Canvas c){
            float width=getWidth(),height=getHeight(),r=px(getContext(),12);
            shape.reset();shape.addRoundRect(0,0,width,height,r,r,Path.Direction.CW);c.clipPath(shape);
            paint.setShader(sky);
            c.drawRect(0,0,width,height,paint);paint.setShader(null);
            paint.setColor(0xffb0fbe6);c.drawCircle(width*.74f,height*.35f,height*.18f,paint);
            c.save();c.scale(width/300,height/100);
            ridge(c,0xff4aa8a7,0,63,64,38,113,60,172,23,226,55,280,34,300,42);
            ridge(c,0xff296c7c,0,57,42,30,123,72,169,54,221,69,277,37,300,44);
            ridge(c,0xff19465d,0,62,53,45,115,72,192,60,262,78,300,55);
            ridge(c,0xff092437,0,45,84,77,140,73,208,90,300,61);
            c.restore();
            c.translate(width/2,height/2);
            float u=Math.min(height*.205f,px(getContext(),26));
            paint.setColor(0xaa08141c);c.drawCircle(0,0,u,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(px(getContext(),1));
            paint.setColor(0x99ffffff);c.drawCircle(0,0,u,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(INK);
            shape.reset();shape.moveTo(-u*.24f,-u*.4f);shape.lineTo(u*.42f,0);shape.lineTo(-u*.24f,u*.4f);shape.close();
            c.drawPath(shape,paint);
        }
    }
}
