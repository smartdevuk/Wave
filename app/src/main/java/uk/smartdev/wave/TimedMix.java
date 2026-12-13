package uk.smartdev.wave;

import java.util.*;
import uk.smartdev.wave.MusicCatalog.Entry;

/** Pick whole songs without exceeding a duration. The pool is already
 * shuffled. Prefer the first path to each duration to retain that variety. */
final class TimedMix {
    private static String key(String text){
        return text.trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);
    }

    static List<Entry> select(List<Entry> pool,int seconds,Set<String> recent){
        if(seconds<1||seconds>3600)return Collections.emptyList();
        List<Entry> songs=new ArrayList<>(),repeats=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(Entry e:pool.subList(0,Math.min(pool.size(),100))){
            if(e.duration<1||e.duration>seconds)continue;
            if(!seen.add(key(e.artist)+"\n"+key(e.title.isEmpty()?e.uri:e.title)))continue;
            if(recent.contains(e.uri))repeats.add(e);
            else songs.add(e);
        }
        int fresh=songs.size();
        songs.addAll(repeats);
        int[] via=new int[seconds+1];
        Arrays.fill(via,-1);
        via[0]=0;
        int best=0;
        for(int i=0;i<songs.size()&&best<seconds;i++){
            if(i==fresh&&best>0&&seconds-best<=15)break;
            int d=songs.get(i).duration;
            for(int t=seconds;t>=d;t--){
                if(via[t]==-1&&via[t-d]!=-1){
                    via[t]=i;
                    best=Math.max(best,t);
                }
            }
        }
        List<Entry> out=new ArrayList<>();
        for(int t=best;t>0;){
            Entry e=songs.get(via[t]);
            out.add(0,e);
            t-=e.duration;
        }
        for(int i=1;i<out.size();i++){
            String last=key(out.get(i-1).artist);
            if(last.isEmpty()||!key(out.get(i).artist).equals(last))continue;
            for(int j=i+1;j<out.size();j++){
                if(!key(out.get(j).artist).equals(last)){
                    out.add(i,out.remove(j));break;
                }
            }
        }
        return out;
    }
}
