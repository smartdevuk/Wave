package uk.smartdev.wave;

import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Saved catalogue, playback route and server identity. All stored credentials are protected by the Android Keystore. */
class PlexConfig {
    static final String ART="wave-plex-art:";
    private static final String ENABLED="plex.enabled", PROFILE="plex.profile", CLIENT="plex.client";
    private static final Pattern THUMB=Pattern.compile("/(?:library/metadata|playlists)/[0-9]+/(?:thumb|composite)(?:/[0-9]+)?");
    final String section,key,server,name,machine,profileId,profileName;
    final boolean remote;
    volatile String base;
    final PlexPaths paths;
    final Map<String,String> mappings;
    private final String clientId;
    private volatile String grant;
    private String renewal="";
    private SharedPreferences prefs;
    private String snapshot;
    private static final Object PROFILES=new Object();
    volatile String revision;
    private volatile boolean stopped;
    private PlexHttp http;
    private volatile long verified;
    private long lastSection=-1,discoverAfter;
    private int failures;
    private volatile String status="";
    private volatile long retryAt;
    private volatile Runnable listener;
    private static final String WAITING="Retrying…", DENIED="Sign in", REVIEW="Check setup";
    private static final class CheckSetup extends IOException {
        CheckSetup(String message){super(message);}
    }
    static final class Section {
        final String id,title,version;
        final List<String> roots=new ArrayList<>();
        Section(Element directory){
            id=directory.getAttribute("key");
            title=Sonos.first(directory.getAttribute("title"),"Music");
            StringBuilder stamp=new StringBuilder();
            for(String key:new String[]{"updatedAt","scannedAt","contentChangedAt"}){
                String value=directory.getAttribute(key);
                if(value.matches("[1-9][0-9]{0,17}"))stamp.append(key).append('=').append(value);
            }
            version=stamp.toString();
            NodeList locations=directory.getElementsByTagName("Location");
            for(int i=0;i<locations.getLength();i++){
                String path=((Element)locations.item(i)).getAttribute("path");
                if(!path.isEmpty() && !roots.contains(path))roots.add(path);
            }
        }
    }
    static List<Section> sections(PlexHttp http)throws IOException{
        Element root=http.get("/library/sections");
        List<Section> result=new ArrayList<>();
        for(Node n=root.getFirstChild();n!=null;n=n.getNextSibling()){
            if(!(n instanceof Element))continue;
            Element d=(Element)n;
            if("artist".equals(d.getAttribute("type")) && d.getAttribute("key").matches("[0-9]{1,12}"))
                result.add(new Section(d));
        }
        if(result.isEmpty())throw new IOException("No music libraries were found on this Plex server.");
        return result;
    }

    private PlexConfig(String base,String machine,String server,String clientId,String grant,String section,
                       String name,String revision,Map<String,String> roots,PlexPaths paths,
                       boolean remote,String profileId,String profileName){
        this.remote=remote;this.profileId=profileId;this.profileName=profileName;
        this.base=base;this.machine=machine;this.server=server;this.grant=grant;this.clientId=clientId;
        this.section=section;this.name=name;this.paths=paths;this.revision=revision;
        mappings=Collections.unmodifiableMap(new LinkedHashMap<>(roots));
        StringBuilder identity=new StringBuilder(machine).append('\n').append(section);
        // Local upgrades keep their original index. A remote index is scoped to one Plex user.
        if(remote)identity.append("\nremote\n").append(profileId);
        for(Map.Entry<String,String> e:new TreeMap<>(roots).entrySet())
            identity.append('\n').append(e.getKey()).append('\n').append(e.getValue());
        key=PodcastStore.digest(identity.toString()).substring(0,32);
    }
    PlexConfig(String section,String revision,PlexPaths paths){
        this("","","","","",section,"Music",revision,Collections.emptyMap(),paths,false,"","");
    }
    static PlexConfig create(String base,String machine,String server,String clientId,String token,
                             Section library,Map<String,String> roots)throws IOException{
        return create(base,machine,server,clientId,token,library,roots,false,"","");
    }
    static PlexConfig create(String base,String machine,String server,String clientId,String token,
                             Section library,Map<String,String> roots,boolean remote,String profileId,String profileName)throws IOException{
        if(remote){
            if(machine.isEmpty() || profileId.isEmpty() || token.isEmpty() || !roots.isEmpty())
                throw new IOException("Check your Plex profile and music library.");
            return new PlexConfig(PlexHttp.remoteBase(base),machine,server,clientId,PlexSecrets.seal(token),
                    library.id,library.title,library.version,roots,new PlexPaths(roots),true,profileId,profileName);
        }
        if(machine.isEmpty() || !new HashSet<>(library.roots).equals(roots.keySet()) || roots.isEmpty())
            throw new IOException("Choose the matching Sonos folder for each Plex folder.");
        Map<String,String> checked=new LinkedHashMap<>();
        for(Map.Entry<String,String> entry:roots.entrySet())
            checked.put(entry.getKey(),PlexPaths.validate(entry.getValue()));
        return new PlexConfig(PlexHttp.normalise(base),machine,server,clientId,PlexSecrets.seal(token),
                library.id,library.title,library.version,checked,new PlexPaths(checked),false,profileId,profileName);
    }
    // Re-approval upgrades an older profile without asking for folder mappings again.
    PlexConfig reauthorise(PlexLink.Server selected,String client)throws IOException{
        if(!machine.equals(selected.machine) || remote!=selected.remote ||
                !profileId.isEmpty() && !profileId.equals(selected.profileId) || base.startsWith("https:") && !selected.base.startsWith("https:"))
            throw new IOException("Choose the original Plex server and secure connection.");
        PlexConfig linked=new PlexConfig(selected.base,machine,selected.name,client,
                PlexSecrets.seal(selected.token),section,name,revision,mappings,paths,remote,selected.profileId,selected.profileName).remember(selected.renewal);
        linked.refreshSection();
        return linked;
    }
    PlexConfig remember(String secret)throws IOException{
        renewal=PlexSecrets.seal(secret);
        return this;
    }
    boolean canRenew(){return !renewal.isEmpty();}
    String renewalKey()throws IOException{return PlexSecrets.open(renewal);}
    String accessToken()throws IOException{return PlexSecrets.open(grant);}
    static String clientId(SharedPreferences prefs){
        String id=prefs.getString(CLIENT,"");
        if(id.isEmpty()){
            id=UUID.randomUUID().toString();
            prefs.edit().putString(CLIENT,id).apply();
        }
        return id;
    }
    static boolean enabled(SharedPreferences p){return p.getBoolean(ENABLED,false) && p.contains(PROFILE);}
    static void disable(SharedPreferences p,boolean forget){
        synchronized(PROFILES){
            SharedPreferences.Editor e=p.edit().remove(ENABLED);
            if(forget)e.remove(PROFILE).remove(CLIENT);
            e.apply();
        }
    }
    private String profile(){
        try{
            JSONObject data=new JSONObject().put("server",server).put("endpoint",base).put("machine",machine)
                    .put("grant",grant).put("renewal",renewal).put("client",clientId).put("section",section).put("library",name)
                    .put("remote",remote).put("user",profileId).put("profileName",profileName)
                    .put("roots",new JSONObject(mappings)).put("stamp",revision);
            return data.toString();
        }catch(JSONException invalid){throw new IllegalStateException(invalid);}
    }
    void use(SharedPreferences p){
        synchronized(PROFILES){
            prefs=p;snapshot=profile();
            p.edit().putString(PROFILE,snapshot).putString(CLIENT,clientId).putBoolean(ENABLED,true).apply();
        }
    }
    // A response arriving after Forget or a source change must never restore an old profile.
    private void persist(){
        synchronized(PROFILES){
            if(prefs==null || stopped || !enabled(prefs) || !snapshot.equals(prefs.getString(PROFILE,"")))return;
            snapshot=profile();
            prefs.edit().putString(PROFILE,snapshot).apply();
        }
    }
    static PlexConfig saved(SharedPreferences prefs){
        if(!prefs.contains(PROFILE))return null;
        try{
            String raw=prefs.getString(PROFILE,"");
            JSONObject data=new JSONObject(raw);
            JSONObject saved=data.getJSONObject("roots");
            Map<String,String> map=new LinkedHashMap<>();
            Iterator<String> keys=saved.keys();
            while(keys.hasNext()){
                String k=keys.next();
                map.put(k,PlexPaths.validate(saved.getString(k)));
            }
            String section=data.getString("section"),machine=data.getString("machine");
            boolean remote=data.optBoolean("remote",false);
            String user=data.optString("user","");
            if(remote && (user.isEmpty() || data.optString("grant").isEmpty()))return null;
            if(map.isEmpty()!=remote || machine.isEmpty() || !section.matches("[0-9]{1,12}"))return null;
            String endpoint=data.getString("endpoint");
            PlexConfig result=new PlexConfig(remote?PlexHttp.remoteBase(endpoint):PlexHttp.normalise(endpoint),machine,data.getString("server"),
                    data.has("client")?data.getString("client"):clientId(prefs),
                    data.getString("grant"),section,data.getString("library"),data.optString("stamp"),map,new PlexPaths(map),remote,user,data.optString("profileName",""));
            result.renewal=data.optString("renewal");result.snapshot=raw;result.prefs=prefs;
            return result;
        }catch(JSONException|IOException|RuntimeException bad){return null;}
    }
    void onStatus(Runnable changed){listener=changed;}
    String status(){return status;}
    boolean retrying(){return WAITING.equals(status);}
    boolean needsSignIn(){return DENIED.equals(status);}
    void recheckIdentity(){verified=-120001;}
    long retryDelay(){return Math.max(0,retryAt-SystemClock.elapsedRealtime());}
    String detail(){
        if(retrying())return "Waiting for Plex. SoYes will retry automatically while Music is open.";
        if(DENIED.equals(status))return "Plex needs permission again. Open Manage Plex to sign in.";
        if(REVIEW.equals(status))return remote?"Check the selected profile and music library in Manage Plex.":"Check the saved server, library and shared folders in Manage Plex.";
        return "";
    }
    private void notifyStatus(String next){
        status=next;
        Runnable callback=listener;
        if(!stopped && callback!=null)callback.run();
    }
    private void check()throws IOException{
        if(stopped || Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex request cancelled.");
    }
    private void failed(IOException problem)throws IOException{
        check();
        http=null;lastSection=-1;
        if(problem instanceof PlexLink.SignInRequired || problem instanceof PlexHttp.AuthException ||
                problem instanceof PlexSecrets.Locked){
            notifyStatus(DENIED);
        }else if(problem instanceof CheckSetup){
            notifyStatus(REVIEW);
        }else{
            // Requests for artwork, search and indexing share the same backoff.
            retryAt=SystemClock.elapsedRealtime()+Math.min(remote?20000L:120000L,5000L<<Math.min(failures++,5));
            notifyStatus(WAITING);
        }
    }
    private void healthy(){
        failures=0;retryAt=0;
        if(!status.isEmpty())notifyStatus("");
    }
    private void validate(PlexHttp candidate)throws IOException{
        for(Section s:sections(candidate))if(section.equals(s.id)){
            if(!remote && !mappings.keySet().equals(new HashSet<>(s.roots)))
                throw new CheckSetup("Plex folders changed. Review the Sonos folders in Settings.");
            revision=s.version;lastSection=SystemClock.elapsedRealtime();return;
        }
        throw new CheckSetup("Choose an available Plex music library in Settings.");
    }
    // Discovery and renewal run on a reader thread. Other readers share the result,
    // never send a saved grant to a new address and never downgrade a secure profile.
    private PlexHttp renew()throws IOException{
        check();
        if(!canRenew())throw new PlexLink.SignInRequired();
        if(SystemClock.elapsedRealtime()<discoverAfter)throw new IOException("Waiting to retry Plex.");
        discoverAfter=SystemClock.elapsedRealtime()+(remote?30000:60000);
        PlexLink.Server fresh=PlexLink.renew(clientId,renewalKey(),machine,base.startsWith("http://"),remote);
        check();
        PlexHttp candidate=new PlexHttp(fresh.base,fresh.token,clientId,remote);
        if(!machine.equals(candidate.identity()))throw new IOException("Waiting for the saved Plex server.");
        check();
        try{validate(candidate);}
        catch(PlexHttp.AuthException notReady){
            // The account exchange succeeded. A restarting server can lag behind Plex.
            throw new PlexHttp.Unavailable("Waiting for the server to accept the new connection.");
        }
        String sealed=PlexSecrets.seal(fresh.token);
        check();
        base=fresh.base;grant=sealed;http=candidate;verified=SystemClock.elapsedRealtime();
        persist();
        healthy();
        return candidate;
    }
    boolean sameConnection(PlexConfig other){
        return other!=null && key.equals(other.key) && clientId.equals(other.clientId);
    }
    // The catalogue and the foreground relay have separate lifetimes. When
    // one rediscovers the server, the other can use the new address immediately.
    private void adoptRenewal(){
        if(!remote || prefs==null)return;
        synchronized(PROFILES){
            if(!enabled(prefs) || snapshot.equals(prefs.getString(PROFILE,"")))return;
            PlexConfig newer=saved(prefs);
            if(!sameConnection(newer))return;
            base=newer.base;grant=newer.grant;renewal=newer.renewal;snapshot=newer.snapshot;
            http=null;lastSection=-1;discoverAfter=0;
        }
        healthy();
    }
    private synchronized PlexHttp connection()throws IOException{
        check();
        adoptRenewal();
        if(!status.isEmpty() && (!retrying() || retryDelay()>0))throw new IOException(detail());
        if(http!=null && SystemClock.elapsedRealtime()-verified<120000)return http;
        try{
            PlexHttp candidate=new PlexHttp(base,accessToken(),clientId,remote);
            String identity;
            try{identity=candidate.identity();}
            catch(IOException unreachable){
                check();
                // Give a rebooting server a chance to come back locally first.
                if(canRenew() && failures>0)return renew();
                throw new PlexHttp.Unavailable("Waiting for the saved Plex server.");
            }
            if(!machine.equals(identity)){
                if(canRenew())return renew();
                throw new CheckSetup("This address belongs to a different Plex server.");
            }
            check();
            if(retrying()){
                try{validate(candidate);}
                catch(PlexHttp.AuthException rejected){return renew();}
                healthy();
            }
            http=candidate;verified=SystemClock.elapsedRealtime();
            return candidate;
        }catch(IOException problem){failed(problem);throw problem;}
    }
    private interface Read<T>{T with(PlexHttp client)throws IOException;}
    private <T>T read(Read<T> action)throws IOException{
        PlexHttp client=connection();
        for(int attempt=0;;attempt++){
            check();
            try{return action.with(client);}
            catch(PlexHttp.AuthException | PlexHttp.Unavailable | InterruptedIOException trouble){
                synchronized(this){
                    check();
                    if(client==http){
                        // A forbidden individual item after successful validation is not a sign-out.
                        if(attempt!=0 && trouble instanceof PlexHttp.AuthException)throw trouble;
                        if(!(trouble instanceof PlexHttp.AuthException)){failed(trouble);throw trouble;}
                        try{renew();}
                        catch(IOException problem){failed(problem);throw problem;}
                    }
                    // Another reader may already have renewed access. Retry this read once.
                    if(http==null || attempt!=0)throw trouble;
                    client=http;
                }
            }
        }
    }
    synchronized void refreshSection()throws IOException{
        if(status.isEmpty() && lastSection>=0 && SystemClock.elapsedRealtime()-lastSection<45000)return;
        try{read(client->{
            // Acquiring a replacement connection may already have checked the section.
            if(lastSection<0 || SystemClock.elapsedRealtime()-lastSection>=45000)validate(client);
            return null;
        });}
        catch(CheckSetup changed){failed(changed);throw changed;}
    }
    Element get(String path)throws IOException{return read(client->client.get(path));}
    void download(String path,java.io.File destination)throws IOException{
        if(!remote || !PlexHttp.audioPath(path))throw new IOException("Unsupported Plex audio.");
        read(client->{client.download(path,destination);return null;});
    }
    void stream(String path,PlexAudioSink sink)throws IOException{
        if(!remote || !PlexHttp.audioPath(path) || sink==null)throw new IOException("Unsupported Plex audio.");
        read(client->{client.stream(path,sink);return null;});
    }
    String art(String path){
        return path!=null && THUMB.matcher(path).matches()?ART+key+path:"";
    }
    byte[] image(String reference)throws IOException{
        String prefix=ART+key;
        if(!reference.startsWith(prefix) || !THUMB.matcher(reference.substring(prefix.length())).matches())
            throw new IOException("Artwork unavailable.");
        return read(client->client.image(reference.substring(prefix.length())));
    }
    void stop(){stopped=true;listener=null;}
}
