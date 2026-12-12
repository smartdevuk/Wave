package uk.smartdev.wave;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** One listening session. Only the relay can see a growing file. */
final class PlexBuffer implements Closeable {
    interface Source {
        void stream(String stableId,PlexAudioSink sink)throws IOException;
    }
    static final class Permanent extends IOException {
        Permanent(String message){super(message);}
    }

    private static final long WAIT_MS=60000, WINDOW=110000;
    private final long budget,fileLimit;
    private final File folder;
    private final Source source;
    private final Map<String,Fetch> pending=new HashMap<>();
    private final LinkedHashMap<String,Fetch> ready=new LinkedHashMap<>(8,.75f,true);
    private final Set<String> next=new LinkedHashSet<>();
    private String current="",windowOwner="";
    private boolean closed;

    // A skip can start while the preceding track is still downloading.
    private final ScheduledThreadPoolExecutor foreground=worker("SoYes song",2);
    private final ScheduledThreadPoolExecutor background=worker("SoYes next song",1);
    private static ScheduledThreadPoolExecutor worker(String name,int count){
        ScheduledThreadPoolExecutor executor=new ScheduledThreadPoolExecutor(count,r->{
            Thread t=new Thread(r,name);t.setDaemon(true);return t;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
    private static final class Fetch {
        final String id;
        final File file;
        String part;
        long length=-1,available,furthest,deadline;
        int failures;
        boolean requested,running,done,published;
        IOException error;
        ScheduledFuture<?> task;
        Fetch(String id,File folder){
            this.id=id;file=new File(folder,UUID.randomUUID()+".audio");
            deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(WINDOW);
        }
    }

    PlexBuffer(File folder,Source source)throws IOException{
        this(folder,source,350L*1024*1024,200L*1024*1024);
    }
    PlexBuffer(File folder,Source source,long budget,long fileLimit)throws IOException{
        this.folder=folder;this.source=source;this.budget=budget;this.fileLimit=fileLimit;
        if(!folder.isDirectory() && !folder.mkdirs())throw new IOException("Can’t create the music buffer.");
    }

    /** Waveform analysis must never start a download or read incomplete audio. */
    synchronized File cached(String id){
        Fetch hit=ready.get(id);
        if(hit==null)return null;
        if(hit.file.length()==hit.length)return hit.file;
        ready.remove(id);hit.file.delete();
        return null;
    }
    synchronized File awaitCached(String id,long timeoutMs)throws IOException{
        Fetch f=pending.get(id);
        if(f!=null){
            long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while(!closed && !f.done && pending.get(id)==f)pause(until);
        }
        return cached(id);
    }

    private void pause(long deadline)throws InterruptedIOException{
        long remaining=deadline-System.nanoTime();
        if(remaining<=0)throw new InterruptedIOException("Still waiting for Plex.");
        try{TimeUnit.NANOSECONDS.timedWait(this,remaining);}
        catch(InterruptedException stop){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Music request cancelled.");
        }
    }

    // Estimate three seconds at the average bitrate. Keep both the initial
    // audio lead and the wait for high-resolution songs within reasonable bounds.
    private static boolean primed(Fetch f,int seconds){
        if(f.length<=0)return false;
        long target=seconds>0?(3*f.length+seconds-1)/seconds:192*1024;
        target=Math.max(64*1024,Math.min(512*1024,target));
        return f.length>target && f.available>=target;
    }
    void prepare(String id,int seconds)throws IOException{prepare(id,seconds,WAIT_MS);}
    synchronized void prepare(String id,int seconds,long timeoutMs)throws IOException{
        playable(id,seconds,timeoutMs);
    }
    synchronized PlexRelay.Reader open(String id,int seconds)throws IOException{
        return new Cursor(playable(id,seconds,WAIT_MS));
    }
    private Fetch playable(String id,int seconds,long timeoutMs)throws IOException{
        if(closed || id==null || id.isEmpty())throw new IOException("Music unavailable.");
        if(cached(id)!=null){current=id;return ready.get(id);}
        if(timeoutMs<=0)throw new InterruptedIOException("Still waiting for Plex.");
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.min(WAIT_MS,timeoutMs));
        Fetch f=request(id,true);
        while(!closed && !f.done && !primed(f,seconds))pause(end);
        if(f.error!=null)throw f.error;
        if(closed || !f.file.isFile() || f.file.length()<f.available)throw new IOException("Music unavailable.");
        current=id;f.published=true;
        return f;
    }

    // Every HTTP request has a separate file descriptor. A seek beyond the
    // write position waits for those bytes, never a false EOF or zero padding.
    private final class Cursor implements PlexRelay.Reader {
        final Fetch fetch;
        final RandomAccessFile input;
        final long length;
        Cursor(Fetch f)throws IOException{
            fetch=f;length=f.length;input=new RandomAccessFile(f.file,"r");
        }
        @Override public long length(){return length;}
        @Override public int read(long position,byte[] dest,int count)throws IOException{
            if(position<0 || count<=0 || count>dest.length)throw new IOException("Invalid read.");
            if(position>=length)return -1;
            int n;
            synchronized(PlexBuffer.this){
                long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(WAIT_MS);
                while(!closed && !fetch.done && position>=fetch.available)pause(until);
                if(closed || fetch.error!=null)throw new IOException("Playback interrupted.");
                n=(int)Math.min(count,fetch.available-position);
            }
            if(n<=0)throw new EOFException();
            input.seek(position);input.readFully(dest,0,n);
            return n;
        }
        @Override public void close()throws IOException{input.close();}
    }

    /** Replace the look-ahead window, dropping obsolete queued retries on skips. */
    synchronized void prefetch(List<String> ids){
        if(closed)return;
        windowOwner=current;
        next.clear();
        for(String id:ids){
            if(id!=null && !id.isEmpty())next.add(id);
            if(next.size()==2)break;
        }
        Iterator<Fetch> it=pending.values().iterator();
        while(it.hasNext()){
            Fetch f=it.next();
            if(!f.requested && !f.running && !next.contains(f.id)){
                f.task.cancel(false);it.remove();f.file.delete();
            }
        }
        warm();
    }
    private void warm(){
        // Keep the connection available to the song that is playing first.
        if(closed || !windowOwner.equals(current) || pending.containsKey(current))return;
        for(String id:next)if(cached(id)==null)request(id,false);
    }

    private Fetch request(String id,boolean play){
        Fetch f=pending.get(id);
        if(f==null){
            f=new Fetch(id,folder);pending.put(id,f);
        }else{
            if(!play || f.requested)return f;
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

    // A new attempt starts at byte zero. If a speaker has a live view, compare
    // every byte already published before appending, keeping its descriptor valid.
    private final class Transfer implements PlexAudioSink,Closeable {
        final Fetch f;
        RandomAccessFile out;
        long position,prefix;
        byte[] compare;
        Transfer(Fetch f){this.f=f;}
        @Override public void begin(String part,long length)throws IOException{
            if(out!=null || part==null || length==0 || length< -1)throw new Permanent("Invalid Plex audio.");
            if(length>fileLimit)throw new Permanent("This song is too large to buffer.");
            synchronized(PlexBuffer.this){
                if(closed)throw new InterruptedIOException();
                if(f.published){
                    if(!part.equals(f.part) || length>=0 && length!=f.length)throw changed();
                    prefix=f.available;
                }else{
                    f.part=part;f.length=length;f.available=0;
                }
            }
            try{
                out=new RandomAccessFile(f.file,"rw");
                if(prefix==0)out.setLength(0);
                else if(out.length()<prefix)throw changed();
            }catch(Permanent e){throw e;}
            catch(IOException e){throw storage();}
        }
        @Override public void write(byte[] block,int count)throws IOException{
            if(out==null || count<=0 || count>block.length)throw new IOException("Invalid Plex audio.");
            if(position+count>fileLimit)throw new Permanent("This song is too large to buffer.");
            if(f.length>=0 && position+count>f.length)throw changed();
            int check=(int)Math.min(count,Math.max(0,prefix-position));
            try{
                if(check>0){
                    if(compare==null || compare.length<check)compare=new byte[check];
                    out.readFully(compare,0,check);
                    for(int i=0;i<check;i++)if(compare[i]!=block[i])throw changed();
                }
                if(check<count)out.write(block,check,count-check);
            }catch(Permanent e){throw e;}
            catch(IOException e){throw storage();}
            position+=count;
            synchronized(PlexBuffer.this){
                if(closed || !f.requested && !next.contains(f.id))throw new IOException("No longer needed.");
                // Repeatedly receiving the same short prefix is not progress.
                if(position>f.furthest){
                    f.furthest=position;
                    f.deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(f.requested?WAIT_MS:WINDOW);
                }
                // Keep the last byte until upstream has validated the entire body.
                long visible=f.length>0?Math.min(f.length-1,position):0;
                if(visible>f.available){
                    f.available=visible;
                    PlexBuffer.this.notifyAll();
                }
            }
        }
        void verify()throws IOException{
            if(out==null || position==0 || position!=out.length() || f.length>=0 && position!=f.length)
                throw new EOFException();
        }
        @Override public void close()throws IOException{if(out!=null)out.close();}
    }
    private static Permanent storage(){return new Permanent("Can’t buffer this song. Check available phone storage.");}
    private static Permanent changed(){return new Permanent("The audio changed. Choose the song again.");}

    private void fetch(Fetch f,boolean play){
        boolean expired;
        synchronized(this){
            if(closed || pending.get(f.id)!=f || f.requested!=play || f.running)return;
            f.running=true;
            expired=System.nanoTime()-f.deadline>=0;
        }
        IOException failure=null;
        try(Transfer transfer=new Transfer(f)){
            if(expired)throw new IOException();
            source.stream(f.id,transfer);
            transfer.verify();
        }catch(Permanent denied){failure=denied;}
        catch(IOException | RuntimeException offline){failure=new IOException("Couldn’t load this song from Plex.");}
        synchronized(this){
            f.running=false;
            if(closed){f.file.delete();folder.delete();return;}
            if(!f.requested && !next.contains(f.id)){
                pending.remove(f.id);f.file.delete();notifyAll();return;
            }
            if(failure!=null){
                if(!f.published){f.available=0;f.file.delete();}
                long delay=1000L<<Math.min(3,f.failures++);
                if(!(failure instanceof Permanent) && f.deadline-System.nanoTime()>TimeUnit.MILLISECONDS.toNanos(delay)){
                    schedule(f,delay);return;
                }
                f.file.delete();
            }else{
                f.available=f.length=f.file.length();
                ready.put(f.id,f);
            }
            f.error=failure;f.done=true;pending.remove(f.id);
            if(failure==null){
                if(f.requested && !f.published)current=f.id;
                trim();
                if(f.published && f.id.equals(current))warm();
            }
            notifyAll();
        }
    }

    private void trim(){
        long bytes=0;
        for(Fetch item:ready.values())bytes+=item.length;
        Iterator<Fetch> it=ready.values().iterator();
        while((bytes>budget || ready.size()>6) && it.hasNext()){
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
