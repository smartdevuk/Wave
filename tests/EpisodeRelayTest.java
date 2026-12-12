package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/** Loopback HTTP requests exercise the episode server without a speaker or network. */
public final class EpisodeRelayTest {
    private static final String PHONE="127.0.0.1";
    private static final String LINK="https://example.invalid/tracking/show.m4a?auth=secret";
    private static final byte[] audio=new byte[2*1024*1024+7];

    private static void check(boolean yes,String message) {
        if (!yes) throw new AssertionError(message);
    }
    private static Socket connect(URI uri) throws IOException {
        Socket s=new Socket();
        s.setReceiveBufferSize(32*1024);
        s.connect(new InetSocketAddress(uri.getHost(),uri.getPort()),2000);
        s.setSoTimeout(3000);
        return s;
    }
    private static void send(Socket socket,URI uri,String method,String path,String range) throws IOException {
        String request=method+" "+path+" HTTP/1.1\r\nHost: "+uri.getAuthority()+"\r\n"
                +(range==null?"":"rAnGe: "+range+"\r\n")+"\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    }
    private static void checkResponse(Socket socket,int status,int first,int last,boolean head) throws IOException {
        InputStream in=socket.getInputStream();
        StringBuilder h=new StringBuilder();
        while (h.indexOf("\r\n\r\n")==-1) {
            int x=in.read();
            check(x!=-1 && h.length()<8192,"Truncated or oversized header");
            h.append((char)x);
        }
        String headers=h.toString();
        check(headers.startsWith("HTTP/1.1 "+status+" "),headers);
        check(!headers.contains("secret") && !headers.contains("example.invalid"),headers);
        int count=last-first+1;
        check(headers.contains("Content-Length: "+count+"\r\n"),headers);
        if (status==206) check(headers.contains("Content-Range: bytes "+first+"-"+last+"/"+audio.length+"\r\n"),headers);
        if (status==416) check(headers.contains("Content-Range: bytes */"+audio.length+"\r\n"),headers);
        if (status==206 || status==200) {
            check(headers.contains("Content-Type: audio/mpeg\r\n"),headers);
            check(headers.contains("Accept-Ranges: bytes\r\n"),headers);
        }
        if (!head) {
            byte[] body=new byte[count];
            new DataInputStream(in).readFully(body);
            check(Arrays.equals(Arrays.copyOfRange(audio,first,last+1),body),"Wrong episode bytes");
        }
        check(in.read()==-1,"Unexpected extra data");
    }
    private static void get(URI uri,String range,int code,int first,int last) throws IOException {
        try (Socket conn=connect(uri)) {
            send(conn,uri,"GET",uri.getPath(),range);
            checkResponse(conn,code,first,last,false);
        }
    }
    private static void checkFormat(File f,byte[] bytes,String mime,String ext) throws IOException {
        Files.write(f.toPath(),bytes);
        try (EpisodeRelay relay=new EpisodeRelay(PHONE,PHONE,f,LINK)) {
            check(relay.mime().equals(mime) && relay.url().endsWith("."+ext),relay.mime());
        }
    }
    private static void closed(Socket s) throws IOException {
        try { check(s.getInputStream().read()<0,"Socket still open"); }
        catch (SocketException reset) { /* Closed before request. */ }
    }
    public static void main(String[] args) throws Exception {
        File f=File.createTempFile("wave-test",".audio");
        try {
            new Random(17).nextBytes(audio);
            audio[0]=(byte)0xff;
            audio[1]=(byte)0xfb;
            Files.write(f.toPath(),audio);
            for (String bad:new String[]{"0.0.0.0","1.1.1.1","224.0.0.1","127.0.0.256","localhost"}) {
                try {
                    new EpisodeRelay(PHONE,bad,f,LINK).close();
                    throw new AssertionError("Accepted invalid speaker address "+bad);
                } catch (IOException expected) {}
            }
            try {
                new EpisodeRelay("0.0.0.0",PHONE,f,LINK).close();
                throw new AssertionError("Accepted wildcard listener");
            } catch (IOException expected) {}
            String other;
            try (EpisodeRelay relay=new EpisodeRelay(PHONE,"127.0.0.2",f,LINK)) {
                URI uri=URI.create(relay.url());
                other=uri.getPath();
                try (Socket s=connect(uri)) { closed(s); }
            }
            try (EpisodeRelay relay=new EpisodeRelay(PHONE,PHONE,f,LINK)) {
                URI uri=URI.create(relay.url());
                check(uri.getHost().equals(PHONE) && uri.getPath().matches("/[a-f0-9]{32}\\.mp3"),"Endpoint");
                check(!uri.getPath().equals(other) && uri.getQuery()==null,"Expected fresh token");
                try (Socket s=connect(uri)) {
                    send(s,uri,"GET",other,null);
                    checkResponse(s,404,0,-1,false);
                }
                try (Socket s=connect(uri)) {
                    send(s,uri,"POST",uri.getPath(),null);
                    checkResponse(s,405,0,-1,false);
                }
                try (Socket s=connect(uri)) {
                    send(s,uri,"HEAD",relay.url(),null);
                    checkResponse(s,200,0,audio.length-1,true);
                }
                check(relay.bytesSent()==0,"Probe counted as audio");
                get(uri,null,200,0,audio.length-1);
                get(uri,"bytes=0-1",206,0,1);
                get(uri,"bytes=14-163840",206,14,163840);
                get(uri,"bytes=1800000-",206,1800000,audio.length-1);
                get(uri,"bytes=-34952",206,audio.length-34952,audio.length-1);
                get(uri,"bytes=2060000-18446744073709551615",206,2060000,audio.length-1);
                for (String bad:new String[]{"bytes="+audio.length+"-","bytes=10-9","bytes=-0","bytes=-","bytes=1-2,4-5","bytes=0-1\r\nRange: bytes=3-4"})
                    get(uri,bad,416,0,-1);
                check(relay.bytesSent()>audio.length,"Bytes not counted");
                // A new download at the same filesystem path must never change this endpoint.
                Files.delete(f.toPath());
                Files.write(f.toPath(),new byte[]{1,2,3});
                try (Socket first=connect(uri); Socket second=connect(uri)) {
                    send(first,uri,"GET",uri.getPath(),"bytes=0-");
                    send(second,uri,"GET",uri.getPath(),"bytes=1500-40000");
                    checkResponse(second,206,1500,40000,false);
                    checkResponse(first,206,0,audio.length-1,false);
                }
                try (Socket waiting=connect(uri)) {
                    relay.close();
                    check(relay.closed(),"Expected stopped relay");
                    closed(waiting);
                }
                try (Socket unexpected=connect(uri)) {
                    throw new AssertionError("Listener still active after close");
                } catch (ConnectException expected) {}
            }
            checkFormat(f,new byte[]{0,0,0,22,'f','t','y','p','M','4','A',' '},"audio/mp4","m4a");
            checkFormat(f,new byte[]{'I','D','3',4,0,0,0,0,0,1,0,(byte)0xff,(byte)0xf1},"audio/aac","aac");
            checkFormat(f,new byte[]{'f','L','a','C'},"audio/flac","flac");
            checkFormat(f,new byte[]{'R','I','F','F',0,0,0,0,'W','A','V','E'},"audio/wav","wav");
            for (byte[] bad:new byte[][]{new byte[0],"<html>Blocked</html>".getBytes(StandardCharsets.US_ASCII)}) {
                Files.write(f.toPath(),bad);
                try {
                    new EpisodeRelay(PHONE,PHONE,f,LINK).close();
                    throw new AssertionError("Accepted invalid media");
                } catch (IOException expected) {}
            }
            System.out.println("Episode relay passed: peer and token checks, format probes, full and partial reads, seeking, parallel retries, file replacement, shutdown.");
        } finally { Files.deleteIfExists(f.toPath()); }
    }
}
