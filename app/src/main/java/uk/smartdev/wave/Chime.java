package uk.smartdev.wave;

import android.media.*;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicBoolean;

/** User-initiated low-level media playback, subject to the same capture path as a music app. */
final class Chime {
    private static final AtomicBoolean playing = new AtomicBoolean();
    static void play(Runnable onError) {
        if (!playing.compareAndSet(false,true)) return;
        new Thread(()->{
            AudioTrack track=null;
            try {
                int rate=44100;
                short[] pcm=new short[rate*2];
                final double[] frequencies={392.0,493.88,587.33};
                for(int i=0;i<pcm.length;i++) {
                    double value=0;
                    for(int j=0;j<3;j++) {
                        double t=i/(double)rate-j*.33;
                        if (t>0) {
                            double envelope=Math.min(1,t/.018)*Math.exp(-3.9*t)*Math.min(1,(2-i/(double)rate)*6);
                            value+=Math.sin(t*frequencies[j]*2*Math.PI)*envelope;
                        }
                    }
                    pcm[i]=(short)(value*3900);
                }
                track=new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build())
                        .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.length*2).build();
                if (track.write(pcm,0,pcm.length)!=pcm.length) throw new IllegalStateException();
                if (StreamService.active==null) return;
                track.play();
                long start=SystemClock.elapsedRealtime();
                while (StreamService.active!=null && SystemClock.elapsedRealtime()-start<2200)
                    SystemClock.sleep(80);
            } catch(RuntimeException failure) { onError.run(); }
            finally { if (track!=null) track.release(); playing.set(false); }
        },"SoYes chime").start();
    }
}
