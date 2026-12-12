package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import uk.smartdev.wave.MusicCatalog.Entry;

/**
 * Local music statistics only. Count one playback once by library URI,
 * irrespective of which room, album, playlist or search started it.
 */
final class MusicHistory {
    static final class Hit {
        final Entry entry;
        final int plays;
        Hit(Entry entry,int plays) {this.entry=entry;this.plays=plays;}
    }

    private static MusicHistory instance;
    static synchronized MusicHistory get(Context c) {
        if (instance==null) instance=new MusicHistory(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final SharedPreferences settings;
    private final Counts counts;
    private volatile long version;

    private MusicHistory(Context app) {
        this.app=app;
        settings=app.getSharedPreferences("wave-music-history",Context.MODE_PRIVATE);
        counts=new Counts(app);
    }

    boolean enabled() {return settings.getBoolean("enabled",true);}
    long version() {return version;}

    synchronized void enabled(boolean value) {
        if (enabled()==value) return;
        settings.edit().putBoolean("enabled",value).apply();
        ++version;
        if (!value) MusicWatch.end(app);
    }

    synchronized void clear() {
        ++version;
        SQLiteDatabase db=counts.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("plays",null,null);
            db.delete("songs",null,null);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    // Store no provider media URLs, playback tokens, station names or speech.
    static boolean library(String uri) {
        if (uri==null || uri.length()<15 || uri.length()>8192 ||
                !uri.regionMatches(true,0,"x-file-cifs:",0,12)) return false;
        String path=uri.substring(12).replaceFirst("^/+","");
        int slash=path.indexOf('/');
        return slash>0 && slash<path.length()-1 && path.substring(0,slash).indexOf('@')<0 &&
                !uri.contains("?") && !uri.contains("#") && !uri.contains("\n") && !uri.contains("\r");
    }

    synchronized void record(Entry track,long now,long expectedVersion) {
        if (!enabled() || expectedVersion!=version || !library(track.uri) ||
                !"track".equals(track.kind) || track.folder || track.title.isEmpty()) return;
        SQLiteDatabase db=counts.getWritableDatabase();
        db.beginTransaction();
        try {
            // Replays update artwork and metadata without splitting an existing count.
            db.execSQL("INSERT OR IGNORE INTO songs(uri) VALUES(?)",new Object[]{track.uri});
            db.execSQL("UPDATE songs SET title=?, artist=?, album=?, art=?, length=?, number=?, genre=?, year=? WHERE uri=?",
                    new Object[]{track.title,track.artist,track.album,track.art,track.duration,track.track,track.genre,track.year,track.uri});
            db.execSQL("INSERT INTO plays(song,stamp) SELECT id,? FROM songs WHERE uri=?",
                    new Object[]{now,track.uri});
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
        ++version;
    }

    List<Hit> top(int days,int limit) {
        return top(days,limit,System.currentTimeMillis());
    }

    List<Hit> top(int days,int limit,long now) {
        if (limit<1) return Collections.emptyList();
        long start=days>0?now-TimeUnit.DAYS.toMillis(days):0;
        List<Hit> items=new ArrayList<>();
        // Group the small numeric rows first. Load metadata for ranked songs only.
        String query="SELECT s.uri,s.title,s.artist,s.album,s.art,s.length,s.number,r.plays,s.genre,s.year FROM ("+
                "SELECT song, COUNT(*) AS plays, MAX(stamp) AS last FROM plays WHERE stamp>=? AND stamp<=? GROUP BY song"+
                " ORDER BY plays DESC, last DESC, song DESC LIMIT ?) AS r JOIN songs s ON s.id=r.song"+
                " ORDER BY r.plays DESC, r.last DESC, r.song DESC";
        try (Cursor c=counts.getReadableDatabase().rawQuery(query,
                new String[]{Long.toString(start),Long.toString(now),Integer.toString(limit)})) {
            while (c.moveToNext()) {
                String uri=c.getString(0);
                String id="S:"+uri.substring(12);
                String title=c.getString(1),artist=c.getString(2),album=c.getString(3);
                Entry track=new Entry(id,title,artist,album,c.getString(4),uri,"track",false,c.getInt(5),c.getInt(6),
                        metadata(id,title,artist,album,uri),c.getString(8),c.getInt(9));
                items.add(new Hit(track,c.getInt(7)));
            }
        }
        return items;
    }

    // The saved queue ID is ephemeral. Recreate a local-library entry from
    // the stable network path instead. No provider session descriptors are kept.
    private static String metadata(String id,String title,String artist,String album,String uri) {
        return "<DIDL-Lite xmlns='urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/' "+
                "xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/'>"+
                "<item id='"+Sonos.escaped(id)+"' parentID='A:TRACKS' restricted='true'>"+
                "<dc:title>"+Sonos.escaped(title)+"</dc:title><dc:creator>"+Sonos.escaped(artist)+"</dc:creator>"+
                "<upnp:album>"+Sonos.escaped(album)+"</upnp:album>"+
                "<upnp:class>object.item.audioItem.musicTrack</upnp:class>"+
                "<res protocolInfo='x-file-cifs:*:*:*'>"+Sonos.escaped(uri)+"</res>"+
                "<desc id='cdudn' nameSpace='urn:schemas-rinconnetworks-com:metadata-1-0/'>"+
                "RINCON_AssociatedZPUDN</desc></item></DIDL-Lite>";
    }

    private static final class Counts extends SQLiteOpenHelper {
        Counts(Context c) {
            super(c,"wave-listening.db",null,1);
            setWriteAheadLoggingEnabled(true);
        }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE songs(id INTEGER PRIMARY KEY, uri TEXT NOT NULL UNIQUE, "+
                    "title TEXT, artist TEXT, album TEXT, art TEXT, length INTEGER, number INTEGER, genre TEXT, year INTEGER)");
            db.execSQL("CREATE TABLE plays(song INTEGER NOT NULL, stamp INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX played ON plays(song,stamp)");
        }
        @Override public void onUpgrade(SQLiteDatabase db,int from,int to) {
            throw new IllegalStateException("Unsupported listening history version");
        }
    }

    /**
     * Only credit progress between ordinary playing samples, capped at elapsed
     * time. Seeks, stale responses and time away from the network earn nothing.
     */
    static final class Counter {
        private String uri="";
        private int index,position=-1;
        private long last, listened;
        private boolean playing, counted;

        static int secondsRequired(int duration) {
            return duration<=0 || duration>=60?30:(duration+1)/2;
        }
        boolean sample(Sonos.Now n,long elapsed) {
            if (n==null || !library(n.trackUri)) {
                playing=false;
                return false;
            }
            boolean active="PLAYING".equals(n.state);
            int seconds=n.position;
            long delta=elapsed-last;
            // Repeat-one starts near zero at a natural boundary without changing
            // queue index. A manual rewind partway through a song is not a replay.
            boolean repeat=active && playing && counted && n.duration>0 && seconds>=0 &&
                    seconds<position && position>=n.duration-24 && seconds<=23 &&
                    Math.abs((n.duration-position+seconds)*1000L-delta)<=2300;
            // A queue edit can move the current song to a different index
            // without restarting it. Keep its count while playback progresses.
            boolean restarted=index!=n.track && seconds>=0 && seconds<position;
            if (!uri.equals(n.trackUri) || restarted || repeat) {
                counted=false;
                listened=0;
                playing=false;
            }
            if (active && playing && !counted && seconds>=0 && position>=0 && delta>0 && delta<=45000) {
                long progress=(seconds-(long)position)*1000;
                if (progress>0 && progress<=delta+1800 && progress>=delta-2500)
                    listened+=Math.min(progress,delta);
            }
            uri=n.trackUri; index=n.track; last=elapsed; position=seconds; playing=active;
            if (!counted && active && listened>=secondsRequired(n.duration)*1000L) {
                counted=true;
                return true;
            }
            return false;
        }

        long delay(Sonos.Now n) {
            if (n==null || !playing || n.position<0) return 8000L;
            int left=n.duration-n.position;
            if (counted) return left>0?Math.min(21000L,(left+1L)*1000):15500L;
            long until=secondsRequired(n.duration)*1000L-listened;
            return Math.max(1000L,Math.min(10500L,until+400));
        }
    }
}
