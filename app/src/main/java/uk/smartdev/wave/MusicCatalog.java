package uk.smartdev.wave;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static uk.smartdev.wave.Sonos.*;

/**
 * Sonos's own Music Library index. A directory id is opaque, including any path
 * escapes. A user query is the only part SoYes should percent-encode.
 * Synchronous, off the UI thread. No account or network share credentials.
 */
final class MusicCatalog {
    private MusicCatalog() {}
    static final String ARTISTS = "A:ARTIST", ALBUMS = "A:ALBUM", GENRES = "A:GENRE";
    static final String TRACKS = "A:TRACKS", PLAYLISTS = "A:PLAYLISTS", SAVED = "SQ:";
    static final String ALBUM_ARTISTS = "A:ALBUMARTIST", FOLDERS = "S:";

    static final class Entry {
        final String id, title, artist, album, art, uri, kind;
        final boolean folder, playable;
        final int duration, track;
        final String meta, genre;
        final int year;

        Entry(String id,String title,String artist,String album,String art,String uri,String kind,
              boolean folder,int duration,int track) {
            this(id,title,artist,album,art,uri,kind,folder,duration,track,"");
        }

        Entry(String id,String title,String artist,String album,String art,String uri,String kind,
                      boolean folder,int duration,int track,String meta) {
            this(id,title,artist,album,art,uri,kind,folder,duration,track,meta,"",0);
        }
        Entry(String id,String title,String artist,String album,String art,String uri,String kind,
              boolean folder,int duration,int track,String meta,String genre,int year) {
            this.genre=genre==null?"":genre; this.year=year;
            this.id=id; this.title=title; this.artist=artist; this.album=album; this.art=art;
            this.uri=uri; this.kind=kind; this.folder=folder; this.duration=duration;
            this.track=track; this.meta=meta;
            // Let listeners browse large artists and genres without accidentally
            // appending every album in the collection.
            this.playable=!uri.isEmpty() && ("track".equals(kind) || "album".equals(kind)
                    || "playlist".equals(kind));
        }
    }

    static final class Page {
        final List<Entry> items;
        final int total;
        final String updateId;
        Page(List<Entry> items,int total) { this(items,total,""); }
        Page(List<Entry> items,int total,String updateId) {
            this.updateId=updateId;
            this.items=Collections.unmodifiableList(new ArrayList<>(items));
            this.total=total;
        }
    }

    /** The queue was already changed. A blind retry would append the same music twice. */
    static final class Queued extends IOException {
        private static final long serialVersionUID=1L;
        Queued(String message,IOException cause) { super(message,cause); }
    }

    static Page browse(String ip,String objectId,int offset,int limit) throws IOException {
        return request(ip,objectId,offset,limit,false);
    }

    static Entry metadata(String ip,String objectId) throws IOException {
        Page p=request(ip,objectId,0,1,true);
        if (p.items.isEmpty()) throw new IOException("This library item is no longer available.");
        return p.items.get(0);
    }

    static Page search(String ip,String category,String term,int offset,int limit) throws IOException {
        String query=term==null?"":term.trim();
        if (query.isEmpty()) return browse(ip,category,offset,limit);
        if (query.length()>160) throw new IOException("Use a shorter search.");
        // The Sonos index implements search as a suffix on the Browse id.
        // Form encoding would treat pluses as spaces and slash as a subcategory.
        StringBuilder id=new StringBuilder(category).append(':');
        final String hex="0123456789ABCDEF";
        for (byte b:query.getBytes(StandardCharsets.UTF_8)) {
            int c=b&255;
            if (c>='A' && c<='Z' || c>='a' && c<='z' || c>='0' && c<='9'
                    || c=='-' || c=='_' || c=='.' || c=='~') id.append((char)c);
            else id.append('%').append(hex.charAt(c>>4)).append(hex.charAt(c&15));
        }
        return browse(ip,id.toString(),offset,limit);
    }

    private static int count(String text) throws IOException {
        if (!text.matches("[0-9]{1,9}")) throw new IOException("Sonos returned an invalid item count.");
        return Integer.parseInt(text);
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Library request cancelled.");
    }

    private static Page request(String ip,String id,int offset,int limit,boolean meta) throws IOException {
        if (id==null || id.isEmpty() || id.length()>8192 || offset<0 || limit<1 || limit>100)
            throw new IOException("Invalid library request.");
        checkInterrupted();
        Element page;
        try {
            page=soap(ip,DIRECTORY,"Browse","ObjectID",id,"BrowseFlag",
                    meta?"BrowseMetadata":"BrowseDirectChildren","Filter","*",
                    "StartingIndex",String.valueOf(offset),"RequestedCount",String.valueOf(limit),
                    "SortCriteria","");
        } catch (Sonos.ActionError e) {
            // Empty indexed categories and unmatched searches can also return
            // 'No such object' on older players. Preserve other speaker errors.
            if (!meta && e.getMessage().contains("UPnP 701)"))
                return new Page(Collections.emptyList(),0);
            throw e;
        }
        checkInterrupted();
        int returned=count(field(page,"NumberReturned")), total=count(field(page,"TotalMatches"));
        if (returned==0 && offset>=total) return new Page(Collections.emptyList(),total);
        if (returned==0 || returned>limit || returned>total-offset)
            throw new IOException("Sonos returned an incomplete library page.");
        Element list=parse(field(page,"Result")).getDocumentElement();
        List<Entry> rows=new ArrayList<>(returned);
        for (Node child=list.getFirstChild();child!=null;child=child.getNextSibling()) {
            if (!(child instanceof Element)) continue;
            if ("item".equals(child.getLocalName()) || "container".equals(child.getLocalName()))
                rows.add(entry(ip,(Element)child));
        }
        if (rows.size()!=returned) throw new IOException("The library page changed. Try again.");
        // Players often send fewer rows than requested, even before the last page.
        // The caller advances by the number received and uses total for pagination.
        return new Page(rows,total,optional(page,"UpdateID"));
    }

    private static Entry entry(String ip,Element tag) {
        String id=tag.getAttribute("id"), parent=tag.getAttribute("parentID");
        String type=optional(tag,"class");
        String lower=type.toLowerCase(Locale.ROOT);
        // Sonos often uses an item element for a folder, especially playlists.
        boolean folder=lower.startsWith("object.container") || "container".equals(tag.getLocalName())
                || lower.startsWith("object.item.playlistitem");
        String kind;
        if (!folder) kind="track";
        else if (lower.contains("playlist") || parent.equals(PLAYLISTS) || parent.equals(SAVED)) kind="playlist";
        else if (lower.contains(".album.") || lower.endsWith(".album") || parent.equals(ALBUMS)) kind="album";
        else if (lower.contains(".person") || parent.equals(ARTISTS) || parent.equals(ALBUM_ARTISTS)) kind="artist";
        else if (lower.contains(".genre") || parent.equals(GENRES)) kind="genre";
        else kind="folder";

        String title=first(optional(tag,"title"),"Untitled");
        String artist=first(optional(tag,"creator"),optional(tag,"artist"));
        if (!folder && "Various Artists".equalsIgnoreCase(artist)) artist=first(optional(tag,"artist"),artist);
        String album=optional(tag,"album");
        String art=artwork(ip,optional(tag,"albumArtURI"));
        String uri=optional(tag,"res");
        Element res=(Element)tag.getElementsByTagNameNS("*","res").item(0);
        int duration=res==null?-1:seconds(res.getAttribute("duration"));
        String track=optional(tag,"originalTrackNumber");
        int number=track.matches("[0-9]{1,6}")?Integer.parseInt(track):0;
        String meta=optional(tag,"resMD");
        if (!uri.isEmpty() && meta.isEmpty()) meta=didl(tag,res,id,parent,title,artist,album,type,uri);
        String date=first(optional(tag,"date"),optional(tag,"year"),optional(tag,"releaseDate"));
        int year=date.matches("(19|20)[0-9]{2}.*") ? Integer.parseInt(date.substring(0,4)):0;
        return new Entry(id,title,artist,album,art,uri,kind,folder,duration>0?duration:-1,number,meta,optional(tag,"genre"),year);
    }

    /** Keep the original resource and service descriptor, not the whole directory
     * response. The speaker resolves the original library URL on its own. */
    private static String didl(Element tag,Element res,String id,String parent,String title,String artist,
                               String album,String type,String uri) {
        String node=tag.getLocalName();
        NodeList descs=tag.getElementsByTagNameNS("*","desc");
        String service="RINCON_AssociatedZPUDN";
        for (int i=0;i<descs.getLength();i++) {
            Element d=(Element)descs.item(i);
            if ("cdudn".equals(d.getAttribute("id"))) { service=d.getTextContent(); break; }
        }
        String protocol=res.getAttribute("protocolInfo");
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                +" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                +"<"+node+" id=\""+escaped(id)+"\" parentID=\""+escaped(parent)+"\" restricted=\"true\">"
                +"<dc:title>"+escaped(title)+"</dc:title>"
                +(type.isEmpty()?"":"<upnp:class>"+escaped(type)+"</upnp:class>")
                +(artist.isEmpty()?"":"<dc:creator>"+escaped(artist)+"</dc:creator>")
                +(album.isEmpty()?"":"<upnp:album>"+escaped(album)+"</upnp:album>")
                +"<res"+(protocol.isEmpty()?"":" protocolInfo=\""+escaped(protocol)+"\"")+">"+escaped(uri)+"</res>"
                +"<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">"
                +escaped(service)+"</desc></"+node+"></DIDL-Lite>";
    }

    /** Queue and optionally start at the first new item. Never clear existing music. */
    static void play(Room leader,Entry entry,boolean enqueue) throws IOException {
        add(leader,entry,enqueue?0:1);
    }

    /** Start at a one-based position within the newly appended album or playlist. */
    static void play(Room leader,Entry parent,int startAt) throws IOException {
        if (startAt<1) throw new IOException("Choose a track to play.");
        add(leader,parent,startAt);
    }

    private static void add(Room room,Entry entry,int startAt) throws IOException {
        if (entry==null || !entry.playable || entry.uri.startsWith("plex:") || entry.uri.startsWith("wave-plex:")) throw new IOException("Open this item to choose a track.");
        if (room==null || !room.id.equals(room.coordinator))
            throw new IOException("Select a Sonos group before playing music.");
        checkInterrupted();
        // A group may have changed or an IP may have been reassigned while browsing.
        boolean current=false;
        for (Room r:topology(room.ip))
            if (room.id.equals(r.id) && r.id.equals(r.coordinator) && room.ip.equals(r.ip)) current=true;
        if (!current) throw new IOException("The Sonos group changed. Select a room again.");
        checkInterrupted();
        String uri=entry.uri, meta=entry.meta;
        // Albums may remain open across a room switch. A local playlist URI has
        // the original speaker's ID embedded in it. Point both URI fields at the
        // new coordinator while leaving service URLs and file paths untouched.
        int marker=uri.indexOf('#');
        if (marker>0 && uri.substring(0,marker).matches("x-rincon-playlist:RINCON_[A-Za-z0-9]{1,48}")
                && (uri.startsWith("#A:",marker) || uri.startsWith("#S:",marker))) {
            String target="x-rincon-playlist:"+room.id+uri.substring(marker);
            meta=meta.replace(escaped(uri),escaped(target));
            uri=target;
        }
        Element added=soap(room.ip,TRANSPORT,"AddURIToQueue","InstanceID","0",
                "EnqueuedURI",uri,"EnqueuedURIMetaData",meta,
                "DesiredFirstTrackNumberEnqueued","0","EnqueueAsNext","0");
        int first=count(field(added,"FirstTrackNumberEnqueued"));
        int size=count(field(added,"NumTracksAdded"));
        if (first<1 || size==0) throw new IOException("Sonos did not add any tracks.");
        if (startAt==0) return;
        if (startAt>size) throw new Queued("Tracks were added, but the chosen position changed.",null);
        try {
            playQueue(room.ip,room.id,first+startAt-1);
        } catch (IOException failed) {
            throw new Queued("Added to the queue. Start playback from the Sonos tab.",failed);
        }
    }
}
