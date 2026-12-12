package uk.smartdev.wave;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;
import java.util.concurrent.*;

/** One remote listening session. Only completed files can be opened by the speaker. */
final class PlexBuffer implements Closeable {
    interface Source {
        void download(String stableId,File destination)throws IOException;
    }
    static final class Permanent extends IOException {
        Permanent(String message){super(message);}
    }

    private static final long LIMIT=350L*1024*1024, MAX_FILE=200L*1024*1024;
    // A listener may give up sooner. Let prefetch span the server discovery cooldown.
    private static final long WAIT_MS=60000, WINDOW=110000;
    private final File folder;
    private final Source source;
    private final Map<String,Fetch> pending=new HashMap<>();
    private final LinkedHashMap<String,Fetch> ready=new LinkedHashMap<>(8,.75f,true);
    private final Set<String> next=new LinkedHashSet<>();
    private String current="";
    private boolean closed;

    // Leave a worker free for seeks and skips, even during a slow background transfer.
    private final ScheduledThreadPoolExecutor foreground=worker("Wave song");
    private final ScheduledThreadPoolExecutor background=worker("Wave next song");
    private static ScheduledThreadPoolExecutor worker(String name){
        ScheduledThreadPoolExecutor executor=new ScheduledThreadPoolExecutor(1,r->{
            Thread t=new Thread(r,name);t.setDaemon(true);return t;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
    private static final class Fetch {
        final String id;
        final File file;
        long length,deadline;
        int failures;
        boolean requested,running,done;
        IOException error;
        ScheduledFuture<?> task;
        Fetch(String id,File folder){
            this.id=id;file=new File(folder,UUID.randomUUID()+".audio");
            deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(WINDOW);
        }
    }

    PlexBuffer(File folder,Source source)throws IOException{
        this.folder=folder;this.source=source;
        if(!folder.isDirectory() && !folder.mkdirs())throw new IOException("Can’t create the music buffer.");
    }

    /** Never fetch or wait for a track just to display a waveform. */
    synchronized File cached(String id){
        Fetch hit=ready.get(id);
        if(hit==null)return null;
        if(hit.file.length()==hit.length)return hit.file;
        ready.remove(id);hit.file.delete();
        return null;
    }

    File get(String id)throws IOException{return get(id,WAIT_MS);}
    synchronized File get(String id,long timeoutMs)throws IOException{
        if(closed || id==null || id.isEmpty())throw new IOException("Music unavailable.");
        File hit=cached(id);
        if(hit!=null){current=id;return hit;}
        if(timeoutMs<=0)throw new InterruptedIOException("Still waiting for Plex.");
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.min(WAIT_MS,timeoutMs));
        Fetch f=request(id,true);
        while(!f.done && !closed){
            long remaining=end-System.nanoTime();
            if(remaining<=0)throw new InterruptedIOException("Still waiting for Plex.");
            try{TimeUnit.NANOSECONDS.timedWait(this,remaining);}
            catch(InterruptedException stop){
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Music request cancelled.");
            }
        }
        if(f.error!=null)throw f.error;
        if(closed || f.file.length()!=f.length)throw new IOException("Music unavailable.");
        return f.file;
    }

    /** Replace the look-ahead window, dropping obsolete queued retries on skips. */
    synchronized void prefetch(List<String> ids){
        if(closed)return;
        next.clear();
        for(String id:ids){
            if(id!=null && !id.isEmpty())next.add(id);
            if(next.size()==2)break;
        }
        Iterator<Fetch> it=pending.values().iterator();
        while(it.hasNext()){
            Fetch f=it.next();
            if(!f.requested && !f.running && !next.contains(f.id)){
                f.task.cancel(false);it.remove();
            }
        }
        for(String id:next)if(cached(id)==null)request(id,false);
    }

    // All scheduling and publication use the same lock, never held for network I/O.
    private Fetch request(String id,boolean play){
        Fetch f=pending.get(id);
        if(f==null){
            f=new Fetch(id,folder);pending.put(id,f);
        }else{
            if(!play || f.requested)return f;
            // A foreground request for a prefetched song takes over the same transfer.
            f.deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(WAIT_MS);
            if(!f.running)f.task.cancel(false);
        }
        f.requested=play;
        if(!f.running)schedule(f,0);
        return f;
    }

    private void schedule(Fetch f,long delay){
        boolean play=f.requested;
        f.task=(play?foreground:background).schedule(()->fetch(f,play),delay,TimeUnit.MILLISECONDS);
    }

    private void fetch(Fetch f,boolean play){
        boolean expired;
        synchronized(this){
            if(closed || pending.get(f.id)!=f || f.requested!=play || f.running)return;
            f.running=true;
            expired=System.nanoTime()-f.deadline>=0;
        }
        IOException failure=null;
        try{
            if(expired)throw new IOException();
            source.download(f.id,f.file);
            f.length=f.file.length();
            if(f.length==0)throw new IOException();
            if(f.length>MAX_FILE)throw new Permanent("This song is too large to buffer.");
        }catch(Permanent denied){failure=denied;}
        catch(IOException | RuntimeException offline){failure=new IOException("Couldn’t load this song from Plex.");}
        synchronized(this){
            f.running=false;
            if(closed){f.file.delete();folder.delete();return;}
            if(!f.requested && !next.contains(f.id)){
                pending.remove(f.id);f.file.delete();return;
            }
            if(failure!=null){
                f.file.delete();
                long delay=1000L<<Math.min(3,f.failures++);
                if(!(failure instanceof Permanent) && f.deadline-System.nanoTime()>TimeUnit.MILLISECONDS.toNanos(delay)){
                    schedule(f,delay);return;
                }
            }else{
                if(f.requested)current=f.id;
                ready.put(f.id,f);
                trim();
            }
            f.error=failure;f.done=true;pending.remove(f.id);notifyAll();
        }
    }

    private void trim(){
        long bytes=0;
        for(Fetch item:ready.values())bytes+=item.length;
        Iterator<Fetch> it=ready.values().iterator();
        while((bytes>LIMIT || ready.size()>6) && it.hasNext()){
            Fetch item=it.next();
            if(current.equals(item.id))continue;
            bytes-=item.length;
            it.remove();item.file.delete();
        }
    }

    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        foreground.shutdownNow();background.shutdownNow();
        for(Fetch f:ready.values())f.file.delete();
        for(Fetch f:pending.values())f.file.delete();
        pending.clear();ready.clear();next.clear();
        folder.delete();notifyAll();
    }
}
