package uk.smartdev.wave;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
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
        LinearLayout online=a.col();online.setBackground(a.box(PANEL,BORDER,19));a.pad(online,16,16,10);
        online.addView(a.title("YouTube",20));
        hint(online,"Open a video in your usual app or browser. Use Stream for apps that allow audio sharing. Their picture timing stays unchanged.");
        query=new EditText(a);
        query.setSingleLine();query.setTextSize(15);query.setTextColor(INK);query.setHintTextColor(SUB);
        query.setHint("Search or paste a YouTube link");
        query.setContentDescription("Search or paste a YouTube link");
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        query.setBackground(a.box(DARK,BORDER,12));a.pad(query,12,0,0);
        query.setOnEditorActionListener((v,id,e)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH&&(e==null||e.getKeyCode()!=KeyEvent.KEYCODE_ENTER||e.getAction()!=KeyEvent.ACTION_DOWN))return false;
            launch(false);return true;
        });
        a.add(online,query,MATCH_PARENT,52);a.gap(online,8);
        action(online,"Open YouTube",false,()->launch(false));
        if(a.getPackageManager().getLaunchIntentForPackage(VideoLinks.ADIOS)!=null)
            action(online,"Open ADiOS",false,()->launch(true));
        page.addView(online);
        a.gap(page,10);
        hint(page,"For a browser video with adjustable picture timing, open Video in SoYes on your computer.");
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
    private void launch(boolean adios){
        String url=VideoLinks.address(query.getText().toString());
        if(url==null){query.setError("Enter a search or a YouTube video link.");return;}
        Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(url));
        if(adios){
            if(url.startsWith(VideoLinks.WATCH))intent.setPackage(VideoLinks.ADIOS);
            else if(url.equals(VideoLinks.HOME))intent=a.getPackageManager().getLaunchIntentForPackage(VideoLinks.ADIOS);
            else {query.setError("Paste a video link for ADiOS or use Open YouTube to search.");return;}
        }
        try{
            if(intent==null)throw new ActivityNotFoundException();
            a.startActivity(intent);
        }catch(ActivityNotFoundException|SecurityException e){a.info("Video","No app could open this link.");}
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
