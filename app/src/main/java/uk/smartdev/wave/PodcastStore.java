package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlSerializer;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/**
 * Local podcast library. Block only worker threads on search, feeds, imports and downloads.
 * Positions, queue, bookmarks and completed downloads survive feed refresh and unsubscribe.
 */
final class PodcastStore {
    static class Show {
        public String title="",artist="",art="",feed="",description="";
        public List<Episode> episodes=new ArrayList<>();
    }
    static class Episode {
        public String title="",show="",art="",showArt="",feed="",url="",description="",type="full",guid="";
        public int duration,season,number;
        public long date;
        public TreeMap<Integer,String> chapters=new TreeMap<>();
    }

    private static final int FEED_LIMIT=16*1024*1024, OPML_LIMIT=2*1024*1024, DOWNLOAD_LIMIT=768*1024*1024;
    private static PodcastStore instance;
    static synchronized PodcastStore get(Context context) {
        if (instance==null) instance=new PodcastStore(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences library,listen;
    private final File cache,audio;
    private final LinkedHashMap<String,Show> following=new LinkedHashMap<>();
    private final LinkedHashMap<String,Show> previews=new LinkedHashMap<String,Show>(8,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Show> entry) { return size()>5; }
    };
    private final Set<String> inFlight=new HashSet<>();
    private final ExecutorService disk=Executors.newSingleThreadExecutor();
    private Episode recent;
    private PodcastStore(Context c) {
        context=c;
        library=c.getSharedPreferences("podcast-library",Context.MODE_PRIVATE);
        listen=c.getSharedPreferences("podcast-progress",Context.MODE_PRIVATE);
        cache=new File(c.getFilesDir(),"podcast-feeds");
        audio=new File(c.getFilesDir(),"podcast-audio");
        disk.execute(()->{
            File[] parts=c.getCacheDir().listFiles((dir,n)->n.startsWith("pod-relay-") && n.endsWith(".part"));
            if (parts!=null) for (File f:parts) if(f.lastModified()<System.currentTimeMillis()-3600000L) f.delete();
        });
        recent=decode(listen.getString("recent",""));
        JSONArray index=array(library,"shows");
        for (int i=0;i<index.length();i++) {
            JSONObject item=index.optJSONObject(i);
            if (item==null) continue;
            Show s=new Show();
            s.feed=item.optString("feed"); s.title=item.optString("title"); s.art=item.optString("art");
            s.artist=item.optString("artist"); s.description=item.optString("description");
            if (!s.feed.isEmpty()) following.put(s.feed,s);
        }
        for (Show s:new ArrayList<>(following.values())) disk.execute(()->load(s));
        disk.execute(()->{
            File[] parts=audio.listFiles((dir,n)->n.endsWith(".part"));
            if (parts!=null) for (File f:parts) if (f.lastModified()<System.currentTimeMillis()-86400000L) f.delete();
        });
    }

    static String digest(String s) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder id=new StringBuilder(64);
            for (byte b:bytes) id.append(Integer.toHexString(256+(b&255)),1,3);
            return id.toString();
        } catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String key(Episode e) { return digest(e.feed+"\n"+(e.guid.isEmpty()?e.url:e.guid)); }
    static boolean same(Episode a,Episode b) {
        return a!=null && b!=null && (a.url.equals(b.url) || (a.feed.equals(b.feed) && !a.guid.isEmpty() && a.guid.equals(b.guid)));
    }
    private static JSONObject json(Episode e) {
        try {
            JSONArray chapters=new JSONArray();
            for (Map.Entry<Integer,String> ch:e.chapters.entrySet())
                chapters.put(new JSONArray().put(ch.getKey()).put(ch.getValue()));
            return new JSONObject().put("title",e.title).put("url",e.url).put("show",e.show).put("art",e.art).put("showArt",e.showArt)
                .put("feed",e.feed).put("description",e.description).put("date",e.date).put("guid",e.guid)
                .put("type",e.type).put("duration",e.duration).put("season",e.season).put("number",e.number)
                .put("chapters",chapters);
        } catch(JSONException impossible) { throw new IllegalArgumentException(impossible); }
    }
    private static Episode episode(JSONObject o) {
        if (o==null || o.optString("url").isEmpty()) return null;
        Episode e=new Episode();
        e.title=o.optString("title"); e.url=o.optString("url"); e.show=o.optString("show"); e.feed=o.optString("feed");
        e.art=o.optString("art"); e.showArt=o.optString("showArt"); e.description=o.optString("description"); e.date=o.optLong("date");
        e.type=o.optString("type","full"); e.guid=o.optString("guid"); e.duration=o.optInt("duration");
        e.number=o.optInt("number"); e.season=o.optInt("season");
        JSONArray chapters=o.optJSONArray("chapters");
        if (chapters!=null) for (int i=0;i<chapters.length();i++) {
            JSONArray chapter=chapters.optJSONArray(i);
            if (chapter!=null) e.chapters.put(chapter.optInt(0),chapter.optString(1));
        }
        return e;
    }
    static String encode(Episode e) { return json(e).toString(); }
    static Episode decode(String s) {
        try { return episode(new JSONObject(s)); } catch(JSONException ignored) { return null; }
    }
    private static JSONArray array(SharedPreferences db,String k) {
        try { return new JSONArray(db.getString(k,"[]")); } catch(JSONException ignored) { return new JSONArray(); }
    }
    private static List<Episode> list(JSONArray arr) {
        List<Episode> out=new ArrayList<>();
        for (int i=0;i<arr.length();i++) {
            Episode e=episode(arr.optJSONObject(i));
            if (e!=null) out.add(e);
        }
        return out;
    }
    private static String pack(List<Episode> episodes) {
        JSONArray data=new JSONArray();
        for (Episode e:episodes) data.put(json(e));
        return data.toString();
    }
    private AtomicFile feedFile(String feed) { return new AtomicFile(new File(cache,digest(feed)+".json")); }
    private void load(Show original) {
        try {
            byte[] bytes=feedFile(original.feed).readFully();
            List<Episode> items=list(new JSONArray(new String(bytes,StandardCharsets.UTF_8)));
            Show s=new Show(); s.title=original.title; s.feed=original.feed; s.artist=original.artist;
            s.art=original.art; s.description=original.description; s.episodes=items;
            synchronized(this) { if (following.get(s.feed)==original) following.put(s.feed,s); }
        } catch(IOException | JSONException ignored) { /* The next refresh can rebuild a missing cache. */ }
    }
    private void save(Show show) {
        disk.execute(()->{
            AtomicFile file=feedFile(show.feed);
            FileOutputStream output=null;
            try {
                byte[] bytes=pack(show.episodes).getBytes(StandardCharsets.UTF_8);
                output=file.startWrite();
                output.write(bytes);
                file.finishWrite(output);
            } catch(IOException ignored) { if (output!=null) file.failWrite(output); }
        });
    }
    private void index() {
        JSONArray data=new JSONArray();
        try {
            for (Show s:following.values()) data.put(new JSONObject().put("feed",s.feed).put("title",s.title)
                .put("artist",s.artist).put("art",s.art).put("description",s.description));
            library.edit().putString("shows",data.toString()).apply();
        } catch(JSONException impossible) { throw new IllegalArgumentException(impossible); }
    }
    synchronized List<Show> shows() { return new ArrayList<>(following.values()); }
    synchronized boolean subscribed(String feed) { return following.containsKey(feed); }
    synchronized void subscribe(Show s) {
        if (s==null || s.feed.isEmpty()) return;
        if (s.episodes.isEmpty() && following.containsKey(s.feed)) return;
        following.put(s.feed,s);
        index();
        if (!s.episodes.isEmpty()) save(s);
    }
    synchronized void unsubscribe(String feed) {
        if (following.remove(feed)==null) return;
        index();
        disk.execute(()->feedFile(feed).delete());
    }

    int position(Episode e) { return listen.getInt("pos:"+key(e),0); }
    synchronized void progress(Episode e,int seconds) {
        if (e==null || seconds<0) return;
        String k=key(e);
        SharedPreferences.Editor edit=listen.edit().putInt("pos:"+k,seconds);
        if (seconds>0) edit.remove("played:"+k);
        if (e!=recent) { recent=e; edit.putString("recent",encode(e)); }
        edit.apply();
    }
    synchronized Episode recent() { return recent; }
    boolean played(Episode e) { return listen.getBoolean("played:"+key(e),false); }
    synchronized void played(Episode e,boolean yes) {
        String k=key(e);
        SharedPreferences.Editor edit=listen.edit().putBoolean("played:"+k,yes);
        if (yes) edit.remove("pos:"+k);
        edit.apply();
    }
    synchronized List<Integer> marks(Episode e) {
        List<Integer> values=new ArrayList<>();
        for (String v:listen.getStringSet("marks:"+key(e),Collections.emptySet())) {
            try { values.add(Integer.parseInt(v)); } catch(NumberFormatException ignored) {}
        }
        Collections.sort(values); return values;
    }
    synchronized void mark(Episode e,int sec) { changeMark(e,sec,true); }
    synchronized void unmark(Episode e,int sec) { changeMark(e,sec,false); }
    private void changeMark(Episode e,int sec,boolean add) {
        String k="marks:"+key(e);
        Set<String> values=new HashSet<>(listen.getStringSet(k,Collections.emptySet()));
        if (add) values.add(String.valueOf(Math.max(sec,0))); else values.remove(String.valueOf(sec));
        listen.edit().putStringSet(k,values).apply();
    }
    synchronized List<Episode> queue() { return list(array(library,"queue")); }
    synchronized void enqueue(Episode e) {
        List<Episode> q=queue();
        for (Episode queued:q) if (same(e,queued)) return;
        q.add(e);
        library.edit().putString("queue",pack(q)).apply();
    }
    synchronized void playNext(Episode e) {
        List<Episode> q=queue();
        q.removeIf(queued->same(e,queued));
        q.add(0,e);
        library.edit().putString("queue",pack(q)).apply();
    }
    synchronized void dequeue(Episode e) {
        List<Episode> q=queue();
        if (q.removeIf(queued->same(e,queued))) library.edit().putString("queue",pack(q)).apply();
    }
    synchronized void move(int from,int to) {
        List<Episode> q=queue();
        if (from<0 || to<0 || from>=q.size() || to>=q.size() || from==to) return;
        q.add(to,q.remove(from));
        library.edit().putString("queue",pack(q)).apply();
    }
    // Only move forwards when both episodes have usable metadata.
    private static int compare(Episode a,Episode b) {
        if (a.season>0 && b.season>0 && a.season!=b.season) return Integer.compare(a.season,b.season);
        if (a.season==b.season && a.number>0 && b.number>0 && a.number!=b.number)
            return Integer.compare(a.number,b.number);
        return a.date>0 && b.date>0 ? Long.compare(a.date,b.date):0;
    }
    synchronized Episode next(Episode e,boolean autoContinue) {
        for (Episode queued:queue()) if (!same(e,queued)) return queued;
        if (!autoContinue || e==null) return null;
        Show show=following.get(e.feed);
        if (show==null) show=previews.get(e.feed);
        if (show==null) return null;
        Episode best=null;
        for (Episode candidate:show.episodes) {
            if (!"full".equals(candidate.type) || same(e,candidate) || compare(candidate,e)<=0 || played(candidate)) continue;
            if (best==null || compare(candidate,best)<0) best=candidate;
        }
        return best;
    }

    boolean wifiOnly() { return library.getBoolean("wifi",true); }
    void wifiOnly(boolean yes) { library.edit().putBoolean("wifi",yes).apply(); }
    private File local(Episode e) { return new File(audio,key(e)+".audio"); }
    File offline(Episode e) {
        if (e==null) return null;
        File f=local(e);
        return f.isFile() && f.length()>0 ? f : null;
    }
    synchronized List<Episode> downloads() {
        List<Episode> entries=list(array(library,"downloads"));
        entries.removeIf(e->offline(e)==null);
        return entries;
    }
    synchronized void deleteDownload(Episode e) {
        if (!local(e).delete()) return;
        library.edit().putString("downloads",pack(downloads())).apply();
    }
    private Network wifi() throws IOException {
        ConnectivityManager manager=context.getSystemService(ConnectivityManager.class);
        Network active=manager.getActiveNetwork();
        NetworkCapabilities caps=active==null?null:manager.getNetworkCapabilities(active);
        if (caps==null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            throw new IOException("Connect to Wi-Fi or allow mobile downloads.");
        return active;
    }
    void download(Episode e) throws IOException {
        String id=key(e);
        synchronized(this) {
            if (offline(e)!=null) return;
            if (!inFlight.add(id)) throw new IOException("Already downloading this episode.");
        }
        File part=new File(audio,id+".part");
        try {
            if (!audio.isDirectory() && !audio.mkdirs() && !audio.isDirectory()) throw new IOException("Could not open downloads.");
            Network network=wifiOnly()?wifi():null;
            HttpURLConnection conn=open(e.url,network);
            try {
                String type=lower(conn.getContentType());
                if (type.startsWith("text/") || type.contains("json") || type.contains("xml"))
                    throw new IOException("The server sent a web page instead of audio.");
                if (conn.getContentLengthLong()>DOWNLOAD_LIMIT) throw new IOException("Episode exceeds 768 MB.");
                try (InputStream in=stream(conn); FileOutputStream out=new FileOutputStream(part)) {
                    byte[] buf=new byte[32768];
                    long last=0;
                    int total=0,n;
                    while ((n=in.read(buf))!=-1) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                        if (network!=null && SystemClock.elapsedRealtime()-last>1000) {
                            if (!network.equals(wifi())) throw new IOException("Wi-Fi changed during download. Try again.");
                            last=SystemClock.elapsedRealtime();
                        }
                        total+=n;
                        if (total>DOWNLOAD_LIMIT) throw new IOException("Episode exceeds 768 MB.");
                        out.write(buf,0,n);
                    }
                    if (total==0 || (conn.getContentEncoding()==null && conn.getContentLengthLong()>0 && conn.getContentLengthLong()!=total))
                        throw new IOException("The episode did not finish downloading.");
                    out.getFD().sync();
                }
            } finally { conn.disconnect(); }
            synchronized(this) {
                if (!part.renameTo(local(e))) throw new IOException("Could not save this episode.");
                List<Episode> items=downloads();
                items.removeIf(old->same(old,e)); items.add(0,e);
                library.edit().putString("downloads",pack(items)).apply();
            }
        } finally {
            part.delete(); synchronized(this) { inFlight.remove(id); }
        }
    }
    private static URL web(String url) throws IOException {
        if (url==null || url.length()>16384 || url.indexOf('\\')>=0 || url.indexOf('\r')>=0 || url.indexOf('\n')>=0)
            throw new IOException("Invalid web address.");
        URL u;
        try { u=new URL(url); } catch(MalformedURLException e) { throw new IOException("Enter an HTTP or HTTPS link."); }
        if (!("https".equalsIgnoreCase(u.getProtocol()) || "http".equalsIgnoreCase(u.getProtocol()))
                || u.getUserInfo()!=null || u.getHost().isEmpty() || u.getPort()==0 || u.getPort()>65535)
            throw new IOException("Use an HTTP or HTTPS link without a user name or password.");
        return u;
    }
    private static void validate(String url,Network network) throws IOException {
        URL target=web(url);
        InetAddress[] ips=network==null ? InetAddress.getAllByName(target.getHost()) : network.getAllByName(target.getHost());
        if (ips.length==0) throw new IOException("The podcast server could not be found.");
        for (InetAddress ip:ips) {
            byte[] a=ip.getAddress();
            boolean local=ip.isAnyLocalAddress() || ip.isLinkLocalAddress() || ip.isLoopbackAddress() ||
                ip.isSiteLocalAddress() || ip.isMulticastAddress() ||
                (a.length==16 && (a[0]&254)==252) ||
                (a.length==4 && (a[0]==0 || (a[0]&255)>=240 || (a[0]==100 && (a[1]&192)==64)));
            if (local) throw new IOException("Use a public podcast address.");
        }
    }
    static String resolve(String url) throws IOException {
        validate(url,null); return url;
    }
    // Probe a small range with GET. Many podcast tracking hosts reject HEAD or
    // send it elsewhere. Never make a redirected request to a private host.
    static String playbackUrl(String address) throws IOException {
        HttpURLConnection c=open(address,null,true);
        try {
            String type=lower(c.getContentType());
            if (type.startsWith("text/") || type.contains("json") || type.contains("xml"))
                throw new IOException("The podcast provider returned a web page.");
            return c.getURL().toExternalForm();
        } finally {c.disconnect();}
    }

    interface Progress { boolean update(int bytes,long length); }

    // A relay copy is short-lived and separate from the user's saved Downloads.
    File relayCopy(Episode episode,Progress progress) throws IOException {
        Network network=wifiOnly()?wifi():null;
        File part=File.createTempFile("pod-relay-",".part",context.getCacheDir());
        boolean ok=false;
        try {
            HttpURLConnection c=open(episode.url,network);
            try {
                long length=c.getContentLengthLong();
                String type=lower(c.getContentType());
                if(type.startsWith("text/") || type.contains("json") || type.contains("xml"))
                    throw new IOException("A web page was returned instead of audio.");
                if(length>DOWNLOAD_LIMIT || length>part.getParentFile().getUsableSpace()-8388608L)
                    throw new IOException("Not enough room for this episode.");
                try(InputStream in=stream(c); FileOutputStream output=new FileOutputStream(part)) {
                    byte[] buffer=new byte[65536];
                    int total=0,n; long checked=0;
                    while((n=in.read(buffer))!=-1) {
                        total+=n;
                        if (!progress.update(total,length) || Thread.currentThread().isInterrupted())
                            throw new InterruptedIOException();
                        if(total>DOWNLOAD_LIMIT)throw new IOException("Episode exceeds 768 MB.");
                        if(network!=null && SystemClock.elapsedRealtime()-checked>1000) {
                            if(!network.equals(wifi())) throw new IOException("The Wi-Fi network changed.");
                            checked=SystemClock.elapsedRealtime();
                        }
                        output.write(buffer,0,n);
                    }
                    if(total==0 || (length>0 && c.getContentEncoding()==null && total!=length))
                        throw new IOException("Incomplete episode.");
                }
            } finally {c.disconnect();}
            ok=true;
            return part;
        } finally {if(!ok)part.delete();}
    }

    private static HttpURLConnection open(String url,Network network) throws IOException {
        return open(url,network,false);
    }
    private static HttpURLConnection open(String url,Network network,boolean probe) throws IOException {
        Set<String> seen=new HashSet<>();
        long began=System.nanoTime();
        for (int hop=0;hop<=20;hop++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (!seen.add(url)) throw new IOException("The podcast provider sent a redirect loop.");
            if (System.nanoTime()-began>(probe?18000000000L:45000000000L)) throw new IOException("The podcast server timed out.");
            validate(url,network);
            URL target=web(url);
            HttpURLConnection c=(HttpURLConnection)(network==null ? target.openConnection() : network.openConnection(target));
            try {
                c.setConnectTimeout(probe?4500:9500); c.setReadTimeout(probe?6000:18000); c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent","SoYes/3.3.0 (Android Podcast Player)");
                c.setRequestProperty("Accept-Encoding","identity");
                c.setUseCaches(false);
                if(probe)c.setRequestProperty("Range","bytes=0-4095");
                int code=c.getResponseCode();
                if (code==200 || (probe && code==206)) return c;
                String location=c.getHeaderField("Location");
                if (location==null || (code!=301 && code!=302 && code!=303 && code!=307 && code!=308))
                    throw new IOException("Podcast server returned HTTP "+code+".");
                URL next=new URL(target,location);
                if ("https".equalsIgnoreCase(target.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol()))
                    throw new IOException("Podcast address redirects to an insecure connection.");
                url=next.toExternalForm();
            } catch(IOException e) { c.disconnect(); throw e; }
            c.disconnect();
        }
        throw new IOException("Too many redirects from the podcast server.");
    }
    private static InputStream stream(HttpURLConnection c) throws IOException {
        InputStream in=c.getInputStream();
        return "gzip".equalsIgnoreCase(c.getContentEncoding())?new GZIPInputStream(in):in;
    }
    private static byte[] bounded(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        byte[] chunk=new byte[16384];
        int n;
        while ((n=in.read(chunk))!=-1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (output.size()+n>limit) throw new IOException("This file is too large to read.");
            output.write(chunk,0,n);
        }
        return output.toByteArray();
    }
    List<Show> search(String term) throws IOException {
        String q=term.trim();
        if (q.isEmpty()) return new ArrayList<>();
        String url="https://itunes.apple.com/search?country=gb&media=podcast&entity=podcast&limit=25&term="+
                URLEncoder.encode(q,"UTF-8");
        HttpURLConnection c=open(url,null);
        try (InputStream in=stream(c)) {
            return parseDirectory(new String(bounded(in,2*1024*1024),StandardCharsets.UTF_8));
        } finally { c.disconnect(); }
    }
    static List<Show> parseDirectory(String json) throws IOException {
        List<Show> results=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        try {
            JSONArray hits=new JSONObject(json).getJSONArray("results");
            for (int i=0;i<hits.length();i++) {
                JSONObject result=hits.getJSONObject(i);
                Show s=new Show();
                s.feed=absolute(null,result.optString("feedUrl"));
                if (s.feed.isEmpty() || !seen.add(s.feed)) continue;
                s.title=result.optString("collectionName",result.optString("trackName","Podcast"));
                s.artist=result.optString("artistName");
                s.art=absolute(null,result.optString("artworkUrl600",result.optString("artworkUrl100")));
                results.add(s);
            }
            return results;
        } catch(JSONException e) { throw new IOException("Could not read the directory response."); }
    }
    Show fetch(String feed) throws IOException {
        String url=feed.trim();
        HttpURLConnection c=open(url,null);
        Show loaded;
        try (InputStream in=stream(c)) {
            loaded=parseFeed(bounded(in,FEED_LIMIT),url,c.getURL());
        } finally { c.disconnect(); }
        synchronized(this) {
            previews.put(url,loaded);
            if (following.containsKey(url)) subscribe(loaded);
        }
        return loaded;
    }
    private static String lower(String s) { return s==null?"":s.toLowerCase(Locale.ROOT); }
    private static String absolute(URL base,String text) {
        if (text==null || text.trim().isEmpty()) return "";
        try { return web(new URL(base,text.trim().replace(" ","%20")).toExternalForm()).toExternalForm(); }
        catch(IOException ignored) { return ""; }
    }
    private static XmlPullParser parser(byte[] data) throws XmlPullParserException,IOException {
        XmlPullParser p=Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,false);
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        p.setInput(new ByteArrayInputStream(data),null);
        return p;
    }
    private static int token(XmlPullParser p) throws XmlPullParserException,IOException {
        int n=p.nextToken();
        if (n==XmlPullParser.DOCDECL) throw new IOException("XML document type declarations are unsupported.");
        if (p.getDepth()>64 || p.getAttributeCount()>256) throw new IOException("Invalid XML structure.");
        return n;
    }
    private static String attr(XmlPullParser p,String name) {
        for (int i=0;i<p.getAttributeCount();i++)
            if (name.equalsIgnoreCase(p.getAttributeName(i))) return p.getAttributeValue(i).trim();
        return "";
    }
    int importOpml(InputStream in) throws IOException {
        LinkedHashMap<String,Show> items=new LinkedHashMap<>();
        try {
            XmlPullParser p=parser(bounded(in,OPML_LIMIT));
            int n;
            while ((n=token(p))!=XmlPullParser.END_DOCUMENT) if (n==XmlPullParser.START_TAG) {
                String name=lower(p.getName());
                if (p.getDepth()==1 && !"opml".equals(name)) throw new IOException("Select an OPML subscription file.");
                if ("outline".equals(name)) {
                    String feed=absolute(null,attr(p,"xmlUrl"));
                    if (feed.isEmpty() || items.containsKey(feed)) continue;
                    Show s=new Show();
                    s.feed=feed; s.title=attr(p,"title");
                    if (s.title.isEmpty()) s.title=attr(p,"text");
                    if (s.title.isEmpty()) s.title=web(feed).getHost();
                    items.put(feed,s);
                    if (items.size()>2000) throw new IOException("Too many feeds in this OPML file.");
                }
            }
        } catch(XmlPullParserException e) { throw new IOException("Could not read this OPML file."); }
        if (items.isEmpty()) throw new IOException("No podcast feeds were found in the OPML file.");
        synchronized(this) {
            int count=0;
            for (Show s:items.values()) if (!following.containsKey(s.feed)) { following.put(s.feed,s); count++; }
            if (count>0) index();
            return count;
        }
    }
    void exportOpml(OutputStream out) throws IOException {
        XmlSerializer x=Xml.newSerializer();
        x.setOutput(out,"UTF-8"); x.startDocument("UTF-8",true);
        x.startTag(null,"opml").attribute(null,"version","2.0");
        x.startTag(null,"head").startTag(null,"title").text("SoYes podcasts").endTag(null,"title").endTag(null,"head");
        x.startTag(null,"body");
        for (Show s:shows()) x.startTag(null,"outline").attribute(null,"type","rss").attribute(null,"text",s.title)
                .attribute(null,"title",s.title).attribute(null,"xmlUrl",s.feed).endTag(null,"outline");
        x.endTag(null,"body").endTag(null,"opml"); x.endDocument(); x.flush();
    }
    private static String plain(String text,int max) {
        String value=text.length()>32000?text.substring(0,32000):text;
        value=value.replaceAll("(?is)<(script|style)\\b.*?</\\1>"," ").replaceAll("<[^>]{1,512}>"," ")
            .replace("&nbsp;"," ").replace("&quot;","\"").replace("&#39;","'").replace("&apos;","'")
            .replace("&lt;","<").replace("&gt;",">").replace("&amp;","&").replace("&#8217;","’")
            .replace("&#8211;","–").replace("&#8212;","—").replaceAll("\\s+"," ").trim();
        return value.length()<=max?value:value.substring(0,max);
    }
    private static int number(String s) {
        try { return Math.max(0,Integer.parseInt(s.trim())); }
        catch(NumberFormatException ignored) { return 0; }
    }
    private static int duration(String s) {
        String[] parts=s.trim().split(":",-1);
        if (parts.length>3) return -1;
        try {
            double value=0;
            for (String part:parts) {
                double n=Double.parseDouble(part);
                if (n<0 || Double.isInfinite(n) || Double.isNaN(n)) return -1;
                value=value*60+n;
            }
            return value<=Integer.MAX_VALUE?(int)value:-1;
        } catch(NumberFormatException e) { return -1; }
    }
    private static long date(String text,List<SimpleDateFormat> formats) {
        if (text.isEmpty()) return 0;
        if (text.indexOf('T')>0) {
            try { return OffsetDateTime.parse(text).toInstant().toEpochMilli(); }
            catch(RuntimeException ignored) {}
        }
        String v=text.replaceAll("^\\w{3,9},\\s*","").trim();
        for (SimpleDateFormat sdf:formats) {
            ParsePosition pos=new ParsePosition(0); Date d=sdf.parse(v,pos);
            if (d!=null && pos.getIndex()==v.length()) return d.getTime();
        }
        return 0;
    }
    private static boolean sound(String mime,String url) {
        mime=lower(mime);
        if (mime.startsWith("audio/")) return true;
        if (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("text/")) return false;
        String file=lower(url).split("[?#]",2)[0];
        return mime.isEmpty() || mime.equals("application/octet-stream") || file.matches(".*\\.(mp3|mp4|m4a|aac|flac|ogg|opus|wav|oga)");
    }
    /** Namespace prefixes are retained so that itunes:image, media:content and Atom content do not collide. */
    static Show parseFeed(byte[] data,String feed,URL base) throws IOException {
        if (data.length>FEED_LIMIT) throw new IOException("Feed is too large.");
        Show s=new Show(); s.feed=feed;
        List<SimpleDateFormat> formats=new ArrayList<>();
        for (String pattern:new String[]{"d MMM yyyy HH:mm:ss Z","d MMM yyyy HH:mm Z","d MMM yyyy HH:mm:ss z","yyyy-MM-dd"}) {
            SimpleDateFormat fmt=new SimpleDateFormat(pattern,Locale.US); fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            fmt.setLenient(false); formats.add(fmt);
        }
        Set<String> seen=new HashSet<>();
        String[] tags=new String[65]; tags[0]="";
        StringBuilder[] text=new StringBuilder[65];
        int itemDepth=0; Episode e=null;
        int sourceRank=0;
        try {
            XmlPullParser parser=parser(data); int n;
            while ((n=token(parser))!=XmlPullParser.END_DOCUMENT) {
                int depth=parser.getDepth();
                if (n==XmlPullParser.START_TAG) {
                    String t=lower(parser.getName());
                    if (t.startsWith("atom:")) t=t.substring(5);
                    tags[depth]=t;
                    text[depth]=new StringBuilder();
                    if (depth==1 && !t.equals("rss") && !t.equals("feed") && !t.equals("rdf:rdf"))
                        throw new IOException("This link is not an RSS or Atom feed.");
                    if ((t.equals("item") || t.equals("entry")) && e==null && depth<=3) {
                        e=new Episode(); itemDepth=depth; e.feed=feed; sourceRank=0;
                    }
                    if (t.equals("itunes:image") || t.equals("media:thumbnail") || t.equals("image") ||
                            t.equals("podcast:images") || (t.equals("link") && "image".equalsIgnoreCase(attr(parser,"rel")))) {
                        String raw=attr(parser,t.equals("media:thumbnail")?"url":"href");
                        if (t.equals("podcast:images")) {
                            int best=Integer.MAX_VALUE;
                            for (String candidate:attr(parser,"srcset").split(",")) {
                                String[] pair=candidate.trim().split("\\s+");
                                int width=pair.length>1?number(pair[1].replace("w","")):0;
                                int distance=width>0?Math.abs(width-400):9999;
                                if (distance<best && !pair[0].isEmpty()) { best=distance; raw=pair[0]; }
                            }
                        }
                        String art=absolute(base,raw);
                        if (!art.isEmpty()) {
                            if (e==null) { if (s.art.isEmpty() || t.equals("itunes:image")) s.art=art; }
                            else if (e.art.isEmpty() || t.equals("itunes:image")) e.art=art;
                        }
                    }
                    if (e!=null) {
                        if ((t.equals("chapter") || t.endsWith(":chapter")) && e.chapters.size()<1024) {
                            int start=duration(attr(parser,"start"));
                            String title=plain(attr(parser,"title"),300);
                            if (start>=0 && !title.isEmpty()) e.chapters.put(start,title);
                        }
                        boolean link=t.equals("link") && "enclosure".equalsIgnoreCase(attr(parser,"rel"));
                        if (link || t.equals("enclosure") || t.equals("media:content")) {
                            String url=absolute(base,attr(parser,link?"href":"url"));
                            String mime=lower(attr(parser,"type"));
                            String medium=lower(attr(parser,"medium"));
                            int rank=mime.startsWith("audio/")?3:t.equals("media:content")?1:2;
                            if (medium.equals("image") || mime.startsWith("image/")) {
                                if (e.art.isEmpty()) e.art=url;
                            } else if (!url.isEmpty() && rank>sourceRank && !medium.equals("video") && sound(mime,url)) {
                                e.url=url; sourceRank=rank;
                            }
                        }
                    }
                } else if (n==XmlPullParser.TEXT || n==XmlPullParser.CDSECT || n==XmlPullParser.ENTITY_REF) {
                    if (depth>0 && parser.getText()!=null && text[depth].length()<32000)
                        text[depth].append(parser.getText(),0,Math.min(parser.getText().length(),32000-text[depth].length()));
                } else if (n==XmlPullParser.END_TAG) {
                    String tag=tags[depth],parent=tags[depth-1],value=text[depth].toString().trim();
                    if (depth>1 && !value.isEmpty() && text[depth-1].length()<32000 &&
                            (parent.equals("title") || parent.equals("description") || parent.equals("summary") ||
                             parent.equals("content") || parent.equals("author") || parent.equals("div") || parent.equals("p")))
                        text[depth-1].append(' ').append(value);
                    text[depth]=null;
                    if (e!=null && tag.equals("url") && parent.equals("image") && e.art.isEmpty())
                        e.art=absolute(base,value);
                    if (e!=null && itemDepth==depth) {
                        if (e.url.isEmpty() && e.guid.matches("(?i)https?://.*\\.(mp3|m4a|ogg|aac)(\\?.*)?")) e.url=absolute(base,e.guid);
                        if (!e.url.isEmpty() && seen.add(e.url)) {
                            if (e.title.isEmpty()) e.title="Untitled episode";
                            s.episodes.add(e);
                        }
                        e=null;
                    } else if (e!=null && depth==itemDepth+1) {
                        switch(tag) {
                            case "title": e.title=plain(value,500); break;
                            case "image": case "logo": case "icon":
                                if (e.art.isEmpty() && (value.startsWith("http") || value.startsWith("/"))) e.art=absolute(base,value);
                                break;
                            case "itunes:title": if (e.title.isEmpty()) e.title=plain(value,500); break;
                            case "id": case "guid": e.guid=value; break;
                            case "pubdate": case "published": case "dc:date": e.date=date(value,formats); break;
                            case "updated": if (e.date==0) e.date=date(value,formats); break;
                            case "description": case "content:encoded": case "summary": case "itunes:summary": case "content":
                                if (e.description.isEmpty()) e.description=plain(value,2400);
                                break;
                            case "itunes:duration": case "duration": e.duration=Math.max(0,duration(value)); break;
                            case "itunes:season": e.season=number(value); break;
                            case "itunes:episode": e.number=number(value); break;
                            case "itunes:episodetype": if (!value.isEmpty()) e.type=lower(value); break;
                        }
                    } else if (e==null) {
                        if (tag.equals("url") && parent.equals("image") && s.art.isEmpty()) s.art=absolute(base,value);
                        if (parent.equals("channel") || parent.equals("feed")) switch(tag) {
                            case "title": s.title=plain(value,400); break;
                            case "itunes:author": case "author": case "dc:creator": s.artist=plain(value,400); break;
                            case "logo": case "icon": if (s.art.isEmpty()) s.art=absolute(base,value); break;
                            case "description": case "subtitle": case "itunes:summary":
                                if (s.description.isEmpty()) s.description=plain(value,2000);
                                break;
                        }
                    }
                }
            }
        } catch(XmlPullParserException error) { throw new IOException("Could not read the podcast feed."); }
        if (s.title.isEmpty()) s.title=base.getHost();
        if (s.episodes.isEmpty()) throw new IOException("No audio episodes found. Check the RSS feed link.");
        for (Episode episode:s.episodes) {
            episode.show=s.title; episode.showArt=s.art; if (episode.art.isEmpty()) episode.art=s.art;
        }
        boolean dated=false;
        for (Episode episode:s.episodes) if (episode.date>0) { dated=true; break; }
        if (dated) s.episodes.sort((a,b)->Long.compare(b.date,a.date));
        else s.episodes.sort(Comparator.comparingInt((Episode ep)->ep.season).thenComparingInt(ep->ep.number).reversed());
        return s;
    }
}
