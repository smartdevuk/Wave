package uk.smartdev.wave;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import uk.smartdev.wave.PodcastStore.Episode;
import uk.smartdev.wave.Sonos.Room;

/**
 * One playback timeline for both the Android and direct Sonos outputs.
 * All mutations run on the main thread. A generation invalidates stale worker
 * results when a new output, track or source is selected.
 */
final class PodPlayer {
    private static PodPlayer instance;
    static PodPlayer get(Context c) {
        if (instance == null) instance = new PodPlayer(c.getApplicationContext());
        return instance;
    }
    volatile Episode current;
    volatile boolean playing, busy, remote;
    volatile String roomName = "", error = "";
    volatile int position, duration;
    volatile float speed;
    volatile Room target;

    private final Context context;
    private final PodcastStore store;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile int generation;
    // The previous stack only contains episodes that actually started. Keep it
    // process-local so it never creates an additional store of private RSS URLs.
    private final List<Episode> previous=new ArrayList<>();
    private Episode accepted;
    private int confirmed=-1, goingBack=-1;
    private boolean visible, polling, stopAfter, synchronised, stopped;
    private int pendingSeek = -1, previousSample = -1;
    private long lastSave, unconfirmedSince;
    private String preparedPath;
    private PodService service;
    private volatile EpisodeRelay relay;
    volatile boolean bridging;
    volatile String stage="";
    volatile Room retryTarget;
    private volatile String remoteDigest="";
    private boolean monitoring;
    private long disconnectedAt, pausedAt;
    private java.util.concurrent.Future<?> opening;
    private final ExecutorService files=Executors.newSingleThreadExecutor();

    private PodPlayer(Context c) {
        context=c;
        store=PodcastStore.get(c);
        prefs=c.getSharedPreferences("wave.podcast.player",Context.MODE_PRIVATE);
        speed=prefs.getFloat("speed",1f);
        current=accepted=store.recent();
        if (current==null) return;
        position=store.position(current);
        duration=Math.max(0,current.duration);
        String id=prefs.getString("id","");
        String ip=prefs.getString("ip","");
        if (!id.isEmpty() && Sonos.privateIp(ip) && current.url.equals(prefs.getString("uri",""))) {
            roomName=prefs.getString("room","Sonos");
            target=new Room(id,roomName,ip,id);
            remote=true;
            remoteDigest=prefs.getString("mediaHash","");
        }
    }

    int requestId() {return generation;}
    boolean confirmed() {return confirmed==generation && playing && !busy;}
    List<Episode> previousEpisodes() {return new ArrayList<>(previous);}
    boolean hasPreviousEpisode() {return !previous.isEmpty();}
    boolean hasNextEpisode() {return current!=null && store.next(current,autoNext())!=null;}
    void previousEpisode() {
        if (busy || previous.isEmpty()) return;
        // Rewind the episode queue only after the old episode successfully starts.
        play(previous.get(0),remote?target:retryTarget);
        goingBack=generation;
    }
    void nextEpisode() {
        if (busy || current==null) return;
        Episode e=store.next(current,autoNext());
        if (e!=null) play(e,remote?target:retryTarget);
    }
    void queueChanged() {
        if (service!=null) service.publish();
    }
    private void acknowledge() {
        if (confirmed==generation || current==null) return;
        confirmed=generation;
        if (accepted!=null && !PodcastStore.same(accepted,current)) {
            previous.removeIf(e->PodcastStore.same(e,current) || PodcastStore.same(e,accepted));
            if (goingBack==generation) store.playNext(accepted);
            else previous.add(0,accepted);
            if (previous.size()>20) previous.remove(previous.size()-1);
        }
        accepted=current;
        store.played(current,false);
        store.progress(current,position);
        store.dequeue(current);
        queueChanged();
    }

    boolean autoNext() { return prefs.getBoolean("autoNext",true); }
    void autoNext(boolean value) { prefs.edit().putBoolean("autoNext",value).apply(); queueChanged(); }
    boolean stopAfter() { return stopAfter; }
    void stopAfter(boolean value) { stopAfter=value; }
    void speed(float rate) {
        if (Float.isNaN(rate) || remote) return;
        speed=Math.max(.5f,Math.min(3f,rate));
        prefs.edit().putFloat("speed",speed).apply();
        if (service!=null && playing) service.rate();
    }
    void visible(boolean value) {
        visible=value;
        main.removeCallbacks(poll);
        if ((visible || monitoring) && remote) main.post(poll);
    }

    private void forget() {
        if (opening!=null) {opening.cancel(true); opening=null;}
        if (monitoring) RemotePodService.end(context);
        monitoring=false;
        EpisodeRelay old=relay;
        relay=null;
        if(old!=null) old.close();
        stage=remoteDigest="";
        bridging=false;
        retryTarget=null;
        disconnectedAt=pausedAt=unconfirmedSince=0;
        prefs.edit().remove("id").remove("ip").remove("room").remove("uri").remove("mediaHash").apply();
        remote=false;
        target=null;
        roomName="";
        synchronised=stopped=false;
        main.removeCallbacks(poll);
    }

    /** Another source has taken over. Never issue a Sonos transport command here. */
    void detach() {
        generation++;
        if (service!=null) service.closePlayer(true);
        forget();
        preparedPath=null;
        playing=busy=false;
        stopAfter=false;
        pendingSeek=-1;
        error="";
    }
    private void fail(int g,String message) {
        if (generation!=g) return;
        Room previous=target;
        detach();
        retryTarget=previous;
        error=message;
    }

    void endRemote() {
        if (!remote || target==null) return;
        final Room room=target;
        final Episode item=current;
        final String digest=remoteDigest;
        detach();
        retryTarget=room;
        worker.execute(()->{
            try {
                if(!House.local(context).isEmpty() && owns(Sonos.currentUri(room.ip),item,digest))
                    Sonos.stop(room.ip);
            } catch(IOException ignored) {}
        });
    }

    void play(Episode e,Room dest) { play(e,dest,false); }
    void play(Episode e,Room dest,boolean forceRelay) {
        if (e==null || e.url==null || e.url.isEmpty()) { error="This episode has no playable audio link."; return; }
        final Room old=target;
        final String oldHash=remoteDigest;
        final boolean wasRelay=bridging;
        MusicWatch.end(context);
        final Episode prior=current;
        final boolean same=prior!=null && prior.url.equals(e.url);
        final boolean sameOutput=old!=null && dest!=null && old.id.equals(dest.id);
        final int g=++generation;
        final PodService existingService=service;
        if (existingService!=null) existingService.closePlayer(dest!=null);
        forget();
        pendingSeek=-1;
        previousSample=-1;
        preparedPath=null;
        error="";
        current=e;
        roomName=dest==null?"":dest.name;
        target=dest;
        remote=dest!=null;
        position=Math.max(0,store.position(e));
        // When restarting the same episode, keep the measured length. Feeds
        // sometimes describe a shorter edit than the stream the phone received.
        if (!same || duration<=0) duration=Math.max(0,e.duration);
        busy=true;
        playing=false;
        if(remote) {
            monitoring=true;
            stage=forceRelay?"Preparing local playback…":"Connecting to "+dest.name+"…";
            RemotePodService.start(context);
        } else {
            try {
                // The existing foreground player can advance while SoYes is in the
                // background, without asking Android to start another service.
                if (existingService!=null) existingService.begin(g);
                else context.startForegroundService(new Intent(context,PodService.class)
                        .setAction(PodService.START).putExtra("generation",g));
            } catch (RuntimeException denied) {
                fail(g,"Open SoYes and tap Play again to start phone audio.");
                return;
            }
        }
        final int resumeFrom=position;
        opening=worker.submit(()->{
            try {
                if (generation!=g) return;
                File file=store.offline(e);
                if (file==null && dest==null) PodcastStore.resolve(e.url);
                if (generation!=g) return;
                int point=resumeFrom;
                // On hand-off read the physical speaker just before pausing it.
                // A transfer of the same live episode must pause the old output first.
                if (old!=null && !sameOutput && prior!=null && !House.local(context).isEmpty()) {
                    try {
                        Sonos.Now n=Sonos.now(old.ip);
                        if (generation!=g) return;
                        if (owns(n.uri,prior,oldHash)) {
                            if (n.position>0) {
                                if (same) point=n.position;
                                else main.post(()->{ if (generation==g) store.progress(prior,n.position); });
                            }
                            if (("PLAYING".equals(n.state) || "TRANSITIONING".equals(n.state))
                                    && owns(Sonos.currentUri(old.ip),prior,oldHash) && generation==g) {
                                try { Sonos.pause(old.ip); }
                                catch (IOException pauseFailed) {
                                    if (generation==g && owns(Sonos.currentUri(old.ip),prior,oldHash))
                                        Sonos.stop(old.ip);
                                }
                            }
                        }
                    } catch (IOException failed) {
                        if (dest==null && same && !wasRelay) {
                            main.post(()->fail(g,"Couldn’t confirm the room stopped. Check Sonos before playing here."));
                            return;
                        }
                    }
                }
                final int handoff=point;
                if (generation!=g) return;
                if (dest==null) {
                    String path=file==null?e.url:file.getAbsolutePath();
                    main.post(()->{
                        if (generation!=g) return;
                        if (pendingSeek<0) position=handoff;
                        preparedPath=path;
                        prepareWhenReady();
                    });
                } else {
                    if (House.local(context).isEmpty()) throw new IOException();
                    Room actual=House.find(Sonos.topology(dest.ip),dest.id);
                    if (actual==null || !dest.ip.equals(actual.ip) || !actual.id.equals(actual.coordinator))
                        throw new IOException();
                    if (generation!=g) return;
                    String uri=Sonos.currentUri(dest.ip);
                    boolean existing=!forceRelay && !wasRelay && owns(uri,e,same?oldHash:"");
                    int desired=handoff;
                    if (existing) {
                        Sonos.Now n=Sonos.now(dest.ip);
                        if (generation!=g || !uri.equals(n.uri)) throw new IOException();
                        if ("PLAYING".equals(n.state) || "PAUSED_PLAYBACK".equals(n.state)) {
                            if (n.position>=0 && (sameOutput || !same || resumeFrom==0)) desired=n.position;
                            if ("PAUSED_PLAYBACK".equals(n.state)) Sonos.resume(dest.ip);
                            if (n.position>=0 && desired==n.position) desired=-1;
                        } else existing=false;
                    }
                    if (generation!=g) return;
                    final int offset=desired;
                    if (existing) {
                        main.post(()->connected(g,dest,e,uri,offset,handoff,null));
                    } else if (forceRelay || file!=null) {
                        main.post(()->bridge(g,dest,e,uri,handoff));
                    } else {
                        stage="Checking episode link…";
                        String link;
                        try { link=PodcastStore.playbackUrl(e.url); }
                        catch (IOException blocked) {
                            main.post(()->bridge(g,dest,e,uri,handoff));
                            return;
                        }
                        String art=e.art;
                        if (!art.isEmpty()) try { PodcastStore.resolve(art); } catch (IOException ignored) { art=""; }
                        if (generation!=g) return;
                        final String resolved;
                        try { resolved=new java.net.URI(link.replace(" ","%20")).toASCIIString(); }
                        catch (java.net.URISyntaxException invalid) {
                            main.post(()->bridge(g,dest,e,uri,handoff));
                            return;
                        }
                        if (!uri.equals(Sonos.currentUri(dest.ip)) || generation!=g) throw new IOException();
                        try {
                            stage="Starting on "+dest.name+"…";
                            remoteDigest=PodcastStore.digest(resolved);
                            Sonos.playPodcast(dest.ip,resolved,e.title,e.show,art);
                        } catch(IOException problem) {
                            if(generation!=g) return;
                            String check=Sonos.currentUri(dest.ip);
                            if(!check.equals(uri) && !check.equals(resolved) && !check.isEmpty()) throw new IOException();
                            main.post(()->bridge(g,dest,e,check,handoff));
                            return;
                        }
                        main.post(()->connected(g,dest,e,resolved,offset,handoff,null));
                    }
                }
            } catch (Exception failure) {
                main.post(()->fail(g,dest==null?"Unable to open this episode. Check the connection or try a download.":
                        "Couldn’t start on "+dest.name+". Check the room or choose Play via local relay in the episode menu."));
            }
        });
    }

    private void connected(int g,Room dest,Episode e,String uri,int offset,int handoff,EpisodeRelay live) {
        if(generation!=g) { if(live!=null) live.close(); return; }
        relay=live;
        stage="";
        remoteDigest=PodcastStore.digest(uri);
        position=pendingSeek>=0?pendingSeek:Math.max(0,offset<0?handoff:offset);
        rememberRemote(dest,e);
        int seekTo=pendingSeek>=0?pendingSeek:(offset>0?offset:-1);
        pendingSeek=-1;
        if(seekTo>=0) sendSeek(seekTo,true);
        else { busy=false; schedule(250); }
    }

    // The speaker reads a seekable local file. MediaPlayer is never started on this path.
    private void bridge(int g,Room dest,Episode e,String before,int offset) {
        if(g!=generation || !remote || bridging)return;
        busy=bridging=true;
        playing=false;
        error="";
        stage="Preparing local relay…";
        opening=files.submit(()->{
            File temp=null;
            EpisodeRelay live=null;
            try {
                File audio=store.offline(e);
                if(audio==null) {
                    final int[] last={-1};
                    temp=store.relayCopy(e,(n,length)->{
                        if(generation!=g)return false;
                        int percent=length<=0?n/1048576:(int)Math.min(100,n*100L/length);
                        if(percent!=last[0]) {
                            last[0]=percent;
                            stage="Preparing local relay · "+percent+(length>0?"%":" MB");
                        }
                        return true;
                    });
                    audio=temp;
                }
                if(g!=generation)return;
                String local=House.local(context);
                if(local.isEmpty())throw new IOException();
                Room actual=House.find(Sonos.topology(dest.ip),dest.id);
                if(actual==null || !dest.ip.equals(actual.ip) || !actual.id.equals(actual.coordinator))
                    throw new IOException();
                live=new EpisodeRelay(local,dest.ip,audio,e.url);
                if (g!=generation)return;
                String currentSource=Sonos.currentUri(dest.ip);
                if(!before.equals(currentSource)) {
                    main.post(()->fail(g,"The room switched to another source. Tap Play to retry."));
                    return;
                }
                if(g!=generation)return;
                stage="Starting on "+dest.name+"…";
                remoteDigest=PodcastStore.digest(live.url());
                Sonos.playRelayedPodcast(dest.ip,local,live.url(),live.mime(),e.title,e.show);
                final EpisodeRelay started=live;
                live=null;
                main.post(()->connected(g,dest,e,started.url(),offset,offset,started));
            } catch(Exception failure) {
                main.post(()->fail(g,"Couldn’t relay to "+dest.name+". Check Wi-Fi, free space and the episode download. Phone playback stayed off."));
            } finally {
                if(live!=null)live.close();
                if(temp!=null)temp.delete();
            }
        });
    }

    private void rememberRemote(Room dest,Episode episode) {
        prefs.edit().putString("id",dest.id).putString("room",dest.name)
                .putString("ip",dest.ip).putString("uri",episode.url).putString("mediaHash",remoteDigest).apply();
        unconfirmedSince=SystemClock.elapsedRealtime();
        synchronised=false;
    }

    /** Android calls service startup and feed validation may finish in either order. */
    boolean attach(PodService s,int token) {
        if (token!=generation || remote || current==null || !busy) return false;
        service=s;
        prepareWhenReady();
        return true;
    }
    private void prepareWhenReady() {
        if (service==null || preparedPath==null) return;
        String path=preparedPath;
        preparedPath=null;
        service.prepare(path);
    }
    void released(PodService s) {
        if (s==service) {
            service=null;
            playing=busy=false;
        }
    }
    void startupError(int token) {
        if (token==generation && !remote) fail(token,"Android could not start playback. Open SoYes and retry.");
    }
    void phoneError(PodService s,String message) {
        if (service==s) fail(generation,message);
    }
    // Some feeds have no duration until Android opens the media. Don't play
    // from zero or replace the last good position if a new start time is invalid.
    boolean acceptLength(int length) {
        if (length<=0) return true;
        duration=length;
        if (pendingSeek<length) return true;
        position=store.position(current);
        fail(generation,"Choose a time before "+PodcastJump.time(length)+".");
        return false;
    }
    void started(int length) {
        if (length>0) duration=length;
        if (duration>0) position=Math.min(position,Math.max(0,duration-1));
        pendingSeek=-1;
        playing=true;
        busy=false;
        acknowledge();
        lastSave=SystemClock.elapsedRealtime();
    }
    void save(int seconds,boolean force) {
        if (current==null || seconds<0) return;
        position=seconds;
        long now=SystemClock.elapsedRealtime();
        if (force || now-lastSave>=5000) {
            store.progress(current,position);
            lastSave=now;
        }
    }
    void finished() {
        Episode e=current;
        if (e==null) return;
        playing=busy=false;
        Room lastOutput=target;
        boolean proceed=!stopAfter && !remote;
        stopAfter=false;
        if (service!=null) service.completed();
        store.played(e,true);
        position=0;
        forget();
        Episode next=proceed?store.next(e,autoNext()):null;
        if (next!=null && !e.url.equals(next.url)) play(next,null);
        else { detach(); retryTarget=lastOutput; }
    }

    void toggle() {
        if (current==null || busy) return;
        if (playing) { pause(); return; }
        if (remote) {
            if (!synchronised) { main.post(poll); return; }
            changeTransport(true);
        } else if (service!=null) service.resumePlayback();
        else play(current,retryTarget);
    }
    void pause() {
        if (current==null) return;
        if (busy && !remote) { detach(); return; }
        if (remote) { if (!busy) changeTransport(false); }
        else if (service!=null) service.pausePlayback(false);
    }
    void seek(int seconds) {
        if (current==null) return;
        int desired=Math.max(0,seconds);
        if (duration>0) desired=Math.min(desired,duration-1);
        if (busy) {
            pendingSeek=position=desired;
            return;
        }
        if (remote) sendSeek(desired,false);
        else if (service!=null) service.jump(desired);
        else save(desired,true);
    }
    boolean ownsRemote(String uri) {return remote && owns(uri,current,remoteDigest);}
    java.io.FileDescriptor relayDescriptor(String uri) throws IOException {
        EpisodeRelay running=relay;
        return running!=null && !running.closed() && running.url().equals(uri)?running.descriptor():null;
    }
    private boolean owns(String uri,Episode e) { return owns(uri,e,remoteDigest); }
    private static boolean owns(String uri,Episode e,String digest) {
        if (e==null || e.url.isEmpty() || uri==null || uri.isEmpty()) return false;
        if (e.url.equals(uri) || !digest.isEmpty() && digest.equals(PodcastStore.digest(uri))) return true;
        try { return new java.net.URI(e.url).toASCIIString().equals(uri); }
        catch (java.net.URISyntaxException invalid) { return false; }
    }
    private void changeTransport(boolean resume) {
        int g=generation;
        Episode e=current;
        Room dest=target;
        busy=true;
        error="";
        worker.execute(()->{
            boolean ok=false;
            try {
                if (generation==g && owns(Sonos.currentUri(dest.ip),e) && generation==g) {
                    if (resume) Sonos.resume(dest.ip);
                    else Sonos.pause(dest.ip);
                    ok=true;
                }
            } catch (Exception ignored) {}
            final boolean success=ok;
            main.post(()->{
                if (generation!=g) return;
                if (success) {
                    playing=resume;
                    if (resume && stopped && pendingSeek<0 && position>0) pendingSeek=position;
                }
                else error="Could not control this episode on Sonos. Check the room and connection.";
                busy=false;
                runPendingOrPoll();
            });
        });
    }
    private void sendSeek(int seconds,boolean startup) {
        int g=generation;
        Episode e=current;
        Room dest=target;
        busy=true;
        error="";
        worker.execute(()->{
            boolean done=false;
            int tries=startup?3:1;
            for (int i=0;i<tries && generation==g;i++) {
                if (startup) SystemClock.sleep(i==0?450:1100);
                try {
                    if (generation!=g || !owns(Sonos.currentUri(dest.ip),e) || generation!=g) break;
                    Sonos.seek(dest.ip,seconds);
                    done=true;
                    break;
                } catch (Exception ignored) {}
            }
            final boolean ok=done;
            main.post(()->{
                if (generation!=g) return;
                if (ok) save(seconds,true);
                else error="Sonos could not seek in this episode. Try playback on the phone.";
                busy=false;
                runPendingOrPoll();
            });
        });
    }
    private void runPendingOrPoll() {
        int value=pendingSeek;
        pendingSeek=-1;
        if (value>=0) sendSeek(value,false);
        else schedule(600);
    }
    private void schedule(long delay) {
        main.removeCallbacks(poll);
        if ((visible || monitoring) && remote) main.postDelayed(poll,delay);
    }
    /** Monitor the active output while connected, even with the screen locked. */
    private final Runnable poll=new Runnable() {
        @Override public void run() {
            if ((!visible && !monitoring) || !remote) return;
            if (busy || polling) { schedule(1000); return; }
            final Episode e=current;
            Room latest=House.get(context).find(target.id);
            if (latest!=null && latest.id.equals(latest.coordinator)) target=latest;
            final Room room=target;
            final int g=generation;
            polling=true;
            worker.execute(()->{
                Sonos.Now now=null;
                try {
                    if (generation==g && !House.local(context).isEmpty()) now=Sonos.now(room.ip);
                } catch (Exception ignored) {}
                final Sonos.Now n=now;
                main.post(()->{
                    polling=false;
                    if (generation!=g || !remote) return;
                    if (busy) { schedule(800); return; }
                    long time=SystemClock.elapsedRealtime();
                    if (n==null) {
                        if(disconnectedAt==0)disconnectedAt=time;
                        if(monitoring && time-disconnectedAt>90000) {
                            fail(g,"Lost contact with the room. Tap Play to reconnect.");
                            return;
                        }
                        synchronised=false;
                        playing=false;
                        error="Sonos offline. Reconnect to sync progress or continue on this phone.";
                        schedule(9000);
                        return;
                    }
                    disconnectedAt=0;
                    if (!owns(n.uri,e)) {
                        if(n.uri.isEmpty() && unconfirmedSince>0 && !bridging) {
                            bridge(g,room,e,n.uri,position);
                        } else fail(g,"The room switched to another source.");
                        return;
                    }
                    if (error.startsWith("Sonos offline")) error="";
                    boolean wasPlaying=playing;
                    synchronised=true;
                    playing="PLAYING".equals(n.state);
                    if (n.duration>0) duration=n.duration;
                    stopped="STOPPED".equals(n.state) || "NO_MEDIA_PRESENT".equals(n.state);
                    if (stopped) {
                        if (duration>0 && previousSample>0 && previousSample>=duration-6 && wasPlaying) {
                            finished();
                            return;
                        }
                        if (unconfirmedSince>0 && time-unconfirmedSince>6500) {
                            if (!bridging) bridge(g,room,e,n.uri,position);
                            else fail(g,"This room couldn’t open the local file. Try another episode or a different output.");
                            return;
                        }
                        if (n.position>0) save(n.position,true);
                        if(unconfirmedSince==0 && monitoring) {
                            detach(); retryTarget=room; return;
                        }
                    } else if (playing || n.state.startsWith("PAUSED")) {
                        if(playing)pausedAt=0;
                        else if(pausedAt==0)pausedAt=time;
                        else if(monitoring && time-pausedAt>900000) {
                            detach();retryTarget=room;return;
                        }
                        // A few speakers report PLAYING as soon as they see the file's
                        // metadata, then revert to STOPPED before the first audio frame.
                        if(!playing || n.position>0 || (n.duration>0 && time-unconfirmedSince>5000))
                            unconfirmedSince=0;
                        if (n.position>=0 && (n.position>0 || position<=2)) {
                            if (previousSample!=n.position) save(n.position,true);
                            previousSample=n.position;
                        }
                    }
                    if (playing && unconfirmedSince==0) acknowledge();
                    if (unconfirmedSince>0 && time-unconfirmedSince>20000) {
                        if(!bridging) bridge(g,room,e,n.uri,position);
                        else fail(g,"Sonos couldn’t open the file. Check the speaker and audio format.");
                        return;
                    }
                    schedule(playing && unconfirmedSince>0?900:playing || !n.state.startsWith("PAUSED") ? 3000 : 6500);
                });
            });
        }
    };
}
