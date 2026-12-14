package uk.smartdev.wave;

import android.media.MediaDataSource;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.concurrent.*;

/** Independently seekable MP4 input for the platform decoder. No full movie
 * download, external app, file, JavaScript bridge or device-audio capture. */
final class TrackSource extends MediaDataSource {
    static final int BLOCK=256*1024;
    final YouTube.Track track;
    interface Fetch {byte[] get(YouTube.Track track,long start,int size)throws IOException;}
    private final Fetch fetch;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"SoYes next video block"));
    private final LinkedHashMap<Long,byte[]> cache=new LinkedHashMap<>(8,0.75f,true);
    private Future<byte[]> pending;
    private long next=-1;
    private volatile boolean closed,failed;
    TrackSource(YouTube.Track t){this(t,TrackSource::request);}
    TrackSource(YouTube.Track t,Fetch f){track=t;fetch=f;}

    // Validate both tracks in parallel before touching the room. Probe
    // away from the header so a readable first frame cannot mask a bad seek.
    static void probe(YouTube.Track video,YouTube.Track audio,Fetch fetch)throws IOException{
        if(video==audio){probe(video,fetch);return;}
        FutureTask<Void> sound=new FutureTask<>(()->{probe(audio,fetch);return null;});
        new Thread(sound,"SoYes check soundtrack").start();
        try{
            // Check both results before repeating any request. A concurrent
            // rate limit or transport failure takes priority over a 403.
            YouTube.StreamRefused refused=null;
            try{probe(video,fetch);}catch(YouTube.StreamRefused e){refused=e;}
            sound.get(15,TimeUnit.SECONDS);
            if(refused!=null)throw refused;
        }catch(ExecutionException e){
            if(e.getCause() instanceof IOException)throw (IOException)e.getCause();
            throw new IOException("Soundtrack unavailable");
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new InterruptedIOException();
        }catch(TimeoutException e){
            throw new IOException("Soundtrack timed out");
        }finally{
            sound.cancel(true);
        }
    }
    private static void probe(YouTube.Track track,Fetch fetch)throws IOException{
        long start=track.size/2;
        int size=(int)Math.min(1024,track.size-start);
        if(fetch.get(track,start,size).length!=size)throw new EOFException();
    }
    static byte[] request(YouTube.Track track,long start,int count)throws IOException{
        String address=track.url;
        long end=start+count-1;
        for(int i=0;i<4;i++){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(!YouTube.trusted(address))throw new IOException();
            HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(6000);c.setReadTimeout(8000);
            c.setRequestProperty("Range","bytes="+start+"-"+end);
            c.setRequestProperty("Accept-Encoding","identity");
            c.setRequestProperty("User-Agent",YouTube.UA);
            try{
                int status=c.getResponseCode();
                if(status==301||status==302||status==303||status==307||status==308){
                    address=c.getHeaderField("Location");continue;
                }
                if(status==403){
                    track.refused();
                    throw new YouTube.StreamRefused();
                }
                if(status==429)throw new YouTube.Problem("YouTube has paused requests from this connection. Try again later.");
                String expected="bytes "+start+"-"+end+"/"+track.size;
                if(status!=206||!expected.equals(c.getHeaderField("Content-Range"))||
                        c.getContentType()==null||!track.type.equals(c.getContentType().split(";")[0]))throw new IOException();
                byte[] b=new byte[count];
                try(DataInputStream in=new DataInputStream(c.getInputStream())){in.readFully(b);}
                return b;
            }finally{c.disconnect();}
        }
        throw new IOException();
    }

    private int length(long start){return (int)Math.min(BLOCK,track.size-start);}
    private byte[] get(long start)throws IOException{
        Future<byte[]> load=null;
        synchronized(this){
            if(closed)throw new InterruptedIOException();
            byte[] b=cache.get(start);
            if(b!=null)return b;
            if(start==next)load=pending;
            else if(pending!=null)pending.cancel(true);
            pending=null;next=-1;
        }
        byte[] data;
        try{
            data=load!=null?load.get(15,TimeUnit.SECONDS):fetch.get(track,start,length(start));
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new InterruptedIOException();
        }catch(ExecutionException|TimeoutException|CancellationException e){throw new IOException("Missing media block");}
        if(data.length!=length(start))throw new EOFException();
        synchronized(this){
            if(closed)throw new InterruptedIOException();
            cache.put(start,data);
            if(cache.size()>6)cache.remove(cache.keySet().iterator().next());
        }
        return data;
    }
    private synchronized void ahead(long at){
        if(closed||at>=track.size||cache.containsKey(at)||next==at||pending!=null)return;
        next=at;
        pending=worker.submit(()->fetch.get(track,at,length(at)));
    }
    @Override public int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
        if(position<0||offset<0||size<0||size>buffer.length-offset)throw new IOException();
        if(size==0)return 0;
        if(position>=track.size||closed)return -1;
        int written=0;
        try{
            while(written<size&&position<track.size){
                long start=(position/BLOCK)*BLOCK;
                byte[] data=get(start);
                int from=(int)(position-start),n=Math.min(size-written,data.length-from);
                System.arraycopy(data,from,buffer,offset+written,n);
                written+=n;position+=n;
                if(from+n>=BLOCK/4)ahead(start+BLOCK);
            }
            return written;
        }catch(IOException interrupted){
            if(!closed)failed=true;
            throw interrupted;
        }
    }
    boolean failed(){return failed;}
    @Override public long getSize(){return track.size;}
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;cache.clear();
        if(pending!=null)pending.cancel(true);
        worker.shutdownNow();
    }
}
