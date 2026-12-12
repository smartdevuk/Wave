package uk.smartdev.wave;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.Toast;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read access is optional and confined to the one folder picked by the listener. */
final class WaveformSettings {
    static final int FOLDER=350,IMPORT=351;
    private static final String TREE="waveformFolder";
    private static final ExecutorService files=Executors.newSingleThreadExecutor();
    private final MainActivity a;
    WaveformSettings(MainActivity activity){a=activity;}
    static String folder(Context c){return c.getSharedPreferences("wave",Context.MODE_PRIVATE).getString(TREE,"");}

    void show(){
        int n=WaveformIndex.count(a);
        boolean linked=!folder(a).isEmpty();
        String details=(linked?"Music folder linked":"No folder linked")+"  ·  "+
                (n==0?"No file imported":String.format(Locale.UK,"%,d tracks imported",n));
        new AlertDialog.Builder(a).setTitle("Sonos waveforms")
            .setMessage("Drag the wave to seek. SoYes shows the actual audio shape when it can read the track, including downloaded and relayed episodes. Otherwise it uses a repeating wave to show progress.\n\n"+details)
            .setPositiveButton("Music folder",(d,i)->link())
            .setNeutralButton("Import file",(d,i)->importFile())
            .setNegativeButton("Done",null).show();
    }
    private void link(){
        boolean linked=!folder(a).isEmpty();
        AlertDialog.Builder prompt=new AlertDialog.Builder(a).setTitle("Music folder")
            .setMessage("Choose the root of your Sonos music share or a matching copy on this phone. It must have the same subfolders and filenames.\n\nSoYes reads just the playing track to draw its waveform. A network folder may transfer the whole song. If your share isn’t in Android’s picker, use Import file instead.")
            .setPositiveButton(linked?"Change folder":"Choose folder",(d,i)->pick(FOLDER))
            .setNegativeButton("Cancel",null);
        if(linked)prompt.setNeutralButton("Unlink",(d,i)->useFolder(null));
        prompt.show();
    }
    private void importFile(){
        AlertDialog.Builder prompt=new AlertDialog.Builder(a).setTitle("Import waveforms")
            .setMessage("For music on a NAS, run the waveform builder on a computer that can read your music share. Copy the resulting .waveforms file to your phone and select it here.\n\nThe file contains loudness measurements and hashed track paths. A successful import replaces any earlier one.")
            .setPositiveButton("Choose file",(d,i)->pick(IMPORT))
            .setNegativeButton("Cancel",null)
            .setNeutralButton("Instructions",(d,i)->{
                try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/smartdevuk/Wave/blob/main/GUIDE.md#sonos-waveforms")));}
                catch(android.content.ActivityNotFoundException e){toast("See Sonos waveforms in SoYes’s GitHub guide.");}
            });
        if(WaveformIndex.count(a)>0){
            new AlertDialog.Builder(a).setTitle("Imported waveforms")
                .setMessage("Replacing or removing these measurements leaves the music files and playlists untouched.")
                .setPositiveButton("Replace",(d,i)->prompt.show()).setNegativeButton("Cancel",null)
                .setNeutralButton("Remove",(d,i)->files.execute(()->{
                    WaveformIndex.clear(a);
                    done("Removed imported waveforms");
                })).show();
        }else prompt.show();
    }
    private void pick(int type){
        Intent intent;
        if(type==FOLDER)intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        else intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        try{a.startActivityForResult(intent,type);}
        catch(android.content.ActivityNotFoundException unavailable){toast("No file picker available.");}
    }
    void result(int code,int result,Intent data){
        if(result!=Activity.RESULT_OK || data==null || data.getData()==null)return;
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){toast("Choose a file or folder in the Android picker.");return;}
        if(code==FOLDER){
            if(DocumentsContract.isTreeUri(uri))useFolder(uri);
            else toast("Choose the music folder itself.");
            return;
        }
        files.execute(()->{
            try{
                int n=WaveformIndex.install(a,uri);
                done(String.format(Locale.UK,"Imported %,d waveforms",n));
            }catch(IOException|RuntimeException failure){done("Couldn’t import that file. Choose a complete .waveforms file.");}
        });
    }
    private void useFolder(Uri next){
        String previous=folder(a);
        if(next!=null){
            try{a.getContentResolver().takePersistableUriPermission(next,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(RuntimeException denied){toast("Couldn’t keep read access to that folder.");return;}
        }
        a.house.prefs.edit().putString(TREE,next==null?"":next.toString()).apply();
        if(!previous.isEmpty() && !previous.equals(String.valueOf(next))){
            try{a.getContentResolver().releasePersistableUriPermission(Uri.parse(previous),Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(RuntimeException ignored){ /* Provider or grant is already gone. */ }
        }
        done(next==null?"Music folder unlinked":"Music folder linked");
    }
    private void done(String message){
        a.runOnUiThread(()->{
            PlayerWaveform.clearCache();
            if(!a.isDestroyed() && !a.isFinishing()){a.waveformChanged();toast(message);}
        });
    }
    private void toast(String text){Toast.makeText(a,text,Toast.LENGTH_LONG).show();}
}
