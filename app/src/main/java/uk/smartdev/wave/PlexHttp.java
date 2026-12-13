package uk.smartdev.wave;

import org.w3c.dom.Element;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;

/** Read-only Plex Media Server requests. No cloud API, redirects, proxy or token-bearing URLs. */
final class PlexHttp {
    private static final Pattern SERVER=Pattern.compile("(?i)(?:(https?)://)?([a-z0-9.-]+)(?::([1-9][0-9]{0,4}))?/?");
    private static final Pattern DIRECT=Pattern.compile("([0-9-]{7,15})\\.[a-z0-9]{1,63}\\.plex\\.direct");
    private static final Pattern RELAY=Pattern.compile(
            "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.){1,3}(?:plex\\.direct|relay\\.plex\\.tv)");
    private static final Pattern AUDIO=Pattern.compile("/library/parts/[0-9]{1,19}/(?:[0-9]{1,19}/)?file\\."+
            "(?i:mp3|flac|alac|mp4|m4a|aac|wav|aiff|aif|wma|ogg|oga|opus)");
    private static final Pattern XML=Pattern.compile("/(?:identity|library/sections(?:/[0-9]+(?:/[a-zA-Z]+)?)?|"+
            "library/metadata/[0-9]+(?:/children|/allLeaves)?|playlists(?:/[0-9]+(?:/items)?)?)");
    private static final Pattern THUMB=Pattern.compile("/(?:library/metadata|playlists)/[0-9]+/(?:thumb|composite)(?:/[0-9]+)?");
    private static final String START="X-Plex-Container-Start", SIZE="X-Plex-Container-Size";
    private static final int MAX_XML=8*1024*1024, MAX_IMAGE=6*1024*1024, MAX_AUDIO=200*1024*1024;
    private final String base,token,clientId,peer;
    private final boolean remote;
    private final SSLSocketFactory tls;

    static final class Unavailable extends IOException {
        Unavailable(String message){super(message);}
    }
    static final class AuthException extends IOException {
        AuthException(){super("Plex denied access. Check the server and sign in again.");}
    }

    static String normalise(String input)throws IOException{
        String value=input==null?"":input.trim();
        Matcher address=SERVER.matcher(value);
        if(value.length()<=150 && address.matches()){
            boolean secure="https".equalsIgnoreCase(address.group(1));
            String host=address.group(2).toLowerCase(Locale.ROOT);
            int port=address.group(3)==null?32400:Integer.parseInt(address.group(3));
            String ip=secure?directIp(host):null;
            if(port<=65535 && Sonos.privateIp(ip==null?host:ip))
                return (secure?"https://":"http://")+host+":"+port;
        }
        throw new IOException("Enter a private IPv4 address and optional port, such as 192.168.1.20:32400.");
    }
    private static String directIp(String host){
        Matcher direct=DIRECT.matcher(host);
        return direct.matches()?direct.group(1).replace('-','.'):null;
    }

    // Only call this on connections advertised for a server by the Plex account API.
    // Never interpret an untrusted URL or a remote address as a manual LAN server.
    static String remoteBase(String input)throws IOException{
        String value=input==null?"":input;
        Matcher address=SERVER.matcher(value);
        if(value.length()<=255 && address.matches() && "https".equalsIgnoreCase(address.group(1))){
            String host=address.group(2).toLowerCase(Locale.ROOT);
            int port=address.group(3)==null?443:Integer.parseInt(address.group(3));
            String ip=directIp(host);
            if(port<=65535 && (ip!=null?publicV4(ip):publicV4(host) || RELAY.matcher(host).matches()))
                return "https://"+host+":"+port;
        }
        throw new IOException("Invalid remote Plex address.");
    }
    private static boolean publicV4(String address){
        String[] parts=address.split("\\.",-1);
        if(parts.length!=4)return false;
        int[] p=new int[4];
        for(int i=0;i<4;i++){
            String v=parts[i];
            if(v.isEmpty() || v.length()>3 || v.length()>1 && v.charAt(0)=='0')return false;
            for(int j=0;j<v.length();j++){
                int digit=v.charAt(j)-'0';
                if(digit<0 || digit>9)return false;
                p[i]=p[i]*10+digit;
            }
            if(p[i]>255)return false;
        }
        int a=p[0],b=p[1],c=p[2];
        return !(a==0 || a==10 || a==127 || a>=224 || a==100 && b>=64 && b<=127 ||
                a==169 && b==254 || a==172 && b>=16 && b<=31 ||
                a==192 && (b==168 || b==0 && (c==0 || c==2) || b==88 && c==99) ||
                a==198 && (b==18 || b==19 || b==51 && c==100) || a==203 && b==0 && c==113);
    }
    private static boolean allowedPeer(String peer,InetAddress address){
        if(address==null)return false;
        if(peer!=null)return peer.equals(address.getHostAddress());
        if(address instanceof Inet4Address)return publicV4(address.getHostAddress());
        byte[] b=address.getAddress();
        // IPv6 relay addresses must be global unicast. Exclude documentation and tunnels.
        return b.length==16 && (b[0]&0xe0)==0x20 && !(b[0]==0x20 && (b[1]==2 ||
                b[1]==1 && (b[2]==0 && b[3]==0 || b[2]==0x0d && b[3]==(byte)0xb8)));
    }

    PlexHttp(String base,String token,String clientId)throws IOException{
        this(base,token,clientId,false);
    }
    PlexHttp(String base,String token,String clientId,boolean remote)throws IOException{
        this.remote=remote;
        this.base=remote?remoteBase(base):normalise(base);
        String host=URI.create(this.base).getHost();
        this.peer=directIp(host);
        // Reuse the factory so HTTPS connections can be pooled during a long catalogue scan.
        this.tls=peer!=null || remote && !publicV4(host)?
                new CheckedTls(HttpsURLConnection.getDefaultSSLSocketFactory(),peer):null;
        this.token=token==null?"":token.trim();
        if(!this.token.matches("[A-Za-z0-9._~+/=-]{0,8192}") || clientId==null ||
                !clientId.matches("[A-Za-z0-9._:-]{1,180}"))throw new IOException("Check the Plex sign-in details.");
        this.clientId=clientId;
    }

    /** No token accompanies a probe, even if one was supplied to the constructor. */
    String identity()throws IOException{
        String id=get("/identity").getAttribute("machineIdentifier");
        if(!id.matches("[A-Za-z0-9._-]{1,180}"))throw new Unavailable("Couldn’t identify this Plex server.");
        return id;
    }
    Element get(String path)throws IOException{
        String xml=new String(request(path,false,null),StandardCharsets.UTF_8);
        check();
        try{
            // Parse decoded characters. Reject DTDs, custom entities and unexpected roots.
            Element root=Sonos.parse(xml).getDocumentElement();
            if("MediaContainer".equals(root.getTagName()))return root;
        }catch(IOException | RuntimeException invalid){ /* Do not echo the body or any credentials. */ }
        throw new IOException("Unexpected reply from Plex. Check the server and port.");
    }
    byte[] image(String path)throws IOException{return request(path,true,null);}

    static boolean audioPath(String path){
        return path!=null && path.length()<100 && AUDIO.matcher(path).matches();
    }
    void stream(String path,PlexAudioSink sink)throws IOException{
        if(!remote || !audioPath(path) || sink==null || token.isEmpty())throw invalid();
        request(path,false,sink);
    }
    // A listener can seek or reconnect at any moment. A partly fetched track
    // must never replace an existing file or appear at the final path.
    void download(String path,File destination)throws IOException{
        if(!remote || !audioPath(path) || destination==null || token.isEmpty())throw invalid();
        check();
        File temp;
        try{temp=File.createTempFile("wave-audio-",".part",destination.getAbsoluteFile().getParentFile());}
        catch(IOException | SecurityException e){throw storage();}
        try{
            try(OutputStream out=openFile(temp)){
                stream(path,new PlexAudioSink(){
                    public void begin(String part,long length){}
                    public void write(byte[] block,int count)throws IOException{
                        try{out.write(block,0,count);}catch(IOException e){throw storage();}
                    }
                });
            }
            check();
            try{
                Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException | SecurityException e){throw storage();}
        }finally{temp.delete();}
    }
    private static ReplyError storage(){return new ReplyError("Couldn’t save audio. Check available phone storage.");}

    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex request cancelled.");
    }
    private static IOException invalid(){return new IOException("Invalid Plex library request.");}

    private byte[] request(String path,boolean image,PlexAudioSink audio)throws IOException{
        check();
        if(path==null || path.length()>8192)throw invalid();
        int q=path.indexOf('?');
        String endpoint=q<0?path:path.substring(0,q);
        Pattern allowed=audio!=null?AUDIO:image?THUMB:XML;
        if(!allowed.matcher(endpoint).matches())throw invalid();
        boolean probe=endpoint.equals("/identity");
        String start=null,size=null;
        if(q>=0){
            if(image || probe || audio!=null)throw invalid();
            for(String pair:path.substring(q+1).split("&",-1)){
                int equal=pair.indexOf('=');
                if(equal<=0)throw invalid();
                String key=pair.substring(0,equal),value=pair.substring(equal+1);
                if(!key.matches("[A-Za-z0-9._:-]{1,80}") || key.equalsIgnoreCase("X-Plex-Token") ||
                        !value.matches("[A-Za-z0-9_%+.,:~*!=-]*"))throw invalid();
                if(START.equals(key) || SIZE.equals(key)){
                    if(!value.matches("[0-9]{1,9}"))throw invalid();
                    if(START.equals(key))start=value;else size=value;
                }
            }
        }
        URL url;
        try{url=new URI(base+path).toURL();}
        catch(URISyntaxException | MalformedURLException bad){throw invalid();}
        HttpURLConnection http=null;
        try{
            if(tls!=null){
                // Check every address before trying the connection. The socket
                // factory rechecks the actual peer before sending credentials.
                InetAddress[] answers=InetAddress.getAllByName(url.getHost());
                if(answers.length==0)throw new UnknownHostException();
                for(InetAddress ip:answers)if(!allowedPeer(peer,ip))throw new UnknownHostException();
            }
            check();
            http=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);
            if(tls!=null)((HttpsURLConnection)http).setSSLSocketFactory(tls);
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(remote?5500:3500);http.setReadTimeout(remote?15000:10000);
            http.setRequestMethod("GET");
            http.setRequestProperty("Accept",audio!=null?"*/*":image?"image/*":"application/xml");
            if(audio!=null)http.setRequestProperty("Accept-Encoding","identity");
            http.setRequestProperty("X-Plex-Product","SoYes");
            http.setRequestProperty("X-Plex-Version","3.3.0");
            http.setRequestProperty("X-Plex-Platform","Android");
            http.setRequestProperty("X-Plex-Client-Identifier",clientId);
            if(start!=null)http.setRequestProperty(START,start);
            if(size!=null)http.setRequestProperty(SIZE,size);
            if(!probe && !token.isEmpty())http.setRequestProperty("X-Plex-Token",token);
            return receive(http,audio!=null?MAX_AUDIO:image?MAX_IMAGE:MAX_XML,audio,endpoint);
        }catch(SinkFailure local){throw local.problem;}
        catch(AuthException | ReplyError | Unavailable known){throw known;}
        catch(UnknownHostException unavailable){throw new Unavailable("Couldn’t resolve the secure Plex address. Check your network.");}
        catch(SSLException secure){throw new Unavailable("Couldn’t verify the secure connection to Plex.");}
        catch(InterruptedIOException timeout){
            check();
            if(remote)throw new Unavailable("Plex took too long to respond.");
            throw new InterruptedIOException("Plex took too long to respond.");
        }
        catch(IOException | RuntimeException failure){throw new Unavailable("Couldn’t reach Plex. Check the server and your home network.");}
        finally{if(http!=null)http.disconnect();}
    }

    static final class ReplyError extends IOException {
        ReplyError(String message){super(message);}
    }
    // Keep local writes distinct from network I/O. A full disk must not put
    // the saved server into discovery or interrupt unrelated catalogue reads.
    private static final class SinkFailure extends IOException {
        final IOException problem;
        SinkFailure(IOException problem){this.problem=problem;}
    }
    private static byte[] receive(HttpURLConnection http,int limit,PlexAudioSink audio,String path)throws IOException{
        int code=http.getResponseCode();
        if(code==401 || code==403 || code==498)throw new AuthException();
        // Plex uses 509 when direct playback exceeds the server's available bandwidth.
        if(audio!=null && code==509)throw new ReplyError("Plex has too little bandwidth to play this track.");
        if(code>=500 || code==408 || code==429)throw new Unavailable("Plex is temporarily unavailable.");
        if(code>=300 && code<400)throw new ReplyError("Plex redirected the request. Check the server address.");
        if(code!=200)throw new ReplyError("Plex returned HTTP "+code+".");
        long length=http.getContentLengthLong();
        if(length>limit)throw new ReplyError("Plex response is too large.");
        if(audio!=null){
            if(length==0 || length< -1)throw new Unavailable("Incorrect Plex response length.");
            String type=http.getContentType();
            if(type!=null){
                type=type.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
                if(!type.startsWith("audio/") && !type.equals("application/octet-stream") &&
                        !type.equals("application/ogg") && !type.equals("video/mp4"))
                    throw new ReplyError("Plex didn’t return audio.");
            }
            if(http.getHeaderField("Content-Range")!=null || http.getContentEncoding()!=null &&
                    !"identity".equalsIgnoreCase(http.getContentEncoding()))throw new ReplyError("Unexpected audio response.");
        }
        ByteArrayOutputStream memory=audio==null?new ByteArrayOutputStream(length>0?(int)length:16384):null;
        try(InputStream input=http.getInputStream()){
            check();
            if(audio!=null){
                try{audio.begin(path,length);}
                catch(IOException e){throw new SinkFailure(e);}
            }
            byte[] block=new byte[audio==null?16384:65536];
            int size=0;
            long end=System.nanoTime()+(audio==null?30000000000L:300000000000L);
            while(true){
                check();
                if(System.nanoTime()-end>=0)throw new InterruptedIOException();
                int n=input.read(block);
                if(n<0)break;
                size+=n;
                if(size>limit)throw new ReplyError("Plex response is too large.");
                if(length>=0 && size>length)throw new Unavailable("Incorrect Plex response length.");
                if(audio==null)memory.write(block,0,n);
                else{
                    check();
                    try{audio.write(block,n);}
                    catch(IOException e){throw new SinkFailure(e);}
                }
            }
            check();
            if(size==0 || length>=0 && length!=size)throw new Unavailable("Incomplete reply from Plex.");
            return memory==null?null:memory.toByteArray();
        }
    }
    private static OutputStream openFile(File file)throws IOException{
        try{return new FileOutputStream(file);}
        catch(IOException | SecurityException e){throw storage();}
    }

    // Keep the platform's TLS and hostname checks. Also verify the connected peer in case
    // the name resolves differently between our initial check and the HTTPS connection.
    private static final class CheckedTls extends SSLSocketFactory {
        private final SSLSocketFactory platform;
        private final String expected;
        CheckedTls(SSLSocketFactory platform,String expected){this.platform=platform;this.expected=expected;}
        @Override public String[] getDefaultCipherSuites(){return platform.getDefaultCipherSuites();}
        @Override public String[] getSupportedCipherSuites(){return platform.getSupportedCipherSuites();}
        private Socket checked(Socket socket)throws IOException{
            if(allowedPeer(expected,socket.getInetAddress()))return socket;
            socket.close();throw new SSLException("Unexpected Plex address.");
        }
        @Override public Socket createSocket(Socket socket,String host,int port,boolean close)throws IOException{
            return platform.createSocket(checked(socket),host,port,close);
        }
        @Override public Socket createSocket(String host,int port)throws IOException{return checked(platform.createSocket(host,port));}
        @Override public Socket createSocket(InetAddress ip,int port)throws IOException{return checked(platform.createSocket(ip,port));}
        @Override public Socket createSocket(String host,int port,InetAddress bind,int from)throws IOException{
            return checked(platform.createSocket(host,port,bind,from));
        }
        @Override public Socket createSocket(InetAddress ip,int port,InetAddress bind,int from)throws IOException{
            return checked(platform.createSocket(ip,port,bind,from));
        }
    }
}
