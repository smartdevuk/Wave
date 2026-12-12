package uk.smartdev.wave;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import uk.smartdev.wave.MusicCatalog.Entry;

/**
 * SoYes playlists live on the phone. Each row holds a local track and DIDL
 * or a profile-scoped Plex reference. Never persist a temporary relay URL.
 * Immutable snapshots also keep an in-progress play request stable during edits.
 */
final class WaveLists extends SQLiteOpenHelper {
    static final int NAME_LIMIT=60;
    private static WaveLists instance;
    static synchronized WaveLists get(Context c) {
        String scope=MusicHistory.scope(c);
        if(instance==null || !instance.scope.equals(scope)){
            if(instance!=null)instance.close();
            instance=new WaveLists(c.getApplicationContext(),scope);
        }
        return instance;
    }

    static final class Listing {
        final String id, name;
        final List<Entry> tracks;
        Listing(String id,String name,List<Entry> tracks) {
            this.id=id;
            this.name=name;
            this.tracks=Collections.unmodifiableList(new ArrayList<>(tracks));
        }
    }

    private LinkedHashMap<String,Listing> library;
    private volatile long version;
    long version(){return version;}
    private final Context app;
    private final String scope;
    WaveLists(Context context) {this(context,MusicHistory.scope(context));}
    private WaveLists(Context context,String scope) {
        super(context,scope.isEmpty()?"wave-lists.db":"wave-lists-"+scope+".db",null,1);
        app=context.getApplicationContext();
        this.scope=scope;
    }
    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE playlists (id TEXT PRIMARY KEY, name TEXT NOT NULL, name_key TEXT UNIQUE NOT NULL)");
        db.execSQL("CREATE TABLE tracks (list_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,"
                +"uri TEXT NOT NULL, ordinal INTEGER NOT NULL, item_id TEXT, title TEXT, artist TEXT, album TEXT,"
                +"art TEXT, duration INTEGER, track_no INTEGER, meta TEXT, genre TEXT, year INTEGER,"
                +"PRIMARY KEY(list_id,uri))");
        db.execSQL("CREATE INDEX by_position ON tracks(list_id,ordinal)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int previous,int next) {
        throw new IllegalStateException("Unsupported playlist database version");
    }

    private static String key(String name) {
        return Normalizer.normalize(name,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
    private String validate(String id,String input) {
        String name=input==null?"":input.replaceAll("[\\p{Z}\\s]+"," ").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("Give the playlist a name");
        if (name.length()>NAME_LIMIT) throw new IllegalArgumentException("Use 60 characters or fewer");
        String candidate=key(name);
        for (Listing existing:library.values()) {
            if (!existing.id.equals(id) && key(existing.name).equals(candidate))
                throw new IllegalArgumentException("That playlist name is already in use");
        }
        return name;
    }

    private void load() {
        if (library!=null) return;
        LinkedHashMap<String,Listing> loaded=new LinkedHashMap<>();
        SQLiteDatabase db=getReadableDatabase();
        try (Cursor lists=db.rawQuery("SELECT id,name FROM playlists ORDER BY rowid",null)) {
            while(lists.moveToNext()) {
                String id=lists.getString(0);
                ArrayList<Entry> tracks=new ArrayList<>();
                try (Cursor c=db.rawQuery("SELECT item_id,title,artist,album,art,uri,duration,track_no,meta,genre,year "
                        +"FROM tracks WHERE list_id=? ORDER BY ordinal",new String[]{id})) {
                    while(c.moveToNext()) {
                        tracks.add(new Entry(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                                c.getString(4),c.getString(5),"track",false,c.getInt(6),c.getInt(7),
                                c.getString(8),c.getString(9),c.getInt(10)));
                    }
                }
                loaded.put(id,new Listing(id,lists.getString(1),tracks));
            }
        }
        library=loaded;
    }
    synchronized List<Listing> all() {
        load();
        return new ArrayList<>(library.values());
    }
    synchronized Listing find(String id) {
        load();
        return library.get(id);
    }

    /** Resolve the song that was pressed, even if its queue position has since changed.
     * No library scan or further request to the speaker is needed. Worker thread only. */
    static Entry fromQueue(Sonos.Item item,LibraryIndex index) {
        Entry remote=MusicHistory.original(item.uri);
        if(remote!=null)return remote;
        String uri=item.uri;
        if(!MusicHistory.library(uri))return null;
        Entry cached=index==null?null:index.trackFor(uri);
        String title=Sonos.first(cached==null?"":cached.title,item.title,"Untitled");
        String artist=Sonos.first(cached==null?"":cached.artist,item.artist);
        String album=Sonos.first(cached==null?"":cached.album,item.album);
        String art=Sonos.first(cached==null?"":cached.art,item.art);
        int duration=cached==null || cached.duration<=0?item.duration:cached.duration;
        // Queue IDs and provider metadata are transient. Use only a stable track reference.
        String id=MusicHistory.trackId(uri);
        return new Entry(id,title,artist,album,art,uri,"track",false,duration,cached==null?0:cached.track,
                MusicHistory.metadata(id,title,artist,album,uri),cached==null?"":cached.genre,cached==null?0:cached.year);
    }
    synchronized Listing create(String input) {
        load();
        String id=UUID.randomUUID().toString();
        String name=validate(id,input);
        ContentValues v=new ContentValues();
        v.put("id",id); v.put("name",name); v.put("name_key",key(name));
        getWritableDatabase().insertOrThrow("playlists",null,v);
        Listing item=new Listing(id,name,Collections.emptyList());
        library.put(id,item);version++;
        return item;
    }
    synchronized boolean rename(String id,String input) {
        Listing current=find(id);
        if (current==null) return false;
        String name=validate(id,input);
        if (current.name.equals(name)) return true;
        ContentValues v=new ContentValues();
        v.put("name",name); v.put("name_key",key(name));
        if (getWritableDatabase().update("playlists",v,"id=?",new String[]{id})!=1) return false;
        library.put(id,new Listing(id,name,current.tracks));
        return true;
    }

    /** One transaction for the whole album. First copy wins, including within a batch. */
    synchronized int add(String id,List<Entry> items) {
        if(!scope.equals(MusicHistory.scope(app)))return 0;
        Listing current=find(id);
        if (current==null || items.isEmpty()) return 0;
        HashSet<String> seen=new HashSet<>();
        for (Entry track:current.tracks) seen.add(track.uri);
        ArrayList<Entry> tracks=new ArrayList<>(current.tracks);
        for (Entry item:items) {
            if(item==null || !item.playable || item.folder || !"track".equals(item.kind))continue;
            if(item.uri.startsWith("http://")){
                Entry remote=MusicHistory.original(item.uri);
                if(remote!=null)item=remote;
                // An expired PlexRelay URL contains a 24-byte random path.
                // Other local playlist imports can include ordinary HTTP tracks.
                else if(item.uri.matches("http://[0-9.]+:[0-9]+/[a-f0-9]{48}[.][a-z0-9]{2,5}"))continue;
            }
            if(item==null || !MusicHistory.belongs(scope,item.uri) || !seen.add(item.uri))continue;
            tracks.add(MusicHistory.persistent(item,scope));
        }
        int count=tracks.size()-current.tracks.size();
        if (count==0) return 0;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try (SQLiteStatement insert=db.compileStatement(
                "INSERT INTO tracks(list_id,uri,ordinal,item_id,title,artist,album,art,duration,track_no,meta,genre,year)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (int i=current.tracks.size();i<tracks.size();i++) {
                Entry e=tracks.get(i);
                insert.bindString(1,id); insert.bindString(2,e.uri); insert.bindLong(3,i);
                insert.bindString(4,e.id); insert.bindString(5,e.title); insert.bindString(6,e.artist);
                insert.bindString(7,e.album); insert.bindString(8,e.art); insert.bindLong(9,e.duration);
                insert.bindLong(10,e.track); insert.bindString(11,e.meta);
                insert.bindString(12,e.genre); insert.bindLong(13,e.year);
                insert.executeInsert();
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        library.put(id,new Listing(id,current.name,tracks));version++;
        return count;
    }

    synchronized boolean remove(String id,String uri) {return edit(id,uri,-1);}
    synchronized boolean move(String id,String uri,int toIndex) {
        return toIndex>=0 && edit(id,uri,toIndex);
    }
    // Locate by URI again at commit time. A stale menu must never edit a different song.
    private boolean edit(String id,String uri,int to) {
        Listing current=find(id);
        if (current==null || to>=current.tracks.size()) return false;
        int from=0;
        while (from<current.tracks.size() && !current.tracks.get(from).uri.equals(uri)) from++;
        if (from==current.tracks.size()) return false;
        if (from==to) return true;
        ArrayList<Entry> tracks=new ArrayList<>(current.tracks);
        Entry item=tracks.remove(from);
        if (to>=0) tracks.add(to,item);
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            if (to<0) {
                db.delete("tracks","list_id=? AND uri=?",new String[]{id,uri});
                db.execSQL("UPDATE tracks SET ordinal=ordinal-1 WHERE list_id=? AND ordinal>?",new Object[]{id,from});
            } else {
                int shift=to>from?-1:1;
                db.execSQL("UPDATE tracks SET ordinal=ordinal+? WHERE list_id=? AND ordinal BETWEEN ? AND ?",
                        new Object[]{shift,id,Math.min(from,to),Math.max(from,to)});
                db.execSQL("UPDATE tracks SET ordinal=? WHERE list_id=? AND uri=?",new Object[]{to,id,uri});
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        library.put(id,new Listing(id,current.name,tracks));
        return true;
    }
    synchronized boolean delete(String id) {
        if (find(id)==null) return false;
        if (getWritableDatabase().delete("playlists","id=?",new String[]{id})!=1) return false;
        library.remove(id);
        return true;
    }
    @Override public synchronized void close() {
        super.close();
        library=null;
    }
}
