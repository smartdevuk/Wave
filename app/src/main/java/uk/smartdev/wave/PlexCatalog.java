package uk.smartdev.wave;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import static uk.smartdev.wave.MusicCatalog.*;
import static uk.smartdev.wave.Sonos.first;

/**
 * Read-only, paged Plex catalogue. Remote tracks use an account-scoped ID.
 * No Plex URLs, credentials or part keys enter playlists or the Sonos queue.
 */
final class PlexCatalog {
    private static final Pattern NUMBER=Pattern.compile("[0-9]{1,18}");
    private static final Pattern REMOTE=Pattern.compile("wave-plex:[a-f0-9]{32}/[0-9]{1,18}[.][a-z0-9]{2,5}");
    static boolean remoteUri(String uri){return uri!=null && REMOTE.matcher(uri).matches();}
    private final PlexConfig config;
    PlexCatalog(PlexConfig config){this.config=config;}

    Page browse(String ip,String id,int offset,int limit)throws IOException{
        return search(ip,id,"",offset,limit);
    }

    Page search(String ip,String id,String term,int offset,int limit)throws IOException{
        check();
        String query=term==null?"":term.trim();
        if(id==null || !NUMBER.matcher(config.section).matches() || offset<0 ||
                limit<1 || limit>1000 || query.length()>160)
            throw new IOException("Invalid Plex library request.");
        String base="/library/sections/"+config.section;
        String path,kind;
        switch(id){
            case ARTISTS: case ALBUM_ARTISTS:
                path=base+"/all?type=8";kind="artist";break;
            case ALBUMS:
                path=base+"/all?type=9";kind="album";break;
            case TRACKS:
                path=base+"/all?type=10";kind="track";break;
            case GENRES:
                // Genre choices are a facet. Plex may ignore paging and title
                // filters here, so filter the short list before slicing it.
                return genres(config.get(base+"/genre?type=9"),query,offset,limit);
            case PLAYLISTS:
                path="/playlists?playlistType=audio&sectionID="+config.section;kind="playlist";break;
            default:
                String[] parts=id.split(":",-1);
                if(parts.length!=3 || !"plex".equals(parts[0]) || !NUMBER.matcher(parts[2]).matches())
                    throw new IOException("Invalid Plex collection.");
                String key=parts[2];
                switch(parts[1]){
                    case "genre": path=base+"/all?type=9&genre="+key;kind="album";break;
                    case "artist":case "album":
                        path="/library/metadata/"+key+"/children";
                        kind="artist".equals(parts[1])?"album":"track";break;
                    case "playlist": path="/playlists/"+key+"/items";kind="track";break;
                    default:throw new IOException("Unknown Plex collection.");
                }
        }
        path+=path.indexOf('?')<0?"?":"&";
        if(!query.isEmpty())path+="title="+URLEncoder.encode(query,"UTF-8").replace("+","%20")+"&";
        path+="X-Plex-Container-Start="+offset+"&X-Plex-Container-Size="+limit;
        return page(config.get(path),kind,offset,limit);
    }

    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Plex request cancelled.");
    }
    private static IOException incomplete(){return new IOException("Plex returned an incomplete music page.");}
    private static int count(Element root,String field,int fallback)throws IOException{
        String text=root.getAttribute(field);
        if(text.isEmpty())return fallback;
        try{
            int result=Integer.parseInt(text);
            if(result>=0)return result;
        }catch(NumberFormatException invalid){ /* incomplete */ }
        throw incomplete();
    }
    private static int positive(String value){
        if(value.isEmpty())return 0;
        try{return Math.max(0,Integer.parseInt(value));}
        catch(NumberFormatException ignored){return 0;}
    }
    private static List<Element> rows(Element root)throws IOException{
        check();
        if(root==null || !"MediaContainer".equals(root.getTagName()))throw incomplete();
        List<Element> rows=new ArrayList<>();
        for(Node n=root.getFirstChild();n!=null;n=n.getNextSibling()){
            if(!(n instanceof Element))continue;
            switch(n.getNodeName()){
                case "Directory":case "Track":case "Playlist":rows.add((Element)n);break;
                default:break; // Container-level sort and filter descriptions.
            }
        }
        if(count(root,"size",rows.size())!=rows.size())throw incomplete();
        return rows;
    }
    private Page genres(Element root,String query,int offset,int limit)throws IOException{
        String term=query.toLowerCase(Locale.ROOT);
        List<Entry> genres=new ArrayList<>();
        for(Element tag:rows(root)){
            check();
            String key=tag.getAttribute("key"),title=tag.getAttribute("title");
            if(!title.isEmpty() && NUMBER.matcher(key).matches() && title.toLowerCase(Locale.ROOT).contains(term))
                genres.add(new Entry("plex:genre:"+key,title,"","","","","genre",true,-1,0));
        }
        int start=Math.min(offset,genres.size());
        return new Page(genres.subList(start,Math.min(start+limit,genres.size())),genres.size(),config.revision);
    }
    private Page page(Element root,String kind,int offset,int limit)throws IOException{
        List<Element> values=rows(root);
        int start=count(root,"offset",-1);
        int total=count(root,"totalSize",-1);
        // Older servers sometimes return every child of an album or playlist.
        // Slice that complete response locally, never repeat page one in a queue.
        if(total<0)total=values.size()+Math.max(start,0);
        if(start<0)start=total==values.size()?0:offset;
        if(start>total || values.size()>total-start || start>offset ||
                offset<total && offset-start>=values.size())throw incomplete();
        List<Entry> result=new ArrayList<>();
        for(int i=offset-start;i<values.size() && result.size()<limit;i++){
            check();
            Element item=values.get(i);
            String type=item.getAttribute("type");
            if(!type.isEmpty() && !kind.equals(type))throw incomplete();
            String key=item.getAttribute("ratingKey");
            if(!NUMBER.matcher(key).matches())throw incomplete();
            String id="plex:"+kind+":"+key;
            String title=first(item.getAttribute("title"),"Untitled");
            if("track".equals(kind)){
                result.add(track(root,item,id,title));
            }else{
                if("playlist".equals(kind) && !"audio".equals(first(item.getAttribute("playlistType"),"audio")))
                    throw incomplete();
                String artist="album".equals(kind)?first(item.getAttribute("parentTitle"),root.getAttribute("parentTitle")):"";
                String uri="artist".equals(kind)?"":id;
                String art=first(item.getAttribute("thumb"),item.getAttribute("composite"));
                result.add(new Entry(id,title,artist,"",config.art(art),uri,kind,
                        true,-1,0,"",genre(item),positive(item.getAttribute("year"))));
            }
        }
        return new Page(result,total,config.revision);
    }

    private Entry track(Element parent,Element item,String id,String title){
        // On compilations grandparentTitle may be "Various Artists".
        String artist=first(item.getAttribute("originalTitle"),item.getAttribute("grandparentTitle"),
                parent.getAttribute("grandparentTitle"));
        String album=first(item.getAttribute("parentTitle"),parent.getAttribute("parentTitle"));
        String art=config.art(first(item.getAttribute("thumb"),item.getAttribute("parentThumb"),
                parent.getAttribute("thumb")));
        int year=positive(first(item.getAttribute("year"),item.getAttribute("parentYear"),parent.getAttribute("parentYear")));
        int number=positive(item.getAttribute("index"));
        int millis=positive(item.getAttribute("duration"));
        String uri="",meta="";
        String section=first(item.getAttribute("librarySectionID"),parent.getAttribute("librarySectionID"),config.section);
        // A playlist can contain inaccessible items or tracks in another library.
        // Preserve those positions as unavailable, never guess a playable path.
        if(config.section.equals(section)){
            NodeList media=item.getElementsByTagName("Media");
            for(int n=0;n<media.getLength() && uri.isEmpty();n++){
                NodeList parts=((Element)media.item(n)).getElementsByTagName("Part");
                if(parts.getLength()!=1)continue; // One Sonos queue item cannot concatenate multiple files.
                Element part=(Element)parts.item(0);
                if("0".equals(part.getAttribute("exists")))continue;
                if(config.remote){
                    String path=part.getAttribute("key");
                    if(!PlexHttp.audioPath(path))continue;
                    uri="wave-plex:"+config.key+"/"+item.getAttribute("ratingKey")+"."+
                            extension(path);
                    if(millis==0)millis=positive(part.getAttribute("duration"));
                    continue;
                }
                uri=config.paths.uri(part.getAttribute("file"));
                if(!uri.isEmpty()){
                    if(millis==0)millis=positive(part.getAttribute("duration"));
                    meta=MusicHistory.metadata("S:"+uri.substring(12),title,artist,album,uri);
                }
            }
        }
        return new Entry(id,title,artist,album,art,uri,"track",false,
                millis>0?Math.max(1,millis/1000):-1,number,meta,genre(item),year);
    }
    private static String extension(String path){
        return path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    }

    void download(String uri,java.io.File file)throws IOException{
        config.download(audioPart(uri),file);
    }
    void stream(String uri,PlexAudioSink sink)throws IOException{
        config.stream(audioPart(uri),sink);
    }
    // Resolve a fresh part only when needed. A rescan can replace a part key
    // without changing the song. A playlist is never an arbitrary media URL.
    private String audioPart(String uri)throws IOException{
        if(!config.remote || !remoteUri(uri) || !uri.startsWith("wave-plex:"+config.key+"/"))
            throw new PlexBuffer.Permanent("Choose the original Plex profile and library.");
        String id=uri.substring(uri.indexOf('/')+1,uri.lastIndexOf('.'));
        Element container=config.get("/library/metadata/"+id);
        for(Element track:rows(container)){
            if(!"Track".equals(track.getTagName()) || !id.equals(track.getAttribute("ratingKey")) ||
                    !config.section.equals(first(track.getAttribute("librarySectionID"),
                            container.getAttribute("librarySectionID"),config.section)))continue;
            NodeList media=track.getElementsByTagName("Media");
            for(int i=0;i<media.getLength();i++){
                NodeList parts=((Element)media.item(i)).getElementsByTagName("Part");
                if(parts.getLength()!=1)continue;
                Element part=(Element)parts.item(0);
                String path=part.getAttribute("key");
                if(!"0".equals(part.getAttribute("exists")) && PlexHttp.audioPath(path) &&
                        uri.endsWith("."+extension(path))){
                    return path;
                }
            }
        }
        throw new PlexBuffer.Permanent("Plex no longer lists this track in the selected library.");
    }
    private static String genre(Element item){
        StringBuilder genres=new StringBuilder();
        NodeList tags=item.getElementsByTagName("Genre");
        for(int i=0;i<tags.getLength();i++){
            if(genres.length()>0)genres.append(", ");
            genres.append(((Element)tags.item(i)).getAttribute("tag"));
        }
        return genres.toString();
    }
}
