package uk.smartdev.wave;

import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** A library is a catalogue, never an audio output. Only the encrypted server grant is persisted. */
class PlexConfig {
    static final String ART="wave-plex-art:";
    private static final String ENABLED="plex.enabled", PROFILE="plex.profile", CLIENT="plex.client";
    private static final Pattern THUMB=Pattern.compile("/(?:library/metadata|playlists)/[0-9]+/(?:thumb|composite)(?:/[0-9]+)?");
    final String section,key,server,name,base,machine;
    final PlexPaths paths;
    final Map<String,String> mappings;
    private final String grant,clientId;
    volatile String revision;
    private volatile boolean stopped;
    private PlexHttp http;
    private long verified;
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
                       String name,String revision,Map<String,String> roots,PlexPaths paths){
        this.base=base;this.machine=machine;this.server=server;this.grant=grant;this.clientId=clientId;
        this.section=section;this.name=name;this.paths=paths;this.revision=revision;
        mappings=Collections.unmodifiableMap(new LinkedHashMap<>(roots));
        StringBuilder identity=new StringBuilder(machine).append('\n').append(section);
        for(Map.Entry<String,String> e:new TreeMap<>(roots).entrySet())
            identity.append('\n').append(e.getKey()).append('\n').append(e.getValue());
        key=PodcastStore.digest(identity.toString()).substring(0,32);
    }
    PlexConfig(String section,String revision,PlexPaths paths){
        this("","","","","",section,"Music",revision,Collections.emptyMap(),paths);
    }
    static PlexConfig create(String base,String machine,String server,String clientId,String token,
                             Section library,Map<String,String> roots)throws IOException{
        if(machine.isEmpty() || !new HashSet<>(library.roots).equals(roots.keySet()) || roots.isEmpty())
            throw new IOException("Choose the matching Sonos folder for each Plex folder.");
        Map<String,String> checked=new LinkedHashMap<>();
        for(Map.Entry<String,String> entry:roots.entrySet())
            checked.put(entry.getKey(),PlexPaths.validate(entry.getValue()));
        return new PlexConfig(PlexHttp.normalise(base),machine,server,clientId,PlexSecrets.seal(token),
                library.id,library.title,library.version,checked,new PlexPaths(checked));
    }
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
        SharedPreferences.Editor e=p.edit().remove(ENABLED);
        if(forget)e.remove(PROFILE).remove(CLIENT);
        e.apply();
    }
    void use(SharedPreferences p){
        try{
            JSONObject data=new JSONObject().put("server",server).put("endpoint",base).put("machine",machine)
                    .put("grant",grant).put("section",section).put("library",name)
                    .put("roots",new JSONObject(mappings)).put("stamp",revision);
            p.edit().putString(PROFILE,data.toString()).putBoolean(ENABLED,true).apply();
        }catch(JSONException invalid){throw new IllegalStateException(invalid);}
    }
    static PlexConfig saved(SharedPreferences prefs){
        if(!prefs.contains(PROFILE))return null;
        try{
            JSONObject data=new JSONObject(prefs.getString(PROFILE,""));
            JSONObject saved=data.getJSONObject("roots");
            Map<String,String> map=new LinkedHashMap<>();
            Iterator<String> keys=saved.keys();
            while(keys.hasNext()){
                String k=keys.next();
                map.put(k,PlexPaths.validate(saved.getString(k)));
            }
            String section=data.getString("section"),machine=data.getString("machine");
            if(map.isEmpty() || machine.isEmpty() || !section.matches("[0-9]{1,12}"))return null;
            return new PlexConfig(data.getString("endpoint"),machine,data.getString("server"),clientId(prefs),
                    data.getString("grant"),section,data.getString("library"),data.optString("stamp"),map,new PlexPaths(map));
        }catch(JSONException|IOException|RuntimeException bad){return null;}
    }
    // Never use a saved server grant at an edited address, or before checking server identity.
    synchronized PlexHttp connection()throws IOException{
        if(stopped)throw new IOException("Library changed.");
        if(http==null || SystemClock.elapsedRealtime()-verified>120000){
            PlexHttp next=new PlexHttp(base,accessToken(),clientId);
            if(!machine.equals(next.identity()))throw new IOException("This address now belongs to another Plex server. Reconnect in Settings.");
            if(stopped)throw new IOException("Library changed.");
            http=next;verified=SystemClock.elapsedRealtime();
        }
        return http;
    }
    private long lastSection=-1;
    synchronized void refreshSection()throws IOException{
        if(lastSection>=0 && SystemClock.elapsedRealtime()-lastSection<45000)return;
        for(Section s:sections(connection()))if(section.equals(s.id)){
            if(!mappings.keySet().equals(new HashSet<>(s.roots)))
                throw new IOException("Plex folders changed. Review the Sonos folders in Settings.");
            revision=s.version;lastSection=SystemClock.elapsedRealtime();return;
        }
        throw new IOException("Choose an available Plex music library in Settings.");
    }
    Element get(String path)throws IOException{return connection().get(path);}
    String art(String path){
        return path!=null && THUMB.matcher(path).matches()?ART+key+path:"";
    }
    byte[] image(String reference)throws IOException{
        String prefix=ART+key;
        if(!reference.startsWith(prefix) || !THUMB.matcher(reference.substring(prefix.length())).matches())
            throw new IOException("Artwork unavailable.");
        return connection().image(reference.substring(prefix.length()));
    }
    void stop(){stopped=true;}
}
