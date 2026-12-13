package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import uk.smartdev.wave.Sonos.Room;

/**
 * Local chart keys and ranked result selection for LibraryIndex. Includes the
 * Wave 2.2 chart-only codec so an existing scan can seed the new catalogue.
 */
final class ChartMatch {
    private ChartMatch() {}
    static final class Song {
        final String title,artist;
        Song(String title,String artist) { this.title=title; this.artist=artist; }
    }
    interface Progress { boolean update(int scanned,int total,int matches); }

    private static final int PAGE=100, VERSION=1;
    private static final long TTL=24*60*60*1000L;
    private static final String FILE="wave-track-map.gz";
    private static final Pattern MARKS=Pattern.compile("\\p{M}+");
    private static final Pattern PUNCT=Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final String FEATURE="(?:feat(?:uring)?|ft)\\.?\\s+";
    private static final Pattern CREDIT=Pattern.compile(
        "\\s*[(\\[]\\s*"+FEATURE+"[^()\\[\\]]+[)\\]]|(?:\\s+|[;,]\\s*)"+FEATURE+"[^()\\[\\]]+$");
    private static final Pattern EDIT=Pattern.compile(
        "(?:\\s*[(\\[]|\\s+[-–—]\\s+|,\\s*)\\s*(?:(?:[0-9]{4}\\s+)?(?:digital(?:ly)?\\s+)?"
        +"remaster(?:ed)?(?:\\s+(?:in\\s+)?[0-9]{4})?(?:\\s+version)?"
        +"|(?:radio|single|album|original) (?:edit|version)|edited version|mono|stereo|explicit|clean)\\s*[)\\]]?\\s*$");

    private static String clean(String text) {
        if(text==null || text.length()>1024)return "";
        return MARKS.matcher(Normalizer.normalize(text,Normalizer.Form.NFKD))
                .replaceAll("").toLowerCase(Locale.ROOT).replace('’','\'').trim();
    }
    private static String compact(String text) {
        return PUNCT.matcher(text.replace("&","and")).replaceAll("");
    }
    // Preserve live, karaoke, remix and acoustic qualifiers. Removing arbitrary
    // parenthetical text would match unrelated songs and cover recordings.
    static String key(String title,String artist) {
        String t=clean(title),a=clean(artist);
        for(int n=0;n<3;n++) {
            String edit=EDIT.matcher(t).replaceFirst("");
            if(t.equals(edit))break;
            t=edit;
        }
        t=compact(CREDIT.matcher(t).replaceFirst(""));
        a=CREDIT.matcher(a).replaceFirst("").replace("p!nk","pink").replace("ke$ha","kesha");
        if(a.startsWith("the ") && !a.equals("the the"))a=a.substring(4);
        if(a.endsWith(", the"))a=a.substring(0,a.length()-5);
        a=compact(a);
        if(t.isEmpty() || a.isEmpty() || a.equals("variousartists") ||
                a.equals("unknownartist") || a.equals("unknown")) return "";
        return t+'\n'+a;
    }

    static boolean exact(String expected,String found){return compact(clean(expected)).equals(compact(clean(found)));}
    static final class Ranked {
        final int limit;
        final Map<String,Integer> ranks=new HashMap<>();
        final TreeMap<Integer,Entry> hits=new TreeMap<>();
        final List<Song> songs;
        Ranked(List<Song> songs,int limit) {
            this.songs=songs;this.limit=limit;
            for(int i=0;i<songs.size();i++) {
                Song s=songs.get(i);
                if(s==null)continue;
                String k=key(s.title,s.artist);
                if(!k.isEmpty())ranks.putIfAbsent(k,i);
            }
        }
        Integer rank(String key) {
            Integer at=ranks.get(key);
            return at!=null && (hits.size()<limit || at<=hits.lastKey())?at:null;
        }
        void accept(int at,Entry e) {
            Entry prior=hits.get(at);
            if(prior!=null) {
                String wanted=compact(clean(songs.get(at).title));
                if(compact(clean(prior.title)).equals(wanted) || !compact(clean(e.title)).equals(wanted))return;
            }
            for(Iterator<Map.Entry<Integer,Entry>> rows=hits.entrySet().iterator();rows.hasNext();) {
                Map.Entry<Integer,Entry> row=rows.next();
                if(!row.getValue().uri.equals(e.uri))continue;
                if(row.getKey()<=at)return;
                rows.remove();
                break;
            }
            hits.put(at,e);
            if(hits.size()>limit)hits.pollLastEntry();
        }
        List<Entry> results(){return new ArrayList<>(hits.values());}
    }

    private static void check(Progress progress,int done,int total,Ranked ranked) throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted() || progress!=null && !progress.update(done,total,ranked.hits.size()))
            throw new InterruptedIOException("Music matching cancelled.");
    }

    /** Compare the first page even when an older speaker supplies no UpdateID. */
    private static long signature(Page p) {
        CRC32 checksum=new CRC32();
        for(Entry e:p.items) {
            for(String value:new String[]{e.uri,e.title,e.artist,e.album,e.art,e.genre,String.valueOf(e.year)}) {
                checksum.update(value.getBytes(StandardCharsets.UTF_8));checksum.update(0);
            }
        }
        return checksum.getValue();
    }

    static List<Entry> find(Context c,Room room,List<Song> ranked,int limit,boolean refresh,
                            Progress progress) throws IOException {
        if(ranked==null || ranked.isEmpty() || limit<=0)return Collections.emptyList();
        if(room==null || !Sonos.privateIp(room.ip))throw new IOException("Choose an available Sonos room.");
        Ranked chart=new Ranked(ranked,Math.min(100,limit));
        if(chart.ranks.isEmpty())return Collections.emptyList();
        check(progress,0,0,chart);
        Page first=MusicCatalog.browse(room.ip,MusicCatalog.TRACKS,0,PAGE);
        int total=first.total;
        if(total==0)return Collections.emptyList();
        if(total>100000)throw new IOException("This library is too large to match.");
        check(progress,0,total,chart);
        File folder=c==null?null:c.getCacheDir();
        File file=folder==null || first.items.size()==total?null:new File(folder,FILE);
        if(file!=null && !refresh && file.isFile()) {
            try {
                if(read(file,room,first,chart,progress))return chart.results();
            } catch(InterruptedIOException cancelled) { throw cancelled; }
            catch(IOException damaged) {
                // A truncated cache must never produce partial matches.
                chart.hits.clear();
            }
        }
        Snapshot snapshot=new Snapshot(file,room,first);
        try {
            Page page=first;
            int offset=0;
            boolean changed=false;
            while(offset<total) {
                if(page.total!=total || page.items.isEmpty())
                    throw new IOException("The Sonos index changed. Refresh and try again.");
                if(!first.updateId.equals(page.updateId))changed=true;
                for(Entry e:page.items) {
                    String k=e.playable && !e.folder && e.kind.equals("track")?key(e.title,e.artist):"";
                    Integer at=chart.rank(k);
                    if(at!=null)chart.accept(at,e);
                    snapshot.write(k,e);
                }
                offset+=page.items.size();
                check(progress,offset,total,chart);
                if(offset<total)page=MusicCatalog.browse(room.ip,MusicCatalog.TRACKS,offset,PAGE);
            }
            // Some firmware changes the global revision even during unrelated
            // queue edits. Confirm the library before publishing those results.
            if(changed) {
                Page last=MusicCatalog.browse(room.ip,MusicCatalog.TRACKS,0,PAGE);
                if(last.total!=total || signature(first)!=signature(last))
                    throw new IOException("The Sonos index changed. Refresh and try again.");
                check(progress,total,total,chart);
            } else snapshot.commit();
            return chart.results();
        } finally {snapshot.discard();}
    }

    /**
     * One short-lived, app-private compressed snapshot. A partial or cancelled
     * refresh never replaces the last complete one. Each record starts with a
     * normalized key so other time periods skip all unneeded XML and artwork.
     */
    private static final class Snapshot {
        final File destination;
        File temp;
        DataOutputStream stream;
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream(2048);
        final DataOutputStream row=new DataOutputStream(bytes);
        long raw;
        Snapshot(File file,Room room,Page first) {
            destination=file;
            if(file==null)return;
            try {
                temp=File.createTempFile("wave-chart-",".part",file.getParentFile());
                stream=new DataOutputStream(new BufferedOutputStream(
                        new GZIPOutputStream(new FileOutputStream(temp),32768),32768));
                stream.writeInt(VERSION);
                stream.writeLong(System.currentTimeMillis());
                stream.writeUTF(room.id);stream.writeUTF(room.ip);
                stream.writeInt(first.total);stream.writeUTF(first.updateId);
                stream.writeLong(signature(first));
            } catch(IOException noSpace) {discard();}
        }
        void write(String key,Entry e) {
            if(stream==null)return;
            try {
                stream.writeUTF(key);
                if(key.isEmpty())return;
                bytes.reset();
                row.writeUTF(e.id);row.writeUTF(e.title);row.writeUTF(e.artist);
                row.writeUTF(e.album);row.writeUTF(e.art);row.writeUTF(e.uri);
                row.writeInt(e.duration);row.writeInt(e.track);
                row.writeUTF(e.meta);row.writeUTF(e.genre);row.writeInt(e.year);
                raw+=bytes.size();
                if(bytes.size()>256*1024 || raw>160L*1024*1024){discard();return;}
                stream.writeInt(bytes.size());bytes.writeTo(stream);
            } catch(IOException unwritable) {discard();}
        }
        void commit() {
            if(stream==null)return;
            try {
                stream.close();stream=null;
                // Publish only a complete snapshot. File.renameTo may refuse
                // to replace an older cache on some filesystems.
                java.nio.file.Files.move(temp.toPath(),destination.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                temp=null;
            } catch(IOException ignored) {}
        }
        void discard() {
            if(stream!=null) {
                try {stream.close();} catch(IOException ignored) {}
                stream=null;
            }
            if(temp!=null) {temp.delete();temp=null;}
        }
    }
    private static boolean header(DataInputStream in,Room room,Page first)throws IOException {
        if(in.readInt()!=VERSION)return false;
        long age=System.currentTimeMillis()-in.readLong();
        return age>=0 && age<=TTL && room.id.equals(in.readUTF()) && room.ip.equals(in.readUTF()) &&
                first.total==in.readInt() && first.updateId.equals(in.readUTF()) &&
                signature(first)==in.readLong();
    }
    private static Entry track(DataInputStream in)throws IOException {
        return new Entry(in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF(),
                in.readUTF(),in.readUTF(),"track",false,in.readInt(),in.readInt(),
                in.readUTF(),in.readUTF(),in.readInt());
    }
    private static boolean read(File file,Room room,Page first,Ranked chart,Progress progress) throws IOException {
        try(FileInputStream raw=new FileInputStream(file);
            DataInputStream in=new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(raw,32768),32768))) {
            if(!header(in,room,first))return false;
            for(int n=0;n<first.total;n++) {
                String k=in.readUTF();
                if(!k.isEmpty()) {
                    int length=in.readInt();
                    if(length<=0 || length>256*1024)throw new IOException("Invalid track record.");
                    Integer rank=chart.rank(k);
                    if(rank==null) {
                        if(in.skipBytes(length)!=length)throw new EOFException();
                    } else {
                        chart.accept(rank,track(in));
                    }
                }
                if((n+1)%500==0)check(progress,n+1,first.total,chart);
            }
            if(in.read()!=-1)throw new IOException("Incomplete track snapshot.");
            check(progress,first.total,first.total,chart);
            return true;
        }
    }

    static File legacyFile(Context c){return new File(c.getCacheDir(),FILE);}
    /** Validate the whole old GZIP stream including its CRC before importing.
     * Wave 2.2 omitted songs without chart keys. For a page containing even
     * one such gap, use the normal speaker request so search misses no titles. */
    static final class Legacy implements Closeable {
        private final DataInputStream in;
        private final Page first;
        private int cursor;
        private Legacy(DataInputStream in,Page first){this.in=in;this.first=first;}
        static Legacy open(File file,Room room,Page first) {
            if(!file.isFile())return null;
            try{
                if(!read(file,room,first,new Ranked(Collections.emptyList(),1),null))return null;
                FileInputStream raw=new FileInputStream(file);
                try{
                    DataInputStream in=new DataInputStream(new BufferedInputStream(
                            new GZIPInputStream(raw,32768),32768));
                    if(header(in,room,first))return new Legacy(in,first);
                    in.close();
                }catch(IOException e){raw.close();}
            }catch(IOException ignored){}
            return null;
        }
        Page page(int start,int count){
            if(start<cursor)return null;
            List<Entry> items=new ArrayList<>();
            int end=Math.min(first.total,start+count);
            try {
                while(cursor<end){
                    if(Thread.currentThread().isInterrupted())return null;
                    int n=cursor++;
                    if(in.readUTF().isEmpty())continue;
                    int bytes=in.readInt();
                    if(bytes<1 || bytes>256*1024)throw new IOException("Invalid track record.");
                    if(n<start){if(in.skipBytes(bytes)!=bytes)throw new EOFException();continue;}
                    byte[] data=new byte[bytes];in.readFully(data);
                    DataInputStream row=new DataInputStream(new ByteArrayInputStream(data));
                    Entry e=track(row);
                    if(row.available()!=0)throw new IOException("Invalid track length.");
                    items.add(e);
                }
                if(items.size()==end-start)return new Page(items,first.total,first.updateId);
            }catch(IOException failure){close();}
            return null;
        }
        @Override public void close(){cursor=Integer.MAX_VALUE;try{in.close();}catch(IOException ignored){}}
    }
}
