package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static uk.smartdev.wave.Instruments.*;
import static android.view.ViewGroup.LayoutParams.*;

/** A cancelled or failed setup never replaces the active catalogue. */
final class LibrarySettings {
    private final MainActivity a;
    private final SharedPreferences prefs;
    private final ExecutorService work=Executors.newSingleThreadExecutor();
    private int generation;
    private AlertDialog dialog;
    private Future<?> task;
    LibrarySettings(MainActivity activity){a=activity;prefs=a.house.prefs;}

    private void cancel(){
        generation++;
        if(task!=null)task.cancel(true);
        task=null;
        if(dialog!=null)dialog.dismiss();
        dialog=null;
    }
    void close(){cancel();work.shutdownNow();}
    private AlertDialog display(AlertDialog.Builder builder){
        cancel();
        dialog=builder.show();
        return dialog;
    }
    private void message(String text){Toast.makeText(a,text,Toast.LENGTH_LONG).show();}
    private void use(PlexConfig selected,boolean forget){
        PlexConfig old=PlexConfig.saved(prefs);
        if(!a.selectLibrary(selected,forget))return;
        if(old!=null && (forget || selected!=null && !old.key.equals(selected.key))){
            Context app=a.getApplicationContext();
            work.execute(()->LibraryIndex.forgetPlex(app,old.key));
        }
        message(forget?"Plex connection removed":selected==null?"Using the Sonos music library":"Using Plex · "+selected.name);
    }
    private void row(LinearLayout body,String name,String detail,boolean active,Runnable action){
        LinearLayout line=a.row();line.setBackground(a.touch(active?0xff312442:PANEL,active?PURPLE:BORDER,15));
        a.pad(line,14,13,13);
        LinearLayout words=a.col();words.addView(a.label(name,16,active?PASTEL:INK));
        a.gap(words,4);words.addView(a.text(detail,13,SUB,"sans-serif"));
        a.flex(line,words,WRAP_CONTENT);a.gap(line,6);
        a.add(line,new Icon(a,active?"tick":"right",active?GREEN:PURPLE,21),24,24);
        a.button(line,name+(active?", selected":""),v->{dialog.dismiss();action.run();});
        body.addView(line);
    }
    private LinearLayout body(){LinearLayout b=a.col();a.pad(b,21,12,5);return b;}
    private ScrollView scroll(LinearLayout body){
        ScrollView v=new ScrollView(a);v.addView(body);return v;
    }
    void show(){
        PlexConfig saved=PlexConfig.saved(prefs);
        boolean active=saved!=null && PlexConfig.enabled(prefs);
        LinearLayout b=body();
        row(b,"Sonos music library","Default · Indexed by your speakers",!active,()->{
            if(active || PlexConfig.enabled(prefs))use(null,false);
        });a.gap(b,10);
        row(b,"Plex Media Server",saved==null?"Your server or a shared music library":
                saved.server+" · "+saved.name+(saved.profileName.isEmpty()?"":" · "+saved.profileName),active,()->{
            if(saved==null)setup();
            else if(!active)use(saved,false);
            else manage(saved);
        });
        a.gap(b,16);
        b.addView(a.text(active && saved.remote?
                "Remote Plex · Keep this phone on the same Wi-Fi as your speakers. Switching libraries ends remote playback.":
                "Use a shared music folder at home or play from a remote Plex server through this phone.",14,SUB,"sans-serif"));
        if(active && a.musicIndex()!=null){
            LibraryIndex.State s=a.musicIndex().state();
            a.gap(b,10);
            String count=s.total>0?String.format(Locale.UK,"%,d of %,d tracks indexed",s.scanned-s.unmapped,s.total):"";
            if(s.unmapped>0)count+=String.format(Locale.UK,saved.remote?"\n%,d tracks unavailable":"\n%,d unavailable · Check folder paths",s.unmapped);
            PlexConfig current=a.activePlex();
            String detail=current!=null && !current.status().isEmpty()?current.detail():s.error;
            if(!detail.isEmpty())count+=(count.isEmpty()?"":"\n")+detail;
            if(saved.canRenew() && (current==null || !current.needsSignIn()))
                count+=(count.isEmpty()?"":"\n")+"Automatic renewal on";
            if(!count.isEmpty())b.addView(a.text(count,13,PASTEL,"sans-serif"));
        }
        AlertDialog.Builder builder=new AlertDialog.Builder(a).setTitle("Music source")
                .setView(scroll(b)).setPositiveButton("Done",null);
        if(saved!=null)builder.setNeutralButton("Manage Plex",(d,i)->manage(saved));
        display(builder);
    }
    private void manage(PlexConfig saved){
        boolean active=PlexConfig.enabled(prefs);
        String login=saved.canRenew()?"Sign in again":"Enable automatic renewal";
        List<String> options=new ArrayList<>();
        if(active && (!saved.canRenew() || a.activePlex()!=null && a.activePlex().needsSignIn()))options.add(login);
        options.add(saved.remote?"Music library":"Library and folders");
        if(active)options.add("Refresh Plex index");
        options.add("Reconnect or change server");options.add("Forget server");
        String[] actions=options.toArray(new String[0]);
        display(new AlertDialog.Builder(a).setTitle(saved.server+" · "+saved.name)
            .setItems(actions,(d,i)->{
                if(actions[i].equals(login)){signIn(saved);return;}
                switch(actions[i]){
                    case "Music library": case "Library and folders":
                        connect(saved.base,saved.server,saved.machine,PlexConfig.clientId(prefs),saved::accessToken,saved::renewalKey,
                                saved.remote,saved.profileId,saved.profileName);break;
                    case "Refresh Plex index":
                        if(a.musicIndex()==null || a.house.leader()==null)message("Select a connected Sonos room first.");
                        else{a.musicIndex().start(a.house.leader(),true);message("Refreshing Plex in the background");}
                        break;
                    case "Forget server":
                        display(new AlertDialog.Builder(a).setTitle("Forget this Plex server?")
                            .setMessage(saved.remote?"Stop the phone relay and remove this connection and its index? Your Plex account is unchanged.":
                                    "Remove the saved connection and its library index from Wave. Your playlists and history stay on the phone. Playback continues.")
                            .setPositiveButton("Forget",(drop,j)->use(null,true)).setNegativeButton("Cancel",null));break;
                    default: setup();
                }
            }).setNegativeButton("Back",(d,i)->show()));
    }
    private void setup(){
        display(new AlertDialog.Builder(a).setTitle("Connect Plex")
            .setMessage("Sign in once and choose your Plex profile. Wave remembers the server and library, even after a restart. Manual setup is for local servers only.")
            .setPositiveButton("Sign in",(d,i)->signIn(null)).setNeutralButton("Manual",(d,i)->manual(""))
            .setNegativeButton("Cancel",null));
    }
    private interface Read<T>{T run()throws IOException;}
    private <T> void run(String label,Read<T> read,Consumer<T> done,Runnable retry){
        AlertDialog busy=display(new AlertDialog.Builder(a).setTitle("Plex").setMessage(label)
                .setNegativeButton("Cancel",(d,i)->cancel()).setOnCancelListener(d->cancel()));
        int ticket=generation;
        task=work.submit(()->{
            try{
                T value=read.run();
                a.runOnUiThread(()->{
                    if(!alive(ticket) || !busy.isShowing())return;
                    task=null;busy.dismiss();done.accept(value);
                });
            }catch(IOException|RuntimeException failure){
                String detail=failure instanceof IOException && failure.getMessage()!=null?failure.getMessage():
                        "Couldn’t open this library. Check the server and try again.";
                a.runOnUiThread(()->{
                    if(!alive(ticket) || !busy.isShowing())return;
                    task=null;
                    display(new AlertDialog.Builder(a).setTitle("Plex connection").setMessage(detail)
                        .setPositiveButton("Try again",(d,i)->retry.run()).setNegativeButton("Cancel",null));
                });
            }
        });
    }
    private boolean alive(int ticket){return ticket==generation && !a.isFinishing() && !a.isDestroyed();}
    private void signIn(PlexConfig previous){
        // A failed or cancelled pairing must leave the current device authorisation intact.
        String id=UUID.randomUUID().toString();
        run("Opening Plex sign-in…",()->PlexLink.begin(id),pin->{
            continueSignIn(pin,previous);
            browser(pin);
        },()->signIn(previous));
    }
    private void browser(PlexLink.Pin pin){
        try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(pin.url)));}
        catch(ActivityNotFoundException absent){message("Install a browser or use manual setup.");}
    }
    private void continueSignIn(PlexLink.Pin pin,PlexConfig previous){
        display(new AlertDialog.Builder(a).setTitle("Sign in with Plex")
            .setMessage("Finish signing in through Plex in your browser. Return to Wave and tap Continue to choose a profile.")
            .setPositiveButton("Continue",(d,i)->find(pin,previous))
            .setNegativeButton("Cancel",null).setNeutralButton("Reopen",(d,i)->{continueSignIn(pin,previous);browser(pin);}));
    }
    private void find(PlexLink.Pin pin,PlexConfig previous){
        String id=pin.client;
        run("Looking up your Plex profiles…",()->PlexLink.login(id,pin),
                login->profiles(id,login,previous),()->continueSignIn(pin,previous));
    }
    private void profiles(String id,PlexLink.Login login,PlexConfig previous){
        List<PlexLink.Profile> choices=login.profiles;
        if(previous!=null && !previous.profileId.isEmpty()){
            for(PlexLink.Profile p:choices)if(previous.profileId.equals(p.id)){
                profile(id,login,p,previous);return;
            }
            message("Sign in with the original Plex profile. Your existing connection is unchanged.");return;
        }
        if(choices.size()==1){profile(id,login,choices.get(0),previous);return;}
        String[] labels=new String[choices.size()];
        for(int i=0;i<labels.length;i++){
            PlexLink.Profile p=choices.get(i);
            labels[i]=p.name+(p.protectedByPin?"   ·   PIN":"");
        }
        display(new AlertDialog.Builder(a).setTitle("Who’s listening?").setItems(labels,
                (d,i)->profile(id,login,choices.get(i),previous)).setNegativeButton("Cancel",null));
    }
    private void profile(String id,PlexLink.Login login,PlexLink.Profile profile,PlexConfig previous){
        if(!profile.protectedByPin){servers(id,login,profile,"",previous);return;}
        LinearLayout b=body();
        EditText code=input(b,"Plex Home PIN","4 digits","",true);
        code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        a.gap(b,9);b.addView(a.text("Wave remembers this profile. The PIN isn’t saved.",13,SUB,"sans-serif"));
        AlertDialog d=display(new AlertDialog.Builder(a).setTitle(profile.name).setView(scroll(b))
                .setPositiveButton("Continue",null).setNegativeButton("Cancel",null));
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String digits=code.getText().toString();
            if(!digits.matches("[0-9]{4}")){code.setError("Enter the four-digit PIN.");return;}
            code.setText("");servers(id,login,profile,digits,previous);
        });
    }
    private void servers(String id,PlexLink.Login login,PlexLink.Profile profile,String digits,PlexConfig previous){
        run("Finding servers for "+profile.name+"…",()->PlexLink.servers(login,profile,digits),servers->{
            if(previous!=null){
                for(PlexLink.Server server:servers){
                    if(!previous.machine.equals(server.machine) || previous.remote!=server.remote)continue;
                    if(previous.base.startsWith("https:") && !server.base.startsWith("https:"))continue;
                    run("Checking your saved Plex library…",()->previous.reauthorise(server,id),
                            linked->{
                                if(a.selectLibrary(linked,false))message("Plex connected · Automatic renewal enabled");
                            },()->profile(id,login,profile,previous));
                    return;
                }
                display(new AlertDialog.Builder(a).setTitle("Waiting for your Plex server")
                        .setMessage("Wave couldn’t find the saved server. Your existing connection is unchanged.")
                        .setPositiveButton("Try again",(d,i)->profile(id,login,profile,previous)).setNegativeButton("Cancel",null));
                return;
            }
            if(servers.isEmpty()){
                display(new AlertDialog.Builder(a).setTitle("No available servers")
                    .setMessage("Check that this profile can access the music library. For a server elsewhere, check Plex Remote Access.")
                    .setPositiveButton("Manual",(d,i)->manual("")).setNegativeButton("Cancel",null));return;
            }
            if(servers.size()==1 && servers.get(0).remote){openServer(id,servers.get(0));return;}
            String[] labels=new String[servers.size()];
            for(int i=0;i<labels.length;i++){
                PlexLink.Server s=servers.get(i);
                labels[i]=s.name+"\n"+(s.remote?"Remote · Through this phone":s.base.startsWith("https:")?"Local · Shared music folder":s.base+" · Unencrypted");
            }
            display(new AlertDialog.Builder(a).setTitle("Choose a Plex server").setItems(labels,(d,i)->{
                PlexLink.Server server=servers.get(i);
                Runnable next=()->openServer(id,server);
                if(server.base.startsWith("https:"))next.run();
                else display(new AlertDialog.Builder(a).setTitle("Use local HTTP?")
                    .setMessage("The connection to "+server.base+" is unencrypted, including the server access token. Continue only on a trusted home network.")
                    .setPositiveButton("Connect",(warn,j)->next.run()).setNegativeButton("Cancel",null));
            }).setNegativeButton("Cancel",null));
        },()->profile(id,login,profile,previous));
    }
    private void openServer(String client,PlexLink.Server s){
        connect(s.base,s.name,s.machine,client,()->s.token,()->s.renewal,s.remote,s.profileId,s.profileName);
    }
    private EditText input(LinearLayout b,String name,String hint,String value,boolean secret){
        a.gap(b,12);b.addView(a.label(name,13,PASTEL));
        EditText field=new EditText(a);
        field.setSingleLine();field.setTextColor(INK);field.setHintTextColor(FAINT);field.setHint(hint);
        field.setTextSize(15);field.setContentDescription(name);field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        field.setText(value);field.setSelection(field.length());b.addView(field);return field;
    }
    private void manual(String initial){
        LinearLayout b=body();
        b.addView(a.text("Use the local IP of the computer running Plex. HTTP is unencrypted, including any token. Use it only on a trusted network.",14,SUB,"sans-serif"));
        EditText address=input(b,"Server address","192.168.1.20:32400",initial,false);
        EditText token=input(b,"Plex token, if needed","X-Plex-Token","",true);
        AlertDialog d=display(new AlertDialog.Builder(a).setTitle("Local Plex server")
            .setView(scroll(b)).setPositiveButton("Connect",null).setNegativeButton("Cancel",null));
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String base;
            try{base=PlexHttp.normalise(address.getText().toString());}
            catch(IOException bad){address.setError(bad.getMessage());return;}
            String grant=token.getText().toString().trim();token.setText("");
            connect(base,URI.create(base).getHost(),"",PlexConfig.clientId(prefs),()->grant,()->"",false,"","");
        });
    }
    private void connect(String base,String server,String expected,String client,Read<String> grant,Read<String> renewal,boolean remote,String user,String profileName){
        LibraryIndex index=a.musicIndex();
        run("Reading music libraries…",()->{
            String token=grant.run();
            PlexHttp http=new PlexHttp(base,token,client,remote);
            String machine=http.identity();
            if(!expected.isEmpty() && !expected.equals(machine))throw new IOException("This server has changed. Reconnect through Plex.");
            List<PlexConfig.Section> libraries=PlexConfig.sections(http);
            List<String> samples=remote || index==null?Collections.emptyList():index.exampleUris();
            return (Runnable)()->choose(libraries,s->{
                if(remote)remote(base,server,machine,client,token,renewal,user,profileName,s);
                else folders(base,server,machine,client,token,renewal,user,profileName,s,samples,Collections.emptyMap());
            });
        },Runnable::run,()->{if(expected.isEmpty())manual(base);else setup();});
    }
    private void choose(List<PlexConfig.Section> libraries,Consumer<PlexConfig.Section> next){
        if(libraries.size()==1){next.accept(libraries.get(0));return;}
        String[] labels=new String[libraries.size()];
        for(int i=0;i<labels.length;i++)labels[i]=libraries.get(i).title;
        display(new AlertDialog.Builder(a).setTitle("Choose a music library").setItems(labels,(d,i)->next.accept(libraries.get(i)))
            .setNegativeButton("Cancel",null));
    }
    private void remote(String base,String server,String machine,String client,String token,Read<String> renewal,
                        String user,String profileName,PlexConfig.Section section){
        run("Checking remote music…",()->{
            PlexConfig next=PlexConfig.create(base,machine,server,client,token,section,Collections.emptyMap(),
                    true,user,profileName).remember(renewal.run());
            MusicCatalog.Page sample=new PlexCatalog(next).browse("",MusicCatalog.TRACKS,0,20);
            if(sample.total<1)throw new IOException("This profile has no music in that library.");
            boolean playable=false;
            for(MusicCatalog.Entry track:sample.items)if(track.playable){playable=true;break;}
            if(!playable)throw new IOException("Plex didn’t return any usable audio files in the first tracks.");
            String label=profileName+" · "+server+" · "+section.title+String.format(Locale.UK,"\n%,d tracks",sample.total);
            return (Runnable)()->display(new AlertDialog.Builder(a).setTitle("Play from remote Plex?")
                    .setMessage(label+"\n\nWave buffers music on this phone and sends it to your Sonos rooms. Keep the phone on their Wi-Fi while listening. You can lock the screen.")
                    .setPositiveButton("Use Plex",(d,i)->use(next,false)).setNegativeButton("Cancel",null));
        },Runnable::run,()->remote(base,server,machine,client,token,renewal,user,profileName,section));
    }
    private void folders(String base,String server,String machine,String client,String token,Read<String> renewal,String user,String profileName,
                         PlexConfig.Section section,List<String> samples,Map<String,String> edits){
        if(section.roots.isEmpty()){
            display(new AlertDialog.Builder(a).setTitle("Music folders unavailable")
                .setMessage("Plex must show the music folder and file paths. Try the server owner’s account.")
                .setPositiveButton("OK",null));return;
        }
        LinearLayout b=body();
        b.addView(a.text("Match each Plex folder to the same folder in the Sonos music library. Sonos will read the files directly.",14,SUB,"sans-serif"));
        Map<String,EditText> inputs=new LinkedHashMap<>();
        PlexConfig saved=PlexConfig.saved(prefs);
        for(String root:section.roots){
            String share=edits.containsKey(root)?edits.get(root):
                    saved!=null && saved.machine.equals(machine) && saved.mappings.containsKey(root)?
                    saved.mappings.get(root):PlexPaths.suggest(root,samples);
            a.gap(b,16);b.addView(a.label("Plex folder",13,PASTEL));a.gap(b,4);
            b.addView(a.text(root,15,INK,"sans-serif"));
            inputs.put(root,input(b,"Sonos folder","//NAS/Music",share.replace('\\','/'),false));
        }
        AlertDialog d=display(new AlertDialog.Builder(a).setTitle(section.title+" · Shared folders")
                .setView(scroll(b)).setPositiveButton("Check tracks",null).setNegativeButton("Cancel",null));
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            Map<String,String> map=new LinkedHashMap<>();
            for(Map.Entry<String,EditText> e:inputs.entrySet()){
                try{map.put(e.getKey(),PlexPaths.validate(e.getValue().getText().toString()));}
                catch(IOException bad){e.getValue().setError(bad.getMessage());return;}
            }
            Runnable edit=()->folders(base,server,machine,client,token,renewal,user,profileName,section,samples,map);
            run("Checking paths for the first tracks…",()->{
                PlexConfig config=PlexConfig.create(base,machine,server,client,token,section,map,false,user,profileName).remember(renewal.run());
                MusicCatalog.Page page=new PlexCatalog(config).browse("",MusicCatalog.TRACKS,0,20);
                if(page.total<1)throw new IOException("The selected music library has no tracks.");
                for(MusicCatalog.Entry song:page.items)if(song.playable){
                    String preview=Uri.decode(song.uri.substring(12));
                    return (Runnable)()->confirm(config,page.total,preview,edit);
                }
                throw new IOException("No matching file paths. Check your Plex folder and Sonos share.");
            },Runnable::run,edit);
        });
    }
    private void confirm(PlexConfig config,int total,String preview,Runnable edit){
        String msg=config.server+" · "+config.name+String.format(Locale.UK,"\n%,d tracks in Plex",total)
                +"\n\nExample Sonos path\n"+preview+"\n\nCheck that this is the same file your speakers can access. No music will start or stop.";
        display(new AlertDialog.Builder(a).setTitle("Use Plex for music?").setMessage(msg)
                .setPositiveButton("Use Plex",(d,i)->use(config,false))
                .setNeutralButton("Edit folders",(d,i)->edit.run()).setNegativeButton("Cancel",null));
    }
}
