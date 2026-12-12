package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Real loopback HTTP, no Plex account, phone or Sonos household needed. */
public final class PlexRelayTest {
    private static final String PHONE="127.0.0.1",OTHER="127.0.0.2";
    private static final String TRACK="private-song-123",SECOND="private-song-456";
    private static final byte[] DATA=new byte[1024*1024+9];

    private static void require(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private static Socket connect(URI url)throws IOException{
        Socket socket=new Socket();
        socket.connect(new InetSocketAddress(url.getHost(),url.getPort()),3000);
        socket.setSoTimeout(4000);
        return socket;
    }
    private static void stopped(Socket socket)throws IOException{
        try{require(socket.getInputStream().read()==-1,"Expected a closed socket");}
        catch(SocketException reset){ /* reset and EOF both mean the speaker was disconnected */ }
    }
    private static void send(Socket socket,String method,String path,String range)throws IOException{
        String request=method+" "+path+" HTTP/1.1\r\nHost: "+PHONE+"\r\n"+
                (range==null?"":"rAnGe: "+range+"\r\n")+"\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    }
    private static String headers(DataInputStream in,int code,int start,int end)throws IOException{
        StringBuilder buffer=new StringBuilder();
        while(buffer.indexOf("\r\n\r\n")==-1){
            require(buffer.length()<8192,"Oversized header");
            buffer.append((char)in.readUnsignedByte());
        }
        String h=buffer.toString();
        require(h.startsWith("HTTP/1.1 "+code+" "),h);
        require(!h.contains("private") && !h.contains("secret"),"Private material in response");
        int size=end-start+1;
        require(h.contains("Content-Length: "+size+"\r\n"),h);
        if(code==206)require(h.contains("Content-Range: bytes "+start+"-"+end+"/"+DATA.length+"\r\n"),h);
        if(code==416)require(h.contains("Content-Range: bytes */"+DATA.length+"\r\n"),h);
        if(code==503)require(h.contains("Retry-After:"),h);
        if(code==200 || code==206)require(h.contains("Accept-Ranges: bytes\r\n"),h);
        return h;
    }
    private static void audio(DataInputStream in,int start,int end)throws IOException{
        byte[] body=new byte[end-start+1];
        in.readFully(body);
        require(Arrays.equals(Arrays.copyOfRange(DATA,start,end+1),body),"Unexpected audio");
    }
    private static String response(Socket socket,int code,int start,int end,boolean head)throws IOException{
        DataInputStream in=new DataInputStream(socket.getInputStream());
        String h=headers(in,code,start,end);
        if(!head)audio(in,start,end);
        require(in.read()==-1,"Unexpected trailing data");
        return h;
    }
    private static String get(URI url,String range,int code,int start,int end)throws IOException{
        try(Socket socket=connect(url)){
            send(socket,"GET",url.getPath(),range);
            return response(socket,code,start,end,false);
        }
    }
    private static void reject(URI url,String path,String method,int code)throws IOException{
        try(Socket socket=connect(url)){
            send(socket,method,path,null);
            response(socket,code,0,-1,false);
        }
    }
    private static void test(File file)throws Exception{
        AtomicBoolean available=new AtomicBoolean(false);
        AtomicInteger reads=new AtomicInteger();
        CountDownLatch waiting=new CountDownLatch(1),cancelled=new CountDownLatch(1);
        PlexRelay.Opener opener=id->{
            reads.incrementAndGet();
            if(id.equals("slow")){
                waiting.countDown();
                try{Thread.sleep(15000);}
                catch(InterruptedException interrupted){cancelled.countDown();throw new InterruptedIOException();}
            }
            if(id.equals("missing"))return null;
            if(id.equals(TRACK) && !available.get())throw new IOException("secret");
            RandomAccessFile source=new RandomAccessFile(file,"r");
            return new PlexRelay.Reader(){
                public long length()throws IOException{return source.length();}
                public int read(long position,byte[] data,int count)throws IOException{
                    source.seek(position);return source.read(data,0,count);
                }
                public void close()throws IOException{source.close();}
            };
        };
        for(String ip:new String[]{"localhost","0.0.0.0","127.0.0.256","1.1.1.1","192.168.01.2","::1"}){
            try(PlexRelay ignored=PlexRelay.streaming(ip,opener)){throw new AssertionError("Unsafe bind");}
            catch(IOException expected){}
        }
        URI url;
        try(PlexRelay relay=PlexRelay.streaming(PHONE,opener)){
            try{relay.add(TRACK,"mp3","example.invalid");throw new AssertionError("Public peer");}
            catch(IOException expected){}
            try{relay.add(TRACK,"mp3?tag=xyz",PHONE);throw new AssertionError("Untrusted suffix");}
            catch(IOException expected){}
            url=URI.create(relay.add(TRACK,"FlAc",OTHER));
            require(url.getHost().equals(PHONE) && url.getPath().matches("/[a-f0-9]{48}\\.flac")
                    && url.getQuery()==null,"Opaque audio URL");
            try(Socket denied=connect(url)){stopped(denied);}
            String link=relay.add(SECOND,"mp3",PHONE);
            require(!link.equals(url.toString()) && relay.identify(link).equals(SECOND),"Track identity");
            // This phone may read the second track only, even given the first URL.
            reject(url,url.getPath(),"GET",404);
            String same=relay.add(TRACK,"flac",PHONE);
            require(url.toString().equals(same) && relay.identify(same).equals(TRACK),"Stable URL");
            for(String path:new String[]{"/","/../"+url.getPath(),url.getPath()+"?q=1",url.getPath()+"#tag",
                    url.getPath()+"/../private",url.getPath().replace(".flac",".wav"),"http://elsewhere.invalid"+url.getPath()}){
                require(relay.identify(path).isEmpty(),"Unexpected identity");
                reject(url,path,"GET",404);
            }
            reject(url,url.getPath(),"POST",405);
            require(reads.get()==0,"Invalid requests reached the track opener");
            get(url,null,503,0,-1);
            get(URI.create(relay.add("missing","wav",PHONE)),null,503,0,-1);
            available.set(true);
            try(Socket probe=connect(url)){
                send(probe,"HEAD",same,null);
                require(response(probe,200,0,DATA.length-1,true).contains("Content-Type: audio/flac"),"Wrong MIME");
            }
            get(url,null,200,0,DATA.length-1);
            get(url,"bytes=0-0",206,0,0);
            get(url,"bytes=555-",206,555,DATA.length-1);
            get(url,"bytes=-10",206,DATA.length-10,DATA.length-1);
            get(url,"bytes=2000-18446744073709551615",206,2000,DATA.length-1);
            for(String range:new String[]{"bytes=-","bytes=-0","bytes=4-3","bytes="+DATA.length+"-",
                    "bytes=0-1,5-6","bytes=0-10\r\nRange: bytes=4-5"})get(url,range,416,0,-1);
            try(Socket first=connect(url);Socket second=connect(url)){
                send(first,"GET",url.getPath(),null);
                send(second,"GET",URI.create(link).getPath(),"bytes=1500-65535");
                require(response(second,206,1500,65535,false).contains("Content-Type: audio/mpeg"),"MP3");
                response(first,200,0,DATA.length-1,false);
            }
            String[][] formats={{"m4a","mp4"},{"aac","aac"},{"wav","wav"},{"aiff","aiff"},{"wma","x-ms-wma"},
                    {"alac","mp4"},{"oga","ogg"},{"ogg","ogg"},{"opus","ogg"}};
            for(String[] pair:formats){
                URI media=URI.create(relay.add(pair[0],pair[0],PHONE));
                require(get(media,"bytes=1-3",206,1,3).contains("Content-Type: audio/"+pair[1]+"\r\n"),pair[0]);
            }
            URI slow=URI.create(relay.add("slow","wav",PHONE));
            try(Socket loading=connect(slow);Socket stalled=connect(url)){
                send(loading,"GET",slow.getPath(),null);
                require(waiting.await(3,TimeUnit.SECONDS),"Reader did not start");
                relay.close();
                require(cancelled.await(3,TimeUnit.SECONDS),"Blocked opener was not interrupted");
                require(relay.closed() && relay.identify(same).isEmpty(),"Stale capabilities");
                stopped(loading);stopped(stalled);
            }
            try{relay.add(TRACK,"flac",PHONE);throw new AssertionError("Closed relay accepted a track");}
            catch(IOException expected){}
        }
        try(Socket ignored=connect(url)){throw new AssertionError("Open after stop");}
        catch(ConnectException expected){}
        try(PlexRelay fresh=PlexRelay.streaming(PHONE,opener)){
            URI next=URI.create(fresh.add(TRACK,"flac",PHONE));
            require(!next.getPath().equals(url.getPath()),"Reused token across sessions");
            reject(next,url.getPath(),"GET",404);
        }
    }

    private static final int PREFIX=71137;
    private static final class Growing implements PlexRelay.Opener {
        final CountDownLatch waiting=new CountDownLatch(2),resume=new CountDownLatch(1);
        final CountDownLatch cancelled=new CountDownLatch(1),released=new CountDownLatch(1);
        public PlexRelay.Reader open(String id){
            return new PlexRelay.Reader(){
                public long length()throws IOException{
                    if(id.equals("unknown"))throw new IOException("secret length");
                    return DATA.length;
                }
                public int read(long position,byte[] data,int count)throws IOException{
                    if(position>=PREFIX){
                        if(id.equals("broken"))throw new IOException("secret read failure");
                        waiting.countDown();
                        try{if(!resume.await(10,TimeUnit.SECONDS))throw new IOException("Timed out");}
                        catch(InterruptedException stopped){cancelled.countDown();throw new InterruptedIOException();}
                    }
                    int available=position<PREFIX?PREFIX:DATA.length;
                    int n=Math.min(Math.min(count,3581),available-(int)position);
                    System.arraycopy(DATA,(int)position,data,0,n);
                    return n;
                }
                public void close(){if(id.equals(SECOND))released.countDown();}
            };
        }
    }
    private static void progressive()throws Exception{
        Growing growing=new Growing();
        try(PlexRelay relay=PlexRelay.streaming(PHONE,growing)){
            URI url=URI.create(relay.add(TRACK,"mp3",PHONE));
            try(Socket full=connect(url);Socket seek=connect(url)){
                send(full,"GET",url.getPath(),null);
                DataInputStream song=new DataInputStream(full.getInputStream());
                headers(song,200,0,DATA.length-1);
                audio(song,0,PREFIX-1); // The remainder cannot arrive until resume.
                send(seek,"GET",url.getPath(),"bytes=-123");
                DataInputStream tail=new DataInputStream(seek.getInputStream());
                headers(tail,206,DATA.length-123,DATA.length-1);
                require(growing.waiting.await(3,TimeUnit.SECONDS),"Parallel reads did not reach the download gap");
                // A stalled body must not block metadata or ranges already on disk.
                try(Socket probe=connect(url)){
                    send(probe,"HEAD",url.getPath(),null);
                    response(probe,200,0,DATA.length-1,true);
                }
                get(url,"bytes=127-9001",206,127,9001);
                get(url,"bytes="+DATA.length+"-",416,0,-1);
                growing.resume.countDown();
                audio(tail,DATA.length-123,DATA.length-1);
                audio(song,PREFIX,DATA.length-1);
                require(tail.read()==-1 && song.read()==-1,"Excess audio after resume");
            }
            get(URI.create(relay.add("unknown","mp3",PHONE)),null,503,0,-1);
            URI broken=URI.create(relay.add("broken","mp3",PHONE));
            try(Socket socket=connect(broken)){
                send(socket,"GET",broken.getPath(),null);
                DataInputStream song=new DataInputStream(socket.getInputStream());
                headers(song,200,0,DATA.length-1);
                audio(song,0,PREFIX-1);
                require(song.read()==-1,"Failure inserted text into the audio");
            }
        }finally{growing.resume.countDown();}
    }
    private static void stopMidSong()throws Exception{
        Growing growing=new Growing();
        growing.waiting.countDown();
        try(PlexRelay relay=PlexRelay.streaming(PHONE,growing)){
            URI url=URI.create(relay.add(SECOND,"mp3",PHONE));
            try(Socket socket=connect(url)){
                send(socket,"GET",url.getPath(),"bytes="+(PREFIX-20)+"-");
                DataInputStream song=new DataInputStream(socket.getInputStream());
                headers(song,206,PREFIX-20,DATA.length-1);
                audio(song,PREFIX-20,PREFIX-1);
                require(growing.waiting.await(3,TimeUnit.SECONDS),"Reader did not reach the download gap");
                relay.close();
                stopped(socket);
                require(growing.cancelled.await(3,TimeUnit.SECONDS),"Reader was not interrupted");
                require(growing.released.await(3,TimeUnit.SECONDS),"Reader was not released");
            }
        }finally{growing.resume.countDown();}
    }
    public static void main(String[] args)throws Exception{
        File file=File.createTempFile("wave-plex-test-",".audio");
        try{
            new Random(520).nextBytes(DATA);
            Files.write(file.toPath(),DATA);
            test(file);
            progressive();
            stopMidSong();
            System.out.println("Plex relay passed peer and track isolation, early playback, stalled reads, HEAD, ranges, retries, concurrency, MIME and shutdown.");
        }finally{Files.deleteIfExists(file.toPath());}
    }
}
