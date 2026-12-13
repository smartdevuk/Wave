package uk.smartdev.wave;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.*;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import uk.smartdev.wave.Sonos.Room;

/**
 * A resumable mirror of the selected music library. The scanner writes pages
 * independently of transport controls. Searches use only the local database.
 * Each Plex source has its own file, separate from the Sonos index and from
 * the currently selected room.
 */
final class LibraryIndex {
    private static final int TRACK=0,ALBUM=1,ARTIST=2;
    private static final String SONOS_DB="wave-library-index.db";
    private final int stride,pageSize;
    private final String plexKey;
    private static final String[] IDS={MusicCatalog.TRACKS,MusicCatalog.ALBUMS,MusicCatalog.ARTISTS};
    private static final long DAY=86400000L;
    private static final Pattern MARKS=Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS=Pattern.compile("[^\\p{L}\\p{N}]+");

    static final class State {
        final int scanned,total,albums,artists,unmapped;
        final boolean busy,complete,albumsComplete,artistsComplete,tracksComplete;
        final String error;
        final long version;
        private final long[] epoch;
        private final String ip;
        private State(Part[] parts,String ip,boolean busy,String error,long version) {
            unmapped=parts[TRACK].unmapped;
            scanned=parts[TRACK].done;total=Math.max(0,parts[TRACK].total);
            albums=parts[ALBUM].done;artists=parts[ARTIST].done;
            tracksComplete=parts[TRACK].ready();albumsComplete=parts[ALBUM].ready();
            artistsComplete=parts[ARTIST].ready();
            boolean noneMapped=tracksComplete && scanned>0 && unmapped==scanned;
            complete=tracksComplete && albumsComplete && artistsComplete && !noneMapped;
            if(noneMapped && error.isEmpty())error="No playable Plex tracks. Check library access or shared folders in Settings.";
            epoch=new long[]{parts[TRACK].epoch,parts[ALBUM].epoch,parts[ARTIST].epoch};
            this.ip=ip;this.busy=busy;this.error=error;this.version=version;
        }
        private State(State prior,long version){
            unmapped=prior.unmapped;
            scanned=prior.scanned;total=prior.total;albums=prior.albums;artists=prior.artists;
            albumsComplete=prior.albumsComplete;artistsComplete=prior.artistsComplete;
            tracksComplete=prior.tracksComplete;complete=prior.complete;
            epoch=prior.epoch;ip=prior.ip;busy=true;error="";this.version=version;
        }
        private int count(int kind){return kind==TRACK?scanned:kind==ALBUM?albums:artists;}
    }
    private static final class Part {
        int total=-1,done,unmapped;
        long head,epoch,stamp;
        String update="",room="";
        boolean ready(){return total>=0 && done==total;}
        boolean failed;
        int restarts;
    }
    private static Part[] empty(){return new Part[]{new Part(),new Part(),new Part()};}

    private final Store store;
    private final Context app;
    private volatile SQLiteDatabase database;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile State state=new State(empty(),"",false,"",0);
    private volatile long token;
    private volatile boolean closed;
    private long version,lastCheck,lastNotice;
    private String current="";
    private Future<?> active;
    interface Reader {Page browse(String ip,String id,int offset,int limit)throws IOException;}
    private final Reader source;
    LibraryIndex(Context c,Runnable changed) {this(c,changed,MusicCatalog::browse);}
    LibraryIndex(Context c,Runnable changed,Reader source) {this(c,changed,source,null);}
    LibraryIndex(Context c,Runnable changed,Reader source,String plexKey) {
        this.source=source;
        this.changed=changed;
        this.plexKey=plexKey;
        // Sonos keeps its original ID ranges so existing caches remain usable.
        stride=plexKey==null?100001:1000001;
        pageSize=plexKey==null?100:300;
        app=c.getApplicationContext();
        store=new Store(app,plexKey==null?SONOS_DB:plexFile(plexKey));
        if(plexKey!=null)retainPlex(plexKey);
    }

    private static String plexFile(String key){
        if(key==null || !key.matches("[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid Plex index key.");
        return "wave-plex-"+key+".db";
    }
    // Activity recreation and switching libraries can overlap an asynchronous
    // close. Never unlink a database under an active scanner or a WAL reader.
    private static final Map<String,Integer> users=new HashMap<>();
    private static final Set<String> forgotten=new HashSet<>();
    private static synchronized void retainPlex(String key){
        users.put(key,users.getOrDefault(key,0)+1);
    }
    private static synchronized void releasePlex(Context c,String key){
        int left=users.get(key)-1;
        if(left>0)users.put(key,left);
        else {
            users.remove(key);
            if(forgotten.remove(key))c.deleteDatabase(plexFile(key));
        }
    }
    static synchronized void forgetPlex(Context c,String key){
        String file=plexFile(key);
        if(users.containsKey(key))forgotten.add(key);
        else c.deleteDatabase(file);
    }
    State state(){return state;}

    // Background media controls can reuse the active index without retaining
    // the screen, opening another database or starting a scan.
    private static volatile WeakReference<LibraryIndex> latest=new WeakReference<>(null);
    static LibraryIndex forMedia(PlexConfig config){
        LibraryIndex index=latest.get();
        return index!=null && !index.closed && Objects.equals(index.plexKey,config==null?null:config.key)?index:null;
    }

    void start(Room room,boolean force) { start(room,force,false); }

    // A recovered connection can resume a partial scan immediately, even
    // inside the freshness window. Keep the normal cached-page validation.
    void reconnected(Room room) {
        if(plexKey!=null && room!=null)start(room,false,true);
    }

    private synchronized void start(Room room,boolean force,boolean recovered) {
        if(closed)return;
        if(latest.get()!=this)latest=new WeakReference<>(this);
        String key=room==null || !Sonos.privateIp(room.ip)?"":plexKey==null?room.id+"|"+room.ip:plexKey;
        long now=SystemClock.elapsedRealtime();
        if(!force && key.equals(current) && (key.isEmpty() || state.busy ||
                !recovered && now-lastCheck<(state.complete?60000:10000)))return;
        long ticket=++token;
        if(active!=null)active.cancel(true);
        if(!key.equals(current) || key.isEmpty())state=new State(empty(),key.isEmpty()?"":room.ip,!key.isEmpty(),"",++version);
        else state=new State(state,++version);
        current=key;lastCheck=now;lastNotice=0;
        if(!key.isEmpty())active=worker.submit(()->scan(ticket,room,force));
    }
    synchronized void close() {
        if(closed)return;
        closed=true;++token;
        if(active!=null)active.cancel(true);
        main.removeCallbacksAndMessages(null);
        worker.execute(()->{
            database=null;
            try{store.close();}finally{if(plexKey!=null)releasePlex(app,plexKey);}
        });
        worker.shutdown();
    }
    private boolean active(long ticket){return !closed && token==ticket && !Thread.currentThread().isInterrupted();}
    private synchronized void publish(long ticket,Part[] parts,String ip,boolean busy,String error) {
        if(!active(ticket))return;
        State before=state;
        state=new State(parts,ip,busy,error,++version);
        long now=SystemClock.elapsedRealtime();
        if(!busy)lastCheck=now;
        if(lastNotice==0 || now-lastNotice>=450 || !busy ||
                state.albumsComplete!=before.albumsComplete || state.tracksComplete!=before.tracksComplete ||
                state.artistsComplete!=before.artistsComplete) {
            lastNotice=now;
            if(changed!=null)main.post(()->{if(!closed && ticket==token)changed.run();});
        }
    }

    // A screen refresh never clears usable rows merely because the room is
    // offline. A previously unseen speaker must first pass the head check.
    private void scan(long ticket,Room room,boolean force) {
        Part[] visible=empty(),parts=empty();
        String error="";
        ChartMatch.Legacy legacy=null;
        Page trackHead=null;
        try {
            SQLiteDatabase db=store.getWritableDatabase();
            database=db;
            File old=plexKey==null?ChartMatch.legacyFile(app):null;
            String owner=plexKey==null?room.id:plexKey;
            for(int k=0;k<3;k++) {
                parts[k]=load(db,k);
                if(owner.equals(parts[k].room))visible[k]=parts[k];
            }
            publish(ticket,visible,room.ip,true,"");
            // Interleave all three directories so typed tracks, artist folders
            // and album art can appear before any one directory has finished.
            boolean first=true;
            while(active(ticket)) {
                boolean more=false;
                for(int k=0;k<3;k++){
                    Part p=parts[k];
                    if(p.failed || !first && p.ready())continue;
                    if(!active(ticket))return;
                    int start=first?0:p.done;
                    try {
                        Page page=k==TRACK && legacy!=null?legacy.page(start,pageSize):null;
                        if(page==null)page=source.browse(room.ip,IDS[k],start,pageSize);
                        if(!active(ticket))return;
                        if(page.total>=stride)throw new IOException("Too many entries.");
                        if(start!=0 && (page.total!=p.total || !page.updateId.equals(p.update))) {
                            if(p.restarts++>0)throw new IOException("Library changed.");
                            page=source.browse(room.ip,IDS[k],0,pageSize);
                            start=0;
                            if(!active(ticket))return;
                        }
                        if(start==0){
                            if(k==TRACK)trackHead=page;
                            long stamp=System.currentTimeMillis(),head=fingerprint(page);
                            boolean valid=!force && p.total==page.total && p.head==head &&
                                    page.updateId.equals(p.update) && p.done>=page.items.size() &&
                                    (!p.update.isEmpty() || stamp>=p.stamp && stamp-p.stamp<DAY);
                            if(valid){
                                if(!owner.equals(p.room)) {
                                    p.room=owner;
                                    db.execSQL("UPDATE parts SET room=? WHERE k=?",new Object[]{p.room,k});
                                }
                                visible[k]=p;
                                publish(ticket,visible,room.ip,true,error);
                                if(!p.ready())more=true;
                                continue;
                            }
                            Part next=new Part();
                            next.total=page.total;next.head=head;next.stamp=stamp;next.epoch=p.epoch+1;
                            next.update=page.updateId;next.room=owner;next.restarts=p.restarts;
                            parts[k]=p=next;
                        }
                        if(page.total>=stride || page.items.isEmpty() && p.done<p.total)
                            throw new IOException("Incomplete library page.");
                        savePage(db,k,p,page,room.ip);
                        visible[k]=p;
                        if(!p.ready())more=true;
                        publish(ticket,visible,room.ip,true,error);
                    } catch(InterruptedIOException interrupted){
                        if(!active(ticket))return;
                        p.failed=true;error=plexKey==null?"The speaker took too long. Refresh to resume.":
                                "Plex took too long. Refresh to resume.";
                    } catch(IOException offline){
                        p.failed=true;error=plexKey==null?"Couldn’t finish reading the music library. Refresh to resume.":
                                "Couldn’t finish reading Plex. Check your server and music source, then refresh.";
                    }
                }
                if(!more)break;
                if(old!=null && first && !force && trackHead!=null && !parts[TRACK].ready() && active(ticket))
                    legacy=ChartMatch.Legacy.open(old,room,trackHead);
                first=false;
            }
            if(legacy!=null){legacy.close();legacy=null;}
            if(old!=null && active(ticket) && visible[TRACK].ready() && old.exists())old.delete();
        } catch(RuntimeException unavailable) {
            error="Couldn’t update the music index. Check free space on this phone.";
        } finally {
            if(legacy!=null)legacy.close();
            publish(ticket,visible,room.ip,false,error);
        }
    }
    private static long fingerprint(Page first) {
        CRC32 out=new CRC32();
        for(Entry e:first.items){
            // Ignore the coordinator address in artwork and folder URIs.
            String[] fields={e.id,e.title,e.artist,e.album,e.folder?"":e.uri,e.genre,String.valueOf(e.year)};
            for(String s:fields){out.update(s.getBytes(StandardCharsets.UTF_8));out.update(0);}
        }
        return out.getValue();
    }
    private Part load(SQLiteDatabase db,int k){
        Part p=new Part();
        try(Cursor c=db.rawQuery("SELECT total,done,revision,head,stamp,room,epoch FROM parts WHERE k="+k,null)) {
            if(c.moveToFirst()){
                p.total=c.getInt(0);p.done=c.getInt(1);p.update=c.getString(2);p.head=c.getLong(3);
                p.stamp=c.getLong(4);p.room=c.getString(5);p.epoch=c.getLong(6);
            }
        }
        if(plexKey!=null && k==TRACK && p.done>0){
            // Resume offsets count all server rows. Unmapped rows have no
            // entry in the compact search table and cannot become queue items.
            try(Cursor c=db.rawQuery("SELECT COUNT(*) FROM names WHERE n<"+p.done,null)){
                if(c.moveToFirst())p.unmapped=p.done-c.getInt(0);
            }
        }
        return p;
    }
    private static String fold(String raw) {
        if(raw.isEmpty())return "";
        String s=Normalizer.normalize(raw,Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        s=MARKS.matcher(s).replaceAll("").replace("'","").replace("’","").replace("&"," and ");
        return SEPARATORS.matcher(s).replaceAll(" ").trim();
    }
    // A page and its resume offset are one transaction. No network call
    // holds a database lock. Only the small names table is scanned as you type.
    private void savePage(SQLiteDatabase db,int k,Part p,Page page,String ip) {
        int base=k*stride,skipped=0;
        db.beginTransactionNonExclusive();
        try(SQLiteStatement name=db.compileStatement("INSERT INTO names VALUES(?,?,?,?,?,?,?)");
            SQLiteStatement payload=db.compileStatement("INSERT INTO items VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            if(p.done==0){
                String where="n BETWEEN "+base+" AND "+(base+stride-1);
                db.delete("names",where,null);db.delete("items",where,null);
            }
            int index=base+p.done;
            for(Entry e:page.items) {
                if(Thread.currentThread().isInterrupted())throw new CancellationException();
                int n=index++;
                if(k==TRACK?e.folder || !e.playable:!e.folder){skipped++;continue;}
                String t=fold(e.title),a=k==ARTIST?"":fold(e.artist);
                String terms=t+" "+a+(k==TRACK?" "+fold(e.album):"");
                name.bindLong(1,n);name.bindLong(2,p.epoch);
                name.bindString(3,t);name.bindString(4,terms);
                name.bindString(5,k==TRACK?ChartMatch.key(e.title,e.artist):"");
                name.bindString(6,e.title);name.bindString(7,k==ALBUM?e.artist:"");
                name.executeInsert();
                payload.bindLong(1,n);payload.bindLong(2,p.epoch);payload.bindString(3,e.id);
                payload.bindString(4,e.title);payload.bindString(5,e.artist);
                payload.bindString(6,e.album);payload.bindString(7,e.art);payload.bindString(8,e.uri);
                payload.bindString(9,e.kind);payload.bindLong(10,e.duration);payload.bindLong(11,e.track);
                payload.bindString(12,e.meta);payload.bindString(13,e.genre);
                payload.bindLong(14,e.year);payload.bindString(15,ip);payload.executeInsert();
            }
            db.execSQL("INSERT OR REPLACE INTO parts VALUES(?,?,?,?,?,?,?,?)",
                    new Object[]{k,p.total,index-base,p.update,p.head,p.stamp,p.room,p.epoch});
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
        p.done+=page.items.size();
        if(plexKey!=null && k==TRACK)p.unmapped+=skipped;
    }
    private static final class Store extends SQLiteOpenHelper {
        Store(Context c,String file){super(c,file,null,2);setWriteAheadLoggingEnabled(true);}
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE parts(k INTEGER PRIMARY KEY,total INTEGER,done INTEGER,revision TEXT,head INTEGER,stamp INTEGER,room TEXT,epoch INTEGER)");
            db.execSQL("CREATE TABLE names(n INTEGER PRIMARY KEY,epoch INTEGER,t TEXT,terms TEXT,chart TEXT,title TEXT,credit TEXT)");
            db.execSQL("CREATE TABLE items(n INTEGER PRIMARY KEY,epoch INTEGER,identifier TEXT,title TEXT,artist TEXT,album TEXT,art TEXT,uri TEXT,kind TEXT,duration INTEGER,track INTEGER,meta TEXT,genre TEXT,year INTEGER,source TEXT)");
            artworkIndexes(db);
        }
        private static void artworkIndexes(SQLiteDatabase db) {
            db.execSQL("CREATE INDEX track_link ON items(uri) WHERE kind='track'");
            db.execSQL("CREATE INDEX album_covers ON items(artist COLLATE NOCASE,title COLLATE NOCASE) "+
                    "WHERE kind='album' AND art<>''");
            db.execSQL("CREATE INDEX track_covers ON items(artist COLLATE NOCASE,album COLLATE NOCASE) "+
                    "WHERE kind='track' AND art<>''");
        }
        @Override public void onUpgrade(SQLiteDatabase db,int from,int to) {
            // Build the new indexes in place. Preserve the 2.3 catalogue and
            // the last committed page of any unfinished speaker scan.
            if(from<2)artworkIndexes(db);
        }
    }

    /** Worker only. Sample several parts of the last Sonos scan so a second
     * share is not hidden by many tracks from an artist at the start. Never
     * infer a Sonos path from Plex's own generated URIs. */
    List<String> exampleUris(){
        if(cancelled() || !app.getDatabasePath(SONOS_DB).isFile())return Collections.emptyList();
        List<String> samples=new ArrayList<>();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(app.getDatabasePath(SONOS_DB).getPath(),
                null,SQLiteDatabase.OPEN_READONLY)){
            int done;
            try(Cursor c=db.rawQuery("SELECT done FROM parts WHERE k=0",null)){
                if(!c.moveToFirst())return samples;
                done=c.getInt(0);
            }
            int count=Math.min(20,done);
            for(int i=0;i<count && !cancelled();i++){
                try(Cursor c=db.rawQuery("SELECT uri FROM items WHERE n>=? AND n<? AND kind='track' "+
                        "AND uri LIKE 'x-file-cifs://%' ORDER BY n LIMIT 1",new String[]{
                        Integer.toString(i*done/count),Integer.toString((i+1)*done/count)})){
                    if(c.moveToFirst())samples.add(c.getString(0));
                }
            }
        }catch(SQLiteException|IllegalStateException unavailable){ /* Users can still enter a share manually. */ }
        return samples;
    }

    private boolean cancelled(){return closed || Thread.currentThread().isInterrupted();}
    private static final class Result {
        final int n,score;
        Result(int n,int score){this.n=n;this.score=score;}
    }
    private String range(State s,int k) {
        int base=stride*k;
        return "n BETWEEN "+base+" AND "+(base+s.count(k)-1)+" AND epoch="+s.epoch[k];
    }
    /** Worker thread. Match accent-insensitive words, even across columns,
     * and rank exact names, prefixes and word boundaries ahead of substrings. */
    List<Entry> search(String query,String category,int limit) {
        if(query==null || query.length()>160 || limit<1 || cancelled())return Collections.emptyList();
        String q=fold(query);
        if(q.isEmpty())return Collections.emptyList();
        limit=Math.min(limit,200);
        State s=state;
        boolean all=category==null || category.isEmpty();
        List<Result> results=new ArrayList<>();
        try {
            SQLiteDatabase db=database;if(db==null)return Collections.emptyList();
            StringBuilder where=new StringBuilder();
            ArrayList<String> params=new ArrayList<>(Arrays.asList(q,q," "+q,q));
            for(String word:new LinkedHashSet<>(Arrays.asList(q.split(" ")))) {
                where.append(" AND instr(terms,?)>0");params.add(word);
            }
            String[] bind=params.toArray(new String[0]);
            for(int k:new int[]{ARTIST,TRACK,ALBUM}){
                if(s.count(k)==0 || !all && !IDS[k].equals(category))continue;
                if(cancelled())return Collections.emptyList();
                String sql="SELECT n, CASE WHEN t=? THEN 0 WHEN instr(t,?)=1 THEN 1 "+
                        "WHEN instr(' '||t,?)>0 THEN 2 WHEN instr(t,?)>0 THEN 3 ELSE 4 END AS score "+
                        "FROM names WHERE "+range(s,k)+where+" ORDER BY score,length(t),n LIMIT "+limit;
                try(Cursor c=db.rawQuery(sql,bind)) {
                    int i=0;
                    while(c.moveToNext()){
                        int score=10*c.getInt(1)+(k==ARTIST?0:k==TRACK?1:2);
                        // Include songs even with hundreds of matching artists.
                        if(all && k!=TRACK && i>=3)score+=50;
                        results.add(new Result(c.getInt(0),score));i++;
                    }
                }
            }
            results.sort(Comparator.comparingInt(r->r.score));
            ArrayList<Integer> ids=new ArrayList<>();
            for(Result r:results) {ids.add(r.n);if(ids.size()==limit)break;}
            return entries(db,s,ids);
        } catch(SQLiteException|IllegalStateException unavailable){return Collections.emptyList();}
    }

    private static String artwork(String ip,String source,String url) {
        String from="http://"+source+":1400/";
        return url.startsWith(from)?"http://"+ip+":1400/"+url.substring(from.length()):url;
    }
    private boolean sameLibrary(State initial) {
        State current=state;
        return !cancelled() && initial.ip.equals(current.ip) &&
                initial.epoch[TRACK]==current.epoch[TRACK] && initial.epoch[ALBUM]==current.epoch[ALBUM];
    }
    private static boolean usableUri(String uri){
        return uri!=null && !uri.isEmpty() && uri.length()<=8192;
    }
    /** Worker only. Use the actual URI to recover metadata for a queue row
     * that may not carry the library's full artist / album information. */
    Entry trackFor(String trackUri){
        State s=state;
        SQLiteDatabase db=database;
        if(db==null || cancelled() || s.scanned==0 || !usableUri(trackUri))return null;
        try(Cursor c=db.rawQuery("SELECT n FROM items WHERE kind='track' AND uri=? AND "+
                range(s,TRACK)+" LIMIT 1",new String[]{trackUri})){
            if(!c.moveToFirst())return null;
            List<Entry> found=entries(db,s,Collections.singletonList(c.getInt(0)));
            return found.isEmpty() || !sameLibrary(s)?null:found.get(0);
        }catch(SQLiteException|IllegalStateException unavailable){return null;}
    }
    List<String> artFor(String artist,String album){return artFor(artist,album,null);}
    /** Only look up covers on a worker. Match both tags exactly, keeping
     * edition labels and punctuation. Never infer the album from title alone
     * or borrow art from a compilation with an ambiguous artist credit. */
    List<String> artFor(String artist,String album,Entry track){
        State s=state;
        SQLiteDatabase db=database;
        if(db==null || cancelled() || s.scanned+s.albums==0)return Collections.emptyList();
        if(track!=null){
            if(!track.artist.trim().isEmpty())artist=track.artist;
            if(!track.album.trim().isEmpty())album=track.album;
        }
        artist=artist==null?"":artist.trim();
        album=album==null?"":album.trim();
        String credit=fold(artist);
        boolean match=!credit.isEmpty() && !credit.equals("various") && !credit.equals("various artists") &&
                !credit.equals("va") && !credit.equals("v a") && !credit.equals("unknown artist") &&
                !credit.equals("unknown") && !album.isEmpty() && !"unknown album".equalsIgnoreCase(album) &&
                !"unknown".equalsIgnoreCase(album) && !"untitled".equalsIgnoreCase(album);
        LinkedHashSet<String> found=new LinkedHashSet<>();
        try {
            if(match && s.albums>0)coverRows(db,s,ALBUM,artist,album,found);
            if(found.size()<3 && track!=null && !track.art.isEmpty())found.add(track.art);
            if(match && s.scanned>0 && found.size()<3)coverRows(db,s,TRACK,artist,album,found);
            return sameLibrary(s)?new ArrayList<>(found):Collections.emptyList();
        } catch(SQLiteException|IllegalStateException unavailable){return Collections.emptyList();}
    }
    private void coverRows(SQLiteDatabase db,State s,int k,String artist,String album,
                                  Set<String> out){
        String kind=k==ALBUM?"album":"track",field=k==ALBUM?"title":"album";
        String sql="SELECT DISTINCT art,source FROM items WHERE kind='"+kind+"' AND art<>'' "+
                "AND artist=? COLLATE NOCASE AND "+field+"=? COLLATE NOCASE AND "+range(s,k)+" LIMIT 4";
        try(Cursor c=db.rawQuery(sql,new String[]{artist,album})){
            while(out.size()<3 && c.moveToNext())out.add(artwork(s.ip,c.getString(1),c.getString(0)));
        }
    }

    List<Entry> albums(){return albums(null);}
    List<Entry> albums(PopularAlbums filter) {
        State s=state;
        if(s.albums==0 || cancelled())return Collections.emptyList();
        try {
            SQLiteDatabase db=database;if(db==null)return Collections.emptyList();
            List<Integer> ids=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT n,title,credit FROM names WHERE "+range(s,ALBUM),null)){
                while(c.moveToNext()){
                    if(cancelled())return Collections.emptyList();
                    if(filter==null || filter.matches(c.getString(1),c.getString(2)))ids.add(c.getInt(0));
                }
            }
            return entries(db,s,ids);
        }catch(SQLiteException|IllegalStateException unavailable){return Collections.emptyList();}
    }

    private ChartMatch.Ranked ranking;
    private int rankedRows;
    private long rankedEpoch;
    private String rankedIp="";
    private final Object rankingLock=new Object();
    /** Reuse the ranking map and only examine pages added since this period
     * was last displayed. Switching periods reads the compact local keys. */
    List<Entry> hits(List<ChartMatch.Song> songs,int limit) {
        if(songs==null || songs.isEmpty() || limit<1 || cancelled())return Collections.emptyList();
        synchronized(rankingLock) {
            State s=state;
            if(s.scanned==0 || cancelled())return Collections.emptyList();
            limit=Math.min(100,limit);
            try {
                SQLiteDatabase db=database;if(db==null)return Collections.emptyList();
                if(ranking==null || ranking.songs!=songs || ranking.limit!=limit ||
                        rankedRows>s.scanned || rankedEpoch!=s.epoch[TRACK] || !rankedIp.equals(s.ip)) {
                    ranking=new ChartMatch.Ranked(songs,limit);
                    rankedRows=0;rankedEpoch=s.epoch[TRACK];rankedIp=s.ip;
                }
                if(rankedRows<s.scanned){
                    TreeMap<Integer,Integer> ids=new TreeMap<>();
                    try(Cursor c=db.rawQuery("SELECT n,chart,title FROM names WHERE "+range(s,TRACK)+" AND n>="+rankedRows,null)){
                        while(c.moveToNext()){
                            if(cancelled())return Collections.emptyList();
                            Integer rank=ranking.rank(c.getString(1));
                            if(rank==null || ids.size()>=limit && rank>ids.lastKey())continue;
                            if(!ids.containsKey(rank) || ChartMatch.exact(songs.get(rank).title,c.getString(2)))
                                ids.put(rank,c.getInt(0));
                            if(ids.size()>limit)ids.pollLastEntry();
                        }
                    }
                    List<Entry> selected=entries(db,s,new ArrayList<>(ids.values()));
                    if(cancelled() || state.epoch[TRACK]!=s.epoch[TRACK])return Collections.emptyList();
                    for(Entry e:selected) {
                        Integer rank=ranking.rank(ChartMatch.key(e.title,e.artist));
                        if(rank!=null)ranking.accept(rank,e);
                    }
                    rankedRows=s.scanned;
                }
                return ranking.results();
            } catch(SQLiteException|IllegalStateException unavailable){return Collections.emptyList();}
        }
    }

    // Hydrate only visible / matching entries, with their original DIDL and
    // Sonos IDs. The same index can serve another coordinator after validating
    // its first pages. In that case fetch artwork from the current speaker.
    private List<Entry> entries(SQLiteDatabase db,State s,List<Integer> ids){
        List<Entry> out=new ArrayList<>(ids.size());
        for(int i=0;i<ids.size();i+=100){
            if(cancelled())return Collections.emptyList();
            List<Integer> batch=ids.subList(i,Math.min(i+100,ids.size()));
            StringJoiner numbers=new StringJoiner(",");
            for(int n:batch)numbers.add(Integer.toString(n));
            Map<Integer,Entry> items=new HashMap<>();
            try(Cursor c=db.rawQuery("SELECT * FROM items WHERE n IN ("+numbers+")",null)) {
                while(c.moveToNext()){
                    int n=c.getInt(0),kind=n/stride;
                    if(c.getLong(1)!=s.epoch[kind])continue;
                    String art=artwork(s.ip,c.getString(14),c.getString(6));
                    items.put(n,new Entry(c.getString(2),c.getString(3),c.getString(4),
                            c.getString(5),art,c.getString(7),c.getString(8),kind!=TRACK,
                            c.getInt(9),c.getInt(10),c.getString(11),c.getString(12),c.getInt(13)));
                }
            }
            for(int n:batch){Entry item=items.get(n);if(item!=null)out.add(item);}
        }
        return out;
    }
}
