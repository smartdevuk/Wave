package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LAN endpoint for buffered music. Only a registered Sonos peer with the
 * exact random track URL can request that track. The opener owns the cache.
 * Never pass a request path, remote URL or HTTP headers to the opener.
 */
final class PlexRelay implements AutoCloseable {
    interface Opener {Reader open(String trackId) throws IOException;}
    interface Reader extends Closeable {
        // Stable full track length, even while the first bytes are playing.
        long length() throws IOException;
        // Block at a download gap until bytes arrive or the read fails. Each
        // request owns its handle, including concurrent range reads and seeks.
        int read(long position,byte[] dest,int count) throws IOException;
    }

    private static final int MAX_PEERS=6;
    private static final Pattern RANGE=Pattern.compile("(?i)bytes\\s*=\\s*([0-9]*)-([0-9]*)");
    private final ServerSocket server=new ServerSocket();
    private final SecureRandom random=new SecureRandom();
    private final String origin;
    private final Opener opener;
    private final Map<String,Track> tracks=new HashMap<>(),paths=new HashMap<>();
    private final Set<InetAddress> speakers=new HashSet<>();
    private final Set<Peer> peers=new HashSet<>();
    private volatile boolean closed;
    private volatile long activity=System.nanoTime();

    private static final class Track {
        final String id,path,mime;
        final Set<InetAddress> allowed=new HashSet<>();
        Track(String id,String path,String mime){this.id=id;this.path=path;this.mime=mime;}
    }

    static PlexRelay streaming(String phoneIp,Opener opener) throws IOException {
        return new PlexRelay(phoneIp,opener);
    }

    private PlexRelay(String phoneIp,Opener opener) throws IOException {
        this.opener=Objects.requireNonNull(opener);
        try {
            InetAddress local=address(phoneIp);
            server.bind(new InetSocketAddress(local,0),MAX_PEERS);
            server.setSoTimeout(5000);
            origin="http://"+local.getHostAddress()+":"+server.getLocalPort();
            daemon("SoYes music server",this::accept).start();
        } catch(IOException | RuntimeException failure) {
            dispose(server);
            throw failure;
        }
    }

    private static InetAddress address(String ip) throws IOException {
        if(ip!=null && ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")){
            String[] parts=ip.split("\\.");
            byte[] bytes=new byte[4];
            for(int i=0;i<4;i++)bytes[i]=(byte)Integer.parseInt(parts[i]);
            InetAddress a=InetAddress.getByAddress(bytes);
            if(ip.equals(a.getHostAddress()) && (a.isSiteLocalAddress() || a.isLoopbackAddress()))return a;
        }
        throw new IOException("Use a private IPv4 address.");
    }

    static String mime(String ext) throws IOException {
        switch(ext){
            case "mp3": return "audio/mpeg";
            case "flac": return "audio/flac";
            case "m4a": case "alac": case "mp4": return "audio/mp4";
            case "aac": return "audio/aac";
            case "wav": return "audio/wav";
            case "aiff": case "aif": return "audio/aiff";
            case "ogg": case "oga": case "opus": return "audio/ogg";
            case "wma": return "audio/x-ms-wma";
            default: throw new IOException("Unsupported Plex audio format.");
        }
    }

    synchronized String add(String trackId,String extension,String speakerIp) throws IOException {
        if(closed)throw new IOException("Music relay stopped.");
        if(trackId==null || trackId.isEmpty() || extension==null)throw new IOException("Missing track.");
        InetAddress speaker=address(speakerIp);
        String ext=extension.toLowerCase(Locale.ROOT),type=mime(ext);
        Track track=tracks.get(trackId);
        if(track==null){
            byte[] nonce=new byte[24];
            random.nextBytes(nonce);
            StringBuilder path=new StringBuilder("/");
            for(byte b:nonce)path.append(Integer.toHexString(256+(b&255)),1,3);
            track=new Track(trackId,path.append('.').append(ext).toString(),type);
            tracks.put(trackId,track);
            paths.put(track.path,track);
        }else if(!track.path.endsWith("."+ext)){
            throw new IOException("The audio format changed. Choose the track again.");
        }
        speakers.add(speaker);
        track.allowed.add(speaker);
        activity=System.nanoTime();
        return origin+track.path;
    }

    synchronized String identify(String url){
        Track track=url!=null && url.startsWith(origin+"/")?paths.get(url.substring(origin.length())):null;
        return track==null?"":track.id;
    }

    boolean closed(){return closed;}
    long idleMillis(){return (System.nanoTime()-activity)/1_000_000L;}

    private static Thread daemon(String name,Runnable job){
        Thread t=new Thread(job,name);
        t.setDaemon(true);
        return t;
    }

    private void accept(){
        try{
            while(!closed){
                // A speaker can abandon a GET while seeking. Socket read timeouts
                // alone do not interrupt blocked writes on that old connection.
                synchronized(this){
                    for(Peer p:peers)if(System.nanoTime()-p.progress>120_000_000_000L)p.stop();
                }
                Socket socket;
                try{socket=server.accept();}
                catch(SocketTimeoutException idle){continue;}
                synchronized(this){
                    if(closed || !speakers.contains(socket.getInetAddress()) || peers.size()>=MAX_PEERS){
                        dispose(socket);
                        continue;
                    }
                    Peer p=new Peer(socket);
                    peers.add(p);
                    p.thread.start();
                }
            }
        }catch(IOException ended){
            // Closing the listener interrupts accept.
        }finally{close();}
    }

    private final class Peer implements Runnable {
        final Socket socket;
        final Thread thread=daemon("SoYes music reader",this);
        volatile long progress=System.nanoTime();
        Peer(Socket socket){this.socket=socket;}
        void stop(){dispose(socket);thread.interrupt();}

        @Override public void run(){
            try{
                socket.setSoTimeout(5000);
                socket.setTcpNoDelay(true);
                serve(socket.getInputStream(),socket.getOutputStream());
            }catch(IOException disconnected){
                // The speaker can seek or change tracks during any request.
            }finally{
                dispose(socket);
                synchronized(PlexRelay.this){peers.remove(this);}
            }
        }

        private String[] headers(InputStream stream) throws IOException {
            BufferedInputStream in=new BufferedInputStream(stream);
            StringBuilder data=new StringBuilder();
            boolean blank=true;
            while(data.length()<8192 && System.nanoTime()-progress<6_000_000_000L){
                int b=in.read();
                if(b<0)break;
                if(b=='\n'){
                    if(blank)return data.toString().split("\\r?\\n");
                    blank=true;
                }else if(b!='\r')blank=false;
                data.append((char)b);
            }
            throw new IOException("Incomplete or oversized request.");
        }

        private void serve(InputStream in,OutputStream out) throws IOException {
            String[] headers=headers(in);
            String[] request=headers[0].split(" ",3);
            if(request.length!=3 || !("HTTP/1.0".equals(request[2]) || "HTTP/1.1".equals(request[2]))){
                reply(out,"400 Bad Request",0,"");return;
            }
            String path=request[1];
            if(path.startsWith(origin+"/"))path=path.substring(origin.length());
            Track track;
            synchronized(PlexRelay.this){
                track=paths.get(path);
                if(track!=null && !track.allowed.contains(socket.getInetAddress()))track=null;
            }
            if(track==null){reply(out,"404 Not Found",0,"");return;}
            boolean head="HEAD".equals(request[0]);
            if(!head && !"GET".equals(request[0])){
                reply(out,"405 Method Not Allowed",0,"Allow: GET, HEAD\r\n");return;
            }
            String range=null;
            for(int i=1;i<headers.length;i++)if(headers[i].regionMatches(true,0,"Range:",0,6))
                range=range==null?headers[i].substring(6).trim():"";

            activity=progress=System.nanoTime();
            Reader audio=null;
            long size;
            try{
                audio=opener.open(track.id);
                if(audio==null || (size=audio.length())<=0)throw new IOException("Music unavailable.");
            }catch(IOException | RuntimeException unavailable){
                if(audio!=null)dispose(audio);
                reply(out,"503 Service Unavailable",0,"Retry-After: 3\r\n");return;
            }
            try(Reader source=audio){
                long first=0,last=size-1;
                String extra="Content-Type: "+track.mime+"\r\n";
                if(range!=null){
                    Matcher m=RANGE.matcher(range);
                    if(!m.matches() || (m.group(1).isEmpty() && m.group(2).isEmpty()))first=size;
                    else if(m.group(1).isEmpty())first=Math.max(0,size-number(m.group(2)));
                    else{
                        first=number(m.group(1));
                        if(!m.group(2).isEmpty())last=Math.min(last,number(m.group(2)));
                    }
                    if(first>last){
                        reply(out,"416 Range Not Satisfiable",0,"Content-Range: bytes */"+size+"\r\n");return;
                    }
                    extra+="Content-Range: bytes "+first+"-"+last+"/"+size+"\r\n";
                }
                long left=last-first+1;
                reply(out,range==null?"200 OK":"206 Partial Content",left,extra);
                activity=progress=System.nanoTime();
                if(head)return;
                long position=first;
                byte[] buffer=new byte[32*1024];
                while(!closed && left>0){
                    int count=(int)Math.min(left,buffer.length);
                    int n=source.read(position,buffer,count);
                    // Once headers are sent, truncate on failure so the speaker
                    // can retry. Never send an error page inside the audio.
                    if(n<=0 || n>count)throw new EOFException();
                    out.write(buffer,0,n);
                    position+=n;left-=n;
                    activity=progress=System.nanoTime();
                }
            }
        }
    }

    private static long number(String s){
        try{return Long.parseLong(s);}
        catch(NumberFormatException tooLarge){return Long.MAX_VALUE;}
    }
    private static void reply(OutputStream out,String status,long size,String extra) throws IOException {
        String head="HTTP/1.1 "+status+"\r\nConnection: close\r\nCache-Control: no-store\r\n"
                +"Accept-Ranges: bytes\r\nContent-Length: "+size+"\r\n"+extra+"\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
    }
    private static void dispose(Closeable c){
        try{c.close();}catch(IOException ignored){}
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        dispose(server);
        for(Peer p:peers)p.stop();
        paths.clear();tracks.clear();speakers.clear();
    }
}
