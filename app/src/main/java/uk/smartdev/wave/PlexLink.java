package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Optional browser login and background device renewal. Only the Plex account
 * service sees the device proof. Server grants stay scoped to verified servers.
 * See https://developer.plex.tv/pms/ (Authenticating with Plex, Talking to PMS).
 */
final class PlexLink {
    private PlexLink(){}
    private static final String API="https://clients.plex.tv/api/v2/";
    private static final String PINS="https://plex.tv/api/v2/pins";
    private static final String RESOURCES=API+"resources?includeHttps=1&includeRelay=0&includeIPv6=0";
    private static final String REMOTE=API+"resources?includeHttps=1&includeRelay=1&includeIPv6=0";
    private static final String HOME="https://plex.tv/api/home/users";
    private enum Mode { LOCAL, REMOTE, BOTH }

    static final class Pin {
        final String code,url;
        final String client;
        private final long id;
        private final PlexDevice device;
        private Pin(String client,long id,String code,PlexDevice device){
            this.device=device;
            this.client=client;this.id=id;this.code=code;
            url="https://app.plex.tv/auth#?clientID="+client+"&code="+code
                    +"&context%5Bdevice%5D%5Bproduct%5D=SoYes";
        }
    }

    static final class Server {
        final String name,base,token,machine;
        final boolean remote;
        private final boolean relay;
        String renewal="",profileId="",profileName="";
        private Server(String name,String base,String token,String machine,boolean remote,boolean relay){
            this.name=name;this.base=base;this.token=token;this.machine=machine;
            this.remote=remote;this.relay=relay;
        }
    }

    static final class Profile {
        final String id,name;
        final boolean protectedByPin;
        private Profile(String id,String name,boolean locked){
            this.id=id;this.name=label(name,"Plex user");protectedByPin=locked;
        }
    }
    // Exists only during initial setup. Never write the browser session or Home PIN to disk.
    static final class Login {
        final List<Profile> profiles;
        private final String client,owner,user,renewal;
        private Login(String client,String owner,String user,String renewal,Collection<Profile> profiles){
            this.client=client;this.owner=owner;this.user=user;this.renewal=renewal;
            this.profiles=Collections.unmodifiableList(new ArrayList<>(profiles));
        }
    }
    static final class PinRejected extends IOException {
        PinRejected(){super("Check the four-digit Plex Home PIN for this profile.");}
    }
    private static String label(String input,String fallback){
        String clean=input.replaceAll("[\\p{Cntrl}\\p{Cf}]","").trim();
        return clean.isEmpty()?fallback:clean.substring(0,Math.min(100,clean.length()));
    }

    static Pin begin(String clientId)throws IOException{
        if(clientId==null || !clientId.matches("[A-Za-z0-9._-]{1,128}"))
            throw new IOException("Missing Plex client ID.");
        PlexDevice device;
        try{device=PlexDevice.generate();}
        catch(IOException unsupported){device=null;}
        try{
            if(device!=null){
                try{
                    String json=new JSONObject().put("jwk",device.jwk()).put("strong",true).toString();
                    return pin(clientId,request(API+"pins",clientId,"",json),device);
                }catch(Failure rejected){
                    // Older PIN endpoints may only support traditional sign-in.
                    if(rejected.status!=400 && rejected.status!=404 && rejected.status!=405 &&
                            rejected.status!=422)throw rejected;
                }
            }
            return pin(clientId,request(PINS+"?strong=true",clientId,"",""),null);
        }catch(JSONException malformed){throw new IOException("Plex didn’t return a sign-in code. Try again.");}
    }
    private static Pin pin(String client,String body,PlexDevice device)throws JSONException,IOException{
        JSONObject answer=new JSONObject(body);
        long id=answer.optLong("id",0);
        String code=value(answer,"code");
        if(id>0 && code.matches("[A-Za-z0-9._~-]{5,128}"))return new Pin(client,id,code,device);
        throw new IOException("Plex didn’t return a sign-in code. Try again.");
    }

    private static String approve(String clientId,Pin pin)throws IOException{
        if(pin==null || !pin.client.equals(clientId))throw new IOException("Start Plex sign-in again.");
        try{
            String url=pin.device==null?PINS+"/"+pin.id:
                    API+"pins/"+pin.id+"?deviceJWT="+pin.device.sign(clientId,null);
            JSONObject result=new JSONObject(request(url,clientId,"",null));
            if(result.optLong("id",pin.id)!=pin.id ||
                    result.has("code") && !pin.code.equals(value(result,"code")))
                throw new IOException("Start Plex sign-in again.");
            String user=value(result,"authToken");
            if(user.isEmpty())throw new IOException("Finish signing in with Plex in your browser, then try again.");
            if(!validToken(user))throw new IOException("Start Plex sign-in again.");
            return user;
        }catch(JSONException malformed){throw new IOException("Plex returned an unreadable reply. Try again.");}
    }

    static Login login(String clientId,Pin pin)throws IOException{
        String user=approve(clientId,pin);
        try{
            JSONObject me=new JSONObject(request("https://plex.tv/api/v2/user",clientId,user,null));
            String id=me.optString("id");
            if(!id.matches("[0-9]{1,18}"))throw new IOException("Plex couldn’t identify this account.");
            String name=Sonos.first(value(me,"title"),value(me,"username"));
            Map<String,Profile> profiles=new LinkedHashMap<>();
            profiles.put(id,new Profile(id,name,yes(me,"protected")));
            try{
                Element family=home(HOME,clientId,user,null);
                for(Node n=family.getFirstChild();n!=null;n=n.getNextSibling()){
                    if(!(n instanceof Element) || !"User".equals(n.getNodeName()))continue;
                    Element member=(Element)n;
                    String who=member.getAttribute("id");
                    if(!who.matches("[0-9]{1,18}"))continue;
                    String title=Sonos.first(member.getAttribute("title"),member.getAttribute("username"));
                    String lock=member.getAttribute("protected");
                    profiles.put(who,new Profile(who,title,"1".equals(lock) || "true".equalsIgnoreCase(lock)));
                }
            }catch(Failure notInHome){
                if(notInHome.status!=403 && notInHome.status!=404)throw notInHome;
            }
            return new Login(clientId,id,user,renewal(pin,user),profiles.values());
        }catch(JSONException malformed){throw new IOException("Plex couldn’t read this account.");}
    }

    private static Element home(String url,String client,String token,String body)throws IOException{
        String response=request(url,client,token,body,true);
        try{return Sonos.parse(response).getDocumentElement();}
        catch(IOException invalid){throw new IOException("Couldn’t read the Plex Home reply.");}
    }
    private static String switchProfile(Login login,Profile profile,String pin)throws IOException{
        if(profile.protectedByPin && (pin==null || !pin.matches("[0-9]{4}")))throw new PinRejected();
        try{
            // Form parameters stay in the HTTPS POST body, never a URL or a log message.
            Element member=home(HOME+"/"+profile.id+"/switch",login.client,login.user,
                    profile.protectedByPin?"pin="+pin:"");
            String grant=Sonos.first(member.getAttribute("authenticationToken"),member.getAttribute("authToken"));
            if(!"User".equalsIgnoreCase(member.getTagName()) || !profile.id.equals(member.getAttribute("id")) ||
                    !validToken(grant) || !profile.id.equals(login.owner) && login.user.equals(grant))
                throw new IOException("Plex couldn’t authorise the selected profile.");
            return grant;
        }catch(Failure rejected){
            if(profile.protectedByPin && (rejected.status==401 || rejected.status==403 ||
                    rejected.status==400 || rejected.status==422))throw new PinRejected();
            throw rejected;
        }
    }
    private static String renewal(Pin pin,String user)throws IOException{
        return pin.device==null?"account:"+user:"device:"+pin.device.exportKey();
    }
    static List<Server> servers(Login login,Profile profile,String pin)throws IOException{
        if(login==null || !login.profiles.contains(profile))throw new IOException("Choose a Plex profile.");
        boolean owner=login.owner.equals(profile.id);
        String user=owner && !profile.protectedByPin?login.user:switchProfile(login,profile,pin);
        // A Home profile gets only its own Plex authorisation. Never save the parent
        // device proof, parent token or PIN for re-entry after a server restart.
        String renewal=owner?login.renewal:"account:"+user;
        List<Server> servers=discover(resources(login.client,user,true),login.client,"",true,Mode.BOTH,false);
        for(Server server:servers){
            server.renewal=renewal;server.profileId=profile.id;server.profileName=profile.name;
        }
        return servers;
    }

    private static JSONArray resources(String client,String user,boolean remote)throws IOException{
        try{return new JSONArray(request(remote?REMOTE:RESOURCES,client,user,null));}
        catch(JSONException malformed){throw new IOException("Plex couldn’t list the available servers.");}
    }
    // Compatibility for local-only connections created before Home selection.
    static List<Server> servers(String clientId,Pin pin)throws IOException{
        String user=approve(clientId,pin);
        List<Server> servers=discover(resources(clientId,user,false),clientId,"",true,Mode.LOCAL,true);
        for(Server server:servers)server.renewal=renewal(pin,user);
        return servers;
    }

    static final class SignInRequired extends IOException {
        SignInRequired(){super("Plex needs your permission again. Open Manage Plex to sign in.");}
    }

    // Called only for a saved browser authorisation. A server grant from Manual
    // is never presented to plex.tv. No browser interaction on this path.
    static Server renew(String client,String renewal,String machine,boolean allowHttp)throws IOException{
        return renew(client,renewal,machine,allowHttp,false);
    }
    static Server renew(String client,String renewal,String machine,boolean allowHttp,boolean remote)throws IOException{
        if(machine.isEmpty())throw new IOException("No Plex server selected.");
        try{
            String user;
            if(renewal.startsWith("device:")){
                PlexDevice device;
                try{device=PlexDevice.restore(renewal.substring(7));}
                catch(IOException missingKey){throw new SignInRequired();}
                JSONObject challenge=new JSONObject(request(API+"auth/nonce",client,"",null));
                String nonce=value(challenge,"nonce");
                if(nonce.isEmpty() || nonce.length()>512)throw new IOException("Invalid Plex challenge.");
                String body=new JSONObject().put("jwt",device.sign(client,nonce)).toString();
                JSONObject response=new JSONObject(request(API+"auth/token",client,"",body));
                user=value(response,"auth_token");
                if(user.isEmpty())user=value(response,"authToken");
            }else if(renewal.startsWith("account:"))user=renewal.substring(8);
            else throw new SignInRequired();
            if(!validToken(user))throw new IOException("Plex couldn’t refresh access.");
            List<Server> servers=discover(resources(client,user,remote),client,machine,allowHttp,
                    remote?Mode.REMOTE:Mode.LOCAL,false);
            if(servers.isEmpty())throw new IOException("Waiting for the saved Plex server.");
            return servers.get(0);
        }catch(Failure failure){
            if(failure.status==401 || failure.status==403 || failure.status==498)throw new SignInRequired();
            throw failure;
        }catch(JSONException malformed){throw new IOException("Plex couldn’t refresh access.");}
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
                return new Server(name,base,grant,machine,false,false);
        }catch(IOException unreachable){
            // Some routers block plex.direct lookups. A plain address can be
            // offered for explicit selection only if this server permits it.
            if(allowHttp && endpoint.startsWith("https://") && !Thread.currentThread().isInterrupted()){
                return verify(client,name,machine,grant,address,port,"http://"+address+":"+port,false);
            }
        }
        return null;
    }
    private static Server verifyRemote(String client,String name,String machine,String grant,String base,boolean relay){
        try{
            if(machine.equals(new PlexHttp(base,"",client,true).identity()))
                return new Server(name,base,grant,machine,true,relay);
        }catch(IOException unavailable){ /* A stale public address can be replaced by another route. */ }
        return null;
    }
    // Return at most one LAN choice and one internet choice per machine. For
    // renewal, probe only the saved machine and transport. Never send a token
    // while trying addresses, and never substitute a different server by name.
    private static List<Server> discover(JSONArray items,String client,String target,boolean allowHttp,
                                         Mode mode,boolean ownedOnly)throws IOException{
        List<Callable<Server>> checks=new ArrayList<>(),local=new ArrayList<>(),relays=new ArrayList<>();
        Set<String> machines=new HashSet<>(),seen=new HashSet<>();
        for(int i=0;i<items.length() && seen.size()<40;i++){
            JSONObject resource=items.optJSONObject(i);
            if(resource==null || ownedOnly && !yes(resource,"owned") ||
                    !Arrays.asList(value(resource,"provides").split(",")).contains("server"))continue;
            String grant=value(resource,"accessToken"),id=value(resource,"clientIdentifier");
            if(!target.isEmpty() && !target.equals(id))continue;
            JSONArray endpoints=resource.optJSONArray("connections");
            if(!validToken(grant) || !id.matches("[a-zA-Z0-9._-]{1,160}") || endpoints==null)continue;
            String name=label(value(resource,"name"),"Plex Media Server");
            boolean plain=allowHttp && resource.has("httpsRequired") && !resource.isNull("httpsRequired") &&
                    ("false".equals(resource.optString("httpsRequired")) || "0".equals(resource.optString("httpsRequired")));
            for(int j=0;j<endpoints.length() && seen.size()<40;j++){
                JSONObject c=endpoints.optJSONObject(j);
                if(c==null || yes(c,"IPv6"))continue;
                String address=value(c,"address"),base=value(c,"uri");
                if(!yes(c,"local")){
                    if(mode==Mode.LOCAL)continue;
                    String secure;
                    try{secure=PlexHttp.remoteBase(base);}catch(IOException invalid){continue;}
                    if(!seen.add(id+"\n"+secure))continue;
                    boolean relay=yes(c,"relay");
                    machines.add(id+":remote");
                    (relay?relays:checks).add(()->verifyRemote(client,name,id,grant,secure,relay));
                    continue;
                }
                if(mode==Mode.REMOTE || yes(c,"relay"))continue;
                int port=c.optInt("port",-1);
                if(!Sonos.privateIp(address) || port<1 || port>65535)continue;
                String literal=address+":"+port;
                String direct="https://"+address.replace('.','-')+"\\.[a-zA-Z0-9]+\\.plex\\.direct:"+port;
                if(!(base.equals("https://"+literal) || base.matches(direct) ||
                        plain && base.equals("http://"+literal)) || !seen.add(id+"\n"+base))continue;
                machines.add(id+":local");
                local.add(()->verify(client,name,id,grant,address,port,base,plain));
            }
        }
        // Outside the home network local addresses often time out. Start
        // advertised Internet routes first so the LAN cannot starve them.
        checks.addAll(relays);checks.addAll(local);
        if(checks.isEmpty())return Collections.emptyList();
        Map<String,Server> found=new LinkedHashMap<>();
        ExecutorService workers=Executors.newFixedThreadPool(Math.min(6,checks.size()));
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
                String key=s.machine+(s.remote?":remote":":local");
                boolean best=s.remote?!s.relay:s.base.startsWith("https://");
                if(best || !found.containsKey(key))found.put(key,s);
                if(best)machines.remove(key);
            }
        }catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Plex sign-in cancelled.");
        }finally{workers.shutdownNow();}
        List<Server> list=new ArrayList<>(found.values());
        list.sort(Comparator.comparing((Server s)->s.name,String.CASE_INSENSITIVE_ORDER)
                .thenComparing(s->s.remote));
        return list;
    }

    private static String request(String url,String client,String token,String post)throws IOException{
        return request(url,client,token,post,false);
    }
    private static String request(String url,String client,String token,String post,boolean home)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex sign-in cancelled.");
        HttpURLConnection h=null;
        try{
            h=(HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
            h.setInstanceFollowRedirects(false);h.setUseCaches(false);
            h.setConnectTimeout(6000);h.setReadTimeout(8000);
            h.setRequestProperty("Accept",home?"application/xml":"application/json");
            h.setRequestProperty("X-Plex-Product","SoYes");
            h.setRequestProperty("X-Plex-Version","3.2.0");
            h.setRequestProperty("X-Plex-Platform","Android");
            h.setRequestProperty("X-Plex-Client-Identifier",client);
            if(!token.isEmpty())h.setRequestProperty("X-Plex-Token",token);
            if(post!=null){
                byte[] bytes=post.getBytes(StandardCharsets.UTF_8);
                h.setRequestMethod("POST");h.setDoOutput(true);h.setFixedLengthStreamingMode(bytes.length);
                if(home)h.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
                else if(bytes.length>0)h.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=h.getOutputStream()){out.write(bytes);}
            }
            int status=h.getResponseCode();
            if(status==404 || status==401 || status==410)throw new Failure(status,"Plex sign-in expired. Start again.");
            if(status==429)throw new Failure(status,"Plex is busy. Wait a minute and try again.");
            if(status!=200 && status!=201)throw new Failure(status,"Plex sign-in failed. Try again.");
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
        final int status;
        Failure(int status,String message){super(message);this.status=status;}
    }
}
