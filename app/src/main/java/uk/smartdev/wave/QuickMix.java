package uk.smartdev.wave;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import static uk.smartdev.wave.MusicCatalog.*;

/** Read-only, bounded sampling of the selected library. Call on a worker thread. */
final class QuickMix {
    private static final int PAGE=64, MAX_CALLS=26;
    private static final List<String> GENRE_NAMES=Arrays.asList("Indie","Rock","Pop","Classical","UK indie");
    private static final Pattern SEPARATORS=Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern MARKS=Pattern.compile("\\p{M}+");

    // A conservative fallback for UK collections tagged only as Indie, Alternative or Rock.
    // Match complete artist names, never substrings in song titles or directory names.
    private static final Set<String> UK=new HashSet<>(Arrays.asList(
            "arctic monkeys","blur","oasis","suede","pulp","verve","smiths","stone roses","libertines",
            "franz ferdinand","bloc party","foals","wombats","kooks","supergrass","stereophonics",
            "elbow","kaiser chiefs","manic street preachers","james","ash","courteeners","kasabian",
            "vaccines","maccabees","sundays","charlatans","happy mondays","belle and sebastian",
            "belle sebastian","housemartins","wedding present","primal scream","teenage fanclub",
            "radiohead","joy division","new order","cure","pale waves","wet leg","florence and the machine",
            "florence the machine","wolf alice","alt j","xx","last shadow puppets","catfish and the bottlemen",
            "two door cinema club","peace","bombay bicycle club","glasvegas","bis","british sea power",
            "doves","feeder","kula shaker","ocean colour scene","shed seven","cast","bluetones",
            "echo and the bunnymen","echo the bunnymen","jesus and mary chain","sleeper","ride","slowdive",
            "razorlight","editors","gomez","biffy clyro","travis","keane","snow patrol","mystery jets",
            "cribs","lathums","inspiral carpets","sundara karma","easy life","yard act"
    ));

    static List<String> names(int month) {
        List<String> names=new ArrayList<>();
        if(month==12) names.add("Christmas");
        if(month>=6 && month<=8) names.add("Summer");
        names.addAll(GENRE_NAMES);
        names.add("All songs");
        return names;
    }

    interface Search {
        Page search(String ip,String id,String term,int offset,int limit) throws IOException;
    }
    static List<Entry> build(Sonos.Room room,String mix,int count) throws IOException {
        return build(room,mix,count,MusicCatalog::search);
    }
    static List<Entry> build(Sonos.Room room,String mix,int count,Search search) throws IOException {
        if(room==null || !room.id.equals(room.coordinator)) throw new IOException("Choose a room or group first.");
        if(count<=0 || count>100) throw new IOException("Choose between 1 and 100 songs.");
        if(!GENRE_NAMES.contains(mix) && !"All songs".equals(mix) && !"Christmas".equals(mix) && !"Summer".equals(mix))
            throw new IOException("Unknown mix.");
        QuickMix q=new QuickMix(room.ip,mix,count,search);
        q.load();
        checkCancelled();
        return q.sequence();
    }

    private final String ip, mix;
    private final Search source;
    private final int count;
    private final Random random=new Random();
    private final long started=System.nanoTime();
    private final Map<String,Entry> pool=new LinkedHashMap<>();
    private final Set<String> songs=new HashSet<>(), visited=new HashSet<>();
    private int calls;

    private QuickMix(String ip,String mix,int count,Search search) {
        this.ip=ip; this.mix=mix; this.count=count; this.source=search;
    }

    private static String words(String raw) {
        if(raw==null || raw.isEmpty()) return "";
        String plain=MARKS.matcher(Normalizer.normalize(raw,Normalizer.Form.NFD)).replaceAll("");
        return SEPARATORS.matcher(plain.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }
    private static String artist(String name) {
        String key=words(name);
        return key.startsWith("the ")?key.substring(4):key;
    }
    private static boolean has(String raw,String... terms) {
        String key=" "+words(raw)+" ";
        for(String term:terms) if(key.contains(" "+term+" "))return true;
        return false;
    }
    private boolean genre(String s) {
        switch(mix) {
            case "Indie": return has(s,"indie","indiepop","indierock","britpop","brit pop","madchester");
            case "Rock": return has(s,"rock","rockabilly","postrock","rocknroll","hardrock");
            case "Pop": return has(s,"pop","poprock","synthpop","electropop","britpop","indiepop","kpop");
            case "Classical": return has(s,"classical","baroque","orchestral","opera","chamber music",
                    "symphony","concerto","classique","klassik","neoclassical");
            case "UK indie": return has(s,"britpop","brit pop","madchester") ||
                    has(s,"indie","indiepop","indierock") && has(s,"british","brit","uk","u k","english","scottish","welsh","northern irish");
            case "Christmas": return has(s,"christmas","xmas","x mas","yuletide","christmastime","noel",
                    "navidad","weihnachten","jingle bells","mistletoe","santa claus","rudolph","sleigh ride",
                    "winter wonderland","silent night","fairytale of new york","festive","holy night","jingle bell");
            case "Summer": return has(s,"summer","summertime","sunshine","midsummer","summerfest",
                    "heatwave","heat wave","sunny day","summernight","beach party","sunny afternoon");
            default: return false;
        }
    }
    private boolean seasonal() {return mix.equals("Christmas") || mix.equals("Summer");}
    private boolean match(Entry e) {
        return genre(e.genre) || seasonal() && (genre(e.title) || genre(e.album)) ||
                (mix.equals("UK indie") || mix.equals("Indie")) && UK.contains(artist(e.artist));
    }
    private void take(Entry e,boolean inCategory) {
        if(e.folder || !e.playable || !e.kind.equals("track") || pool.containsKey(e.uri))return;
        if(!inCategory && !match(e))return;
        if(!e.artist.isEmpty() && !e.title.equals("Untitled") &&
                !songs.add(artist(e.artist)+"\n"+words(e.title)))return;
        pool.put(e.uri,e);
    }

    private static void checkCancelled() throws IOException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Mix cancelled.");
    }
    private boolean available() throws IOException {
        checkCancelled();
        boolean timedOut=System.nanoTime()-started>8000000000L;
        if(timedOut && pool.isEmpty())throw new IOException("The library took too long to respond.");
        return !timedOut && calls<MAX_CALLS;
    }
    private Page page(String id,String search,int start,int size) throws IOException {
        calls++;
        try {
            return source.search(ip,id,search,start,size);
        } catch(Sonos.ActionError rejected) {
            // Some older libraries still allow normal Browse when a text filter fails.
            if(!search.isEmpty())return new Page(Collections.emptyList(),0);
            throw rejected;
        }
    }

    /** Honour short responses. Spread sample windows across the index instead of
     * repeatedly taking the alphabetically first page from a large library. */
    private List<Entry> sample(String id,String term,int windows) throws IOException {
        List<Entry> out=new ArrayList<>();
        if(!available())return out;
        Page first=page(id,term,0,PAGE);
        int length=first.items.size();
        if(length==0 || first.total==length) return new ArrayList<>(first.items);
        int pages=(first.total+length-1)/length;
        int n=Math.min(Math.min(pages,windows),MAX_CALLS-calls+1);
        int start=pages<=n || n==1?0:random.nextInt(pages);
        for(int i=0;i<n;i++){
            int offset=(int)(((start+(long)i*pages/n)%pages)*length);
            if(offset==0)out.addAll(first.items);
            else if(available())out.addAll(page(id,term,offset,length).items);
        }
        if(out.isEmpty())out.addAll(first.items);
        return out;
    }

    private void load() throws IOException {
        if(mix.equals("All songs")) {
            for(Entry e:sample(TRACKS,"",6))take(e,true);
            return;
        }
        // Seasonal titles often have ordinary Pop or Rock tags.
        if(seasonal()) {
            for(Entry e:sample(TRACKS,mix,3))take(e,false);
            for(Entry e:sample(ALBUMS,mix,1)) {
                if(e.folder && genre(e.title)) collect(e,0);
                if(pool.size()>=count*2 || calls>=9)break;
            }
        }

        List<Entry> groups=new ArrayList<>(), indie=new ArrayList<>();
        List<Entry> tags=sample(GENRES,"",3);
        if(!seasonal() && tags.stream().noneMatch(e->genre(e.title)))
            tags.addAll(sample(GENRES,mix.equals("UK indie")?"indie":mix,1));
        for(Entry e:tags) {
            if(!e.folder)continue;
            if(genre(e.title))groups.add(e);
            else if(mix.equals("UK indie") && has(e.title,"indie","indierock","indiepop"))indie.add(e);
        }
        Collections.shuffle(groups,random);
        // Prefer the exact tag, then include related subgenres.
        groups.sort(Comparator.comparingInt(e->mix.equalsIgnoreCase(e.title)?0:1));
        int used=0;
        for(Entry e:groups) {
            if(!available() || used>=4 || used>=2 && pool.size()>=count*2)break;
            collect(e,2); used++;
        }
        if(mix.equals("UK indie") && pool.size()<count*2) {
            // A collection may only have the broader "Indie" tag. Filter that
            // artist list before trying a wider sample of the entire collection.
            Collections.shuffle(indie,random);
            if(!indie.isEmpty())ukArtists(indie.get(0).id);
            if(pool.size()<count*2)ukArtists(ARTISTS);
        }
        if(pool.size()<count && seasonal()) {
            String[] terms=mix.equals("Christmas")?
                    new String[]{"xmas","santa","jingle","noel","mistletoe","sleigh","navidad","rudolph","festive","winter wonderland","fairytale of new york"}:
                    new String[]{"sunshine","sunny","heatwave","midsummer","beach party"};
            for(String t:terms) {
                if(pool.size()>=count || !available() || calls>=MAX_CALLS-3) break;
                for(Entry e:sample(TRACKS,t,1))take(e,false);
            }
        }
        if(pool.size()<count && available())
            for(Entry e:sample(TRACKS,"",6))take(e,false);
    }

    private void ukArtists(String id) throws IOException {
        if(id.isEmpty() || !available())return;
        List<Entry> artists=sample(id,"",5);
        Collections.shuffle(artists,random);
        for(Entry e:artists) {
            if(!available() || calls>=MAX_CALLS-4)break;
            if(e.folder && UK.contains(artist(e.title)))collect(e,1);
            else if(!e.folder)take(e,false);
        }
    }

    // Sonos indexes genres by artist, then album, then track. Empty path components
    // can select all artists/albums. Fall back to the actual IDs returned by the
    // speaker when that shortcut isn't supported.
    private void collect(Entry folder,int levels) throws IOException {
        if(folder.id.isEmpty() || !visited.add(folder.id) || !available())return;
        String suffix=levels==2?"//":"/";
        if(levels>0 && folder.id.startsWith("A:") && !folder.id.endsWith("/")) {
            try {
                List<Entry> flat=sample(folder.id+suffix,"",2);
                boolean tracks=false;
                for(Entry item:flat) if(!item.folder && item.playable) {take(item,true); tracks=true;}
                if(tracks)return;
            } catch(Sonos.ActionError unsupported) { /* try regular browsing */ }
        }
        List<Entry> children=sample(folder.id,"",2);
        List<Entry> dirs=new ArrayList<>();
        for(Entry e:children) {
            if(e.folder)dirs.add(e); else take(e,true);
        }
        if(levels<=0 || dirs.isEmpty())return;
        Collections.shuffle(dirs,random);
        dirs.sort(Comparator.comparingInt(e->e.id.endsWith("/") || has(e.title,"all tracks","all songs")?0:1));
        int seen=0;
        for(Entry e:dirs) {
            if(!available() || seen>=(levels==2?7:2)) break;
            int before=pool.size();
            collect(e,"album".equals(e.kind)?0:levels-1);
            if(e.id.endsWith("/") && pool.size()-before>=count)break;
            seen++;
        }
    }

    /** Shuffle separately within and across artists. A repeat artist only
     * enters the next round once all remaining artists have had a turn. */
    private List<Entry> sequence() {
        Map<String,ArrayDeque<Entry>> byArtist=new LinkedHashMap<>();
        List<Entry> shuffled=new ArrayList<>(pool.values());
        Collections.shuffle(shuffled,random);
        for(Entry e:shuffled) {
            String key=e.artist.isEmpty()?e.uri:artist(e.artist);
            byArtist.computeIfAbsent(key,k->new ArrayDeque<>()).add(e);
        }
        List<ArrayDeque<Entry>> groups=new ArrayList<>(byArtist.values());
        List<Entry> result=new ArrayList<>();
        while(!groups.isEmpty() && result.size()<count) {
            Collections.shuffle(groups,random);
            if(!result.isEmpty() && groups.size()>1 &&
                    artist(result.get(result.size()-1).artist).equals(artist(groups.get(0).getFirst().artist)))
                Collections.rotate(groups,-1);
            for(Iterator<ArrayDeque<Entry>> it=groups.iterator();it.hasNext();) {
                ArrayDeque<Entry> group=it.next();
                result.add(group.removeFirst());
                if(group.isEmpty())it.remove();
                if(result.size()>=count)break;
            }
        }
        return result;
    }
}
