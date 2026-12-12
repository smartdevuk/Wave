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
    private static void write(File file,int value)throws IOException{
        try(FileOutputStream out=new FileOutputStream(file)){out.write(value);}
    }

    private static void lookAhead()throws Exception{
        File folder=folder();
        ExecutorService clients=Executors.newFixedThreadPool(2);
        CountDownLatch gate=new CountDownLatch(1),started=new CountDownLatch(1);
        List<String> calls=new CopyOnWriteArrayList<>();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,file)->{
            calls.add(id);
            check(!file.getName().contains("secret"),"Credentials in filename");
            write(file,1);
            if(id.equals("secret-A")){started.countDown();pause(gate);}
            write(file,2);
        })){
            List<String> songs=Arrays.asList("secret-A","secret-A","secret-B","secret-C");
            buffer.prefetch(songs);buffer.prefetch(songs);
            pause(started);
            check(buffer.cached("secret-A")==null,"Partial file exposed");
            // A skip promotes the queued second song even while the first is still transferring.
            File second=buffer.get("secret-B",2000);
            check(second.equals(buffer.cached("secret-B")),"Skip stalled by prefetch");
            try{buffer.get("secret-A",20);throw new AssertionError("Timeout ignored");}
            catch(InterruptedIOException expected){}
            Future<File> first=clients.submit(()->buffer.get("secret-A"));
            Future<File> duplicate=clients.submit(()->buffer.get("secret-A"));
            gate.countDown();
            File result=first.get(2,TimeUnit.SECONDS);
            check(result.equals(duplicate.get(2,TimeUnit.SECONDS)),"Duplicate fetch");
            check(Files.readAllBytes(result.toPath())[0]==2,"Incomplete song");
            check(calls.equals(Arrays.asList("secret-A","secret-B")),"Look-ahead depth or deduplication");
        }finally{gate.countDown();clients.shutdownNow();}
        check(!folder.exists(),"Session files left behind");
    }

    private static void recovery()throws Exception{
        File folder=folder();
        AtomicInteger fetches=new AtomicInteger();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,file)->{
            check(!file.exists(),"Previous partial transfer reused");
            int attempt=fetches.incrementAndGet();
            write(file,attempt);
            if(id.equals("blocked"))throw new PlexBuffer.Permanent("Not shared");
            if(attempt==1)throw new IOException("token=never-expose");
        })){
            buffer.prefetch(Collections.singletonList("restart"));
            await(()->buffer.cached("restart")!=null);
            File hit=buffer.get("restart",4500);
            check(Files.readAllBytes(hit.toPath())[0]==2,"Did not resume after reboot");
            check(fetches.get()==2,"Extra requests");
            try{buffer.get("blocked");throw new AssertionError("Access denied ignored");}
            catch(PlexBuffer.Permanent expected){}
            check(fetches.get()==3 && folder.list().length==1,"Permanent error retried or left on disk");
            check(hit.delete(),"Test eviction");
            check(buffer.cached("restart")==null,"Missing file treated as cached");
            check(buffer.get("restart").exists() && fetches.get()==4,"Missing file not recovered");
        }
    }

    private static void limits()throws Exception{
        File folder=folder();
        try(PlexBuffer buffer=new PlexBuffer(folder,(id,file)->{
            try(RandomAccessFile out=new RandomAccessFile(file,"rw")){
                out.setLength(id.startsWith("large")?185L*1024*1024:id.equals("oversized")?201L*1024*1024:5);
            }
        })){
            for(int i=0;i<7;i++)buffer.get("track"+i);
            check(folder.list().length==6 && buffer.cached("track0")==null,"Number of files exceeded");
            buffer.get("large-A");
            buffer.get("large-B");
            check(buffer.cached("large-A")==null && buffer.cached("large-B")!=null,"Byte budget exceeded");
            try{buffer.get("oversized");throw new AssertionError("Accepted oversized file");}
            catch(PlexBuffer.Permanent expected){}
            check(buffer.cached("oversized")==null,"Oversized file persisted");
        }
    }

    private static void shutdown()throws Exception{
        File folder=folder();
        CountDownLatch started=new CountDownLatch(1),gate=new CountDownLatch(1);
        ExecutorService client=Executors.newSingleThreadExecutor();
        PlexBuffer buffer=new PlexBuffer(folder,(id,file)->{
            write(file,1);started.countDown();
            try{pause(gate);}catch(InterruptedIOException stopped){ /* Simulate a slow disconnect. */ }
        });
        try{
            Future<File> pending=client.submit(()->buffer.get("one"));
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
