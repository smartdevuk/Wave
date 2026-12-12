package uk.smartdev.wave;

import org.w3c.dom.Element;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.Sonos.Room;
import static uk.smartdev.wave.Sonos.*;

/** Synchronous Sonos operations for playlists and mixes. Run on a serial worker. */
final class MusicBatch {
    private MusicBatch() {}
    private static final int MAX_BATCH=16;
    interface Browser {
        MusicCatalog.Page browse(String ip,String id,int offset,int limit) throws IOException;
    }
    interface Progress {
        boolean update(int queued,int total);
        /** The first batch is playing. Start monitoring while the remainder is added. */
        default void started() {}
    }

    private static void check() throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled.");
    }

    private static void coordinator(Room room) throws IOException {
        check();
        if(room!=null && room.id.equals(room.coordinator)) {
            for(Room actual:topology(room.ip)) {
                if(room.id.equals(actual.id) && room.ip.equals(actual.ip) && actual.id.equals(actual.coordinator))
                    return;
            }
        }
        throw new IOException("The group has changed. Select the room again.");
    }

    /** Read every page, including short pages returned by older speakers. */
    static List<Entry> expand(Room room,Entry album) throws IOException {
        return expand(room,album,MusicCatalog::browse);
    }
    static List<Entry> expand(Room room,Entry album,Browser browser) throws IOException {
        if(track(album))return Collections.singletonList(album);
        coordinator(room);
        List<Entry> tracks=new ArrayList<>();
        expand(room.ip,album,tracks,new HashSet<>(),browser);
        return tracks;
    }

    private static boolean track(Entry e) {
        return e!=null && e.playable && !e.folder && "track".equals(e.kind) &&
                !e.uri.regionMatches(true,0,"plex:",0,5);
    }
    private static void expand(String ip,Entry item,List<Entry> out,Set<String> path,Browser browser) throws IOException {
        if(item==null || !("album".equals(item.kind) || "playlist".equals(item.kind)))
            throw new IOException("Select a track, album or playlist.");
        if(path.size()>=8 || !path.add(item.id))throw new IOException("Nested playlist could not be opened.");
        int offset=0,total=-1;
        String revision="";
        do {
            check();
            MusicCatalog.Page page=browser.browse(ip,item.id,offset,64);
            if(page.total<offset+page.items.size() || page.items.isEmpty() && offset<page.total)
                throw new IOException("Incomplete collection. Open it again.");
            if(total>=0 && (total!=page.total || !revision.equals(page.updateId)))
                throw new IOException("The collection changed. Open it again.");
            total=page.total;
            revision=page.updateId;
            for(Entry e:page.items) {
                if(track(e))out.add(e);
                else if(e.folder)expand(ip,e,out,path,browser);
                else throw new IOException("A track in this collection has no playable link.");
            }
            offset+=page.items.size();
        } while(offset<total);
        path.remove(item.id);
    }

    /**
     * Append the requested suffix, or shuffle a private copy of all tracks.
     * NORMAL mode prevents Sonos from shuffling older queue items into this set.
     * No queue clearing and no blind retries on timeout or partial success.
     */
    static void play(Room room,List<Entry> tracks,int start,boolean shuffle,Progress progress) throws IOException {
        enqueue(room,tracks,start,shuffle,true,progress);
    }

    /** Append without selecting the queue, changing the play mode or starting playback. */
    static void append(Room room,List<Entry> tracks,Progress progress) throws IOException {
        enqueue(room,tracks,0,false,false,progress);
    }

    private static void enqueue(Room room,List<Entry> tracks,int start,boolean shuffle,boolean play,
                                Progress progress) throws IOException {
        if(tracks==null || tracks.isEmpty())throw new IOException("Choose at least one track.");
        if(!shuffle && (start<0 || start>=tracks.size()))throw new IOException("Choose a track to start from.");
        List<Entry> order=new ArrayList<>(tracks.subList(shuffle?0:start,tracks.size()));
        for(Entry e:order)if(!track(e) || e.uri.startsWith("wave-plex:"))throw new IOException("A track is unavailable. Check the playlist.");
        if(shuffle) Collections.shuffle(order);
        int total=order.size(),queued=0,tail=0;
        boolean started=false,singles=false;
        notifyProgress(progress,queued,total);
        coordinator(room);
        String ip=room.ip,queue="x-rincon-queue:"+room.id+"#0";
        String source=currentUri(ip);
        String update="0";
        check();
        if(play && queue.equals(source))normal(ip);
        try {
            while(queued<total) {
                check();
                if(queued>0 && (queued%MAX_BATCH==0 || !singles)) {
                    coordinator(room);
                    requireSource(ip,play?queue:source);
                }
                Element result=null;
                int size=1;
                if(!singles && total-queued>1) {
                    // Sonos accepts up to 16 space-delimited resources and matching
                    // DIDL documents. Use single adds for opaque resources with a
                    // literal space or missing metadata, without rewriting links.
                    StringBuilder links=new StringBuilder(),meta=new StringBuilder();
                    int count=0,bytes=0;
                    while(count<MAX_BATCH && queued+count<total) {
                        Entry e=order.get(queued+count);
                        if(e.meta==null || e.meta.isEmpty() || e.uri.matches("(?s).*\\s.*"))break;
                        bytes+=escaped(e.uri).getBytes(StandardCharsets.UTF_8).length
                                +escaped(e.meta).getBytes(StandardCharsets.UTF_8).length;
                        if(bytes>48*1024)break;
                        if(count>0){links.append(' ');meta.append(' ');}
                        links.append(e.uri);meta.append(e.meta);count++;
                    }
                    if(count>1) {
                        try {
                            result=soap(ip,TRANSPORT,"AddMultipleURIsToQueue",
                                    "InstanceID","0","UpdateID",update,"NumberOfURIs",Integer.toString(count),
                                    "EnqueuedURIs",links.toString(),"EnqueuedURIsMetaData",meta.toString(),
                                    "ContainerURI","","ContainerMetaData","",
                                    "DesiredFirstTrackNumberEnqueued","0","EnqueueAsNext","0");
                            size=count;
                        } catch(ActionError e) {
                            // An unsupported action or invalid arguments definitively
                            // rejected this batch. Other errors may have added tracks.
                            String message=e.getMessage();
                            if(message==null || !(message.contains("UPnP 401)") || message.contains("UPnP 402)")))
                                throw e;
                            singles=true;
                        }
                    }
                }
                if(result==null) {
                    check();
                    Entry e=order.get(queued);
                    result=soap(ip,TRANSPORT,"AddURIToQueue","InstanceID","0","EnqueuedURI",e.uri,
                            "EnqueuedURIMetaData",e.meta==null?"":e.meta,
                            "DesiredFirstTrackNumberEnqueued","0","EnqueueAsNext","0");
                }
                String nextId=optional(result,"NewUpdateID");
                update=nextId.matches("[0-9]{1,10}")?nextId:"0";
                int first=number(result,"FirstTrackNumberEnqueued");
                int added=number(result,"NumTracksAdded");
                String length=optional(result,"NewQueueLength");
                if(added!=size || first<1 || (tail!=0 && first!=tail+1) ||
                        (!length.isEmpty() && !length.equals(Integer.toString(first+added-1)))) {
                    throw new MusicCatalog.Queued("The queue changed. Check Sonos before adding more tracks.",null);
                }
                tail=first+added-1;
                queued+=added;
                notifyProgress(progress,queued,total);
                if(queued==added) {
                    // Recheck after the first accepted group, even for an append.
                    coordinator(room);
                    requireSource(ip,source);
                    if(!play) {
                        verifyQueue(ip,first,tail,update);
                        continue;
                    }
                    if(!source.equals(queue)) {
                        soap(ip,TRANSPORT,"SetAVTransportURI","InstanceID","0","CurrentURI",queue,
                                "CurrentURIMetaData","");
                        check();
                        normal(ip);
                    }
                    verifyQueue(ip,first,tail,update);
                    requireSource(ip,queue);
                    soap(ip,TRANSPORT,"Seek","InstanceID","0","Unit","TRACK_NR","Target",Integer.toString(first));
                    requireSource(ip,queue);
                    resume(ip);
                    started=true;
                    if(progress!=null)progress.started();
                }
            }
        } catch(MusicCatalog.Queued e) {
            throw e;
        } catch(IOException problem) {
            if(queued==0)throw problem;
            String message=queued+" of "+total+" tracks added. "+(started || !play
                    ?"Check the queue before adding the rest.":"Open the Sonos queue to play them.");
            throw new MusicCatalog.Queued(message,problem);
        }
    }

    private static void notifyProgress(Progress callback,int queued,int total) throws IOException {
        check();
        if(callback!=null && !callback.update(queued,total))throw new InterruptedIOException("Cancelled.");
        check();
    }

    private static void requireSource(String ip,String expected) throws IOException {
        check();
        if(!expected.equals(currentUri(ip)))throw new IOException("The room changed source.");
        check();
    }

    private static void normal(String ip) throws IOException {
        soap(ip,TRANSPORT,"SetPlayMode","InstanceID","0","NewPlayMode","NORMAL");
    }

    private static int number(Element element,String name) throws IOException {
        String text=field(element,name);
        if(!text.matches("[0-9]{1,9}"))throw new IOException("Invalid queue position.");
        return Integer.parseInt(text);
    }

    private static void verifyQueue(String ip,int first,int length,String update) throws IOException {
        check();
        Element peek=soap(ip,DIRECTORY,"Browse","ObjectID","Q:0","BrowseFlag","BrowseDirectChildren",
                "Filter","*","StartingIndex",Integer.toString(first-1),"RequestedCount","1","SortCriteria","");
        String version=optional(peek,"UpdateID");
        if(number(peek,"TotalMatches")!=length || number(peek,"NumberReturned")!=1 ||
                (!"0".equals(update) && !version.isEmpty() && !update.equals(version)))
            throw new IOException("The queue changed before playback.");
    }
}
