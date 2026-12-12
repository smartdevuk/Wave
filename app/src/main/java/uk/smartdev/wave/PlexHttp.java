package uk.smartdev.wave;

import org.w3c.dom.Element;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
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
    private static final Pattern XML=Pattern.compile("/(?:identity|library/sections(?:/[0-9]+(?:/[a-zA-Z]+)?)?|"+
            "library/metadata/[0-9]+(?:/children|/allLeaves)?|playlists(?:/[0-9]+(?:/items)?)?)");
    private static final Pattern THUMB=Pattern.compile("/(?:library/metadata|playlists)/[0-9]+/(?:thumb|composite)(?:/[0-9]+)?");
    private static final String START="X-Plex-Container-Start", SIZE="X-Plex-Container-Size";
    private static final int MAX_XML=8*1024*1024, MAX_IMAGE=6*1024*1024;
    private final String base,token,clientId,peer;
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

    PlexHttp(String base,String token,String clientId)throws IOException{
        this.base=normalise(base);
        this.peer=directIp(URI.create(this.base).getHost());
        // Reuse the factory so HTTPS connections can be pooled during a long catalogue scan.
        this.tls=peer==null?null:new LocalTls(HttpsURLConnection.getDefaultSSLSocketFactory(),peer);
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
        String xml=new String(request(path,false),StandardCharsets.UTF_8);
        check();
        try{
            // Parse decoded characters. Reject DTDs, custom entities and unexpected roots.
            Element root=Sonos.parse(xml).getDocumentElement();
            if("MediaContainer".equals(root.getTagName()))return root;
        }catch(IOException | RuntimeException invalid){ /* Do not echo the body or any credentials. */ }
        throw new IOException("Unexpected reply from Plex. Check the server and port.");
    }
    byte[] image(String path)throws IOException{return request(path,true);}

    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex request cancelled.");
    }
    private static IOException invalid(){return new IOException("Invalid Plex library request.");}

    private byte[] request(String path,boolean image)throws IOException{
        check();
        if(path==null || path.length()>8192)throw invalid();
        int q=path.indexOf('?');
        String endpoint=q<0?path:path.substring(0,q);
        if(!(image?THUMB:XML).matcher(endpoint).matches())throw invalid();
        boolean probe=endpoint.equals("/identity");
        String start=null,size=null;
        if(q>=0){
            if(image || probe)throw invalid();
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
            if(peer!=null){
                // DNS rebinding protection on some routers blocks local Plex domains.
                InetAddress[] answers=InetAddress.getAllByName(url.getHost());
                if(answers.length==0)throw new UnknownHostException();
                for(InetAddress ip:answers)if(!peer.equals(ip.getHostAddress()))throw new UnknownHostException();
            }
            check();
            http=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);
            if(tls!=null)((HttpsURLConnection)http).setSSLSocketFactory(tls);
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(3500);http.setReadTimeout(10000);
            http.setRequestMethod("GET");
            http.setRequestProperty("Accept",image?"image/*":"application/xml");
            http.setRequestProperty("X-Plex-Product","Wave");
            http.setRequestProperty("X-Plex-Version","2.8.0");
            http.setRequestProperty("X-Plex-Platform","Android");
            http.setRequestProperty("X-Plex-Client-Identifier",clientId);
            if(start!=null)http.setRequestProperty(START,start);
            if(size!=null)http.setRequestProperty(SIZE,size);
            if(!probe && !token.isEmpty())http.setRequestProperty("X-Plex-Token",token);
            return receive(http,image?MAX_IMAGE:MAX_XML);
        }catch(AuthException | ReplyError known){throw known;}
        catch(UnknownHostException unavailable){throw new Unavailable("Couldn’t resolve the secure local Plex address. Check your home network.");}
        catch(SSLException secure){throw new Unavailable("Couldn’t verify the secure connection to Plex.");}
        catch(InterruptedIOException timeout){check();throw new InterruptedIOException("Plex took too long to respond.");}
        catch(IOException | RuntimeException failure){throw new Unavailable("Couldn’t reach Plex. Check the server and your home network.");}
        finally{if(http!=null)http.disconnect();}
    }

    private static final class ReplyError extends IOException {
        ReplyError(String message){super(message);}
    }
    private static byte[] receive(HttpURLConnection http,int limit)throws IOException{
        int code=http.getResponseCode();
        if(code==401 || code==403 || code==498)throw new AuthException();
        if(code>=500 || code==408 || code==429)throw new Unavailable("Plex is temporarily unavailable.");
        if(code>=300 && code<400)throw new ReplyError("Plex redirected the request. Check the server address.");
        if(code!=200)throw new ReplyError("Plex returned HTTP "+code+".");
        long length=http.getContentLengthLong();
        if(length>limit)throw new ReplyError("Plex response is too large.");
        try(InputStream input=http.getInputStream()){
            ByteArrayOutputStream out=new ByteArrayOutputStream(length>0?(int)length:16384);
            byte[] block=new byte[16384];
            long end=System.nanoTime()+30000000000L;
            while(true){
                check();
                if(System.nanoTime()-end>=0)throw new InterruptedIOException();
                int n=input.read(block);
                if(n<0)break;
                if(out.size()+n>limit)throw new ReplyError("Plex response is too large.");
                out.write(block,0,n);
            }
            check();
            if(out.size()==0 || length>=0 && length!=out.size())throw new ReplyError("Incomplete reply from Plex.");
            return out.toByteArray();
        }
    }

    // Keep the platform's TLS and hostname checks. Also verify the connected peer in case
    // the name resolves differently between our initial check and the HTTPS connection.
    private static final class LocalTls extends SSLSocketFactory {
        private final SSLSocketFactory platform;
        private final String expected;
        LocalTls(SSLSocketFactory platform,String expected){this.platform=platform;this.expected=expected;}
        @Override public String[] getDefaultCipherSuites(){return platform.getDefaultCipherSuites();}
        @Override public String[] getSupportedCipherSuites(){return platform.getSupportedCipherSuites();}
        private Socket local(Socket socket)throws IOException{
            if(socket.getInetAddress()!=null && expected.equals(socket.getInetAddress().getHostAddress()))return socket;
            socket.close();throw new SSLException("Unexpected Plex address.");
        }
        @Override public Socket createSocket(Socket socket,String host,int port,boolean close)throws IOException{
            return platform.createSocket(local(socket),host,port,close);
        }
        @Override public Socket createSocket(String host,int port)throws IOException{return local(platform.createSocket(host,port));}
        @Override public Socket createSocket(InetAddress ip,int port)throws IOException{return local(platform.createSocket(ip,port));}
        @Override public Socket createSocket(String host,int port,InetAddress bind,int from)throws IOException{
            return local(platform.createSocket(host,port,bind,from));
        }
        @Override public Socket createSocket(InetAddress ip,int port,InetAddress bind,int from)throws IOException{
            return local(platform.createSocket(ip,port,bind,from));
        }
    }
}
