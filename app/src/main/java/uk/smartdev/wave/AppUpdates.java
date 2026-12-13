package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.JsonReader;
import android.util.JsonToken;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

import static android.view.ViewGroup.LayoutParams.*;

/** Read public release metadata only. No download, installer or background service. */
final class AppUpdates {
    interface Lookup { String latest() throws IOException; }
    static final String API="https://api.github.com/repos/smartdevuk/Wave/releases/latest";
    static final String PAGE="https://github.com/smartdevuk/Wave/releases";
    static final String AUTO="updates.daily",LAST="updates.attempt",GOOD="updates.success",LATEST="updates.latest";
    static final long DAY=86400000L;
    private static final int LIMIT=512*1024;
    private static final Pattern NUMBER=Pattern.compile("(0|[1-9][0-9]{0,5})(\\.(0|[1-9][0-9]{0,5})){2}");
    private final MainActivity a;
    private final SharedPreferences prefs;
    private final Lookup lookup;
    private final Executor executor;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable daily=()->check(false);
    final String installed;
    private boolean visible,busy,destroyed;
    private AlertDialog dialog;
    private TextView status;
    private Button check,visit;

    AppUpdates(MainActivity activity){
        this(activity,activity.house.readers,AppUpdates::fetch);
    }
    AppUpdates(MainActivity activity,Executor worker,Lookup source){
        a=activity;
        prefs=a.house.prefs;
        executor=worker;
        lookup=source;
        String name;
        try{name=a.getPackageManager().getPackageInfo(a.getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){name=null;}
        installed=valid(name)?name:"local build";
    }
    static boolean valid(String s){return s!=null&&NUMBER.matcher(s).matches();}
    static boolean newer(String candidate,String current){
        if(!valid(candidate)||!valid(current))return false;
        String[] v=candidate.split("\\."),u=current.split("\\.");
        for(int i=0;i<3;i++){
            int delta=Integer.parseInt(v[i])-Integer.parseInt(u[i]);
            if(delta!=0)return delta>0;
        }
        return false;
    }
    static String parse(String body)throws IOException{
        String tag=null;
        boolean published=false,stable=false;
        try(JsonReader reader=new JsonReader(new StringReader(body))){
            reader.beginObject();
            while(reader.hasNext()){
                switch(reader.nextName()){
                    case "tag_name": tag=reader.nextString();break;
                    case "draft": published=!reader.nextBoolean();break;
                    case "prerelease": stable=!reader.nextBoolean();break;
                    default: reader.skipValue();
                }
            }
            reader.endObject();
            if(reader.peek()!=JsonToken.END_DOCUMENT||!published||!stable||
                tag==null||!tag.startsWith("v")||!valid(tag.substring(1)))throw new IOException("Invalid release");
            return tag.substring(1);
        }catch(IllegalStateException e){throw new IOException("Invalid metadata",e);}
    }
    private static String fetch()throws IOException{
        HttpsURLConnection h=(HttpsURLConnection)new URL(API).openConnection();
        try{
            h.setConnectTimeout(5000);h.setReadTimeout(8000);
            h.setUseCaches(false);h.setInstanceFollowRedirects(false);
            h.setRequestProperty("Accept","application/vnd.github+json");
            h.setRequestProperty("User-Agent","SoYes-Update-Check");
            h.setRequestProperty("X-GitHub-Api-Version","2026-03-10");
            if(h.getResponseCode()!=200||h.getContentLengthLong()>LIMIT)throw new IOException("Release unavailable");
            try(InputStream in=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[8192];
                for(int n;(n=in.read(buf))!=-1;){
                    if(out.size()+n>LIMIT)throw new IOException("Metadata too large");
                    out.write(buf,0,n);
                }
                return parse(new String(out.toByteArray(),StandardCharsets.UTF_8));
            }
        }finally{h.disconnect();}
    }
    static long remaining(long now,long last){
        if(last<=0||now<last)return 0;
        return Math.max(0,DAY-(now-last));
    }
    private String latest(){return prefs.getString(LATEST,"");}
    boolean available(){return newer(latest(),installed);}
    void start(){visible=true;schedule();refresh();}
    void stop(){visible=false;handler.removeCallbacks(daily);}
    void destroy(){
        stop();destroyed=true;
        if(dialog!=null)dialog.dismiss();
        handler.removeCallbacksAndMessages(null);
    }
    void enable(boolean value){
        prefs.edit().putBoolean(AUTO,value).apply();
        schedule();
    }
    private void schedule(){
        handler.removeCallbacks(daily);
        if(!visible||busy||!prefs.getBoolean(AUTO,false))return;
        long delay=remaining(System.currentTimeMillis(),prefs.getLong(LAST,0));
        handler.postDelayed(daily,delay==0?2500:delay);
    }
    void check(boolean manual){
        if(destroyed||busy||!visible)return;
        long now=System.currentTimeMillis();
        if(!manual&&(!prefs.getBoolean(AUTO,false)||remaining(now,prefs.getLong(LAST,0))>0)){
            schedule();return;
        }
        busy=true;
        prefs.edit().putLong(LAST,now).apply();
        schedule();refresh();
        executor.execute(()->{
            String version=null;
            try{version=lookup.latest();}catch(IOException|RuntimeException ignored){}
            final String result=version;
            handler.post(()->{
                busy=false;
                if(prefs.getLong(LAST,0)==now&&valid(result))
                    prefs.edit().putString(LATEST,result).putLong(GOOD,now).apply();
                if(!destroyed){refresh();schedule();}
            });
        });
    }
    private void refresh(){
        if(visible)a.updateSettingsIcon();
        if(dialog==null)return;
        long at=prefs.getLong(GOOD,0),attempt=prefs.getLong(LAST,0);
        String v=latest();
        String result=available()?"SoYes "+v+" is available.":at>0&&valid(installed)&&valid(v)
            ?(v.equals(installed)?"You’re up to date.":"Your version is newer than the current release."):"";
        if(at>0)result+="\nLast checked "+DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(at))+".";
        if(busy)result="Checking GitHub…";
        else if(attempt!=at)result="Couldn’t check GitHub. Try again later."+(available()?"\nLast known release · "+v:"");
        else if(result.isEmpty())result="Check GitHub for a newer version of SoYes.";
        status.setText(result);
        check.setEnabled(!busy);
        visit.setVisibility(!busy&&(available()||attempt!=at||!valid(installed))?android.view.View.VISIBLE:android.view.View.GONE);
        visit.setText(available()?"View release on GitHub":"View releases on GitHub");
    }
    private void open(){
        String address=available()?PAGE+"/tag/v"+latest():PAGE;
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(address)));}
        catch(ActivityNotFoundException|SecurityException e){a.info("Updates","Visit soyes.app for downloads.");}
    }
    void show(){
        if(dialog!=null||destroyed)return;
        LinearLayout content=a.col();
        a.pad(content,22,8,8);
        status=new TextView(a);status.setTextSize(16);
        content.addView(status);
        a.gap(content,12);
        CheckBox auto=new CheckBox(a);
        auto.setText("Check daily while SoYes is open");
        auto.setMinHeight(a.dp(48));auto.setChecked(prefs.getBoolean(AUTO,false));
        auto.setOnCheckedChangeListener((v,on)->enable(on));
        content.addView(auto);
        TextView note=new TextView(a);
        note.setText("Only version information is checked. Downloads open in your browser. Nothing installs automatically.");
        note.setTextSize(14);content.addView(note);
        a.gap(content,16);
        visit=new Button(a);visit.setAllCaps(false);visit.setOnClickListener(v->open());
        check=new Button(a);check.setAllCaps(false);check.setText("Check for updates");check.setOnClickListener(v->check(true));
        content.addView(visit,MATCH_PARENT,WRAP_CONTENT);
        content.addView(check,MATCH_PARENT,WRAP_CONTENT);
        ScrollView scroll=new ScrollView(a);scroll.addView(content);
        dialog=new AlertDialog.Builder(a).setTitle("SoYes "+installed).setView(scroll).setPositiveButton("Done",null).create();
        dialog.setOnDismissListener(d->{dialog=null;status=null;check=null;visit=null;});
        refresh();dialog.show();
    }
}
