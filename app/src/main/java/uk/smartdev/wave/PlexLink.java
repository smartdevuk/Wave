package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * Optional, user-initiated browser login. Only the Plex account service sees
 * the sign-in token. The UI gets server-specific grants after LAN verification.
 * See https://developer.plex.tv/pms/ (Authenticating with Plex, Talking to PMS).
 */
final class PlexLink {
    private PlexLink(){}
    private static final String PINS="https://plex.tv/api/v2/pins";
    private static final String RESOURCES="https://clients.plex.tv/api/v2/resources?includeHttps=1&includeRelay=0&includeIPv6=0";

    static final class Pin {
        final String code,url;
        private final String client;
        private final long id;
        private Pin(String client,long id,String code){
            this.client=client;this.id=id;this.code=code;
            url="https://app.plex.tv/auth#?clientID="+client+"&code="+code
                    +"&context%5Bdevice%5D%5Bproduct%5D=Wave";
        }
    }

    static final class Server {
        final String name,base,token,machine;
        private Server(String name,String base,String token,String machine){
            this.name=name;this.base=base;this.token=token;this.machine=machine;
        }
    }

    static Pin begin(String clientId)throws IOException{
        if(clientId==null || !clientId.matches("[A-Za-z0-9._-]{1,128}"))
            throw new IOException("Missing Plex client ID.");
        try {
            JSONObject answer=new JSONObject(request(PINS+"?strong=true",clientId,"",true));
            long id=answer.optLong("id",0);
            String code=value(answer,"code");
            if(id>0 && code.matches("[A-Za-z0-9._~-]{5,128}"))return new Pin(clientId,id,code);
        }catch(JSONException malformed){ /* Don't expose the response in errors. */ }
        throw new IOException("Plex didn’t return a sign-in code. Try again.");
    }

    static List<Server> servers(String clientId,Pin pin)throws IOException{
        if(pin==null || !pin.client.equals(clientId))throw new IOException("Start Plex sign-in again.");
        try{
            JSONObject result=new JSONObject(request(PINS+"/"+pin.id,clientId,"",false));
            if(result.optLong("id",pin.id)!=pin.id ||
                    result.has("code") && !pin.code.equals(value(result,"code")))
                throw new IOException("Start Plex sign-in again.");
            String user=value(result,"authToken");
            if(user.isEmpty())throw new IOException("Finish signing in with Plex in your browser, then try again.");
            if(!validToken(user))throw new IOException("Start Plex sign-in again.");
            JSONArray items=new JSONArray(request(RESOURCES,clientId,user,false));
            return discover(items,clientId);
        }catch(JSONException malformed){throw new IOException("Plex returned an unreadable reply. Try again.");}
    }

    private static String value(JSONObject item,String field){
        Object raw=item.opt(field);
        return raw instanceof String?(String)raw:"";
    }
    private static boolean yes(JSONObject item,String field){
        return item.optBoolean(field,false) || "1".equals(item.optString(field));
    }
    private static boolean validToken(String token){
        return token.matches("[A-Za-z0-9._~+=/-]{1,4096}");
    }

    // Plex often reports several local interfaces (including virtual networks).
    // Check only the advertised private address and port, without credentials.
    private static Server verify(String client,String name,String machine,String grant,
                                 String address,int port,String endpoint,boolean allowHttp){
        try{
            String base=PlexHttp.normalise(endpoint);
            if(machine.equals(new PlexHttp(base,"",client).identity()))
                return new Server(name,base,grant,machine);
        }catch(IOException unreachable){
            // Some routers block plex.direct lookups. A plain address can be
            // offered for explicit selection only if this server permits it.
            if(allowHttp && endpoint.startsWith("https://") && !Thread.currentThread().isInterrupted()){
                return verify(client,name,machine,grant,address,port,"http://"+address+":"+port,false);
            }
        }
        return null;
    }
    private static List<Server> discover(JSONArray items,String client)throws IOException{
        List<Callable<Server>> checks=new ArrayList<>();
        Set<String> machines=new HashSet<>(),seen=new HashSet<>();
        for(int i=0;i<items.length() && checks.size()<24;i++){
            JSONObject resource=items.optJSONObject(i);
            if(resource==null || !yes(resource,"owned") ||
                    !Arrays.asList(value(resource,"provides").split(",")).contains("server"))continue;
            String grant=value(resource,"accessToken"),id=value(resource,"clientIdentifier");
            JSONArray endpoints=resource.optJSONArray("connections");
            if(!validToken(grant) || !id.matches("[a-zA-Z0-9._-]{1,160}") || endpoints==null)continue;
            String label=value(resource,"name").replaceAll("[\\p{Cntrl}\\p{Cf}]","").trim();
            String name=label.isEmpty()?"Plex Media Server":label.substring(0,Math.min(100,label.length()));
            boolean plain=resource.has("httpsRequired") && !resource.isNull("httpsRequired") &&
                    ("false".equals(resource.optString("httpsRequired")) || "0".equals(resource.optString("httpsRequired")));
            for(int j=0;j<endpoints.length() && checks.size()<24;j++){
                JSONObject c=endpoints.optJSONObject(j);
                if(c==null || !yes(c,"local") || yes(c,"relay") || yes(c,"IPv6"))continue;
                String address=value(c,"address"),base=value(c,"uri");
                int port=c.optInt("port",-1);
                if(!Sonos.privateIp(address) || port<1 || port>65535)continue;
                String literal=address+":"+port;
                String direct="https://"+address.replace('.','-')+"\\.[a-zA-Z0-9]+\\.plex\\.direct:"+port;
                if(!(base.equals("https://"+literal) || base.matches(direct) ||
                        plain && base.equals("http://"+literal)) || !seen.add(id+"\n"+base))continue;
                machines.add(id);
                checks.add(()->verify(client,name,id,grant,address,port,base,plain));
            }
        }
        if(checks.isEmpty())return Collections.emptyList();
        Map<String,Server> found=new LinkedHashMap<>();
        ExecutorService workers=Executors.newFixedThreadPool(Math.min(4,checks.size()));
        try{
            CompletionService<Server> responses=new ExecutorCompletionService<>(workers);
            for(Callable<Server> check:checks)responses.submit(check);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
            for(int i=0;i<checks.size() && !machines.isEmpty();i++){
                Future<Server> response=responses.poll(deadline-System.nanoTime(),TimeUnit.NANOSECONDS);
                if(response==null)break;
                Server s;
                try{s=response.get();}catch(ExecutionException unavailable){continue;}
                if(s==null)continue;
                boolean secure=s.base.startsWith("https://");
                if(secure || !found.containsKey(s.machine))found.put(s.machine,s);
                if(secure)machines.remove(s.machine);
            }
        }catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Plex sign-in cancelled.");
        }finally{workers.shutdownNow();}
        List<Server> list=new ArrayList<>(found.values());
        list.sort(Comparator.comparing(s->s.name,String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    private static String request(String url,String client,String token,boolean post)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex sign-in cancelled.");
        HttpURLConnection h=null;
        try{
            h=(HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
            h.setInstanceFollowRedirects(false);h.setUseCaches(false);
            h.setConnectTimeout(6000);h.setReadTimeout(8000);
            h.setRequestProperty("Accept","application/json");
            h.setRequestProperty("X-Plex-Product","Wave");
            h.setRequestProperty("X-Plex-Version","2.7.0");
            h.setRequestProperty("X-Plex-Platform","Android");
            h.setRequestProperty("X-Plex-Client-Identifier",client);
            if(!token.isEmpty())h.setRequestProperty("X-Plex-Token",token);
            if(post){h.setRequestMethod("POST");h.setFixedLengthStreamingMode(0);h.setDoOutput(true);h.getOutputStream().close();}
            int status=h.getResponseCode();
            if(status==404 || status==401 || status==410)throw new Failure("Plex sign-in expired. Start again.");
            if(status==429)throw new Failure("Plex is busy. Wait a minute and try again.");
            if(status!=200 && status!=201)throw new Failure("Plex sign-in failed. Try again.");
            try(InputStream input=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];
                for(int n;(n=input.read(buffer))!=-1;){
                    if(Thread.currentThread().isInterrupted() || out.size()+n>2*1024*1024)throw new IOException();
                    out.write(buffer,0,n);
                }
                return new String(out.toByteArray(),StandardCharsets.UTF_8);
            }
        }catch(Failure known){throw known;}
        catch(IOException | RuntimeException network){throw new IOException("Couldn’t reach Plex. Check your connection and try again.");}
        finally{if(h!=null)h.disconnect();}
    }
    private static final class Failure extends IOException {
        Failure(String message){super(message);}
    }
}
