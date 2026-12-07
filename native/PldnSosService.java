// PLDN-FAYL: PldnSosService.java | versiya: sos-1.0 | satr: 108 | 5-dek-2026
package __PKG__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * SOS davom etayotganda yoki yuborilmagan xabarlar qolganda ishlaydi (bildirishnomada «To'xtatish» tugmasi bor).
 * Hammasi yuborilib, SOS tugagach o'zi to'xtaydi.
 */
public class PldnSosService extends Service {
    public static final String ACT_STOP = "pldn.sos.STOP";
    static final String CH = "pldn_sos_ch";
    static final int NID = 4301;
    public static volatile boolean running = false;
    final Handler main = new Handler(Looper.getMainLooper());
    final Runnable tick = new Runnable() {
        public void run() {
            if (!running) { return; }
            if (PldnSos.idle()) { finish(); return; }
            try { ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(NID, buildNotif()); } catch (Throwable e) { }
            main.postDelayed(this, 2500);
        }
    };

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, PldnSosService.class);
            if (Build.VERSION.SDK_INT >= 26) { c.startForegroundService(i); } else { c.startService(i); }
        } catch (Throwable e) { }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent it, int flags, int startId) {
        if (it != null && ACT_STOP.equals(it.getAction())) {
            PldnSos.init(this);
            PldnSos.end();
            PldnSos.stopRecording();
            PldnSos.note(PldnSos.T("SOS to'xtatildi.", "SOS остановлен."));
            finish();
            return START_NOT_STICKY;
        }
        PldnSos.init(this);
        Notification n = buildNotif();
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 29) {
            int mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, loc = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, ds = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            int[] tryTypes = {mic | loc | ds, mic | ds, loc | ds, ds};
            for (int t : tryTypes) {
                try { startForeground(NID, n, t); ok = true; break; } catch (Throwable e) { }
            }
        }
        if (!ok) { try { startForeground(NID, n); ok = true; } catch (Throwable e) { } }
        if (!ok) { stopSelf(); return START_NOT_STICKY; }
        running = true;
        main.removeCallbacks(tick);
        main.postDelayed(tick, 2500);
        return START_STICKY;
    }

    void finish() {
        running = false;
        main.removeCallbacks(tick);
        try { stopForeground(true); } catch (Throwable e) { }
        stopSelf();
    }

    Notification buildNotif() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            try { nm.createNotificationChannel(new NotificationChannel(CH, "PLDN SOS", NotificationManager.IMPORTANCE_LOW)); } catch (Throwable e) { }
        }
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent st = new Intent(this, PldnSosService.class);
        st.setAction(ACT_STOP);
        PendingIntent pStop = PendingIntent.getService(this, 41, st, fl);
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent pOpen = open == null ? null : PendingIntent.getActivity(this, 42, open, fl);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("PLDN SOS")
            .setContentText(PldnSos.statusLine())
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, PldnSos.T("To'xtatish", "Остановить"), pStop);
        if (pOpen != null) { b.setContentIntent(pOpen); }
        if (Build.VERSION.SDK_INT < 26) { b.setPriority(Notification.PRIORITY_LOW); }
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(tick);
        super.onDestroy();
    }
}
