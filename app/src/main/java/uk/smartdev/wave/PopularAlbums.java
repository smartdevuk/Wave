package uk.smartdev.wave;

import android.content.Context;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import uk.smartdev.wave.MusicCatalog.Entry;

/** A small offline chart matched only against albums in the current Sonos index. */
final class PopularAlbums {
    private static final Pattern MARKS=Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS=Pattern.compile("[^\\p{L}\\p{N}]+");
    // Remove edition labels only at the end. Avoid treating live, tribute, remix
    // or re-recorded albums as equivalent to the studio release.
    private static final Pattern EDITION=Pattern.compile(
            "(?:\\s*[(\\[]|\\s+[-–—:]?\\s*)(?:(?:super |expanded )?deluxe(?: edition| version)?"
            +"|(?:expanded|special|standard|anniversary|collector'?s) edition"
            +"|\\d{1,3}(?:st|nd|rd|th) anniversary(?: deluxe)?(?: edition)?"
            +"|(?:\\d{4} )?(?:digitally )?remaster(?:ed)?(?: in)?(?: \\d{4})?(?: edition| version)?"
            +"|(?:disc|disk|cd) ?\\d{1,2}|explicit|clean)\\s*[)\\]]?$");

    private final Map<String,Map<String,Integer>> byArtist=new HashMap<>();
    private PopularAlbums(){}

    static PopularAlbums read(Context context) throws IOException {
        PopularAlbums chart=new PopularAlbums();
        int count=0;
        try(BufferedReader in=new BufferedReader(new InputStreamReader(
                context.getAssets().open("charts/albums.tsv"),StandardCharsets.UTF_8))){
            String line;
            while((line=in.readLine())!=null){
                String[] fields=line.split("\t",-1);
                if(fields.length!=2)throw new IOException("Invalid album chart.");
                String artist=artist(fields[0]),album=name(fields[1],artist);
                if(artist.isEmpty() || album.isEmpty())throw new IOException("Missing album credit.");
                chart.byArtist.computeIfAbsent(artist,k->new HashMap<>()).putIfAbsent(album,count++);
            }
        }
        if(count!=100)throw new IOException("Incomplete album chart.");
        return chart;
    }

    private static String clean(String raw){
        if(raw==null || raw.length()>512)return "";
        String text=Normalizer.normalize(raw,Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        return MARKS.matcher(text).replaceAll("").replace('’','\'').trim();
    }
    private static String compact(String text){
        return SEPARATORS.matcher(text.replace("&","and")).replaceAll("");
    }
    private static String artist(String text){
        String a=clean(text);
        if(a.startsWith("the "))a=a.substring(4);
        if(a.endsWith(", the"))a=a.substring(0,a.length()-5);
        return compact(a);
    }
    private static String name(String raw,String artist){
        String s=clean(raw);
        for(int i=0;i<3;i++){
            String shortened=EDITION.matcher(s).replaceFirst("").trim();
            if(shortened.equals(s))break;
            s=shortened;
        }
        // Punctuation-only album names need identities of their own.
        if(artist.equals("edsheeran")){
            if(s.equals("÷") || s.equals("÷ (divide)"))return "divide";
            if(s.equals("×") || s.equals("× (multiply)") || s.equals("multiply"))return "x";
            if(s.equals("+-=÷×") || s.equals("+-=÷× (tour collection)"))return "mathematicstourcollection";
        }
        if(artist.equals("xxxtentacion") && s.equals("?"))return "questionmark";
        String key=compact(s);
        if(artist.equals("sza") && key.equals("sosdeluxelana"))return "sos";
        if(artist.equals("taylorswift") && key.equals("thetorturedpoetsdepartmenttheanthology"))
            return "thetorturedpoetsdepartment";
        if(artist.equals("katyperry") && key.equals("teenagedreamthecompleteconfection"))
            return "teenagedream";
        if(artist.equals("queen") && key.equals("bohemianrhapsodytheoriginalsoundtrack"))
            return "bohemianrhapsody";
        return key;
    }
    private Integer rank(String title,String credit){
        String artist=artist(credit);
        Map<String,Integer> releases=byArtist.get(artist);
        return releases==null?null:releases.get(name(title,artist));
    }
    boolean matches(String title,String artist){return rank(title,artist)!=null;}
    private Integer rank(Entry item){
        if(item==null)return null;
        if(item.folder && "album".equals(item.kind))return rank(item.title,item.artist);
        if(!item.folder && "track".equals(item.kind))return rank(item.album,item.artist);
        return null;
    }
    boolean matches(Entry item){return rank(item)!=null;}

    // Always keep the speaker's real IDs, artwork and URIs. For equivalent
    // releases prefer a complete album folder over a representative track.
    private static int quality(Entry item){
        return (item.folder?4:0)+(item.playable?2:0)+(item.art.isEmpty()?0:1);
    }
    List<Entry> find(Iterable<Entry> albums){
        Map<Integer,Entry> results=new TreeMap<>();
        for(Entry item:albums){
            Integer rank=rank(item);
            if(rank==null)continue;
            Entry old=results.get(rank);
            if(old==null || quality(item)>quality(old))results.put(rank,item);
        }
        return new ArrayList<>(results.values());
    }
    List<Entry> picks(Iterable<Entry> albums){
        List<Entry> matches=find(albums);
        Collections.shuffle(matches);
        return new ArrayList<>(matches.subList(0,Math.min(8,matches.size())));
    }
}
