package uk.smartdev.wave;

import org.junit.Test;
import java.util.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import static org.junit.Assert.*;

public class TimedMixTest {
    private Entry song(String title,String artist,int duration){
        return new Entry(title,title,artist,"Album","",title,"track",false,duration,1);
    }
    @Test public void wholeSongsWithRoomForFreshTracks(){
        Entry old=song("Old","X",120),a=song("North","A",280),b=song("South","A",200),c=song("East","C",107);
        List<Entry> pool=Arrays.asList(old,a,b,c);
        Set<String> recent=Collections.singleton(old.uri);
        assertEquals(Arrays.asList(a,c,b),TimedMix.select(pool,600,recent));
        assertEquals(Arrays.asList(a,old,b),TimedMix.select(pool.subList(0,3),600,recent));
        assertTrue(TimedMix.select(pool,106,recent).isEmpty());
        assertEquals(Collections.singletonList(a),TimedMix.select(Arrays.asList(a,song(" NORTH ","a",280),
                song("No length","A",0),song("Bad","A",-3)),600,recent));
    }
    @Test public void closestFitAcrossManyDurations(){
        List<Entry> pool=new ArrayList<>();
        Set<Integer> possible=new TreeSet<>();possible.add(0);
        for(int n:new int[]{47,90,133,107,512,310,302,117}){
            pool.add(song("Song "+n,"Band "+(n%3),n));
            for(int t:new ArrayList<>(possible))possible.add(t+n);
        }
        for(int limit=1;limit<1800;limit+=3){
            List<Entry> result=TimedMix.select(pool,limit,Collections.emptySet());
            assertEquals(result.size(),new HashSet<>(result).size());
            int best=0,total=0;
            for(int t:possible)if(t<=limit)best=Math.max(best,t);
            for(Entry e:result)total+=e.duration;
            assertEquals(best,total);
        }
    }
}
