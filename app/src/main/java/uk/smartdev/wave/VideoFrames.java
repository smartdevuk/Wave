package uk.smartdev.wave;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Surface;
import android.view.TextureView;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Video-only decoder. The submitted MP3 timeline is the sole playback clock.
 * Holding or skipping a frame never changes audio speed or restarts a player.
 * The Activity and decoder never wait for each other when a surface disappears.
 */
@android.annotation.SuppressLint("ViewConstructor") // Created with the chosen file and session listener, never inflated.
final class VideoFrames extends TextureView implements TextureView.SurfaceTextureListener, AutoCloseable {
    interface Listener {
        void prepared(int duration);
        void failed();
    }
    private final Uri file;
    private final YouTube.Track track;
    private final int startAt;
    private final Context context;
    private final Listener listener;
    private int videoWidth,videoHeight;
    private volatile Reader reader;
    private boolean closed;
    private volatile VideoAudio audio;
    private volatile int delay;
    private volatile int preview=-1;
    // Presentation timestamp actually latched by the texture, for diagnostics.
    private volatile long displayedUs=-1;
    private volatile int frames;

    VideoFrames(Context activity,Uri file,YouTube.Movie movie,Listener listener){
        super(activity);
        track=movie==null?null:movie.video;
        startAt=movie==null?0:movie.offset;
        context=activity.getApplicationContext();
        this.file=file;
        this.listener=listener;
        setSurfaceTextureListener(this);
    }
    void follow(VideoAudio audio,int delay){this.delay=delay;this.audio=audio;}
    void preview(int ms){preview=ms;}
    int displayedMillis(){long value=displayedUs;return value<0?-1:(int)(value/1000L);}
    int rendered(){return frames;}
    @Override protected void onMeasure(int width,int height){
        int w=MeasureSpec.getSize(width),h=MeasureSpec.getSize(height);
        if(videoWidth>0&&videoHeight>0){
            if((long)w*videoHeight>(long)h*videoWidth)w=(int)((long)h*videoWidth/videoHeight);
            else h=(int)((long)w*videoHeight/videoWidth);
        }
        setMeasuredDimension(w,h);
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h){
        if(closed)return;
        Reader next=new Reader(texture);
        reader=next;
        new Thread(next,"SoYes video frames").start();
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture){
        Reader current=reader;
        if(current==null||current.texture!=texture)return;
        // RenderThread may still be latching this buffer. Reading here
        // immediately can report the previous frame until the next decode,
        // especially when a seek is followed by a pause or speaker delay.
        postOnAnimation(()->{
            if(current!=reader||!current.active()||texture.isReleased())return;
            displayedUs=texture.getTimestamp()/1000L;
            current.display.shown(displayedUs,SystemClock.elapsedRealtime());
            VideoAudio playing=audio;
            if(playing!=null&&track!=null)playing.frameAt(displayedMillis());
            frames++;
        });
    }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture){
        Reader current=reader;
        if(current==null||current.texture!=texture)return true;
        reader=null;
        // If the reader has already stopped, let the framework release it.
        // Otherwise release on the decoder thread after the codec detaches.
        synchronized(current){
            if(current.done)return true;
            current.ownsTexture=true;
            return false;
        }
    }
    @Override public void close(){
        closed=true;
        audio=null;
        Reader current=reader;
        if(current!=null)current.cancelled=true;
    }

    private final class Reader implements Runnable {
        final SurfaceTexture texture;
        private boolean done,ownsTexture;
        volatile boolean cancelled;
        private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        private final SyncClock.Display display=new SyncClock.Display();
        private MediaCodec codec;
        private MediaExtractor extractor;
        private TrackSource network;
        private boolean eof;
        Reader(SurfaceTexture texture){this.texture=texture;}
        boolean active(){return reader==this&&!cancelled;}
        @Override public void run(){
            Surface surface=null;
            try{
                surface=new Surface(texture);
                extractor=new MediaExtractor();
                if(track==null)extractor.setDataSource(context,file,null);
                else {
                    network=new TrackSource(track);
                    extractor.setDataSource(network);
                }
                for(int i=0;i<extractor.getTrackCount()&&active();i++){
                    MediaFormat f=extractor.getTrackFormat(i);
                    String mime=f.getString(MediaFormat.KEY_MIME);
                    if(mime==null||!mime.startsWith("video/"))continue;
                    int width=f.getInteger(MediaFormat.KEY_WIDTH),height=f.getInteger(MediaFormat.KEY_HEIGHT);
                    long length=track!=null?track.duration:f.getLong(MediaFormat.KEY_DURATION)/1000;
                    if(width<=0||height<=0||length<1||length>Integer.MAX_VALUE)throw new IOException("Video duration");
                    boolean rotate=f.containsKey(MediaFormat.KEY_ROTATION)&&f.getInteger(MediaFormat.KEY_ROTATION)%180!=0;
                    extractor.selectTrack(i);
                    avc=MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime);
                    codec=MediaCodec.createDecoderByType(mime);
                    codec.configure(f,surface,null,0);
                    codec.start();
                    int fps=25;
                    if(f.containsKey(MediaFormat.KEY_FRAME_RATE)){
                        try{fps=f.getInteger(MediaFormat.KEY_FRAME_RATE);}catch(ClassCastException ignored){}
                    }
                    decode(rotate?height:width,rotate?width:height,(int)length,
                            Math.max(5,Math.min(22,500/Math.max(1,fps))));
                    return;
                }
                if(active())throw new IOException("No video");
            }catch(Exception failure){
                if(active())post(()->{if(active())listener.failed();});
            }finally{
                if(codec!=null)try{codec.release();}catch(RuntimeException ignored){}
                if(extractor!=null)extractor.release();
                if(network!=null)network.close();
                if(surface!=null)surface.release();
                synchronized(this){
                    done=true;
                    if(ownsTexture)texture.release();
                }
            }
        }
        private boolean firstInput,showKey,avc;
        private void fill(int skipBefore)throws IOException{
            // Feed enough samples for reordered video while keeping shutdown responsive.
            for(int i=0;i<(skipBefore>0?12:5)&&!eof&&active();i++){
                int id=codec.dequeueInputBuffer(0);
                if(id<0)return;
                ByteBuffer in=codec.getInputBuffer(id);
                if(in==null)throw new IOException("No decoder buffer");
                int size;
                for(int n=0;;n++){
                    in.clear();
                    size=extractor.readSampleData(in,0);
                    if(network!=null&&network.failed())throw new IOException("Network read failed");
                    // No other frame uses these slices. Skip only while
                    // seeking and well before the first possible output.
                    if(!avc||firstInput||skipBefore<=0||size<=0||n>=6||
                            extractor.getSampleFlags()!=0||extractor.getSampleTime()<0||
                            extractor.getSampleTime()>=skipBefore*1000L||!AvcSeek.disposable(in,size))break;
                    extractor.advance();
                }
                if(size<0){
                    codec.queueInputBuffer(id,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    eof=true;
                }else{
                    if((extractor.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)
                        throw new IOException("Protected video");
                    long stamp=extractor.getSampleTime();
                    int flags=0;
                    // Keep a quick keyframe preview. Suppress output for the
                    // intervening references while decoding to the exact point.
                    if(android.os.Build.VERSION.SDK_INT>=34&&!firstInput&&stamp>=0&&stamp<skipBefore*1000L)
                        flags=MediaCodec.BUFFER_FLAG_DECODE_ONLY;
                    firstInput=false;
                    codec.queueInputBuffer(id,0,size,stamp,flags);
                    extractor.advance();
                }
            }
        }
        private void decode(int w,int h,int duration,int halfFrame)throws Exception{
            int held=-1,previous=0,lastPreview=-1;
            boolean first=true,ended=false,seeking=false,previewReady=false;
            long lastOutput=SystemClock.elapsedRealtime(),lastPreviewTime=0;
            while(active()){
                VideoAudio current=audio;
                // Aim to have the nearest frame on screen when its sound arrives.
                int lead=display.lead();
                SyncClock.Picture point=current==null?null:current.timeline.at(SystemClock.elapsedRealtime(),Math.max(0,delay-lead));
                // Decode a linked start position behind the confirmation
                // panel. Room connection and sound still require a tap.
                int target=point==null?(first?0:startAt):point.ms;
                if(point!=null&&point.moving)target+=Math.max(0,lead-delay);
                // During a drag decode only an occasional keyframe. Leave
                // the audio alone and perform one precise seek on release.
                int requested=preview;
                boolean dragging=requested>=0&&!first;
                boolean commit=!dragging&&lastPreview>=0;
                if(dragging){
                    if(previewReady&&(requested==lastPreview||SystemClock.elapsedRealtime()-lastPreviewTime<(track==null?95:280))){
                        Thread.sleep(15);continue;
                    }
                    if(lastPreview<0||previewReady){
                        codec.flush();
                        extractor.seekTo(requested*1000L,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        lastPreview=requested;
                        lastPreviewTime=lastOutput=SystemClock.elapsedRealtime();
                        previewReady=false;
                        held=-1;eof=ended=seeking=false;
                    }
                }else if(!first&&(commit||target<previous-35||target>previous+550)){
                    // Flush invalidates any held output slot. Seek back to the
                    // closest keyframe, then discard frames up to the new time.
                    codec.flush();
                    extractor.seekTo(target*1000L,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    held=-1;eof=ended=false;seeking=true;
                    firstInput=true;showKey=track!=null;
                    if(current!=null&&track!=null)current.frameAt(displayedMillis());
                    lastPreview=-1;previewReady=false;
                    lastOutput=SystemClock.elapsedRealtime();
                }
                previous=target;
                if(ended){
                    if(first)throw new IOException("Empty video");
                    Thread.sleep(25);continue;
                }
                if(held<0){
                    fill(seeking?target-65:-1);
                    // Decode-only references have no output. Don't wait five
                    // milliseconds per packet while the input queue is hungry.
                    held=codec.dequeueOutputBuffer(info,seeking?350:5000);
                    if(held<0){
                        if(SystemClock.elapsedRealtime()-lastOutput>8000)throw new IOException("Video stalled");
                        continue;
                    }
                    lastOutput=SystemClock.elapsedRealtime();
                }
                boolean last=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                boolean frame=info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0;
                int ahead=(int)(info.presentationTimeUs/1000L)-target;
                if(frame&&!first&&!dragging&&ahead>halfFrame&&!(seeking&&ahead<=50)){
                    // Keep only a single output buffer. A paused clock simply
                    // leaves the next frame here until it becomes due.
                    // When paused or waiting several seconds, there is no
                    // need to wake for every frame of a high frame-rate file.
                    if(point==null||!point.moving)Thread.sleep(22);
                    else Thread.sleep(Math.min(20,ahead-halfFrame));
                    continue;
                }
                boolean show=frame&&(first||dragging||ahead>=(seeking?-halfFrame:-55)||last);
                boolean quick=showKey&&seeking&&frame&&!show&&!dragging;
                if(frame)showKey=false;
                if(dragging&&(show||last))previewReady=true;
                if(show&&!dragging)display.submit(info.presentationTimeUs,SystemClock.elapsedRealtime());
                codec.releaseOutputBuffer(held,show||quick);
                held=-1;ended=last;
                lastOutput=SystemClock.elapsedRealtime();
                if(show){
                    seeking=false;
                    if(first){
                        first=false;
                        post(()->{
                            if(!active())return;
                            videoWidth=w;videoHeight=h;requestLayout();
                            listener.prepared(duration);
                        });
                    }
                }
            }
        }
    }
}
