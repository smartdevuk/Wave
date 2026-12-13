package uk.smartdev.wave;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.projection.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.os.Process;
import android.widget.RemoteViews;
import java.io.IOException;
import java.util.concurrent.*;
import uk.smartdev.wave.Sonos.Room;

/** The projection supplies only a playback mix. This service never creates a display or a file. */
public final class StreamService extends Service {
    static final String STOP = "uk.smartdev.wave.STOP";
    private static final String PHONE_MUTE = "uk.smartdev.wave.PHONE_MUTE";
    private static final String PHONE_UNMUTE = "uk.smartdev.wave.PHONE_UNMUTE";
    private static final String QUIETER = "uk.smartdev.wave.STREAM_QUIETER";
    private static final String LOUDER = "uk.smartdev.wave.STREAM_LOUDER";
    private static final String CHANNEL = "stream";
    private static final int NOTIFICATION = 42;
    static volatile Session active;
    static volatile String lastMessage = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;
    private StreamControls controls;
    private final Runnable statusUpdate=this::updateNotification;
    private long nextStatus;
    private String shown="";
    private MediaProjection projection;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;

    static final class Session {
        final Room room;
        final String phone;
        final long started = SystemClock.elapsedRealtime();
        final android.net.Uri actions=android.net.Uri.parse("wave:stream/"+java.util.UUID.randomUUID());
        final Spectrum fft=new Spectrum();
        final SyncClock.Cue cue=new SyncClock.Cue();
        volatile boolean analyse;
        volatile long responseMs=-1;
        final float[] history = new float[84];
        final ScheduledExecutorService transport = Executors.newSingleThreadScheduledExecutor();
        volatile boolean ended,replaced;
        volatile Relay server;
        volatile String status = "Connecting";
        volatile long signal = started, lastFrame = started;
        long lastConnected = started, nextRetry = started + 9000;
        int retries;
        Session(Room r,String address) { room=r; phone=address; }

        synchronized void measure(short[] pcm,int n) {
            if (analyse && n>=2048) fft.measure(pcm);
            double sum=0;
            for (int i=0;i<n;i++) sum += (double) pcm[i] * pcm[i];
            double rms = Math.sqrt(sum/n)/32768.0;
            if (rms>0.0005) signal = SystemClock.elapsedRealtime();
            System.arraycopy(history,1,history,0,history.length-1);
            history[history.length-1]=(float)Math.min(1, Math.pow(rms,0.56)*1.48);
        }
        synchronized void copy(float[] dest) {
            System.arraycopy(history,0,dest,0,history.length);
        }
        boolean owns(String uri) {
            Relay r = server;
            if (r==null || uri==null) return false;
            String url = r.url();
            return uri.equals(url) || uri.equals("x-rincon-mp3radio"+url.substring(4));
        }
    }
    @Override public IBinder onBind(Intent i) { return null; }
    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            finishStream("Android ended audio sharing. Start streaming again to reconnect.");
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent==null || (STOP.equals(intent.getAction()) && !intent.hasExtra("session"))) {
            finishStream("");
            return START_NOT_STICKY;
        }
        String command=intent.getAction();
        if (PHONE_MUTE.equals(command) || PHONE_UNMUTE.equals(command) ||
                QUIETER.equals(command) || LOUDER.equals(command) || STOP.equals(command)) {
            // A delayed tap must never affect a newer stream or its destination.
            if (session==null) stopSelfResult(startId);
            else if (controls!=null && session==active && !session.ended &&
                    session.actions.equals(intent.getData()) && session.started==intent.getLongExtra("session",-1)) {
                if (STOP.equals(command)) finishStream("");
                else if (QUIETER.equals(command) || LOUDER.equals(command))
                    StreamControls.volumeKey(this,QUIETER.equals(command)?AudioManager.ADJUST_LOWER:AudioManager.ADJUST_RAISE);
                else controls.setPhoneMute(PHONE_MUTE.equals(command));
            }
            return START_NOT_STICKY;
        }
        if (session!=null) return START_NOT_STICKY;
        lastMessage="";
        try {
            String name=intent.getStringExtra("name"), id=intent.getStringExtra("id");
            Room r = new Room(id,name,intent.getStringExtra("ip"),id);
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL,"Phone audio",NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTIFICATION,notification(name,null,false),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            // Leave time for Android to post the initial foreground notice
            // before publishing its interactive replacement.
            nextStatus=SystemClock.uptimeMillis()+450;
            Intent grant=intent.getParcelableExtra("grant");
            String address = House.local(this);
            if (address.isEmpty() || !Sonos.privateIp(r.ip) || grant==null) {
                finishStream("Check your Wi-Fi connection and try again.");
                return START_NOT_STICKY;
            }
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            projection=manager.getMediaProjection(Activity.RESULT_OK,grant);
            projection.registerCallback(callback,main);
            AudioPlaybackCaptureConfiguration mix = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            cpu=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SoYes:playback");
            cpu.acquire();
            WifiManager m=getApplicationContext().getSystemService(WifiManager.class);
            if (m!=null) {
                wifi=m.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"SoYes:stream");
                wifi.acquire();
            }
            final Session s=new Session(r,address);
            active=session=s;
            s.analyse=House.get(this).prefs.getBoolean("spectrum",false);
            controls=new StreamControls(this,s,this::updateNotification);
            controls.start();
            WaveTile.update(this);
            new Thread(()->capture(s,mix),"SoYes audio").start();
        } catch (RuntimeException e) {
            finishStream("Android could not start sharing. Allow audio access and approve a new session.");
        }
        return START_NOT_STICKY;
    }
    private void updateNotification() {
        main.removeCallbacks(statusUpdate);
        if (controls==null || session==null || session.ended) return;
        long now=SystemClock.uptimeMillis();
        if (now<nextStatus) {
            main.postAtTime(statusUpdate,nextStatus);
            return;
        }
        int count=House.get(this).size(session.room.id);
        String name=session.room.name+(count>1?" + "+(count-1):"");
        Integer level=controls.knownLevel();
        boolean muted=StreamControls.phoneMuted(this);
        String summary=name+"|"+level+"|"+muted;
        if (shown.equals(summary)) return;
        nextStatus=now+450;
        try {
            getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(name,level,muted));
            shown=summary;
        } catch (RuntimeException ignored) {
            // Notification restrictions must not interrupt audio playback.
        }
    }

    private PendingIntent streamAction(String action) {
        Intent command=new Intent(this,StreamService.class).setAction(action)
                .setData(session.actions).putExtra("session",session.started);
        return PendingIntent.getService(this,NOTIFICATION,command,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification(String name,Integer level,boolean muted) {
        int f=PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),f);
        String detail=session==null?"Sharing phone audio over Wi-Fi":
                (level==null?"Sonos":("Sonos "+level+"%"))+(muted?"  ·  Phone muted":"  ·  Phone sound on");
        Notification.Builder item=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_wave)
                .setContentTitle("SoYes  ·  "+name).setContentText(detail)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE).setColor(0xff42f5cf);
        if (Build.VERSION.SDK_INT>=31)
            item.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (session==null) return item.build();
        // Leave media transport with the app supplying the audio. The expanded
        // row controls the speakers separately from the phone's own mute.
        RemoteViews row=new RemoteViews(getPackageName(),R.layout.stream_notification);
        row.setTextViewText(R.id.stream_room,name);
        row.setTextViewText(R.id.stream_level,detail);
        row.setOnClickPendingIntent(R.id.stream_quieter,streamAction(QUIETER));
        row.setOnClickPendingIntent(R.id.stream_louder,streamAction(LOUDER));
        row.setContentDescription(R.id.stream_quieter,"Lower Sonos volume in "+name);
        row.setContentDescription(R.id.stream_louder,"Raise Sonos volume in "+name);
        PendingIntent phone=streamAction(muted?PHONE_UNMUTE:PHONE_MUTE);
        return item.setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomBigContentView(row)
                .addAction(new Notification.Action.Builder(null,muted?"Unmute phone":"Mute phone",phone).build())
                .addAction(new Notification.Action.Builder(null,"Stop",streamAction(STOP)).build()).build();
    }
    private void capture(Session s, AudioPlaybackCaptureConfiguration mix) {
        AudioRecord input=null;
        try (Mp3 mp3=new Mp3(); Relay server=new Relay(s.phone,s.room.ip)) {
            s.server=server;
            if (s.ended) return;
            // Consent can be revoked after the activity has handed off the projection.
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
                fail(s,"Streaming needs Android audio permission. Allow it and start a new session.");
                return;
            }
            int min=AudioRecord.getMinBufferSize(44100,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT);
            AudioFormat format=new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setSampleRate(44100).build();
            input=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(mix)
                    .setAudioFormat(format).setBufferSizeInBytes(Math.max(46080,min*3)).build();
            input.startRecording();
            if (input.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Playback mix unavailable");
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            short[] pcm=new short[2304];
            int frames=0;
            if (s.ended) return;
            s.transport.execute(()->startSpeaker(s));
            while (!s.ended) {
                int total=0;
                while (total<pcm.length && !s.ended) {
                    int n=input.read(pcm,total,pcm.length-total,AudioRecord.READ_BLOCKING);
                    if (n<=0) throw new IllegalStateException("Audio read stopped");
                    total+=n;
                }
                if (s.ended) break;
                if (frames++%3==0) s.measure(pcm,total);
                s.cue.mix(pcm,SystemClock.elapsedRealtime());
                byte[] frame=mp3.encode(pcm,total);
                if (frame.length>0) server.push(frame);
                s.lastFrame=SystemClock.elapsedRealtime();
            }
        } catch (Exception e) {
            fail(s,e instanceof IOException ? "Could not open a stream on this Wi-Fi network." :
                    "Audio capture stopped. Check Android audio permissions and try again.");
        } finally {
            if (input!=null) {
                try { input.stop(); } catch (RuntimeException ignored) {}
                input.release();
            }
        }
    }
    private void startSpeaker(Session s) {
        if (s.ended) return;
        try {
            Room target=House.find(Sonos.topology(s.room.ip),s.room.id);
            if (target==null || !target.id.equals(target.coordinator) || !target.ip.equals(s.room.ip)) {
                fail(s,"Rooms changed. Refresh and select the destination again.");
                return;
            }
            if (s.ended) return;
            Sonos.play(s.room.ip,s.server.url());
            if (!s.ended) {
                s.nextRetry=SystemClock.elapsedRealtime()+10000;
                s.transport.scheduleWithFixedDelay(()->watch(s),1,3,TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            fail(s,"Playback could not start. "+House.detail(e));
        }
    }
    private void watch(Session s) {
        if (s.ended) return;
        long now=SystemClock.elapsedRealtime();
        if (now-s.lastFrame>8500) { fail(s,"Phone audio stalled. Start streaming again."); return; }
        boolean connected=s.server.connected();
        if (connected) {
            s.lastConnected=now;
            s.retries=0;
            s.nextRetry=now+6000;
            s.status="Live";
        } else {
            s.status=s.server.bytesSent()>0 || s.retries>0 ? "Retrying" : "Connecting";
            if (now-s.lastConnected>48000) {
                fail(s,"The speaker could not reach your phone. Check Wi-Fi and guest isolation.");
                return;
            }
        }
        try {
            String address=House.local(this);
            if (address.isEmpty()) return;
            if (!s.phone.equals(address)) { fail(s,"Wi-Fi address changed. Start a new stream."); return; }
            long before=SystemClock.elapsedRealtime();
            String uri=Sonos.currentUri(s.room.ip);
            s.responseMs=SystemClock.elapsedRealtime()-before;
            if (!s.owns(uri)) { fail(s,"The speaker switched to another source."); return; }
            if (!connected && now>=s.nextRetry && !s.ended && s.retries<3) {
                String state=Sonos.state(s.room.ip);
                if (state.startsWith("PAUSED")) { fail(s,"Playback was paused on Sonos."); return; }
                s.nextRetry=now+10000;
                s.retries++;
                if (!s.ended && !s.server.connected() && s.owns(Sonos.currentUri(s.room.ip)) && !s.ended)
                    Sonos.resume(s.room.ip);
            }
        } catch (Exception ignored) {
            s.responseMs=-1;
            // Transient SOAP failures do not interrupt a working audio socket.
        }
    }
    private void fail(Session s,String why) {
        main.post(()->{ if (session==s && !s.ended) finishStream(why); });
    }
    private void finishStream(String why) {
        lastMessage=why;
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }
    private void release() {
        Session s=session;
        session=null;
        main.removeCallbacks(statusUpdate);
        nextStatus=0;
        shown="";
        if (s!=null) {
            s.ended=true;
            if (active==s) active=null;
            if (controls!=null){controls.close();controls=null;}
            Sleep.ended(s);
            WaveTile.update(this);
            if (s.server!=null) s.server.close();
            s.transport.execute(()->{
                try {
                    if (!s.replaced && s.server!=null && s.owns(Sonos.currentUri(s.room.ip))) Sonos.stop(s.room.ip);
                } catch (Exception ignored) {}
            });
            s.transport.shutdown();
        }
        if (projection!=null) {
            projection.unregisterCallback(callback);
            try { projection.stop(); } catch (RuntimeException ignored) {}
            projection=null;
        }
        if (wifi!=null && wifi.isHeld()) wifi.release();
        if (cpu!=null && cpu.isHeld()) cpu.release();
        cpu=null;
        wifi=null;
    }
    @Override public void onDestroy() { release(); super.onDestroy(); }
}
