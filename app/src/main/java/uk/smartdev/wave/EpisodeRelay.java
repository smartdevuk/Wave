package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;

/**
 * Shares a single completed episode with the group coordinator. A fresh URL
 * identifies the file for this session. No playback, capture or URL forwarding.
 * Open on a worker and close when the speaker changes source or the service ends.
 */
public final class EpisodeRelay implements AutoCloseable {
    private static final int MAX_PEERS=4;
    private static final Pattern RANGE=Pattern.compile("(?i)bytes\\s*=\\s*([0-9]*)-([0-9]*)");
    private final ServerSocket server;
    private final InetAddress speaker;
    private final FileInputStream fileHandle;
    private final FileChannel audio;
    private final long length;
    private final String path, url, type;
    private final List<Peer> peers=new ArrayList<>();
    private final AtomicLong sent=new AtomicLong();
    private volatile long activity=System.nanoTime();
    private volatile boolean closed;

    public EpisodeRelay(String localIp,String speakerIp,File file,String originalUrl) throws IOException {
        InetAddress local=address(localIp);
        speaker=address(speakerIp);
        if (!file.isFile()) throw new IOException("Missing episode file.");
        byte[] nonce=new byte[16];
        new SecureRandom().nextBytes(nonce);
        StringBuilder token=new StringBuilder("/");
        for (byte b:nonce) token.append(Integer.toHexString(256+(b&255)),1,3);
        server=new ServerSocket();
        FileInputStream source=null;
        try {
            // Pin this exact file across retries, even if a download is removed
            // and a different file subsequently takes its place on disk.
            fileHandle=source=new FileInputStream(file);
            audio=fileHandle.getChannel();
            length=audio.size();
            if (length<=0) throw new IOException("Empty episode file.");
            Format format=format(originalUrl);
            type=format.mime;
            path=token+"."+format.suffix;
            server.bind(new InetSocketAddress(local,0),MAX_PEERS);
            server.setSoTimeout(5000);
            url="http://"+local.getHostAddress()+":"+server.getLocalPort()+path;
            start("SoYes episode server",this::accept);
        } catch (IOException | RuntimeException e) {
            dispose(server);
            if (source!=null) dispose(source);
            throw e;
        }
    }

    public String url() { return url; }
    // The relay may be serving an already unlinked temporary file. The analyser
    // borrows its descriptor and never changes the relay's positional reads.
    FileDescriptor descriptor() throws IOException {return fileHandle.getFD();}
    public String mime() { return type; }
    public long bytesSent() { return sent.get(); }
    public boolean closed() { return closed; }
    public long idleMillis() {
        long last=activity;
        return (System.nanoTime()-last)/1_000_000L;
    }

    private static InetAddress address(String text) throws IOException {
        if (text==null || !text.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))
            throw new IOException("Expected an IPv4 address.");
        String[] parts=text.split("\\.");
        byte[] address=new byte[4];
        for (int i=0;i<4;i++) {
            int n=Integer.parseInt(parts[i]);
            if (n>255 || (parts[i].length()>1 && parts[i].startsWith("0")))
                throw new IOException("Invalid IPv4 address.");
            address[i]=(byte)n;
        }
        InetAddress result=InetAddress.getByAddress(address);
        if (!result.isSiteLocalAddress() && !result.isLoopbackAddress())
            throw new IOException("Use a private Wi-Fi address.");
        return result;
    }

    private enum Format {
        MP3("mp3","audio/mpeg"), AAC("aac","audio/aac"), MP4("m4a","audio/mp4"),
        OGG("ogg","audio/ogg"), FLAC("flac","audio/flac"), WAV("wav","audio/wav"),
        AIFF("aiff","audio/aiff"), WMA("wma","audio/x-ms-wma");
        final String suffix,mime;
        Format(String suffix,String mime) { this.suffix=suffix; this.mime=mime; }
    }

    // Publishers often use tracking URLs with no suffix. Prefer file signatures.
    private Format format(String original) throws IOException {
        byte[] data=new byte[48];
        int n=audio.read(ByteBuffer.wrap(data),0);
        boolean id3=n>=10 && data[0]=='I' && data[1]=='D' && data[2]=='3';
        if (id3) {
            int size=0;
            for (int i=6;i<=9;i++) size=(size<<7)|(data[i]&127);
            long offset=10L+size+((data[5]&0x10)==0?0:10);
            if (offset<length) n=audio.read(ByteBuffer.wrap(data),offset);
        }
        String head=new String(data,0,Math.max(0,n),StandardCharsets.US_ASCII);
        if (head.startsWith("ftyp",4)) return Format.MP4;
        if (head.startsWith("fLaC")) return Format.FLAC;
        if (head.startsWith("OggS")) return Format.OGG;
        if (head.startsWith("RIFF") && head.startsWith("WAVE",8)) return Format.WAV;
        if (head.startsWith("FORM") && head.startsWith("AIF",8)) return Format.AIFF;
        if (n>=2 && (data[0]&255)==255) {
            if ((data[1]&0xf6)==0xf0) return Format.AAC;
            if ((data[1]&0xe0)==0xe0) return Format.MP3;
        }
        if (!id3 && (head.trim().startsWith("<") || head.startsWith("#EXTM3U")))
            throw new IOException("The download is not an audio file.");
        String link=original==null?"":original.split("[?#]",2)[0].toLowerCase(Locale.ROOT);
        if (link.endsWith(".mp4")) return Format.MP4;
        if (link.endsWith(".oga") || link.endsWith(".opus")) return Format.OGG;
        for (Format f:Format.values()) if (link.endsWith("."+f.suffix)) return f;
        return Format.MP3;
    }

    private void accept() {
        try {
            while (!closed) {
                // A speaker can pause or abandon an old connection while seeking.
                // Closing from the listener also interrupts a stalled socket write.
                Peer[] current;
                synchronized (peers) { current=peers.toArray(new Peer[0]); }
                for (Peer p:current) if (System.nanoTime()-p.progress>120_000_000_000L) dispose(p.socket);
                Socket socket;
                try { socket=server.accept(); }
                catch (SocketTimeoutException idle) { continue; }
                Peer p=new Peer(socket);
                synchronized (peers) {
                    if (closed || !speaker.equals(socket.getInetAddress()) || peers.size()>=MAX_PEERS) {
                        dispose(socket);
                        continue;
                    }
                    peers.add(p);
                }
                start("SoYes episode reader",p);
            }
        } catch (IOException ignored) {
            // Normal shutdown closes the listening socket.
        } finally { close(); }
    }

    private final class Peer implements Runnable {
        final Socket socket;
        volatile long progress=System.nanoTime();
        Peer(Socket socket) { this.socket=socket; }

        @Override public void run() {
            try {
                socket.setSoTimeout(5000);
                socket.setTcpNoDelay(true);
                serve(socket.getInputStream(),socket.getOutputStream());
            } catch (IOException ignored) {
                // Probing, seeking and changing sources can all interrupt a GET.
            } finally {
                synchronized (peers) { peers.remove(this); }
                dispose(socket);
            }
        }

        void serve(InputStream stream,OutputStream out) throws IOException {
            String[] lines=headers(stream).split("\\r?\\n");
            if (lines.length==0) return;
            String[] req=lines[0].split(" ",3);
            if (req.length!=3 || (!path.equals(req[1]) && !url.equals(req[1]))) {
                reply(out,"404 Not Found",0,"");
                return;
            }
            if (!"GET".equals(req[0]) && !"HEAD".equals(req[0])) {
                reply(out,"405 Method Not Allowed",0,"Allow: GET, HEAD\r\n");
                return;
            }
            String range=null;
            for (int i=1;i<lines.length;i++) {
                if (lines[i].regionMatches(true,0,"Range:",0,6)) {
                    range=range==null ? lines[i].substring(6).trim() : "";
                }
            }
            long first=0,last=length-1;
            if (range!=null) {
                Matcher m=RANGE.matcher(range);
                if (m.matches() && !(m.group(1).isEmpty() && m.group(2).isEmpty())) {
                    if (m.group(1).isEmpty()) first=Math.max(0,length-number(m.group(2)));
                    else {
                        first=number(m.group(1));
                        if (!m.group(2).isEmpty()) last=Math.min(last,number(m.group(2)));
                    }
                } else first=length;
                if (first>last) {
                    reply(out,"416 Range Not Satisfiable",0,"Content-Range: bytes */"+length+"\r\n");
                    return;
                }
            }
            activity=progress=System.nanoTime();
            String partial=range==null?"":"Content-Range: bytes "+first+"-"+last+"/"+length+"\r\n";
            reply(out,range==null?"200 OK":"206 Partial Content",last-first+1,
                    "Content-Type: "+type+"\r\n"+partial);
            if ("HEAD".equals(req[0])) return;

            // FileChannel positional reads give each connection a separate cursor.
            ByteBuffer buf=ByteBuffer.allocate(32*1024);
            for (long at=first;!closed && at<=last;) {
                buf.clear();
                buf.limit((int)Math.min(buf.capacity(),last-at+1));
                int n=audio.read(buf,at);
                if (n<=0) break;
                out.write(buf.array(),0,n);
                at+=n;
                sent.addAndGet(n);
                activity=progress=System.nanoTime();
            }
        }

        private String headers(InputStream stream) throws IOException {
            BufferedInputStream in=new BufferedInputStream(stream);
            StringBuilder all=new StringBuilder();
            boolean blank=true;
            while (all.length()<8192 && System.nanoTime()-progress<6_000_000_000L) {
                int b=in.read();
                if (b<0) break;
                if (b=='\n') {
                    if (blank) return all.toString();
                    blank=true;
                } else if (b!='\r') blank=false;
                all.append((char)b);
            }
            throw new IOException("Incomplete or oversized request.");
        }
    }

    private static long number(String digits) {
        // Some players probe up to the maximum unsigned 64-bit offset.
        try { return Long.parseLong(digits); }
        catch (NumberFormatException overflow) { return Long.MAX_VALUE; }
    }
    private static void reply(OutputStream out,String status,long size,String extra) throws IOException {
        String head="HTTP/1.1 "+status+"\r\nConnection: close\r\nCache-Control: no-store\r\n"
                +"Accept-Ranges: bytes\r\nContent-Length: "+size+"\r\n"+extra+"\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
    }
    private static void start(String name,Runnable job) {
        Thread thread=new Thread(job,name);
        thread.setDaemon(true);
        thread.start();
    }
    private static void dispose(Closeable c) {
        try { c.close(); } catch (IOException ignored) {}
    }
    @Override public void close() {
        Peer[] current;
        synchronized (peers) {
            if (closed) return;
            closed=true;
            current=peers.toArray(new Peer[0]);
            peers.clear();
        }
        dispose(server);
        for (Peer p:current) dispose(p.socket);
        dispose(fileHandle);
    }
}
