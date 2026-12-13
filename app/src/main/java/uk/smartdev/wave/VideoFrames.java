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

    VideoFrames(Context activity,Uri file,Listener listener){
        super(activity);
        context=activity.getApplicationContext();
        this.file=file;
        this.listener=listener;
        setSurfaceTextureListener(this);
    }
    void follow(VideoAudio audio,int delay){this.delay=delay;this.audio=audio;}
    void preview(int ms){preview=ms;}
    int displayedMillis(){return (int)(displayedUs/1000L);}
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
        private boolean eof;
        Reader(SurfaceTexture texture){this.texture=texture;}
        boolean active(){return reader==this&&!cancelled;}
        @Override public void run(){
            Surface surface=null;
            try{
                surface=new Surface(texture);
                extractor=new MediaExtractor();
                extractor.setDataSource(context,file,null);
                for(int i=0;i<extractor.getTrackCount()&&active();i++){
                    MediaFormat f=extractor.getTrackFormat(i);
                    String mime=f.getString(MediaFormat.KEY_MIME);
                    if(mime==null||!mime.startsWith("video/"))continue;
                    int width=f.getInteger(MediaFormat.KEY_WIDTH),height=f.getInteger(MediaFormat.KEY_HEIGHT);
                    long length=f.getLong(MediaFormat.KEY_DURATION)/1000;
                    if(width<=0||height<=0||length<1||length>Integer.MAX_VALUE)throw new IOException("Video duration");
                    boolean rotate=f.containsKey(MediaFormat.KEY_ROTATION)&&f.getInteger(MediaFormat.KEY_ROTATION)%180!=0;
                    extractor.selectTrack(i);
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
                if(surface!=null)surface.release();
                synchronized(this){
                    done=true;
                    if(ownsTexture)texture.release();
                }
            }
        }
        private void fill()throws IOException{
            // Feed enough samples for reordered video while keeping shutdown responsive.
            for(int i=0;i<5&&!eof&&active();i++){
                int id=codec.dequeueInputBuffer(0);
                if(id<0)return;
                ByteBuffer in=codec.getInputBuffer(id);
                if(in==null)throw new IOException("No decoder buffer");
                in.clear();
                int size=extractor.readSampleData(in,0);
                if(size<0){
                    codec.queueInputBuffer(id,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    eof=true;
                }else{
                    if((extractor.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)
                        throw new IOException("Protected video");
                    codec.queueInputBuffer(id,0,size,extractor.getSampleTime(),0);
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
                int target=point==null?0:point.ms;
                if(point!=null&&point.moving)target+=Math.max(0,lead-delay);
                // During a drag decode only an occasional keyframe. Leave
                // the audio alone and perform one precise seek on release.
                int requested=preview;
                boolean dragging=requested>=0&&!first;
                boolean commit=!dragging&&lastPreview>=0;
                if(dragging){
                    if(previewReady&&(requested==lastPreview||SystemClock.elapsedRealtime()-lastPreviewTime<95)){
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
                    lastPreview=-1;previewReady=false;
                    lastOutput=SystemClock.elapsedRealtime();
                }
                previous=target;
                if(ended){
                    if(first)throw new IOException("Empty video");
                    Thread.sleep(25);continue;
                }
                if(held<0){
                    fill();
                    held=codec.dequeueOutputBuffer(info,5000);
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
                    Thread.sleep(Math.min(20,ahead-halfFrame));continue;
                }
                boolean show=frame&&(first||dragging||ahead>=(seeking?-halfFrame:-55)||last);
                if(dragging&&(show||last))previewReady=true;
                if(show&&!dragging)display.submit(info.presentationTimeUs,SystemClock.elapsedRealtime());
                codec.releaseOutputBuffer(held,show);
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
