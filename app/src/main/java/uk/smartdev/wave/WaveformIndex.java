package uk.smartdev.wave;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Locale;

/** Offline, fixed-width output of tools/build_waveforms.py. No audio, names or share addresses. */
final class WaveformIndex {
    private static final long MAGIC=0x57415645414d5031L; // WAVEAMP1
    private static final int BINS=256, HEADER=44, RECORD=32+4+BINS, LIMIT=100000;
    private WaveformIndex(){}

    private static File index(Context c){return new File(c.getNoBackupFilesDir(),"library.waveforms");}
    private static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    static int count(Context c){
        long n=index(c).length()-HEADER;
        return n>0 && n<=LIMIT*RECORD && n%RECORD==0?(int)(n/RECORD):0;
    }
    static void clear(Context c){index(c).delete();}

    private static int compare(byte[] x,byte[] y){
        for(int i=0;i<32;i++){
            int diff=(x[i]&255)-(y[i]&255);
            if(diff!=0)return diff;
        }
        return 0;
    }

    /** Worker only. Never expose partial, unsorted or corrupt imports to playback. */
    static int install(Context c,Uri uri) throws IOException {
        if(uri==null || !("content".equals(uri.getScheme()) || "file".equals(uri.getScheme())))
            throw new IOException("Choose a .waveforms file.");
        File dest=index(c),temp=File.createTempFile("waveforms-",".part",dest.getParentFile());
        try {
            InputStream source=c.getContentResolver().openInputStream(uri);
            if(source==null)throw new IOException("Could not open the file.");
            int total;
            try(DataInputStream in=new DataInputStream(new BufferedInputStream(source));
                DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                if(in.readLong()!=MAGIC || (total=in.readInt())<=0 || total>LIMIT)
                    throw new IOException("Choose a valid SoYes waveform index.");
                byte[] expected=new byte[32],key=new byte[32],prev=new byte[32],levels=new byte[BINS];
                in.readFully(expected);
                out.writeLong(MAGIC);out.writeInt(total);out.write(expected);
                MessageDigest digest=sha();
                DataOutputStream body=new DataOutputStream(new java.security.DigestOutputStream(out,digest));
                for(int i=0;i<total;i++){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    in.readFully(key);
                    int ms=in.readInt();
                    if(ms<=0 || ms>14400000 || i>0 && compare(prev,key)>=0)
                        throw new IOException("Invalid waveform record.");
                    in.readFully(levels);
                    body.write(key);body.writeInt(ms);body.write(levels);
                    byte[] swap=prev;prev=key;key=swap;
                }
                if(in.read()!=-1 || !MessageDigest.isEqual(expected,digest.digest()))
                    throw new IOException("Damaged waveform index.");
            }
            Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return total;
        }catch(EOFException truncated){throw new IOException("Incomplete waveform index.",truncated);}
        catch(SecurityException denied){throw new IOException("Could not read the selected file.",denied);}
        finally{temp.delete();}
    }

    /** Match the full path below the share. Identical filenames in different
     * album folders must never share a waveform. */
    private static byte[] key(String uri){
        String[] components=WaveFolder.path(uri);
        if(components==null)return null;
        String path=String.join("/",components).toLowerCase(Locale.ROOT);
        return sha().digest(Normalizer.normalize(path,Normalizer.Form.NFC).getBytes(StandardCharsets.UTF_8));
    }

    /** Worker only. A 50,000-track library takes at most 16 probes. */
    static float[] find(Context c,String uri,int durationSeconds){
        byte[] target=key(uri);
        if(target==null || durationSeconds<=0 || count(c)==0)return null;
        try(RandomAccessFile in=new RandomAccessFile(index(c),"r")){
            if(in.readLong()!=MAGIC)return null;
            int n=in.readInt();
            if(n<=0 || n>LIMIT || in.length()!=HEADER+n*RECORD)return null;
            byte[] record=new byte[32];
            int lo=0,hi=n-1;
            while(lo<=hi){
                int mid=(lo+hi)>>>1;
                in.seek(HEADER+(long)mid*RECORD);
                in.readFully(record);
                int order=compare(record,target);
                if(order<0)lo=mid+1;
                else if(order>0)hi=mid-1;
                else{
                    if(Math.abs(in.readInt()-1000L*durationSeconds)>2000)return null;
                    byte[] bytes=new byte[BINS];in.readFully(bytes);
                    float[] levels=new float[BINS];
                    for(int i=0;i<BINS;i++)levels[i]=(bytes[i]&255)/255f;
                    return levels;
                }
            }
        }catch(IOException unavailable){ /* Removed or replaced during lookup. */ }
        return null;
    }
}
