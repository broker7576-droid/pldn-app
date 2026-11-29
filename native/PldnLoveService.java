// PLDN-FAYL: PldnLoveService.java | versiya: love-svc-1.0 | satr: 421 | 28-noy-2026
package __PKG__;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Sevgi rejimi: ilova yopiq bo'lsa ham joylashuvni o'z serverimizga yuboradi.
 * Har 15 soniyada: eng yaxshi nuqta + yig'ilgan yo'l nuqtalari + aloqa turi/signal darajasi.
 * Internet yo'q paytda nuqtalar xotirada yig'iladi va aloqa qaytgach yuboriladi.
 */
public class PldnLoveService extends Service {
    public static final String ACT_START = "pldn.love.START";
    public static final String ACT_STOP = "pldn.love.STOP";
    public static volatile boolean running = false;
    static final String PREFS = "pldn_love";
    static final String CH = "pldn_love_ch";
    static final int NID = 7311;
    static final long BEAT_MS = 15000L;
    static final float PATH_ACC = 30f;   // yo'lga faqat shu aniqlikdan yaxshi nuqtalar
    static final float PATH_DIST = 8f;   // yoki shuncha siljish
    static final long PATH_GAP = 60000L; // yoki shuncha vaqt

    private HandlerThread ht;
    private Handler h;
    private LocationManager lm;
    private PowerManager.WakeLock wl;
    private String base = "", key = "";
    private long until = 0;
    private boolean stopping = false;
    private boolean userStop = false;

    private Location best = null;          // joriy oynadagi eng yaxshi nuqta
    private Location lastFix = null;       // eng so'nggi nuqta
    private Location lastPath = null;      // yo'lga yozilgan so'nggi nuqta
    private final List<JSONObject> queue = new ArrayList<JSONObject>();
    private volatile boolean sending = false;

    private final LocationListener ll = new LocationListener() {
        @Override public void onLocationChanged(Location l) { onFix(l); }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent it, int flags, int startId) {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String act = it == null ? null : it.getAction();
        if (ACT_STOP.equals(act)) {
            userStop = true;
            finish("stop");
            return START_NOT_STICKY;
        }
        if (it != null && ACT_START.equals(act)) {
            base = it.getStringExtra("base") == null ? "" : it.getStringExtra("base");
            key = it.getStringExtra("key") == null ? "" : it.getStringExtra("key");
            until = it.getLongExtra("until", 0L);
            sp.edit().putString("base", base).putString("key", key).putLong("until", until).putBoolean("on", true).apply();
        } else {
            // tizim xizmatni qayta yoqdi: saqlangan sozlamalardan davom etamiz
            if (!sp.getBoolean("on", false)) { stopSelf(); return START_NOT_STICKY; }
            base = sp.getString("base", "");
            key = sp.getString("key", "");
            until = sp.getLong("until", 0L);
        }
        if (base.length() == 0 || key.length() == 0 || (until > 0 && System.currentTimeMillis() >= until)) {
            sp.edit().putBoolean("on", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running && h != null) { updateNotif(); return START_STICKY; }
        startForegroundNow();
        running = true;
        stopping = false;
        ht = new HandlerThread("pldn-love");
        ht.start();
        h = new Handler(ht.getLooper());
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pldn:love");
            wl.setReferenceCounted(false);
            wl.acquire(until > 0 ? Math.max(60000L, until - System.currentTimeMillis() + 60000L) : 12L * 3600000L);
        } catch (Throwable e) { }
        startUpdates();
        h.postDelayed(beat, 2000L);
        return START_STICKY;
    }

    // ---------- bildirishnoma ----------
    private void startForegroundNow() {
        Notification n = buildNotif();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NID, n);
            }
        } catch (Throwable e) {
            try { startForeground(NID, n); } catch (Throwable e2) { }
        }
    }
    private void updateNotif() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NID, buildNotif());
        } catch (Throwable e) { }
    }
    private Notification buildNotif() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CH, "Sevgi rejimi", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = open == null ? null : PendingIntent.getActivity(this, 0, open, fl);
        Intent st = new Intent(this, PldnLoveService.class);
        st.setAction(ACT_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, st, fl);
        String text;
        if (until > 0) {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm");
            text = "Joylashuv " + f.format(new java.util.Date(until)) + " gacha ulashilmoqda";
        } else {
            text = "Joylashuv ulashilmoqda";
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_mylocation)
         .setContentTitle("PLDN \u2764 Sevgi rejimi")
         .setContentText(text)
         .setOngoing(true)
         .setOnlyAlertOnce(true);
        if (pi != null) b.setContentIntent(pi);
        b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "To'xtatish", ps).build());
        return b.build();
    }

    // ---------- GPS ----------
    private boolean hasLoc() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private void startUpdates() {
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (!hasLoc()) return;
            try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000L, 0f, ll, ht.getLooper()); } catch (Throwable e) { }
            try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 8000L, 0f, ll, ht.getLooper()); } catch (Throwable e) { }
            Location a = null;
            try { a = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER); } catch (Throwable e) { }
            if (a != null && System.currentTimeMillis() - a.getTime() < 60000L) onFix(a);
        } catch (Throwable e) { }
    }
    private void onFix(Location l) {
        if (l == null) return;
        long now = System.currentTimeMillis();
        long t = l.getTime() > 1000000000000L ? l.getTime() : now;
        if (t > now + 120000L) t = now;
        // yomon aniqlikdagi tarmoq nuqtasi yaxshi GPS nuqtasini bosib ketmasin
        if (lastFix != null && l.getAccuracy() > lastFix.getAccuracy() + 15f && now - lastFix.getTime() < 8000L && "network".equals(l.getProvider())) {
            return;
        }
        lastFix = l;
        if (best == null || l.getAccuracy() <= best.getAccuracy()) best = l;
        if (l.getAccuracy() <= PATH_ACC) {
            boolean add = lastPath == null
                || l.distanceTo(lastPath) >= PATH_DIST
                || t - lastPath.getTime() >= PATH_GAP;
            if (add && lastPath != null) {
                float d = l.distanceTo(lastPath);
                float dt = Math.max(1f, (t - lastPath.getTime()) / 1000f);
                if (d > 200f && d / dt > 90f) add = false; // GPS sakrashi
            }
            if (add) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("lat", l.getLatitude()); o.put("lng", l.getLongitude());
                    o.put("acc", Math.round(l.getAccuracy())); o.put("ts", t);
                    synchronized (queue) {
                        queue.add(o);
                        while (queue.size() > 3000) queue.remove(0);
                    }
                    lastPath = l;
                } catch (Throwable e) { }
            }
        }
    }

    // ---------- har 15 soniyada yuborish ----------
    private final Runnable beat = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            try {
                if (until > 0 && System.currentTimeMillis() >= until) { finish("expired"); return; }
                sendBeat("beat");
            } catch (Throwable e) { }
            if (h != null && !stopping) h.postDelayed(this, BEAT_MS);
        }
    };

    private String gpsState() {
        try {
            if (!hasLoc()) return "denied";
            if (lm == null) lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            boolean g = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
            boolean n = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            if (!g && !n) return "off";
            if (lastFix == null || System.currentTimeMillis() - lastFix.getTime() > 90000L) return "nosignal";
            return "ok";
        } catch (Throwable e) { return ""; }
    }

    /** Aloqa holati: {type: wifi|mobile|none, level: 0..4 yoki -1, gen: "4G" ...} */
    public static JSONObject netInfo(Context c) {
        JSONObject o = new JSONObject();
        String type = "none"; int level = -1; String gen = "";
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities nc = null;
            if (Build.VERSION.SDK_INT >= 23) {
                Network n = cm.getActiveNetwork();
                if (n != null) nc = cm.getNetworkCapabilities(n);
            }
            if (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) type = "wifi";
                else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) type = "mobile";
                else type = "mobile";
            } else if (Build.VERSION.SDK_INT < 23) {
                android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                if (ni != null && ni.isConnected()) type = ni.getType() == ConnectivityManager.TYPE_WIFI ? "wifi" : "mobile";
            }
            if ("wifi".equals(type)) {
                try {
                    WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    WifiInfo wi = wm.getConnectionInfo();
                    if (wi != null) level = WifiManager.calculateSignalLevel(wi.getRssi(), 5);
                } catch (Throwable e) { }
            } else if ("mobile".equals(type)) {
                try {
                    TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
                    if (Build.VERSION.SDK_INT >= 28) {
                        SignalStrength ss = tm.getSignalStrength();
                        if (ss != null) level = ss.getLevel();
                    }
                    if (ContextCompat.checkSelfPermission(c, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < 30) {
                        int nt = tm.getNetworkType();
                        switch (nt) {
                            case TelephonyManager.NETWORK_TYPE_LTE: gen = "4G"; break;
                            case 20: gen = "5G"; break; // NETWORK_TYPE_NR
                            case TelephonyManager.NETWORK_TYPE_UMTS:
                            case TelephonyManager.NETWORK_TYPE_HSDPA:
                            case TelephonyManager.NETWORK_TYPE_HSUPA:
                            case TelephonyManager.NETWORK_TYPE_HSPA:
                            case TelephonyManager.NETWORK_TYPE_HSPAP: gen = "3G"; break;
                            case TelephonyManager.NETWORK_TYPE_EDGE:
                            case TelephonyManager.NETWORK_TYPE_GPRS: gen = "2G"; break;
                            default: break;
                        }
                    }
                } catch (Throwable e) { }
            }
        } catch (Throwable e) { }
        try { o.put("type", type); o.put("level", level); o.put("gen", gen); } catch (Throwable e) { }
        return o;
    }

    private void sendBeat(final String ev) {
        if (sending) return;
        final JSONObject body = new JSONObject();
        final List<JSONObject> batch = new ArrayList<JSONObject>();
        try {
            Location l = best != null ? best : lastFix;
            if (l != null) {
                body.put("lat", l.getLatitude()); body.put("lng", l.getLongitude());
                body.put("acc", Math.round(l.getAccuracy()));
                long t = l.getTime() > 1000000000000L ? l.getTime() : System.currentTimeMillis();
                body.put("ts", t);
            }
            body.put("net", netInfo(this));
            body.put("gps", gpsState());
            body.put("ev", ev);
            synchronized (queue) {
                int n = Math.min(queue.size(), 500);
                for (int i = 0; i < n; i++) batch.add(queue.get(i));
            }
            JSONArray arr = new JSONArray();
            for (JSONObject o : batch) arr.put(o);
            body.put("pts", arr);
        } catch (Throwable e) { return; }
        best = null;
        sending = true;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = post(body);
                if (ok) {
                    synchronized (queue) { for (int i = 0; i < batch.size() && !queue.isEmpty(); i++) queue.remove(0); }
                }
                sending = false;
            }
        }).start();
    }

    private boolean post(JSONObject body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/ingest").openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("X-Love-Key", key);
            byte[] data = body.toString().getBytes("UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(data);
            os.close();
            int code = c.getResponseCode();
            if (code == 409 || code == 401) {
                // server ulashish tugaganini aytdi (muddat/bekor): xizmatni to'xtatamiz
                if (h != null) h.post(new Runnable() { @Override public void run() { finish("server"); } });
            }
            return code >= 200 && code < 300;
        } catch (Throwable e) {
            return false;
        } finally {
            try { if (c != null) c.disconnect(); } catch (Throwable e) { }
        }
    }

    // ---------- to'xtatish ----------
    private void finish(final String why) {
        if (stopping) return;
        stopping = true;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("on", false).apply();
        final boolean tell = "stop".equals(why);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (tell) {
                        // "To'xtatish" tugmasi: serverga xabar beramiz
                        JSONObject o = new JSONObject();
                        o.put("net", netInfo(PldnLoveService.this)); o.put("gps", gpsState()); o.put("ev", "stop");
                        post(o);
                    }
                } catch (Throwable e) { }
                try { cleanup(); } catch (Throwable e) { }
                try { stopForeground(true); } catch (Throwable e) { }
                try { stopSelf(); } catch (Throwable e) { }
            }
        }).start();
    }
    private void cleanup() {
        running = false;
        try { if (lm != null) lm.removeUpdates(ll); } catch (Throwable e) { }
        try { if (h != null) h.removeCallbacksAndMessages(null); } catch (Throwable e) { }
        try { if (ht != null) ht.quitSafely(); } catch (Throwable e) { }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable e) { }
    }

    @Override
    public void onDestroy() {
        boolean wasRunning = running && !stopping;
        if (wasRunning) {
            // tizim xizmatni o'ldirdi: serverga bildirishga harakat qilamiz
            try {
                final JSONObject o = new JSONObject();
                o.put("net", netInfo(this)); o.put("gps", gpsState()); o.put("ev", "killed");
                Thread t = new Thread(new Runnable() { @Override public void run() { post(o); } });
                t.start();
                t.join(2500L);
            } catch (Throwable e) { }
        }
        cleanup();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // ilova "so'nggi ilovalar"dan o'chirilsa ham xizmat davom etadi
        super.onTaskRemoved(rootIntent);
    }
}
