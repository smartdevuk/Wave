package uk.smartdev.wave;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public class PlexBufferTest {
    private static void check(boolean ok,String what){
        if(!ok)throw new AssertionError(what);
    }
    private static File folder()throws IOException{
        return Files.createTempDirectory("wave-buffer-").toFile();
    }
    private static void await(BooleanSupplier condition)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(10);
        check(condition.getAsBoolean(),"Timed out");
    }
    private static void pause(CountDownLatch gate)throws IOException{
        try{
            if(!gate.await(6,TimeUnit.SECONDS))throw new IOException();
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
    }
    private static void write(PlexAudioSink sink,int value)throws IOException{
        sink.write(new byte[]{(byte)value},1);
    }
    private static File prepare(PlexBuffer buffer,String id)throws IOException{
        buffer.prepare(id,180);
        File file=buffer.cached(id);
        check(file!=null,"Short or unknown-length song returned before completion");
        return file;
    }

    private static void lookAhead()throws Exception{
        File folder=folder();
        ExecutorService clients=Executors.newFixedThreadPool(2);
        CountDownLatch gate=new CountDownLatch(1),started=new CountDownLatch(1);
        List<String> calls=new CopyOnWriteArrayList<>();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,sink)->{
            calls.add(id);
            sink.begin(id,-1);
            write(sink,1);
            if(id.equals("secret-A")){started.countDown();pause(gate);}
            write(sink,2);
        })){
            List<String> songs=Arrays.asList("secret-A","secret-A","secret-B","secret-C");
            buffer.prefetch(songs);buffer.prefetch(songs);
            pause(started);
            check(buffer.cached("secret-A")==null,"Partial file exposed");
            // A skip promotes the queued second song even while the first is still transferring.
            buffer.prepare("secret-B",180,2000);
            check(buffer.cached("secret-B")!=null,"Skip stalled by prefetch");
            for(String name:folder.list())check(!name.contains("secret"),"Credentials in filename");
            try{buffer.prepare("secret-A",180,20);throw new AssertionError("Timeout ignored");}
            catch(InterruptedIOException expected){}
            Future<File> first=clients.submit(()->prepare(buffer,"secret-A"));
            Future<File> duplicate=clients.submit(()->prepare(buffer,"secret-A"));
            gate.countDown();
            File result=first.get(2,TimeUnit.SECONDS);
            check(result.equals(duplicate.get(2,TimeUnit.SECONDS)),"Duplicate fetch");
            check(Arrays.equals(Files.readAllBytes(result.toPath()),new byte[]{1,2}),"Incomplete song");
            check(calls.equals(Arrays.asList("secret-A","secret-B")),"Look-ahead depth or deduplication");
        }finally{gate.countDown();clients.shutdownNow();}
        check(!folder.exists(),"Session files left behind");
    }

    private static void recovery()throws Exception{
        File folder=folder();
        AtomicInteger fetches=new AtomicInteger();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,sink)->{
            int attempt=fetches.incrementAndGet();
            sink.begin(id,-1);
            write(sink,attempt);
            if(id.equals("blocked"))throw new PlexBuffer.Permanent("Not shared");
            if(attempt==1)throw new IOException("token=never-expose");
        })){
            buffer.prefetch(Collections.singletonList("restart"));
            await(()->buffer.cached("restart")!=null);
            buffer.prepare("restart",180,4500);
            File hit=buffer.cached("restart");
            check(Arrays.equals(Files.readAllBytes(hit.toPath()),new byte[]{2}),"Partial transfer reused after reboot");
            check(fetches.get()==2,"Extra requests");
            try{buffer.prepare("blocked",180);throw new AssertionError("Access denied ignored");}
            catch(PlexBuffer.Permanent expected){}
            check(fetches.get()==3 && folder.list().length==1,"Permanent error retried or left on disk");
            check(hit.delete(),"Test eviction");
            check(buffer.cached("restart")==null,"Missing file treated as cached");
            check(prepare(buffer,"restart").exists() && fetches.get()==4,"Missing file not recovered");
        }
    }

    private static void limits()throws Exception{
        File folder=folder();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,sink)->{
            int size=id.startsWith("large")?185:id.startsWith("oversized")?201:5;
            sink.begin(id,id.endsWith("-unknown")?-1:size);
            sink.write(new byte[size],size);
        },350,200)){
            for(int i=0;i<7;i++)prepare(buffer,"track"+i);
            check(folder.list().length==6 && buffer.cached("track0")==null,"Number of files exceeded");
            prepare(buffer,"large-A");
            prepare(buffer,"large-B");
            check(buffer.cached("large-A")==null && buffer.cached("large-B")!=null,"Byte budget exceeded");
            for(String id:Arrays.asList("oversized","oversized-unknown")){
                try{buffer.prepare(id,180);throw new AssertionError("Accepted oversized file");}
                catch(PlexBuffer.Permanent expected){}
                check(buffer.cached(id)==null,"Oversized file persisted");
            }
        }
    }

    private static void shutdown()throws Exception{
        File folder=folder();
        CountDownLatch started=new CountDownLatch(1),gate=new CountDownLatch(1);
        ExecutorService client=Executors.newSingleThreadExecutor();
        PlexBuffer buffer=new PlexBuffer(folder,(id,sink)->{
            sink.begin(id,-1);write(sink,1);started.countDown();
            try{pause(gate);}catch(InterruptedIOException stopped){ /* Simulate a slow disconnect. */ }
        });
        try{
            Future<File> pending=client.submit(()->prepare(buffer,"one"));
            pause(started);
            buffer.close();buffer.close();
            try{pending.get(2,TimeUnit.SECONDS);throw new AssertionError("Closed buffer served music");}
            catch(ExecutionException expected){check(expected.getCause() instanceof IOException,"Wrong error on close");}
            await(()->!folder.exists());
        }finally{gate.countDown();buffer.close();client.shutdownNow();}
    }
    public static void main(String[] args)throws Exception{
        lookAhead();recovery();limits();shutdown();
        System.out.println("Plex buffer passed: look-ahead, concurrent reads, reboot, storage limits and close.");
    }
}
