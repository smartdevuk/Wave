package uk.smartdev.wave;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.HashSet;

/** Foreground-only relay for local and online movies.
 * It never captures device audio. No second audible player and no intermediate audio file. */
final class VideoAudio implements AutoCloseable,Runnable {
    final Sonos.Room room;
    final String address;
    final Context context;
    final Uri source;
    private final YouTube.Track track;
    final SyncClock timeline=new SyncClock();
    final SyncClock.Cue cue=new SyncClock.Cue();
    private int seek=-1; // guarded by timeline
    private volatile int awaitingFrame=-1;
    private volatile long requestedAt;
    boolean waitingForFrame(){return awaitingFrame>=0;}
    void frameAt(int ms){
        if(ms<0||!waitingForFrame())return;
        synchronized(timeline){
            if(awaitingFrame>=0&&Math.abs((long)ms-awaitingFrame)<=80)awaitingFrame=-1;
        }
    }
    final Thread audio=new Thread(this,"SoYes movie audio");
    volatile boolean closed,playing,ready,finished;
    volatile String error="";
    volatile Relay relay;
    volatile int duration;
    private long cursor;
    private final List<String> members;
    private boolean adjusting;
    private int volumeDelta;
    VideoAudio(Context context,Uri uri,Sonos.Room room,String ip,int duration,List<String> members){
        this(context,uri,room,ip,duration,members,null);
    }
    VideoAudio(Context context,Uri uri,Sonos.Room room,String ip,int duration,List<String> members,YouTube.Track track){
        this.track=track;
        this.context=context.getApplicationContext();source=uri;this.room=room;address=ip;this.duration=duration;
        this.members=members;
    }
    void start(){audio.start();}
    // Use relative changes so a hardware key never restores a stale level.
    // Serialize/coalesce repeats separately from the audio decoder.
    synchronized void volume(int delta,java.util.function.IntConsumer feedback){
        if(closed||!ready)return;
        volumeDelta=Math.max(-8,Math.min(8,volumeDelta+delta));
        if(adjusting)return;
        adjusting=true;
        new Thread(()->{
            try{
                while(true){
                    int step;
                    synchronized(this){
                        if(closed||!ready||volumeDelta==0){volumeDelta=0;adjusting=false;return;}
                        step=volumeDelta;volumeDelta=0;
                    }
                    Relay server=relay;
                    if(server==null||!owns(server.url())||!matchesRooms())throw new IOException("Room changed");
                    if(!closed&&ready){
                        int next=StreamControls.adjustSpeaker(room.ip,step,()->!closed&&ready);
                        if(!closed)feedback.accept(next);
                    }
                }
            }catch(Exception e){
                synchronized(this){adjusting=false;volumeDelta=0;}
                if(!closed)feedback.accept(-1);
            }
        },"SoYes video volume").start();
    }
    private boolean matchesRooms() throws IOException {
        List<Sonos.Room> rooms=Sonos.topology(room.ip);
        Sonos.Room live=House.find(rooms,room.id);
        HashSet<String> current=new HashSet<>();
        for(Sonos.Room r:rooms)if(room.id.equals(r.coordinator))current.add(r.id);
        return live!=null&&room.id.equals(live.coordinator)&&room.ip.equals(live.ip)&&
                members!=null&&current.equals(new HashSet<>(members));
    }
    void jump(int value){
        synchronized(timeline){
            seek=Math.max(0,Math.min(value,duration-50));
            timeline.reset(seek);
            if(track!=null){
                requestedAt=SystemClock.elapsedRealtime();
                awaitingFrame=seek;
            }
            finished=false;
        }
    }

    @Override public void run(){
        Thread connect=null;
        try(Decoder d=new Decoder();Mp3 encoder=new Mp3();Relay server=new Relay(address,room.ip)){
            relay=server;
            d.open(context,source,track);
            if(closed)return;
            if(!matchesRooms()){
                error="The group has changed. Choose the room again.";return;
            }
            if(closed)return;
            // Sonos may wait for several frames before completing Play.
            connect=new Thread(()->{
                try{if(!closed)Sonos.play(room.ip,server.url());}
                catch(Exception e){if(!closed)error="Couldn’t start Sonos. Check the room and Wi-Fi.";}
            },"SoYes movie connection");
            connect.start();
            short[] pcm=new short[SyncClock.FRAME*2],first=new short[pcm.length];
            int primed=-1;
            long next=System.nanoTime(),started=SystemClock.elapsedRealtime(),last=started,connected=0;
            while(!closed&&error.isEmpty()){
                long now=SystemClock.elapsedRealtime();
                if(server.connected()){
                    if(connected==0)connected=now;
                    last=now;
                }else if(now-last>(connected>0?3500:18000)){
                    throw new IOException("Speaker disconnected. Check Wi-Fi and reopen the video.");
                }
                ready=connected>0&&now-connected>=1600&&server.connected();
                final int target;
                final long version;
                synchronized(timeline){
                    target=seek;
                    seek=-1;
                    version=timeline.version();
                }
                if(target>=0){
                    d.seek(target);
                    // Fetch and decode the new soundtrack while the picture
                    // catches up. Keep this frame private until the matching
                    // picture has arrived. A newer jump supersedes both.
                    primed=track==null?-1:d.read(first);
                    cursor=target*(long)SyncClock.RATE/1000;
                }
                int position=(int)(cursor*1000/SyncClock.RATE);
                // Feed silence during remote seeks, so the speaker remains
                // connected without announcing speech over a stale frame.
                boolean pending=waitingForFrame();
                if(pending&&now-requestedAt>14000){
                    error="The picture didn’t finish loading. Try reopening the video.";return;
                }
                boolean advancing=playing&&ready&&!finished&&!pending;
                Arrays.fill(pcm,(short)0);
                boolean lastFrame=false;
                if(advancing){
                    int used;
                    if(primed>=0){
                        used=primed;primed=-1;
                        System.arraycopy(first,0,pcm,0,used);
                    }else used=d.read(pcm);
                    cursor+=used/2;
                    lastFrame=used<pcm.length||position>=duration;
                }
                if(closed)return;
                long nanos=next-System.nanoTime();
                if(nanos>0)Thread.sleep(nanos/1000000,(int)(nanos%1000000));
                long submitted=SystemClock.elapsedRealtime();
                // A new jump may have arrived while the decoder was busy.
                // Discard its old sample and any stale end-of-file signal.
                synchronized(timeline){
                    if(!timeline.submit(version,submitted,position,advancing))continue;
                    if(lastFrame){finished=true;playing=false;}
                }
                cue.mix(pcm,submitted);
                byte[] chunk=encoder.encode(pcm,pcm.length);
                if(chunk.length>0)server.push(chunk);
                next+=1000000000L*SyncClock.FRAME/SyncClock.RATE;
                if(next<System.nanoTime()-120000000L)next=System.nanoTime();
            }
        }catch(InterruptedException stop){Thread.currentThread().interrupt();}
        catch(Exception e){
            if(!closed)error=e instanceof IOException && e.getMessage()!=null&&e.getMessage().startsWith("Speaker disconnected")?
                    e.getMessage():track!=null?"The YouTube soundtrack stopped. Check the room and connection, then reopen the video.":"Can’t play this soundtrack. Check the room and try a local MP4 with stereo AAC.";
        }finally{
            ready=false;
            // HTTP cleanup needs a clean interrupt status and must run after
            // SetAVTransportURI has returned, even if Close interrupted sleep.
            if(connect!=null&&relay!=null){
                final Thread pending=connect;
                final String url=relay.url();
                new Thread(()->{
                    try{pending.join();stopIfOwned(url);}
                    catch(InterruptedException ignored){Thread.currentThread().interrupt();}
                },"SoYes movie cleanup").start();
            }
        }
    }
    private boolean owns(String url)throws IOException{
        String current=Sonos.currentUri(room.ip);
        return current.equals(url)||current.equals("x-rincon-mp3radio"+url.substring(4));
    }
    private void stopIfOwned(String url){
        try{if(owns(url))Sonos.stop(room.ip);}catch(Exception ignored){}
    }
    @Override public void close(){
        closed=true;cue.cancel();
        if(relay!=null)relay.close();
        audio.interrupt();
    }

    static final class Decoder implements AutoCloseable {
        private final MediaExtractor extractor=new MediaExtractor();
        private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        private MediaCodec codec;
        private SyncClock.Converter converter;
        private boolean inputDone,outputDone;
        private short[] block=new short[0];
        private int offset;
        private long discardUntil;
        private TrackSource network;
        void open(Context context,Uri uri)throws IOException{open(context,uri,null);}
        void open(Context context,Uri uri,YouTube.Track online)throws IOException{
            if(online!=null){
                network=new TrackSource(online);
                extractor.setDataSource(network);
            }else extractor.setDataSource(context,uri,null);
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat f=extractor.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime==null||!mime.startsWith("audio/"))continue;
                extractor.selectTrack(i);
                converter=new SyncClock.Converter(f.getInteger(MediaFormat.KEY_SAMPLE_RATE),f.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                codec=MediaCodec.createDecoderByType(mime);
                codec.configure(f,null,null,0);
                codec.start();
                return;
            }
            throw new IOException("No audio track.");
        }
        void seek(int ms){
            discardUntil=ms*1000L;
            extractor.seekTo(discardUntil,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec.flush();
            block=new short[0];offset=0;
            converter=new SyncClock.Converter(converter.rate,converter.channels);
            inputDone=outputDone=false;
        }
        int read(short[] dest)throws Exception{
            int written=0;
            long deadline=SystemClock.elapsedRealtime()+3000;
            while(written<dest.length){
                if(Thread.interrupted())throw new InterruptedException();
                if(SystemClock.elapsedRealtime()>deadline)throw new IOException("Decoder timed out");
                if(offset<block.length){
                    int n=Math.min(block.length-offset,dest.length-written);
                    System.arraycopy(block,offset,dest,written,n);offset+=n;written+=n;continue;
                }
                if(outputDone)break;
                if(!inputDone){
                    int in=codec.dequeueInputBuffer(2000);
                    if(in>=0){
                        ByteBuffer bytes=codec.getInputBuffer(in);
                        if(bytes==null)throw new IOException("Decoder input unavailable");
                        bytes.clear();
                        int size=extractor.readSampleData(bytes,0);
                        if(network!=null&&network.failed())throw new IOException("Network read failed");
                        if(size<0){
                            codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone=true;
                        }else{
                            if((extractor.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)throw new IOException("Protected track");
                            codec.queueInputBuffer(in,0,size,extractor.getSampleTime(),0);
                            extractor.advance();
                        }
                    }
                }
                int out=codec.dequeueOutputBuffer(info,4000);
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    MediaFormat f=codec.getOutputFormat();
                    if(f.containsKey(MediaFormat.KEY_PCM_ENCODING)&&f.getInteger(MediaFormat.KEY_PCM_ENCODING)!=AudioFormat.ENCODING_PCM_16BIT)
                        throw new IOException("Unsupported decoder output");
                    converter=new SyncClock.Converter(f.getInteger(MediaFormat.KEY_SAMPLE_RATE),f.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                }else if(out>=0){
                    try{
                        outputDone=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                        if(info.size==0||(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)continue;
                        ByteBuffer b=codec.getOutputBuffer(out);
                        if(b==null||info.size>1024*1024)throw new IOException("Invalid decoder output");
                        b.position(info.offset);b.limit(info.offset+info.size);
                        short[] pcm=new short[info.size/2];
                        b.order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm);
                        block=converter.convert(pcm);
                        long skip=Math.max(0,discardUntil-info.presentationTimeUs);
                        offset=(int)Math.min(block.length,2*(skip*SyncClock.RATE/1000000L));
                    }finally{codec.releaseOutputBuffer(out,false);}
                }
            }
            return written;
        }
        @Override public void close(){
            try{if(codec!=null)codec.release();}finally{extractor.release();if(network!=null)network.close();}
        }
    }
}
