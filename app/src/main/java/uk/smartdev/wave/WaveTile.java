package uk.smartdev.wave;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** An authenticated system tile can request capture. The user still approves every projection. */
public final class WaveTile extends TileService {
    static final String REQUEST="uk.smartdev.wave.START_FROM_TILE";
    private static long requestUntil;
    static boolean consume(Intent i) {
        if (i==null || !REQUEST.equals(i.getAction()) || requestUntil<=SystemClock.elapsedRealtime()) return false;
        requestUntil=0;
        return true;
    }
    static void update(Context c) {
        try { requestListeningState(c,new ComponentName(c,WaveTile.class)); }
        catch (RuntimeException ignored) { }
    }
    @Override public void onStartListening() {
        super.onStartListening();
        Tile t=getQsTile();
        if (t==null) return;
        StreamService.Session s=StreamService.active;
        t.setLabel(getApplicationInfo().loadLabel(getPackageManager()));
        t.setState(s==null?Tile.STATE_INACTIVE:Tile.STATE_ACTIVE);
        t.setSubtitle(s==null?"Stream phone audio":s.room.name);
        t.setContentDescription(s==null?"Start phone audio":"Stop phone audio");
        t.updateTile();
    }
    @Override public void onClick() {
        super.onClick();
        if (StreamService.active!=null) {
            stopService(new Intent(this,StreamService.class));
            return;
        }
        if (isLocked()) unlockAndRun(this::open); else open();
    }
    private void open() {
        requestUntil=SystemClock.elapsedRealtime()+15000;
        Intent intent=new Intent(this,MainActivity.class).setAction(REQUEST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if(Build.VERSION.SDK_INT>=34) {
            PendingIntent start=PendingIntent.getActivity(this,51,intent,
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(start);
        } else openLegacy(intent);
    }
    // The PendingIntent overload only exists on Android 14 and above.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @SuppressWarnings("deprecation")
    private void openLegacy(Intent intent) {
        if (Build.VERSION.SDK_INT < 34) startActivityAndCollapse(intent);
    }
}
