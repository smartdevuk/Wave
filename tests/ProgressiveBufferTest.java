package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Real files and a real loopback speaker. No account, server or music required. */
public class ProgressiveBufferTest {
    static File folder()throws IOException{return Files.createTempDirectory("wave-progressive-").toFile();}
    static void check(boolean test,String reason){if(!test)throw new AssertionError(reason);}
    static void waitFor(CountDownLatch latch)throws IOException{
        try{if(!latch.await(6,TimeUnit.SECONDS))throw new IOException("Test timed out");}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
    }
    static void retry(boolean change)throws Exception{
        CountDownLatch gate=new CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        byte[] start=new byte[127001],end=new byte[300004];
        new Random(6).nextBytes(start);new Random(8).nextBytes(end);
        File dir=folder();
        try(PlexBuffer cache=new PlexBuffer(dir,(id,sink)->{
            int attempt=calls.incrementAndGet();
            sink.begin("same-part",start.length+end.length);
            if(attempt==1){
                sink.write(start,start.length);
                waitFor(gate);throw new IOException("Simulated reboot.");
            }
            byte[] replay=start.clone();
            if(change)replay[90123]^=1;
            sink.write(replay,90000);
            byte[] rest=Arrays.copyOfRange(replay,90000,replay.length);
            sink.write(rest,rest.length);
            sink.write(end,end.length);
        });PlexRelay.Reader reader=cache.open("song",180)){
            check(cache.cached("song")==null,"Published incomplete cache");
            byte[] probe=new byte[start.length];
            check(reader.read(0,probe,probe.length)==probe.length && Arrays.equals(probe,start),"Wrong prefix");
            gate.countDown();
            byte[] after=new byte[end.length];
            if(change){
                try{reader.read(start.length,after,after.length);throw new AssertionError("Different versions mixed");}
                catch(IOException expected){}
                check(cache.cached("song")==null,"Mismatched version cached");
            }else{
                int offset=0;
                while(offset<after.length){
                    int n=reader.read(start.length+offset,after,after.length-offset);
                    check(n>0,"Retry cut short");
                    for(int i=0;i<n;i++)check(after[i]==end[offset+i],"Resumed at wrong position");
                    offset+=n;
                }
                check(cache.cached("song")!=null,"Final cache missing");
                check(reader.read(0,probe,probe.length)==start.length && Arrays.equals(probe,start),"Earlier audio changed");
            }
            check(calls.get()==2,"Excess requests after restart");
        }finally{gate.countDown();}
        check(!dir.exists(),"Session folder left behind");
    }

    static void skipAndClose()throws Exception{
        CountDownLatch gate=new CountDownLatch(1),waiting=new CountDownLatch(1);
        AtomicInteger preloads=new AtomicInteger();
        ExecutorService worker=Executors.newSingleThreadExecutor();
        File dir=folder();
        try(PlexBuffer cache=new PlexBuffer(dir,(id,sink)->{
            if(id.equals("later"))preloads.incrementAndGet();
            if(id.equals("first")){
                sink.begin(id,1000000);sink.write(new byte[150000],150000);waitFor(gate);
            }else{
                sink.begin(id,-1);sink.write(new byte[]{1,2},2);
            }
        });PlexRelay.Reader in=cache.open("first",80)){
            cache.prefetch(Arrays.asList("later","other"));
            Future<Integer> seek=worker.submit(()->{
                waiting.countDown();return in.read(800000,new byte[5],5);
            });
            waitFor(waiting);
            cache.prepare("skip",120,2000);
            check(cache.cached("skip")!=null,"Skip blocked");
            check(preloads.get()==0,"Preload overtook first song");
            check(!seek.isDone(),"Seek read unwritten bytes");
            cache.close();
            try{seek.get(2,TimeUnit.SECONDS);throw new AssertionError("Seek survived close");}
            catch(ExecutionException expected){check(expected.getCause() instanceof IOException,"Wrong close error");}
        }finally{gate.countDown();worker.shutdownNow();}
    }

    // Simulated 20 Mbit/s download. Measure relay readiness only, without
    // including DNS, Plex sign-in, metadata, Sonos commands or speaker buffering.
    static void paced()throws Exception{
        int size=9600000;
        long started=System.nanoTime();
        long[] transfer=new long[2];
        File dir=folder();
        try(PlexBuffer cache=new PlexBuffer(dir,(id,sink)->{
            byte[] block=new byte[25000];
            transfer[0]=System.nanoTime();
            sink.begin(id,size);
            for(int sent=0;sent<size;sent+=block.length){
                long target=transfer[0]+(long)(sent+block.length)*400;
                long wait;
                while((wait=target-System.nanoTime())>0)LockSupport.parkNanos(wait);
                sink.write(block,block.length);
            }
            transfer[1]=System.nanoTime();
        });PlexRelay relay=PlexRelay.streaming("127.0.0.1",id->cache.open(id,240))){
            cache.prepare("song",240);
            String url=relay.add("song","mp3","127.0.0.1");
            HttpURLConnection speaker=(HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
            speaker.setConnectTimeout(3000);speaker.setReadTimeout(6000);
            try(DataInputStream in=new DataInputStream(speaker.getInputStream())){
                check(speaker.getContentLengthLong()==size,"Incomplete announced length");
                check(in.read()==0,"No audio");
                long first=System.nanoTime();
                check(cache.cached("song")==null,"Full download required before first byte");
                byte[] block=new byte[65536];
                int total=1,n;
                while((n=in.read(block))!=-1)total+=n;
                check(total==size,"Playback stopped early");
                System.out.printf(Locale.UK,"Loopback, 20 Mbit/s, 9.6 MB: first byte %.0f ms, complete upstream %.0f ms.%n",
                    (first-started)/1e6,(transfer[1]-transfer[0])/1e6);
            }finally{speaker.disconnect();}
        }
    }
    public static void main(String[] args)throws Exception{
        retry(false);retry(true);skipAndClose();paced();
        System.out.println("Progressive Plex passed recovery, content changes, skip, shutdown and early delivery.");
    }
}
