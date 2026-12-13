package uk.smartdev.wave;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.*;
import java.util.concurrent.*;
import uk.smartdev.wave.Sonos.Room;

/** The activity observes this model. Only the main thread changes published state. */
final class House {
    private static House instance;
    static House get(Context context) {
        if (instance == null) instance = new House(context.getApplicationContext());
        return instance;
    }
    final Context context;
    final SharedPreferences prefs;
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService control = Executors.newSingleThreadExecutor();
    final ExecutorService readers = Executors.newFixedThreadPool(6);
    final ExecutorService writer = Executors.newSingleThreadExecutor();
    final Map<String,Integer> levels = new HashMap<>();
    final Map<String,Map<String,Integer>> quiet = new ConcurrentHashMap<>();
    static final String MUTE = "@mute:";
    static final String GROUP = "@group";
    List<Room> rooms = Collections.emptyList();
    String selected, problem = "", busy = "";
    Runnable listener;
    private long writes;
    private int pendingWrites;
    private boolean syncing;
    private final Map<String,Runnable> pending = new HashMap<>();
    private final Map<String,Long> due = new HashMap<>();

    private House(Context c) {
        context = c;
        prefs = context.getSharedPreferences("wave", Context.MODE_PRIVATE);
        selected = prefs.getString("room","");
    }
    static String local(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        if (n == null) return "";
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        LinkProperties link = cm.getLinkProperties(n);
        if (caps == null || link == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                 !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return "";
        for (LinkAddress a : link.getLinkAddresses()) {
            String ip = a.getAddress().getHostAddress();
            if (a.getAddress() instanceof Inet4Address && Sonos.privateIp(ip)) return ip;
        }
        return "";
    }
    void postUpdate() { if (listener != null) listener.run(); }

    Room find(String id) { return find(rooms,id); }
    static Room find(List<Room> rows, String id) {
        for (Room r : rows) if (r.id.equals(id)) return r;
        return null;
    }
    Room leader() { return find(selected); }
    int size(String id) {
        int n=0;
        for (Room r: rooms) if (r.coordinator.equals(id)) n++;
        return n;
    }
    String label(String id) {
        Room r = find(id);
        int n = size(id);
        return r == null ? "No room selected" : r.name + (n>1 ? " + " + (n-1) : "");
    }
    void choose(String id) {
        if (StreamService.active != null || find(id)==null) return;
        selected = id;
        prefs.edit().putString("room",id).apply();
        levels.remove(GROUP);
        Presets.remember(this);
        postUpdate();
        main.postDelayed(this::poll,200);
    }

    private List<Room> search(String seed, boolean manual) throws IOException {
        String phone = local(context);
        if (phone.isEmpty()) throw new IOException("Connect to your home Wi-Fi. If you use a VPN, try pausing it.");
        if (Sonos.privateIp(seed)) {
            try {
                List<Room> rows = Sonos.topology(seed);
                if (!rows.isEmpty()) return rows;
            } catch (IOException ignored) { }
            if (manual) throw new IOException("No Sonos response from " + seed + ". Check the address and UPnP setting.");
        }
        WifiManager wifi = context.getSystemService(WifiManager.class);
        WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("SoYes:discovery");
        try {
            if (lock != null) lock.acquire();
            List<String> ips = Sonos.discover(phone);
            int attempts=0;
            for (String ip : ips) {
                if (++attempts > 4) break;
                try {
                    List<Room> rows = Sonos.topology(ip);
                    if (!rows.isEmpty()) return rows;
                } catch (IOException ignored) { }
            }
        } finally {
            if (lock != null && lock.isHeld()) lock.release();
        }
        throw new IOException("Connect to the same Wi-Fi as your Sonos speakers, then try again or enter a speaker IP.");
    }

    void scan(String manual) {
        if (!busy.isEmpty()) return;
        busy = "Finding speakers";
        problem = "";
        postUpdate();
        String seed = manual!=null ? manual : prefs.getString("seed","");
        fetch(()->search(seed, manual!=null), true);
    }

    void poll() {
        if (syncing || !busy.isEmpty() || listener==null) return;
        if (rooms.isEmpty()) return;
        String ip = leader()==null ? rooms.get(0).ip : leader().ip;
        fetch(()->{
            if (local(context).isEmpty()) throw new IOException("Waiting for Wi-Fi");
            return Sonos.topology(ip);
        }, false);
    }

    void change(Room room) {
        Room leader = leader();
        if (leader==null || room.id.equals(leader.id) || !busy.isEmpty()) return;
        boolean leaving = room.coordinator.equals(leader.id);
        busy = (leaving ? "Removing " : "Adding ") + room.name;
        postUpdate();
        // Enqueue behind an in-flight poll without allowing it to clear the edit state.
        fetch(()->{
            List<Room> before = Sonos.topology(leader.ip);
            Room actual = find(before,room.id);
            Room lead = find(before,leader.id);
            if (actual==null || lead==null || !lead.id.equals(lead.coordinator)
                    || !actual.coordinator.equals(room.coordinator) || !room.ip.equals(actual.ip))
                throw new IOException("The group changed. Refresh the rooms and try again.");
            if (leaving) Sonos.leave(room.ip);
            else {
                for (Room other: before)
                    if (room.id.equals(other.coordinator) && !room.id.equals(other.id))
                        throw new IOException("Remove the other rooms from " + room.name + " first.");
                Sonos.join(room.ip, leader.id);
            }
            for (int tries=0; tries<6; tries++) {
                Thread.sleep(220+tries*80L);
                List<Room> after = Sonos.topology(leader.ip);
                Room r = find(after,room.id);
                if (r!=null && (leaving ? r.coordinator.equals(r.id) : r.coordinator.equals(leader.id)))
                    return after;
            }
            throw new IOException("Sonos hasn't confirmed the group change yet. Refresh to check.");
        }, true);
    }

    void applyRooms(List<String> ids) {
        if (!busy.isEmpty() || ids.isEmpty()) return;
        Room anchor=find(ids.get(0));
        if (anchor==null) {
            Toast.makeText(context,"The saved main room is offline.",Toast.LENGTH_SHORT).show(); return;
        }
        if (StreamService.active!=null && !selected.equals(anchor.id)) {
            Toast.makeText(context,"Stop streaming to switch the main room.",Toast.LENGTH_LONG).show(); return;
        }
        busy="Applying preset";
        postUpdate();
        fetch(()->Presets.restore(anchor.ip,ids),true,anchor.id);
    }
    // Keep scene/quiet edits on the topology executor. Do not race an
    // in-flight fader change or a previous room operation.
    boolean listen(String message,String lead,Callable<List<Room>> operation){
        if(!busy.isEmpty()||pendingWrites!=0||!pending.isEmpty()){
            Toast.makeText(context,"Wait for the previous change to finish.",Toast.LENGTH_SHORT).show();
            return false;
        }
        busy=message;
        postUpdate();
        fetch(operation,true,lead);
        return true;
    }
    void toggleMute(String id) {
        Room r=find(id);
        if(r==null || !problem.isEmpty())return;
        final String key=MUTE+id;
        Integer before=levels.get(key);
        if(before!=null) levels.put(key,before==0?1:0);
        pendingWrites++;writes++;
        postUpdate();
        writer.execute(()->{
            try {
                boolean next=before!=null?before==0:!Sonos.muted(r.ip);
                Sonos.muted(r.ip,next);
                main.post(()->{levels.put(key,next?1:0);postUpdate();});
            }catch(Exception e){
                main.post(()->{
                    if(before!=null)levels.put(key,before);
                    Toast.makeText(context,"Could not change mute for "+r.name,Toast.LENGTH_SHORT).show();
                    postUpdate();
                });
            }finally{ main.post(()->{pendingWrites--;main.postDelayed(this::poll,150);}); }
        });
    }

    private int queued;
    private void fetch(Callable<List<Room>> operation, boolean requested) {
        fetch(operation,requested,null);
    }
    private void fetch(Callable<List<Room>> operation, boolean requested,String preset) {
        final boolean grouping=requested && !busy.equals("Finding speakers");
        queued++;
        syncing = true;
        final long rev = writes;
        final String wanted = preset==null?selected:preset;
        boolean reliable = pendingWrites==0 && pending.isEmpty();
        control.execute(()->{
            try {
                List<Room> rows = operation.call();
                if (rows.isEmpty()) throw new IOException("No visible Sonos rooms were found.");
                Room r = find(rows,wanted);
                String anchor = r==null ? rows.get(0).coordinator : r.coordinator;
                Room lead = find(rows,anchor);
                if (lead==null) throw new IOException("Waiting for the main speaker. Refresh to try again.");
                Map<String,Integer> result = readVolumes(rows,lead);
                main.post(()->{
                    if (--queued==0) syncing = false;
                    if (requested) busy = "";
                    rooms = rows;
                    problem = "";
                    StreamService.Session s = StreamService.active;
                    if (s!=null) selected=s.room.id;
                    else if (preset!=null || selected.equals(wanted) || find(selected)==null) selected=anchor;
                    Room current = leader();
                    if (current!=null && s==null) selected = current.coordinator;
                    if (current!=null) prefs.edit().putString("seed",current.ip).putString("room",selected).apply();
                    if (!selected.equals(anchor)) result.remove(GROUP);
                    if (rev==writes && reliable) {
                        levels.clear();
                        levels.putAll(result);
                    }
                    if (grouping) Presets.remember(this);
                    postUpdate();
                    if (!selected.equals(anchor) && s==null) main.postDelayed(this::poll,300);
                });
            } catch (Exception e) {
                main.post(()->{
                    if (--queued==0) syncing=false;
                    if (requested) busy="";
                    if (rooms.isEmpty()) problem = detail(e);
                    else if (requested) {
                        Toast.makeText(context,detail(e),Toast.LENGTH_LONG).show();
                        main.postDelayed(this::poll,400);
                    } else problem = "Lost contact with Sonos. Check Wi-Fi and refresh.";
                    postUpdate();
                });
            }
        });
    }
    static String detail(Exception e) {
        String m = e.getMessage();
        if(e instanceof java.net.SocketTimeoutException)
            return "The speaker took too long to reply. Check that it’s on the same Wi-Fi and search again.";
        if(e instanceof java.net.SocketException || (m!=null &&
                (m.contains("ENETUNREACH") || m.contains("EHOSTUNREACH") || m.contains("ENETDOWN") ||
                 m.contains("ECONNREFUSED") || m.contains("ENODEV"))))
            return "Join the same Wi-Fi as your Sonos speakers, then search again. Guest Wi-Fi may block access.";
        if (m==null || m.length()>180 || !(e instanceof IOException)) return "Could not connect to Sonos. Check your Wi-Fi and retry.";
        return m;
    }
    private Map<String,Integer> readVolumes(List<Room> rows,Room lead) {
        Map<String,Future<Integer>> reads = new HashMap<>();
        int n=0;
        for (Room r : rows) {
            if (r.coordinator.equals(lead.id)) n++;
            reads.put(r.id,readers.submit(()->Sonos.volume(r.ip)));
        }
        if (n>1) reads.put(GROUP,readers.submit(()->Sonos.groupVolume(lead.ip)));
        for(Room r:rows)reads.put(MUTE+r.id,readers.submit(()->Sonos.muted(r.ip)?1:0));
        long deadline = SystemClock.elapsedRealtime()+2500;
        Map<String,Integer> result = new HashMap<>();
        for (Map.Entry<String,Future<Integer>> f: reads.entrySet()) {
            try {
                result.put(f.getKey(),f.getValue().get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS));
            } catch (Exception ignored) { f.getValue().cancel(true); }
        }
        return result;
    }

    // Keep a slow speaker from building up a long queue of obsolete slider positions.
    private final ConcurrentHashMap<String,Long> latest = new ConcurrentHashMap<>();
    void setVolume(String key,int value,boolean done) {
        boolean group = key.equals(GROUP);
        Room r = group ? leader() : find(key);
        if (r==null) return;
        levels.put(key,value);
        long id = ++writes;
        Runnable job = ()->{
            pending.remove(key);
            due.remove(key);
            latest.put(key,id);
            pendingWrites++;
            writer.execute(()->{
                try {
                    if (latest.get(key)!=id) return;
                    if (group) Sonos.groupVolume(r.ip,value); else Sonos.volume(r.ip,value);
                } catch (Exception e) {
                    main.post(()->Toast.makeText(context,"Could not set volume. Check the connection.",Toast.LENGTH_SHORT).show());
                } finally {
                    main.post(()->{
                        --pendingWrites;
                        if (pendingWrites==0 && pending.isEmpty()) main.postDelayed(this::poll,220);
                    });
                }
            });
        };
        Runnable existing = pending.get(key);
        if (existing != null) main.removeCallbacks(existing);
        pending.put(key,job);
        if (done) job.run();
        else {
            // Send the latest value at most once per interval while dragging.
            long deadline=due.computeIfAbsent(key,k->SystemClock.uptimeMillis()+140);
            main.postAtTime(job,deadline);
        }
    }
}
