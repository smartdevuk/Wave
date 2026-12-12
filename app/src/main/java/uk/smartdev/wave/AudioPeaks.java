package uk.smartdev.wave;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Decode one local file on a worker. Retain only its normalised loudness envelope. */
final class AudioPeaks {
    static final int BINS=256;
    private static final long SECOND=1_000_000L;
    private final long durationUs;
    private final double[] energy=new double[BINS];
    private final long[] samples=new long[BINS];
    private final short[] block=new short[8192];
    private double decodedUs;
    private long endUs;

    AudioPeaks(long durationUs){this.durationUs=durationUs;}

    static float[] read(Context context,Uri localUri,int expectedSeconds,BooleanSupplier wanted){
        if(localUri==null)return null;
        if(!"content".equals(localUri.getScheme()) && !("file".equals(localUri.getScheme()) &&
                (localUri.getAuthority()==null || localUri.getAuthority().isEmpty())))return null;
        // Provide only a descriptor to the extractor, never a string it could open as a URL.
        return analyse(source->{
            try(AssetFileDescriptor fd=context.getContentResolver().openAssetFileDescriptor(localUri,"r")){
                if(fd==null || !wanted.getAsBoolean())throw new IOException();
                source.setDataSource(fd);
            }
        },expectedSeconds,wanted);
    }

    // The caller retains the relay descriptor. MediaExtractor takes its own reference.
    static float[] read(FileDescriptor descriptor,int expectedSeconds,BooleanSupplier wanted){
        if(descriptor==null || !descriptor.valid())return null;
        return analyse(source->source.setDataSource(descriptor),expectedSeconds,wanted);
    }

    private interface Open {void load(MediaExtractor source)throws IOException;}
    private static float[] analyse(Open open,int expectedSeconds,BooleanSupplier wanted){
        if(expectedSeconds<=0 || !wanted.getAsBoolean())return null;
        try{
            MediaExtractor source=new MediaExtractor();
            try{
                open.load(source);
                for(int i=0;i<source.getTrackCount() && wanted.getAsBoolean();i++){
                    MediaFormat input=source.getTrackFormat(i);
                    String mime=input.getString(MediaFormat.KEY_MIME);
                    if(mime==null || !mime.startsWith("audio/"))continue;
                    long expected=expectedSeconds*SECOND;
                    long length=input.containsKey(MediaFormat.KEY_DURATION)?input.getLong(MediaFormat.KEY_DURATION):expected;
                    if(length<=0)length=expected;
                    if(!sameLength(expected,length))return null;
                    source.selectTrack(i);
                    MediaCodec codec=MediaCodec.createDecoderByType(mime);
                    try{
                        codec.configure(input,null,null,0);
                        codec.start();
                        return new AudioPeaks(length).decode(source,codec,wanted);
                    }finally{codec.release();}
                }
            }finally{source.release();}
        }catch(IOException | RuntimeException unavailable){ /* Inaccessible file or unsupported codec. */ }
        return null;
    }

    static boolean sameLength(long expected,long actual){
        // Sonos reports whole seconds. Allow rounding and small encoder padding differences.
        return actual>0 && Math.abs(actual-expected)<=Math.max(1500000L,Math.min(5000000L,expected/100));
    }

    private float[] decode(MediaExtractor source,MediaCodec codec,BooleanSupplier wanted){
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        MediaFormat output=null;
        boolean sentEnd=false;
        long lastActivity=SystemClock.elapsedRealtime(),origin=Long.MIN_VALUE;
        while(!Thread.currentThread().isInterrupted() && wanted.getAsBoolean()){
            int input=sentEnd?-1:codec.dequeueInputBuffer(0);
            if(input>=0){
                int bytes=source.readSampleData(codec.getInputBuffer(input),0);
                if(bytes<0){
                    codec.queueInputBuffer(input,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    sentEnd=true;
                }else{
                    if((source.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)return null;
                    codec.queueInputBuffer(input,0,bytes,source.getSampleTime(),0);
                    source.advance();
                }
            }
            int index=codec.dequeueOutputBuffer(info,input>=0?0:5000);
            if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)output=codec.getOutputFormat();
            if(index>=0){
                try{
                    if(info.size>0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        if(output==null)output=codec.getOutputFormat();
                        if(origin==Long.MIN_VALUE)origin=info.presentationTimeUs;
                        ByteBuffer pcm=codec.getOutputBuffer(index);
                        pcm.limit(info.offset+info.size).position(info.offset);
                        if(!add(pcm,info.presentationTimeUs-origin,output.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                                output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                                output.containsKey(MediaFormat.KEY_PCM_ENCODING)?
                                        output.getInteger(MediaFormat.KEY_PCM_ENCODING):AudioFormat.ENCODING_PCM_16BIT))return null;
                    }
                }finally{codec.releaseOutputBuffer(index,false);}
                if((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)
                    return wanted.getAsBoolean()?finish():null;
            }
            if(input>=0 || index>=0)lastActivity=SystemClock.elapsedRealtime();
            else if(SystemClock.elapsedRealtime()-lastActivity>5000)return null;
        }
        return null;
    }

    /** Split each decoded buffer at exact frame boundaries. Square before combining
     * channels so opposite stereo phases do not appear as silence. */
    boolean add(ByteBuffer pcm,long startUs,int rate,int channels,int encoding){
        boolean floats=encoding==AudioFormat.ENCODING_PCM_FLOAT;
        if(!floats && encoding!=AudioFormat.ENCODING_PCM_16BIT)return false;
        if(rate<=0 || rate>768000 || channels<1 || channels>32 || startUs<0 || startUs>durationUs+5*SECOND)return false;
        int stride=channels*(floats?4:2);
        if(pcm.remaining()%stride!=0)return false;
        int frames=pcm.remaining()/stride;
        double span=frames*(double)SECOND/rate;
        decodedUs+=span;
        endUs=Math.max(endUs,startUs+Math.round(span));
        if(decodedUs>durationUs+5*SECOND)return false;
        long total=Math.round(durationUs*(double)rate/SECOND);
        long frame=Math.round(startUs*(double)rate/SECOND);
        long stop=Math.min(total,frame+frames);
        pcm.order(ByteOrder.nativeOrder());
        ShortBuffer shorts=floats?null:pcm.asShortBuffer();
        while(frame<stop){
            int bin=(int)(frame*BINS/total);
            long next=Math.min(stop,((bin+1)*total+BINS-1)/BINS);
            int count=(int)(next-frame)*channels;
            samples[bin]+=count;
            if(floats){
                for(int i=0;i<count;i++){
                    float v=pcm.getFloat();
                    if(!Float.isFinite(v))return false;
                    energy[bin]+=v*v;
                }
            }else{
                // Bulk-copy native PCM in fixed blocks, avoiding per-sample direct buffer reads.
                long sum=0;
                while(count>0){
                    int n=Math.min(count,block.length);
                    shorts.get(block,0,n);
                    for(int i=0;i<n;i++)sum+=block[i]*block[i];
                    count-=n;
                }
                energy[bin]+=sum/(32768.0*32768.0);
            }
            frame=next;
        }
        return true;
    }

    float[] finish(){
        if(!sameLength(durationUs,Math.round(decodedUs)) || !sameLength(durationUs,endUs))return null;
        float[] result=new float[BINS];
        for(int i=0;i<BINS;i++)if(samples[i]>0)result[i]=(float)Math.sqrt(energy[i]/samples[i]);
        float[] sorted=result.clone();
        Arrays.sort(sorted);
        // Keep a few stray transients from flattening the rest of a track.
        float level=Math.max(sorted[BINS*98/100],sorted[BINS-1]*.05f);
        if(level>0)for(int i=0;i<BINS;i++)result[i]=(float)Math.sqrt(Math.min(1,result[i]/level));
        return result;
    }
}
