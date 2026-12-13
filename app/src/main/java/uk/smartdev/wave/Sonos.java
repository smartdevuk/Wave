package uk.smartdev.wave;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/** Synchronous local Sonos controller. Only call from a background thread. */
public final class Sonos {
    private Sonos() {}

    static final String DIRECTORY = "ContentDirectory";
    static final String TRANSPORT = "AVTransport";
    private static final String RENDER = "RenderingControl";
    private static final String GROUP = "GroupRenderingControl";
    private static final String TOPOLOGY = "ZoneGroupTopology";
    private static final String DEVICE = "urn:schemas-upnp-org:device:ZonePlayer:1";
    private static final Pattern PLAYER_ID = Pattern.compile("RINCON_[a-zA-Z0-9]{1,48}");
    private static final int XML_LIMIT = 512 * 1024;

    public static final class Room {
        public final String id, name, ip, coordinator;

        public Room(String id, String name, String ip, String coordinator) {
            this.id = id;
            this.name = name;
            this.ip = ip;
            this.coordinator = coordinator;
        }
    }

    // Never resolve hostnames from multicast replies, manually entered addresses or group XML.
    static boolean privateIp(String ip) {
        if (ip == null || ip.length() < 7 || ip.length() > 15) return false;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3 || (part.length() > 1 && part.startsWith("0")))
                return false;
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < '0' || part.charAt(i) > '9') return false;
            }
            if (Integer.parseInt(part) > 255) return false;
        }
        int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
    }

    static boolean speakerReply(String response) {
        String message = response.toLowerCase(Locale.ROOT);
        return (message.startsWith("http/1.1 200") || message.startsWith("http/1.0 200"))
                && message.contains("uuid:rincon_")
                && message.contains(DEVICE.toLowerCase(Locale.ROOT));
    }

    /** Find seed addresses. A single successful topology query discovers the whole household. */
    public static List<String> discover(String phoneIPv4) throws IOException {
        if (!privateIp(phoneIPv4)) throw new IOException("Connect to your home Wi-Fi first.");
        InetAddress local = InetAddress.getByName(phoneIPv4);
        NetworkInterface wifi = NetworkInterface.getByInetAddress(local);
        if (wifi == null) throw new IOException("Join the same Wi-Fi as your speakers, then search again.");
        byte[] request = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                + "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: " + DEVICE + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        DatagramPacket query = new DatagramPacket(request, request.length,
                InetAddress.getByName("239.255.255.250"), 1900);
        Set<String> found = new LinkedHashSet<>();
        try (MulticastSocket socket = new MulticastSocket(null)) {
            socket.bind(new InetSocketAddress(local, 0));
            socket.setNetworkInterface(wifi);
            socket.setTimeToLive(2);
            byte[] buf = new byte[4096];
            // Repeat after one response window to tolerate lost Wi-Fi multicast packets.
            for (int attempt = 0; attempt < 2; attempt++) {
                socket.send(query);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                while (found.size() < 64) {
                    long remaining = until - System.nanoTime();
                    if (remaining <= 0) break;
                    socket.setSoTimeout((int) TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    try {
                        socket.receive(packet);
                    } catch (SocketTimeoutException done) {
                        break;
                    }
                    // A forged LOCATION cannot redirect a query to a different machine.
                    String ip = packet.getAddress().getHostAddress();
                    if (privateIp(ip) && !ip.equals(phoneIPv4) &&
                            speakerReply(new String(buf, 0, packet.getLength(), StandardCharsets.US_ASCII)))
                        found.add(ip);
                }
                if (!found.isEmpty()) break;
            }
        }
        return new ArrayList<>(found);
    }

    public static List<Room> topology(String ip) throws IOException {
        Element response = soap(ip, TOPOLOGY, "GetZoneGroupState");
        Document doc = parse(field(response, "ZoneGroupState"));
        NodeList groups = doc.getElementsByTagNameNS("*", "ZoneGroup");
        List<Room> rooms = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < groups.getLength(); i++) {
            Element group = (Element) groups.item(i);
            String coordinator = group.getAttribute("Coordinator");
            if (!PLAYER_ID.matcher(coordinator).matches()) continue;
            // Only direct room members. Never split a stereo pair or Beam surround setup.
            for (Node node = group.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element) || !"ZoneGroupMember".equals(node.getLocalName())) continue;
                Element member = (Element) node;
                if (flag(member, "Invisible") || flag(member, "IsZoneBridge") || flag(member, "IsSatellite"))
                    continue;
                String id = member.getAttribute("UUID");
                if (!PLAYER_ID.matcher(id).matches()) continue;
                URI location;
                try {
                    location = new URI(member.getAttribute("Location"));
                } catch (URISyntaxException malformed) {
                    continue;
                }
                String address = location.getHost();
                if (!"http".equalsIgnoreCase(location.getScheme()) || location.getPort() != 1400 ||
                        location.getRawUserInfo() != null || !privateIp(address) || !ids.add(id)) continue;
                String name = member.getAttribute("ZoneName").trim();
                rooms.add(new Room(id, name.isEmpty() ? address : name, address, coordinator));
            }
        }
        Collections.sort(rooms, (a, b) -> {
            int diff = a.name.compareToIgnoreCase(b.name);
            return diff != 0 ? diff : a.id.compareTo(b.id);
        });
        return rooms;
    }

    private static boolean flag(Element member, String attr) {
        String value = member.getAttribute(attr);
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    public static int volume(String ip) throws IOException {
        return level(soap(ip, RENDER, "GetVolume", "InstanceID", "0", "Channel", "Master"));
    }

    public static void volume(String ip, int value) throws IOException {
        soap(ip, RENDER, "SetVolume", "InstanceID", "0", "Channel", "Master",
                "DesiredVolume", boundedVolume(value));
    }

    public static int groupVolume(String ip) throws IOException {
        return level(soap(ip, GROUP, "GetGroupVolume", "InstanceID", "0"));
    }

    /** The snapshot lets Sonos preserve relative room levels when the group slider moves. */
    public static void groupVolume(String ip, int value) throws IOException {
        soap(ip, GROUP, "SnapshotGroupVolume", "InstanceID", "0");
        soap(ip, GROUP, "SetGroupVolume", "InstanceID", "0", "DesiredVolume", boundedVolume(value));
    }

    public static int adjustGroup(String ip, int delta) throws IOException {
        soap(ip, GROUP, "SnapshotGroupVolume", "InstanceID", "0");
        int adjustment=Math.max(-100,Math.min(100,delta));
        Element response=soap(ip, GROUP, "SetRelativeGroupVolume", "InstanceID", "0",
                "Adjustment", Integer.toString(adjustment));
        return Math.min(100,Math.max(0,number(field(response, "NewVolume"))));
    }

    private static int level(Element response) throws IOException {
        String value = field(response, "CurrentVolume");
        if (!value.matches("[0-9]{1,3}") || Integer.parseInt(value) > 100)
            throw new IOException("Sonos returned an invalid volume.");
        return Integer.parseInt(value);
    }

    private static String boundedVolume(int value) {
        return Integer.toString(Math.max(0, Math.min(100, value)));
    }

    public static void join(String ip, String coordinatorId) throws IOException {
        if (coordinatorId == null || !PLAYER_ID.matcher(coordinatorId).matches())
            throw new IOException("Invalid Sonos group.");
        setUri(ip, "x-rincon:" + coordinatorId, "");
    }

    public static void leave(String ip) throws IOException {
        soap(ip, TRANSPORT, "BecomeCoordinatorOfStandaloneGroup", "InstanceID", "0");
    }

    private static final String RADIO_METADATA =
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
            + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
            + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
            + "<item id=\"R:0/0/0\" parentID=\"R:0/0\" restricted=\"true\">"
            + "<dc:title>SoYes</dc:title><upnp:class>object.item.audioItem.audioBroadcast</upnp:class>"
            + "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">"
            + "SA_RINCON65031_</desc></item></DIDL-Lite>";

    /** Replace the coordinator's source with a live, non-seekable local radio stream. */
    public static void play(String ip, String httpUrl) throws IOException {
        URI url;
        try {
            url = new URI(httpUrl);
        } catch (URISyntaxException malformed) {
            throw new IOException("Invalid stream address.");
        }
        if (!"http".equalsIgnoreCase(url.getScheme()) || !privateIp(url.getHost())
                || url.getRawUserInfo() != null || url.getPort() < 1 || url.getPort() > 65535
                || url.getRawFragment() != null)
            throw new IOException("The audio stream must be on the local network.");
        setUri(ip, "x-rincon-mp3radio:" + url.getRawSchemeSpecificPart(), RADIO_METADATA);
        resume(ip);
    }

    private static void setUri(String ip, String uri, String metadata) throws IOException {
        soap(ip, TRANSPORT, "SetAVTransportURI", "InstanceID", "0", "CurrentURI", uri,
                "CurrentURIMetaData", metadata);
    }

    public static String currentUri(String ip) throws IOException {
        return field(soap(ip, TRANSPORT, "GetMediaInfo", "InstanceID", "0"), "CurrentURI");
    }

    public static String state(String ip) throws IOException {
        return field(soap(ip, TRANSPORT, "GetTransportInfo", "InstanceID", "0"), "CurrentTransportState");
    }

    public static void stop(String ip) throws IOException {
        soap(ip, TRANSPORT, "Stop", "InstanceID", "0");
    }

    public static void resume(String ip) throws IOException {
        soap(ip, TRANSPORT, "Play", "InstanceID", "0", "Speed", "1");
    }

    // Sonos rendering controls live on each room, independent of its group coordinator.
    public static boolean muted(String ip) throws IOException {
        return number(field(soap(ip, RENDER, "GetMute", "InstanceID", "0",
                "Channel", "Master"), "CurrentMute")) != 0;
    }

    public static void muted(String ip, boolean mute) throws IOException {
        soap(ip, RENDER, "SetMute", "InstanceID", "0", "Channel", "Master",
                "DesiredMute", mute ? "1" : "0");
    }

    private static int number(String value) throws IOException {
        if ("true".equalsIgnoreCase(value)) return 1;
        if ("false".equalsIgnoreCase(value)) return 0;
        try { return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw new IOException("Unexpected Sonos setting."); }
    }

    public static boolean isBeam(String ip) throws IOException {
        if (!privateIp(ip)) throw new IOException("Use the speaker's private IPv4 address.");
        URL url = new URL("http", ip, 1400, "/xml/device_description.xml");
        HttpURLConnection http = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        try {
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(1800);
            http.setReadTimeout(3000);
            if (http.getResponseCode() != 200) throw new IOException("Could not read speaker model.");
            try (InputStream in = http.getInputStream()) {
                Element root = parse(read(in)).getDocumentElement();
                String model = optional(root, "modelName").toLowerCase(Locale.ROOT)
                        .replaceFirst("^sonos\\s+", "").trim();
                return model.matches("(beam|arc|ray|playbar|playbase)([ (].*)?")
                        || optional(root, "modelNumber").matches("S(14|31)");
            }
        } finally {
            http.disconnect();
        }
    }

    private static Element eqRequest(String ip, String name, String value) throws IOException {
        if (value == null) return soap(ip, RENDER, "GetEQ", "InstanceID", "0", "EQType", name);
        return soap(ip, RENDER, "SetEQ", "InstanceID", "0", "EQType", name, "DesiredValue", value);
    }

    // Newer bars separate the speech toggle from the 1–4 intensity. Only fall back on
    // an explicit protocol rejection, never after a timeout or loss of the connection.
    private static Element eq(String ip, String name, String value) throws IOException {
        if ("NightMode".equals(name)) return eqRequest(ip,name,value);
        if (!"DialogLevel".equals(name)) throw new IOException("Unknown Sonos audio control.");
        try {
            return eqRequest(ip,"SpeechEnhanceEnabled",value);
        } catch (ActionError rejected) {
            return eqRequest(ip,"DialogLevel",value);
        }
    }

    public static int tone(String ip, String name) throws IOException {
        if ("Bass".equals(name) || "Treble".equals(name))
            return number(field(soap(ip, RENDER, "Get" + name, "InstanceID", "0"), "Current" + name));
        if ("Loudness".equals(name))
            return number(field(soap(ip, RENDER, "GetLoudness", "InstanceID", "0",
                    "Channel", "Master"), "CurrentLoudness"));
        return number(field(eq(ip,name,null), "CurrentValue")) == 0 ? 0 : 1;
    }

    public static void tone(String ip, String name, int value) throws IOException {
        String on = value > 0 ? "1" : "0";
        if ("Bass".equals(name) || "Treble".equals(name)) {
            soap(ip, RENDER, "Set" + name, "InstanceID", "0", "Desired" + name,
                    Integer.toString(Math.max(-10,Math.min(10,value))));
        } else if ("Loudness".equals(name)) {
            soap(ip, RENDER, "SetLoudness", "InstanceID", "0", "Channel", "Master", "DesiredLoudness", on);
        } else {
            eq(ip,name,on);
        }
    }

    private static String validId(String id) throws IOException {
        if (id == null || !PLAYER_ID.matcher(id).matches()) throw new IOException("Invalid Sonos room.");
        return id;
    }

    public static void tv(String ip, String roomId) throws IOException {
        setUri(ip, "x-sonos-htastream:" + validId(roomId) + ":spdif", "");
    }

    public static void pause(String ip) throws IOException {
        soap(ip, TRANSPORT, "Pause", "InstanceID", "0");
    }

    public static void previous(String ip) throws IOException {
        soap(ip, TRANSPORT, "Previous", "InstanceID", "0");
    }

    public static void next(String ip) throws IOException {
        soap(ip, TRANSPORT, "Next", "InstanceID", "0");
    }

    private static String clock(int seconds) {
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    static int seconds(String value) {
        if (!value.matches("[0-9]{1,5}:[0-5]\\d:[0-5]\\d(?:\\.\\d+)?")) return -1;
        String[] parts = value.split("[:.]");
        return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60 + Integer.parseInt(parts[2]);
    }

    public static void seek(String ip, int seconds) throws IOException {
        soap(ip, TRANSPORT, "Seek", "InstanceID", "0", "Unit", "REL_TIME",
                "Target", clock(Math.max(0,seconds)));
    }

    /** The speaker owns this timer and can finish it while the phone is offline. Zero cancels. */
    public static void sleep(String ip, int seconds) throws IOException {
        if (seconds < 0 || seconds > 86399) throw new IOException("Choose a timer shorter than 24 hours.");
        soap(ip, TRANSPORT, "ConfigureSleepTimer", "InstanceID", "0", "NewSleepTimerDuration",
                seconds == 0 ? "" : clock(seconds));
    }

    public static int sleep(String ip) throws IOException {
        String left = field(soap(ip, TRANSPORT, "GetRemainingSleepTimerDuration", "InstanceID","0"),
                "RemainingSleepTimerDuration");
        if (left.isEmpty()) return 0;
        int n = seconds(left);
        if (n < 0) throw new IOException("Sonos returned an invalid remaining time.");
        return n;
    }

    // Sonos combines shuffle and repeat in one play mode. In particular
    // SHUFFLE means repeat-all, while SHUFFLE_NOREPEAT plays through once.
    enum QueueMode {
        NORMAL, REPEAT_ALL, REPEAT_ONE, SHUFFLE_NOREPEAT, SHUFFLE, SHUFFLE_REPEAT_ONE;
        boolean shuffled(){return this==SHUFFLE_NOREPEAT || this==SHUFFLE || this==SHUFFLE_REPEAT_ONE;}
        QueueMode withShuffle(boolean enabled){
            switch(this){
                case REPEAT_ALL:case SHUFFLE:return enabled?SHUFFLE:REPEAT_ALL;
                case REPEAT_ONE:case SHUFFLE_REPEAT_ONE:return enabled?SHUFFLE_REPEAT_ONE:REPEAT_ONE;
                default:return enabled?SHUFFLE_NOREPEAT:NORMAL;
            }
        }
    }
    static QueueMode queueMode(String ip) throws IOException {
        String mode=field(soap(ip,TRANSPORT,"GetTransportSettings","InstanceID","0"),"PlayMode");
        try{return QueueMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));}
        catch(IllegalArgumentException unknown){throw new IOException("Unrecognised Sonos play mode.");}
    }
    /** Never reload, seek, reorder or clear a queue to change the shuffle flag.
     * Read repeat again in case another controller has changed it since polling. */
    static QueueMode shuffleQueue(Room room,boolean enabled) throws IOException {
        if(room==null || !validId(room.id).equals(room.coordinator))throw new IOException("Group changed.");
        QueueMode before=queueMode(room.ip);
        QueueMode desired=before.withShuffle(enabled);
        if(!("x-rincon-queue:"+room.id+"#0").equalsIgnoreCase(currentUri(room.ip)))
            throw new IOException("The speaker has changed source.");
        if(desired==before)return before;
        soap(room.ip,TRANSPORT,"SetPlayMode","InstanceID","0","NewPlayMode",desired.name());
        // Some controllers respond successfully even when the mode was not applied.
        return queueMode(room.ip);
    }

    public static final class Now {
        public String title="", artist="", album="", art="", uri="", trackUri="", state="";
        public int position=-1, duration=-1, track=0, tracks=0;
        QueueMode queueMode;
        public Now() {}
    }

    static String optional(Element element, String name) {
        if (element == null) return "";
        NodeList values = element.getElementsByTagNameNS("*",name);
        if (values.getLength() == 0) return "";
        String value = values.item(0).getTextContent().trim();
        return "NOT_IMPLEMENTED".equals(value) ? "" : value;
    }

    private static Element didl(String metadata) {
        if (!metadata.startsWith("<")) return null;
        try { return parse(metadata).getDocumentElement(); }
        catch (IOException e) { return null; } // Some sources send no metadata or an invalid XML fragment.
    }

    static String first(String... options) {
        for (String value:options) if (value!=null && !value.trim().isEmpty()) return value.trim();
        return "";
    }

    static String artwork(String ip, String raw) {
        if (raw.isEmpty()) return "";
        if (raw.startsWith("//")) return "";
        if (raw.startsWith("/")) return "http://" + ip + ":1400" + raw;
        try {
            URI uri = new URI(raw);
            if (uri.getRawUserInfo()!=null || uri.getHost()==null) return "";
            if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) return raw;
        } catch (URISyntaxException ignored) {}
        return "";
    }

    private static void streamTags(Now now, String data) {
        if (data.isEmpty() || data.startsWith("x-sonos") || data.startsWith("ZPSTR_")) return;
        int boundary=data.indexOf(" - ");
        if (data.contains("TYPE=SNG|")) {
            for (String part : data.split("\\|")) {
                if (part.startsWith("TITLE ")) now.title=first(part.substring(6),now.title);
                if (part.startsWith("ARTIST ")) now.artist=first(part.substring(7),now.artist);
                if (part.startsWith("ALBUM ")) now.album=first(part.substring(6),now.album);
            }
        } else if (boundary>0) {
            now.artist=data.substring(0,boundary).trim();
            now.title=data.substring(boundary+3).trim();
        } else if (!data.contains("://") && !data.contains("TYPE=")) {
            now.title=data;
        }
    }

    public static Now now(String ip) throws IOException {
        Now n = new Now();
        n.state=state(ip);
        Element source=soap(ip,TRANSPORT,"GetMediaInfo","InstanceID","0");
        n.uri=optional(source,"CurrentURI");
        String count=optional(source,"NrTracks");
        n.tracks=count.matches("[0-9]{1,8}")?Integer.parseInt(count):0;
        Element media=didl(optional(source,"CurrentURIMetaData"));
        Element track=null;
        boolean tv=n.uri.startsWith("x-sonos-htastream:");
        if (!"NO_MEDIA_PRESENT".equals(n.state) && !tv) {
            Element pos=soap(ip,TRANSPORT,"GetPositionInfo","InstanceID","0");
            n.position=seconds(optional(pos,"RelTime"));
            n.duration=seconds(optional(pos,"TrackDuration"));
            if (n.duration <= 0) n.duration=-1;
            String index=optional(pos,"Track");
            n.track=index.matches("[0-9]{1,8}") ? Integer.parseInt(index) : 0;
            n.trackUri=optional(pos,"TrackURI");
            track=didl(optional(pos,"TrackMetaData"));
        }
        // Some publishers send a signed media URL in place of the title.
        for (String label : new String[]{optional(track,"title"),optional(media,"title")}) {
            if (!label.isEmpty() && !label.contains("://") && !label.equals(n.uri) && !label.equals(n.trackUri)) {
                n.title=label;
                break;
            }
        }
        n.artist=first(optional(track,"creator"),optional(track,"artist"),optional(media,"creator"),
                optional(media,"artist"));
        n.album=first(optional(track,"album"),optional(media,"album"));
        n.art=artwork(ip,first(optional(track,"albumArtURI"),optional(media,"albumArtURI")));
        if (n.duration<=0) streamTags(n,optional(track,"streamContent"));
        if (tv || n.trackUri.startsWith("x-sonos-htastream:")) {
            n.title="TV"; n.artist=""; n.album=""; n.art="";
        }
        return n;
    }

    public static final class Item {
        public final String title, subtitle, art, uri, meta;
        public final int index;
        final String artist, album;
        final int duration;
        /** FV:2 entries can reference a browsable collection without a playable URI. */
        final String referenceTitle, feed, musicId;
        final boolean podcast, shortcut;
        public Item(String title, String subtitle, String art, String uri, String meta, int index) {
            this(title,subtitle,art,uri,meta,index,subtitle,"",-1);
        }
        Item(String title,String subtitle,String art,String uri,String meta,int index,
             String artist,String album,int duration) {
            this(title,subtitle,art,uri,meta,index,artist,album,duration,null,null);
        }
        private Item(String title, String subtitle, String art, String uri, String meta, int index,
                     String artist,String album,int duration,Element wrapper,Element inner) {
            this.title=first(title); this.subtitle=first(subtitle); this.art=first(art);
            this.uri=first(uri); this.meta=first(meta); this.index=index;
            this.artist=first(artist); this.album=first(album); this.duration=duration;
            if (wrapper==null) {
                referenceTitle=this.title; feed=musicId=""; podcast=shortcut=false;
                return;
            }
            // r:resMD carries the real service object. Its element may be <item> even
            // for a folder. The outer ID (e.g. FV:2/7) is only the shortcut's index.
            Element object=inner;
            if (inner!=null && "DIDL-Lite".equals(inner.getLocalName())) {
                for(Node n=inner.getFirstChild();n!=null;n=n.getNextSibling()) {
                    if(n instanceof Element){ object=(Element)n; break; }
                }
            }
            String id=first(object==null?"":object.getAttribute("id"),wrapper.getAttribute("id"));
            // Some services substitute a signed URL for a missing title. Never
            // send a transport URL or feed token as a podcast directory query.
            referenceTitle=first(displayName(optional(inner,"title")),displayName(this.title));
            String type=first(optional(inner,"class"),optional(wrapper,"class")).toLowerCase(Locale.ROOT);
            boolean folder=type.startsWith("object.container") || type.startsWith("object.item.playlistitem")
                    || "container".equals(wrapper.getLocalName())
                    || object!=null && "container".equals(object.getLocalName());
            shortcut=this.uri.isEmpty() || "shortcut".equalsIgnoreCase(optional(wrapper,"type"));
            musicId=musicFolder(id,this.uri,folder);
            String link=this.uri.toLowerCase(Locale.ROOT);
            // Percent escapes appear in Spotify object IDs and BBC Sounds URNs.
            // Decode for classification only, never rewrite the signed transport URI.
            String identity=(id.toLowerCase(Locale.ROOT)+" "+link).replace("%25","%")
                    .replace("%3a",":").replace("%7e","~").replace("%2f","/");
            String description=first(optional(wrapper,"description"),optional(inner,"description")).toLowerCase(Locale.ROOT);
            String path=link.split("[?#]",2)[0];
            boolean episode=type.contains("episode") || identity.contains(":episode:") ||
                    identity.contains("ondemand~playable~") || description.equals("podcast episode") ||
                    path.matches(".*\\.(mp3|m4a|ogg|aac|opus|wav|flac|mp4)");
            String rss=first(optional(inner,"feedUrl"),optional(wrapper,"feedUrl"),
                    optional(inner,"feedURL"),optional(wrapper,"feedURL"),
                    optional(inner,"rssUrl"),optional(wrapper,"rssUrl"),
                    optional(inner,"rssURL"),optional(wrapper,"rssURL"));
            Element res=(Element)wrapper.getElementsByTagNameNS("*","res").item(0);
            String format=res==null?"":res.getAttribute("protocolInfo").toLowerCase(Locale.ROOT);
            if (rss.isEmpty() && (path.endsWith(".rss") || path.endsWith(".xml") ||
                    format.contains("application/rss+xml") || format.contains("application/atom+xml") ||
                    path.endsWith(".atom") || path.endsWith("/feed") || path.endsWith("/rss")))
                rss=this.uri;
            feed=episode?"":publicFeed(rss);
            boolean identifier=identity.contains("spotify:show:") || identity.contains(":radio:brand:") ||
                    identity.contains("ondemand~container~") || identity.contains(":podcast:") ||
                    link.matches("x-sonosapi-(stream|radio):p[0-9]+([?].*)?");
            boolean label=description.contains("podcast") || description.equals("show") ||
                    description.equals("series") || type.contains("podcast") ||
                    (shortcut || folder) && referenceTitle.toLowerCase(Locale.ROOT).contains("podcast");
            podcast=musicId.isEmpty() && !episode && (!feed.isEmpty() || identifier ||
                    label && (shortcut || folder || !type.startsWith("object.item.audioitem")));
        }
        private String displayName(String text) {
            String lower=text.toLowerCase(Locale.ROOT);
            if (text.equals(uri) || text.contains("://") || lower.contains("%3a%2f%2f") ||
                    lower.startsWith("x-sonos") || lower.startsWith("x-rincon")) return "";
            return text;
        }
        private static String publicFeed(String value) {
            if (value.isEmpty()) return "";
            try { return episodeAddress(value).toASCIIString(); }
            catch (IOException ignored) { return ""; }
        }
        private static String musicFolder(String id,String uri,boolean folder) {
            if (id.startsWith("SQ:") || folder && (id.startsWith("A:") || id.startsWith("S:"))) return id;
            if (uri.matches("file:///jffs/settings/savedqueues\\.rsq#[0-9]+"))
                return "SQ:"+uri.substring(uri.indexOf('#')+1);
            if (uri.startsWith("x-rincon-playlist:") && uri.contains("#")) {
                id=uri.substring(uri.indexOf('#')+1);
                if (id.startsWith("A:") || id.startsWith("SQ:") || id.startsWith("S:")) return id;
            }
            return "";
        }
    }

    public static List<Item> queue(String ip) throws IOException { return browse(ip,"Q:0"); }
    public static List<Item> favourites(String ip) throws IOException { return browse(ip,"FV:2"); }
    public static List<Item> radios(String ip) throws IOException { return browse(ip,"R:0/0"); }

    /** Returned indexes are one-based Sonos transport positions, even when the
     * page begins in the middle of a queue. Browse offsets are zero-based. */
    static final class QueuePage {
        final List<Item> items;
        final int total;
        final String version;
        QueuePage(List<Item> items,int total,String version){
            this.items=items;this.total=total;this.version=version;
        }
    }
    static QueuePage queuePage(String ip,int offset,int count) throws IOException {
        if(offset<0 || offset>100000 || count<1 || count>64)
            throw new IOException("Invalid queue range.");
        return browse(ip,"Q:0",offset,count);
    }
    private static final int PREVIEW_SIZE=10;
    private static int previewOffset(int track,int total){
        // Keep the previous track within reach. At the end, fill the remaining
        // spaces with earlier tracks instead of shrinking the preview.
        int offset=Math.max(0,track-2);
        return total>=track ? Math.min(offset,Math.max(0,total-PREVIEW_SIZE)) : offset;
    }
    static QueuePage queuePreview(String ip,int track,int totalHint) throws IOException {
        if(track<1 || track>100000)throw new IOException("Invalid queue position.");
        int offset=previewOffset(track,totalHint);
        // GetMediaInfo may omit NrTracks or the queue may have changed since
        // polling. Trust Browse and retry once if the window needs to shift.
        for(int attempt=0;attempt<2;attempt++){
            QueuePage page=queuePage(ip,offset,PREVIEW_SIZE);
            if(page.total<track)break;
            int corrected=previewOffset(track,page.total);
            if(corrected==offset)return page;
            offset=corrected;
        }
        throw new IOException("The queue changed. Refresh and try again.");
    }
    private static List<Item> browse(String ip,String source) throws IOException {
        return browse(ip,source,0,10000).items;
    }
    private static QueuePage browse(String ip,String source,int offset,int count) throws IOException {
        List<Item> rows = new ArrayList<>();
        int start=offset, total=-1;
        String version="";
        while (total<0 || start<total && rows.size()<count) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Loading cancelled.");
            int requested=Math.min(64,count-rows.size());
            Element page=soap(ip,DIRECTORY,"Browse","ObjectID",source,"BrowseFlag","BrowseDirectChildren",
                    "Filter","*","StartingIndex",Integer.toString(start),"RequestedCount",Integer.toString(requested),"SortCriteria","");
            String update=optional(page,"UpdateID");
            if (!version.isEmpty() && !version.equals(update)) throw new IOException("The list changed. Refresh and try again.");
            version=update;
            int returned=number(field(page,"NumberReturned"));
            int latest=number(field(page,"TotalMatches"));
            if(total!=-1 && latest!=total)throw new IOException("The list changed. Refresh and try again.");
            total=latest;
            if(total<0 || total>(count==10000?10000:100000)) throw new IOException("Invalid Sonos list size.");
            if(start>=total && returned==0)break;
            if(returned<=0 || returned>requested || returned>total-start)
                throw new IOException("Sonos returned an incomplete list.");
            Element list=parse(field(page,"Result")).getDocumentElement();
            int previous=rows.size();
            for (Node child=list.getFirstChild(); child!=null; child=child.getNextSibling()) {
                if (!(child instanceof Element) || !("item".equals(child.getLocalName()) ||
                        "container".equals(child.getLocalName()))) continue;
                Element tag=(Element) child;
                String meta=optional(tag,"resMD");
                Element inner=didl(meta);
                String resource=first(optional(tag,"res"),optional(inner,"res"));
                String title=first(optional(tag,"title"),optional(inner,"title"),"Untitled");
                String subtitle=first(optional(tag,"description"),optional(tag,"creator"),optional(tag,"artist"),
                        optional(inner,"creator"),optional(tag,"album"));
                String art=artwork(ip,first(optional(tag,"albumArtURI"),optional(inner,"albumArtURI")));
                if ("R:0/0".equals(source) || optional(tag,"class").contains("audioBroadcast")
                        || optional(inner,"class").contains("audioBroadcast")) {
                    if (resource.startsWith("http://")) resource="x-rincon-mp3radio:"+resource.substring(5);
                    if (meta.isEmpty()) meta=RADIO_METADATA.replace("<dc:title>SoYes</dc:title>",
                            "<dc:title>"+escaped(title)+"</dc:title>");
                }
                String artist=first(optional(tag,"creator"),optional(tag,"artist"),optional(inner,"creator"),optional(inner,"artist"));
                String album=first(optional(tag,"album"),optional(inner,"album"));
                Element res=(Element)tag.getElementsByTagNameNS("*","res").item(0);
                int duration=res==null?-1:seconds(res.getAttribute("duration"));
                rows.add(new Item(title,subtitle,art,resource,meta,offset+rows.size()+1,
                        artist,album,duration,"FV:2".equals(source)?tag:null,inner));
            }
            if (rows.size()-previous != returned) throw new IOException("Sonos returned an incomplete list.");
            start+=returned;
        }
        return new QueuePage(rows,total,version);
    }

    static boolean queues(Item item) {
        String uri=item.uri.toLowerCase(Locale.ROOT);
        String type=optional(didl(item.meta),"class");
        return uri.startsWith("x-rincon-cpcontainer:") || uri.startsWith("x-rincon-playlist:") ||
                uri.startsWith("file:///jffs/settings/savedqueues.rsq#") ||
                type.startsWith("object.container") || type.startsWith("object.item.playlistItem");
    }

    /** Play a radio favourite directly. Albums and playlists are appended, preserving earlier queue items. */
    public static void playItem(String ip, String roomId, Item item) throws IOException {
        if (item==null || item.uri.isEmpty()) throw new IOException("This item has no playable address.");
        if (queues(item)) {
            validId(roomId);
            Element result=soap(ip,TRANSPORT,"AddURIToQueue","InstanceID","0","EnqueuedURI",item.uri,
                    "EnqueuedURIMetaData",item.meta,"DesiredFirstTrackNumberEnqueued","0","EnqueueAsNext","0");
            int firstTrack=number(field(result,"FirstTrackNumberEnqueued"));
            if (firstTrack<1 || "0".equals(optional(result,"NumTracksAdded")))
                throw new IOException("Sonos could not add playable tracks.");
            playQueue(ip,roomId,firstTrack);
        } else {
            setUri(ip,item.uri,item.meta);
            resume(ip);
        }
    }

    private static String index(int position) throws IOException {
        if (position<1 || position>=Integer.MAX_VALUE) throw new IOException("Invalid queue position.");
        return Integer.toString(position);
    }

    public static void playQueue(String ip,String roomId,int position) throws IOException {
        String target=index(position);
        setUri(ip,"x-rincon-queue:"+validId(roomId)+"#0","");
        soap(ip,TRANSPORT,"Seek","InstanceID","0","Unit","TRACK_NR","Target",target);
        resume(ip);
    }

    public static void removeQueue(String ip,int position) throws IOException {
        soap(ip,TRANSPORT,"RemoveTrackRangeFromQueue","InstanceID","0","UpdateID","0",
                "StartingIndex",index(position),"NumberOfTracks","1");
    }

    public static void clearQueue(String ip) throws IOException {
        soap(ip,TRANSPORT,"RemoveAllTracksFromQueue","InstanceID","0");
    }

    public static void moveQueue(String ip,int from,int to) throws IOException {
        String start=index(from);
        index(to);
        if (from==to) return;
        // InsertBefore uses the original list, before removing the source item.
        soap(ip,TRANSPORT,"ReorderTracksInQueue","InstanceID","0","StartingIndex",start,
                "NumberOfTracks","1","InsertBefore",index(to>from ? to+1 : to),"UpdateID","0");
    }

    private static URI episodeAddress(String address) throws IOException {
        if (address==null || address.length()>16384) throw new IOException("Invalid episode address.");
        try {
            URI uri=new URI(address);
            String host=uri.getHost();
            if (host==null || (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getRawUserInfo()!=null || uri.getPort()>65535 || uri.getPort()==0)
                throw new IOException("Sonos needs an HTTP or HTTPS episode link.");
            host=host.toLowerCase(Locale.ROOT).replaceFirst("\\.$","");
            if (host.equals("localhost") || host.endsWith(".local") || host.endsWith(".localhost") || !host.contains(".")
                    || host.startsWith("[") || host.matches("[0-9.]+") && (!host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")
                    || privateIp(host) || host.startsWith("169.254.") || host.startsWith("127.") || host.startsWith("0.")))
                throw new IOException("Direct playback needs a public podcast link.");
            return uri;
        } catch (URISyntaxException e) { throw new IOException("Invalid episode address."); }
    }

    /** Send a seekable file URI, not a radio station, so the speaker can report a podcast position. */
    public static void playPodcast(String ip,String url,String title,String show,String art) throws IOException {
        URI uri=episodeAddress(url);
        String path=uri.getPath().toLowerCase(Locale.ROOT);
        String mime=path.endsWith(".aac")?"audio/aac":path.endsWith(".m4a") || path.endsWith(".mp4")?"audio/mp4":"audio/mpeg";
        podcastUri(ip,uri.toASCIIString(),mime,title,show,art);
    }

    /** Only app-generated private file endpoints can enter this path. */
    static void playRelayedPodcast(String ip,String phone,String link,String mime,String title,String show) throws IOException {
        if (!privateIp(phone) || link==null || !link.startsWith("http://"+phone+":")
                || !link.substring(("http://"+phone+":").length()).matches("[0-9]{1,5}/[a-f0-9]{32}[.][a-z0-9]{2,5}")
                || mime==null || !mime.matches("audio/[a-z0-9-]+"))
            throw new IOException("Invalid local episode.");
        podcastUri(ip,link,mime,title,show,"");
    }

    private static void podcastUri(String ip,String link,String mime,String title,String show,String art) throws IOException {
        String music=first(show);
        String image="";
        if (art!=null && !art.isEmpty()) {
            try { image="<upnp:albumArtURI>"+escaped(episodeAddress(art).toASCIIString())+"</upnp:albumArtURI>"; }
            catch (IOException ignored) { /* Missing artwork should not block playback. */ }
        }
        String meta="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                +" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                +"<item id=\"1\" parentID=\"0\" restricted=\"true\"><dc:title>"+escaped(first(title,"Podcast"))+"</dc:title>"
                +"<dc:creator>"+escaped(music)+"</dc:creator><upnp:album>"+escaped(music)+"</upnp:album>"+image
                +"<upnp:class>object.item.audioItem.musicTrack</upnp:class>"
                +"<res protocolInfo=\"http-get:*:"+mime+":*\">"+escaped(link)+"</res>"
                +"<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">RINCON_AssociatedZPUDN</desc>"
                +"</item></DIDL-Lite>";
        setUri(ip,link,meta);
        resume(ip);
    }

    static String escaped(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    static final class ActionError extends IOException {
        private static final long serialVersionUID = 1L;
        ActionError(String message) { super(message); }
    }

    static Element soap(String ip, String service, String action, String... args)
            throws IOException {
        if (!privateIp(ip)) throw new IOException("Use the speaker's private IPv4 address.");
        String namespace = "urn:schemas-upnp-org:service:" + service + ":1";
        StringBuilder body = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:")
                .append(action).append(" xmlns:u=\"").append(namespace).append("\">");
        for (int i = 0; i < args.length; i += 2) {
            body.append('<').append(args[i]).append('>').append(escaped(args[i + 1]))
                    .append("</").append(args[i]).append('>');
        }
        body.append("</u:").append(action).append("></s:Body></s:Envelope>");
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        String path = (TOPOLOGY.equals(service) ? "/" : DIRECTORY.equals(service) ? "/MediaServer/" : "/MediaRenderer/") + service + "/Control";
        URL endpoint = new URL("http", ip, 1400, path);
        HttpURLConnection http = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        try {
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(1800);
            http.setReadTimeout(3000);
            http.setRequestMethod("POST");
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(payload.length);
            http.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            http.setRequestProperty("SOAPAction", "\"" + namespace + "#" + action + "\"");
            try (OutputStream out = http.getOutputStream()) {
                out.write(payload);
            }
            int status = http.getResponseCode();
            if (status != 200) {
                String code = "";
                try (InputStream err = http.getErrorStream()) {
                    if (err != null) {
                        Element root = parse(read(err)).getDocumentElement();
                        String detail = field(root, "errorCode");
                        if (detail.matches("[0-9]{1,5}")) code = ", UPnP " + detail;
                    }
                } catch (IOException ignored) {
                    // Non-XML HTTP errors still have a useful status code.
                }
                String message="Sonos " + action + " failed (HTTP " + status + code + ").";
                if (status == 500) throw new ActionError(message);
                throw new IOException(message);
            }
            try (InputStream in = http.getInputStream()) {
                Document response = parse(read(in));
                NodeList nodes = response.getElementsByTagNameNS("*", action + "Response");
                if (nodes.getLength() == 0) throw new IOException("Unexpected response to " + action + ".");
                return (Element) nodes.item(0);
            }
        } finally {
            http.disconnect();
        }
    }

    private static String read(InputStream stream) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int count;
        while ((count = stream.read(buf)) != -1) {
            if (bytes.size() + count > XML_LIMIT) throw new IOException("Sonos response is too large.");
            bytes.write(buf, 0, count);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    static String field(Element parent, String name) throws IOException {
        NodeList matches = parent.getElementsByTagNameNS("*", name);
        if (matches.getLength() == 0) throw new IOException("Sonos didn't return " + name + ".");
        return matches.item(0).getTextContent().trim();
    }

    static Document parse(String text) throws IOException {
        // Parse already decoded characters so an encoding declaration cannot disguise a DTD.
        // Android does not support all of desktop JAXP's setFeature switches.
        if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY"))
            throw new IOException("Unsupported XML declaration.");
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder parser = factory.newDocumentBuilder();
            parser.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entity"); });
            parser.setErrorHandler(new DefaultHandler());
            return parser.parse(new InputSource(new StringReader(text)));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Could not read the Sonos response.", e);
        }
    }
}
