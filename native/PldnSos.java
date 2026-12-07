// PLDN-FAYL: PldnSos.java | versiya: sos-1.0 | satr: 675 | 5-dek-2026
package __PKG__;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.MediaRecorder;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.telephony.SmsManager;
import android.util.Base64;
import androidx.core.content.ContextCompat;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * SOS mexanizmi (ilova yopiq bo'lsa ham ishlaydi, PldnSosService bilan tirik turadi).
 * - Navbat diskda saqlanadi; yuborilmaguncha qayta uriniladi (tarmoq: oddiy, mobil, Wi-Fi navbati bilan).
 * - Server (/sos) har bir ishni bir marta yozadi, shuning uchun qayta yuborish ikkilanish yaratmaydi.
 * - Joylashuv, SMS, ovoz yozish, o'qildi holati, ovozli kod shu yerda.
 * Ovoz yozuvlari faqat SOS vaqtida va SOS kontaktlariga yuboriladi.
 */
public class PldnSos {
    public interface Listener { void onNote(String text); }

    static final String PREF = "pldn_sos";
    static volatile Listener listener = null;
    static Context app;
    static HandlerThread ht;
    static Handler h;
    static final Object QL = new Object();
    static final ArrayList<JSONObject> queue = new ArrayList<JSONObject>();

    public static volatile String curEv = "";
    static volatile long lastSendAt = 0;
    static volatile String lastNote = "";
    static volatile boolean recording = false;
    static volatile boolean recStop = false;
    static int jobSeq = 0;
    static int sentCount = 0;
    static int smsReq = 0;

    // joylashuv
    static LocationManager lm;
    static LocationListener ll;
    static Location bestLoc = null;
    static long lastLocJobAt = 0;
    static Location lastLocJob = null;
    static boolean freshSent = false;
    static boolean provSent = false;
    static boolean smsStarted = false;
    static int smsOk = 0, smsFail = 0, smsTotal = 0;

    // holat kuzatuvi
    static final HashSet<String> readAnnounced = new HashSet<String>();
    static String pollEv = "";
    static long pollUntil = 0;
    static boolean pollOn = false;
    static long lastNetNoteAt = 0;
    static boolean noKeyNoted = false;
    static boolean noContactNoted = false;

    // ---------------------------------------------------------------- umumiy
    static long now() { return System.currentTimeMillis(); }
    static SharedPreferences sp(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    static boolean ru() {
        try { return "ru".equals(app.getSharedPreferences("pldn_wake", Context.MODE_PRIVATE).getString("lang", "uz")); } catch (Throwable e) { return false; }
    }
    static String T(String uz, String r) { return ru() ? r : uz; }

    public static synchronized void init(Context c) {
        if (app == null) { app = c.getApplicationContext(); }
        if (ht != null) { return; }
        ht = new HandlerThread("pldn-sos");
        ht.start();
        h = new Handler(ht.getLooper());
        loadQueue();
        registerNet();
        h.postDelayed(new Runnable() { public void run() { adoptOrphans(); if (hasWork()) { PldnSosService.start(app); kick(); } } }, 1500);
    }

    // ---------------------------------------------------------------- sozlamalar
    public static void configure(Context c, String key, String base, JSONArray phones, String name, int nUsers) {
        init(c);
        sp(c).edit().putString("key", key == null ? "" : key).putString("base", base == null ? "" : base)
            .putString("phones", phones == null ? "[]" : phones.toString()).putString("name", name == null ? "" : name)
            .putInt("users", Math.max(0, nUsers)).apply();
        noKeyNoted = false;
        noContactNoted = false;
    }
    public static boolean configured(Context c) {
        SharedPreferences s = sp(c);
        return s.getString("key", "").length() > 0 && s.getString("base", "").length() > 0;
    }
    public static int phoneCount(Context c) { return phones(c).size(); }
    public static int userCount(Context c) { return sp(c).getInt("users", 0); }
    static ArrayList<String> phones(Context c) {
        ArrayList<String> out = new ArrayList<String>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("phones", "[]"));
            for (int i = 0; i < a.length(); i++) {
                String n = a.optString(i, "").replaceAll("[^0-9+]", "");
                if (n.length() >= 3 && !out.contains(n)) { out.add(n); }
            }
        } catch (Throwable e) { }
        return out;
    }
    static String ownerName() {
        String n = sp(app).getString("name", "");
        return n.length() > 0 ? n : "PLDN";
    }

    // ---------------------------------------------------------------- ovozli kod
    static String hashCode(String salt, String code) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((salt + ":" + code).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) { sb.append(String.format("%02x", b & 0xff)); }
            return sb.toString();
        } catch (Throwable e) { return ""; }
    }
    public static boolean setCode(Context c, String code) {
        if (code == null || !code.matches("[0-9]{4,12}")) { return false; }
        String salt = Long.toHexString(new Random().nextLong()) + Long.toHexString(System.nanoTime());
        sp(c).edit().putString("vc_salt", salt).putString("vc_hash", hashCode(salt, code)).apply();
        return true;
    }
    public static void clearCode(Context c) { sp(c).edit().remove("vc_salt").remove("vc_hash").apply(); }
    public static boolean hasCode(Context c) { return sp(c).getString("vc_hash", "").length() > 0; }
    public static boolean checkCode(Context c, String code) {
        SharedPreferences s = sp(c);
        String hh = s.getString("vc_hash", "");
        if (hh.length() == 0 || code == null || code.length() == 0) { return false; }
        String x = hashCode(s.getString("vc_salt", ""), code);
        return MessageDigest.isEqual(hh.getBytes(), x.getBytes());
    }

    // ---------------------------------------------------------------- bildirish
    static void note(String t) {
        lastNote = t;
        Listener l = listener;
        if (l != null) { try { l.onNote(t); } catch (Throwable e) { } }
    }
    public static String statusLine() {
        int q;
        synchronized (QL) { q = queue.size(); }
        StringBuilder sb = new StringBuilder();
        sb.append(curEv.length() > 0 ? T("🆘 SOS faol", "🆘 SOS активен") : T("🆘 SOS yuborilmoqda", "🆘 SOS отправляется"));
        sb.append(" · ").append(T("yuborildi: ", "отправлено: ")).append(sentCount);
        if (q > 0) { sb.append(" · ").append(T("navbatda: ", "в очереди: ")).append(q); }
        return sb.toString();
    }
    public static boolean hasWork() {
        synchronized (QL) { if (!queue.isEmpty()) { return true; } }
        return curEv.length() > 0 || recording || pollOn;
    }
    public static boolean idle() { return !hasWork(); }

    // ---------------------------------------------------------------- navbat (diskda)
    static File qFile() { return new File(app.getFilesDir(), "sos-queue.json"); }
    static File recDir() { File d = new File(app.getFilesDir(), "sosrec"); d.mkdirs(); return d; }
    static void saveQueue() {
        try {
            JSONArray a = new JSONArray();
            synchronized (QL) { for (JSONObject o : queue) { a.put(o); } }
            File t = new File(app.getFilesDir(), "sos-queue.tmp");
            FileOutputStream os = new FileOutputStream(t);
            os.write(a.toString().getBytes("UTF-8"));
            os.close();
            t.renameTo(qFile());
        } catch (Throwable e) { }
    }
    static void loadQueue() {
        try {
            File f = qFile();
            if (!f.exists()) { return; }
            FileInputStream is = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = is.read(b)) > 0) { bo.write(b, 0, n); }
            is.close();
            JSONArray a = new JSONArray(bo.toString("UTF-8"));
            synchronized (QL) { queue.clear(); for (int i = 0; i < a.length(); i++) { queue.add(a.getJSONObject(i)); } }
        } catch (Throwable e) { }
    }
    static String newId() { return "j" + Long.toString(now(), 36) + "_" + (jobSeq++); }
    static void enqueue(JSONObject o) {
        try { if (!o.has("id")) { o.put("id", newId()); } o.put("tries", 0); } catch (Throwable e) { }
        synchronized (QL) { queue.add(o); }
        saveQueue();
        kick();
    }
    /** Yozuv tugallanmay (jarayon o'chib) qolgan fayllarni "uzilib qolgan" deb yuboradi. */
    static void adoptOrphans() {
        try {
            File[] fs = recDir().listFiles();
            if (fs == null) { return; }
            HashSet<String> used = new HashSet<String>();
            synchronized (QL) { for (JSONObject o : queue) { used.add(o.optString("file", "")); } }
            String ev = sp(app).getString("lastEv", "");
            for (File f : fs) {
                if (used.contains(f.getAbsolutePath()) || now() - f.lastModified() < 20000) { continue; }
                if (ev.length() == 0 || f.length() < 1500) { f.delete(); continue; }
                JSONObject j = new JSONObject();
                j.put("kind", "voice"); j.put("ev", ev); j.put("file", f.getAbsolutePath());
                j.put("sec", Math.max(1, (int) (f.length() / 3000))); j.put("partial", true);
                enqueue(j);
            }
        } catch (Throwable e) { }
    }

    // ---------------------------------------------------------------- tarmoq
    static ConnectivityManager cm() { return (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE); }
    static void registerNet() {
        try {
            cm().registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { kick(); }
            });
        } catch (Throwable e) { }
    }
    static class Lease {
        Network net;
        ConnectivityManager.NetworkCallback cb;
        void release() { try { if (cb != null) { cm().unregisterNetworkCallback(cb); } } catch (Throwable e) { } cb = null; }
    }
    /** tries: 0 oddiy tarmoq, 1 mobil internet, 2 Wi-Fi (navbat bilan aylanadi). */
    static Lease pick(int tries) {
        Lease l = new Lease();
        try {
            int m = tries % 3;
            if (m == 1) {
                final CountDownLatch cl = new CountDownLatch(1);
                final Network[] got = new Network[1];
                NetworkRequest rq = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
                l.cb = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network n) { got[0] = n; cl.countDown(); }
                };
                cm().requestNetwork(rq, l.cb);
                cl.await(4000, TimeUnit.MILLISECONDS);
                l.net = got[0];
            } else if (m == 2) {
                for (Network n : cm().getAllNetworks()) {
                    NetworkCapabilities c = cm().getNetworkCapabilities(n);
                    if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) { l.net = n; break; }
                }
            }
        } catch (Throwable e) { }
        return l;
    }
    static String lastBody = "";
    /** Javob kodi, yoki -1 (tarmoq xatosi). Javob matni lastBody ga yoziladi. */
    static int http(String method, String url, String body, String key, Network net) {
        HttpURLConnection c = null;
        lastBody = "";
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) (net != null ? net.openConnection(u) : u.openConnection());
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setRequestMethod(method);
            c.setRequestProperty("X-Sos-Key", key);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] d = body.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(d.length);
                OutputStream os = c.getOutputStream();
                os.write(d);
                os.close();
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = is.read(b)) > 0 && bo.size() < 200000) { bo.write(b, 0, n); }
                is.close();
                lastBody = bo.toString("UTF-8");
            }
            return code;
        } catch (Throwable e) { return -1; }
        finally { try { if (c != null) { c.disconnect(); } } catch (Throwable e) { } }
    }

    /** Hozirgi ulanish va eng kuchli Wi-Fi haqida ovozli maslahat. */
    static String netAdvice() {
        try {
            JSONObject ni = PldnLoveService.netInfo(app);
            String type = ni.optString("type", "none");
            int lvl = ni.optInt("level", -1);
            WifiManager wm = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            try { if (Build.VERSION.SDK_INT < 29 && wm != null && !wm.isWifiEnabled()) { wm.setWifiEnabled(true); } } catch (Throwable e) { }
            String bestName = "";
            int bestLvl = -1;
            try {
                wm.startScan();
                List<ScanResult> l = wm.getScanResults();
                if (l != null) {
                    for (ScanResult r : l) {
                        if (r.SSID == null || r.SSID.length() == 0) { continue; }
                        int v = WifiManager.calculateSignalLevel(r.level, 5);
                        if (v > bestLvl) { bestLvl = v; bestName = r.SSID; }
                    }
                }
            } catch (Throwable e) { }
            String cur;
            if ("wifi".equals(type)) { cur = T("Wi-Fi", "Wi-Fi") + (lvl >= 0 ? " " + lvl + "/4" : ""); }
            else if ("mobile".equals(type)) { cur = T("mobil internet", "мобильный интернет") + (lvl >= 0 ? " " + lvl + "/4" : ""); }
            else { cur = T("internet yo'q", "нет интернета"); }
            String s = T("Internet sust. Hozir: ", "Интернет слабый. Сейчас: ") + cur + ".";
            if (bestName.length() > 0) {
                s += T(" Eng kuchli Wi-Fi: ", " Самый сильный Wi-Fi: ") + bestName + " " + bestLvl + "/4." + T(" Unga ulaning.", " Подключитесь к нему.");
            } else {
                s += T(" Boshqa Wi-Fi topilmadi.", " Других Wi-Fi не найдено.");
            }
            return s;
        } catch (Throwable e) { return T("Internet sust.", "Интернет слабый."); }
    }

    // ---------------------------------------------------------------- yuborish
    static final Runnable pump = new Runnable() { public void run() { pumpOnce(); } };
    static void kick() {
        if (h == null) { return; }
        h.removeCallbacks(pump);
        h.post(pump);
    }
    static void pumpOnce() {
        JSONObject j;
        synchronized (QL) { j = queue.isEmpty() ? null : queue.get(0); }
        if (j == null) { return; }
        if (!configured(app)) { h.postDelayed(pump, 5000); return; }
        boolean ok = false;
        try { ok = sendJob(j); } catch (Throwable e) { ok = false; }
        if (ok) {
            synchronized (QL) { if (!queue.isEmpty() && queue.get(0) == j) { queue.remove(0); } }
            String f = j.optString("file", "");
            if (f.length() > 0) { try { new File(f).delete(); } catch (Throwable e) { } }
            saveQueue();
            h.post(pump);
        } else {
            int t = j.optInt("tries", 0) + 1;
            try { j.put("tries", t); } catch (Throwable e) { }
            saveQueue();
            if (t >= 2 && now() - lastNetNoteAt > 25000) { lastNetNoteAt = now(); note(netAdvice()); }
            long wait = Math.min(1000L + t * 700L, 8000L);
            h.postDelayed(pump, wait);
        }
    }
    /** true: yuborildi (yoki ish yaroqsiz, tashlandi). false: qayta uriniladi. */
    static boolean sendJob(JSONObject j) throws Exception {
        SharedPreferences s = sp(app);
        String base = s.getString("base", ""), key = s.getString("key", "");
        String kind = j.optString("kind", "text");
        JSONObject body = new JSONObject();
        body.put("id", j.optString("id")); body.put("ev", j.optString("ev"));
        String path;
        if ("voice".equals(kind)) {
            File f = new File(j.optString("file", ""));
            if (!f.exists() || f.length() < 100) { return true; }
            FileInputStream is = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = is.read(b)) > 0) { bo.write(b, 0, n); }
            is.close();
            body.put("audio", "data:audio/mp4;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
            body.put("duration", j.optInt("sec", 1));
            if (j.optBoolean("partial", false)) { body.put("partial", true); }
            path = "/voice";
        } else {
            body.put("kind", kind);
            if (j.has("text")) { body.put("text", j.optString("text")); }
            if (j.optBoolean("partial", false)) { body.put("partial", true); }
            if ("loc".equals(kind)) {
                body.put("lat", j.optDouble("lat")); body.put("lng", j.optDouble("lng"));
                body.put("acc", j.optDouble("acc", 0)); body.put("age", j.optLong("age", 0));
            }
            path = "/send";
        }
        int tries = j.optInt("tries", 0);
        Lease ls = pick(tries);
        int code;
        try { code = http("POST", base + path, body.toString(), key, ls.net); } finally { ls.release(); }
        if (code == 401) {
            if (!noKeyNoted) { noKeyNoted = true; note(T("SOS kaliti yaroqsiz. Ilovada SOS bo'limini qayta saqlang.", "Ключ SOS недействителен. Сохраните раздел SOS в приложении заново.")); }
            return false;
        }
        if (code == 400 || code == 413) { return true; }
        if (code < 200 || code >= 300) { return false; }
        lastSendAt = now();
        sentCount++;
        JSONObject r = new JSONObject(lastBody.length() > 0 ? lastBody : "{}");
        JSONArray sent = r.optJSONArray("sent");
        int total = r.optInt("n", 0);
        StringBuilder names = new StringBuilder();
        if (sent != null) { for (int i = 0; i < sent.length(); i++) { if (i > 0) { names.append(", "); } names.append(sent.getJSONObject(i).optString("name", "")); } }
        if (total == 0) {
            if (!noContactNoted) { noContactNoted = true; note(T("PLDN SOS kontaktlari yo'q. Ilovada qo'shing.", "В SOS нет контактов PLDN. Добавьте в приложении.")); }
        } else if ("sos".equals(kind)) {
            note(T("SOS yuborildi: ", "SOS отправлен: ") + names);
        } else if ("loc".equals(kind)) {
            note(T("Joylashuv yuborildi.", "Местоположение отправлено."));
        } else if ("voice".equals(kind)) {
            note(T("Ovozli xabar yuborildi.", "Голосовое отправлено."));
        } else {
            note(j.optBoolean("partial", false) ? T("Uzilib qolgan xabar yuborildi.", "Прерванное сообщение отправлено.") : T("Xabar yuborildi.", "Сообщение отправлено."));
        }
        if (total > 0) { startPoll(j.optString("ev")); }
        return true;
    }

    // ---------------------------------------------------------------- o'qildi holati
    static void startPoll(String ev) {
        pollEv = ev;
        pollUntil = now() + 20 * 60000L;
        if (pollOn) { return; }
        pollOn = true;
        h.postDelayed(pollRun, 6000);
    }
    static final Runnable pollRun = new Runnable() {
        public void run() {
            boolean allRead = false;
            try {
                SharedPreferences s = sp(app);
                int code = http("GET", s.getString("base", "") + "/status?ev=" + pollEv, null, s.getString("key", ""), null);
                if (code == 200) {
                    JSONArray a = new JSONObject(lastBody).optJSONArray("contacts");
                    int reads = 0, n = a == null ? 0 : a.length();
                    for (int i = 0; i < n; i++) {
                        JSONObject c = a.getJSONObject(i);
                        if (c.optBoolean("read", false)) {
                            reads++;
                            String id = pollEv + ":" + c.optString("username");
                            if (readAnnounced.add(id)) { note(T("O'qidi: ", "Прочитал(а): ") + c.optString("name")); }
                        }
                    }
                    allRead = n > 0 && reads == n;
                }
            } catch (Throwable e) { }
            boolean more = !allRead && now() < pollUntil;
            if (more) { h.postDelayed(this, 8000); } else { pollOn = false; }
        }
    };

    // ---------------------------------------------------------------- SOS boshlash / tugatish
    public static synchronized String begin(Context c, Listener l) {
        init(c);
        if (l != null) { listener = l; }
        if (curEv.length() > 0) { return curEv; }
        curEv = "e" + Long.toString(now(), 36) + Integer.toString(new Random().nextInt(1296), 36);
        sp(app).edit().putString("lastEv", curEv).apply();
        bestLoc = null; lastLocJob = null; lastLocJobAt = 0; freshSent = false; provSent = false; smsStarted = false;
        smsOk = 0; smsFail = 0; smsTotal = 0; sentCount = 0;
        readAnnounced.clear();
        PldnSosService.start(app);
        JSONObject j = new JSONObject();
        try { j.put("kind", "sos"); j.put("ev", curEv); } catch (Throwable e) { }
        enqueue(j);
        startLoc();
        final String ev = curEv;
        h.postDelayed(new Runnable() { public void run() { if (ev.equals(curEv) && !smsStarted) { sendSms(); } } }, 10000);
        return curEv;
    }
    public static void end() {
        curEv = "";
        stopLoc();
    }
    public static boolean active() { return curEv.length() > 0; }

    public static void text(String text, boolean partial) {
        if (curEv.length() == 0 || text == null || text.trim().length() == 0) { return; }
        JSONObject j = new JSONObject();
        try { j.put("kind", "text"); j.put("ev", curEv); j.put("text", text.trim()); j.put("partial", partial); } catch (Throwable e) { }
        enqueue(j);
    }

    // ---------------------------------------------------------------- joylashuv
    static boolean hasLoc() {
        return ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    static void startLoc() {
        h.post(new Runnable() { public void run() {
            try {
                if (!hasLoc()) { note(T("Joylashuv ruxsati yo'q, joylashuv yuborilmaydi.", "Нет доступа к местоположению.")); return; }
                lm = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
                ll = new LocationListener() {
                    @Override public void onLocationChanged(Location l) { onFix(l, false); }
                    @Override public void onStatusChanged(String p, int s, Bundle b) { }
                    @Override public void onProviderEnabled(String p) { }
                    @Override public void onProviderDisabled(String p) { }
                };
                try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, ll, ht.getLooper()); } catch (Throwable e) { }
                try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 0f, ll, ht.getLooper()); } catch (Throwable e) { }
                Location best = null;
                String[] ps = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
                for (String p : ps) {
                    try { Location x = lm.getLastKnownLocation(p); if (x != null && (best == null || x.getTime() > best.getTime())) { best = x; } } catch (Throwable e) { }
                }
                if (best != null) { onFix(best, true); }
                if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER) && !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    note(T("Telefonda joylashuv (GPS) o'chiq. Yoqing.", "GPS выключен. Включите."));
                }
            } catch (Throwable e) { }
        } });
    }
    static void stopLoc() {
        h.post(new Runnable() { public void run() { try { if (lm != null && ll != null) { lm.removeUpdates(ll); } } catch (Throwable e) { } ll = null; } });
    }
    static void onFix(Location l, boolean old) {
        if (l == null || curEv.length() == 0) { return; }
        long ageMs = Math.max(0, now() - l.getTime());
        if (!old && ageMs > 120000) { old = true; }
        bestLoc = l;
        boolean send = false;
        if (old) { if (!provSent && !freshSent) { provSent = true; send = true; } }
        else if (!freshSent) { freshSent = true; send = true; }
        else if (now() - lastLocJobAt >= 60000 || (lastLocJob != null && l.distanceTo(lastLocJob) >= 25f)) { send = true; }
        if (send) {
            lastLocJobAt = now();
            lastLocJob = l;
            try {
                JSONObject j = new JSONObject();
                j.put("kind", "loc"); j.put("ev", curEv); j.put("lat", l.getLatitude()); j.put("lng", l.getLongitude());
                j.put("acc", l.getAccuracy()); j.put("age", old ? ageMs / 1000 : 0);
                enqueue(j);
            } catch (Throwable e) { }
        }
        if (!old && !smsStarted) { sendSms(); }
    }

    // ---------------------------------------------------------------- SMS
    static void sendSms() {
        smsStarted = true;
        ArrayList<String> ps = phones(app);
        if (ps.isEmpty()) { return; }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            note(T("SMS ruxsati yo'q, SMS yuborilmaydi.", "Нет разрешения на SMS."));
            return;
        }
        String t = T("SOS! " + ownerName() + " yordam so'rayapti.", "SOS! " + ownerName() + " просит о помощи.");
        Location l = bestLoc;
        if (l != null) { t += T(" Joylashuv: ", " Местоположение: ") + "https://maps.google.com/?q=" + String.format(java.util.Locale.US, "%.6f,%.6f", l.getLatitude(), l.getLongitude()); }
        smsTotal = ps.size();
        for (String n : ps) { smsTo(n, t, 0); }
    }
    static void smsTo(final String num, final String text, final int attempt) {
        try {
            SmsManager sm = Build.VERSION.SDK_INT >= 31 ? app.getSystemService(SmsManager.class) : SmsManager.getDefault();
            ArrayList<String> parts = sm.divideMessage(text);
            final String act = "pldn.sos.sms." + System.nanoTime();
            final int[] left = {parts.size()};
            final int[] fail = {0};
            BroadcastReceiver rc = new BroadcastReceiver() {
                public void onReceive(Context c, Intent it) {
                    if (getResultCode() != Activity.RESULT_OK) { fail[0] = getResultCode(); }
                    left[0] = left[0] - 1;
                    if (left[0] <= 0) {
                        try { app.unregisterReceiver(this); } catch (Throwable e) { }
                        final boolean ok = fail[0] == 0;
                        h.post(new Runnable() { public void run() { smsDone(num, text, attempt, ok); } });
                    }
                }
            };
            ContextCompat.registerReceiver(app, rc, new IntentFilter(act), ContextCompat.RECEIVER_NOT_EXPORTED);
            ArrayList<PendingIntent> sent = new ArrayList<PendingIntent>();
            for (int k = 0; k < parts.size(); k++) {
                Intent si = new Intent(act);
                si.setPackage(app.getPackageName());
                sent.add(PendingIntent.getBroadcast(app, 900 + (smsReq++ % 5000), si, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            }
            if (parts.size() > 1) { sm.sendMultipartTextMessage(num, null, parts, sent, null); }
            else { sm.sendTextMessage(num, null, text, sent.get(0), null); }
        } catch (Throwable e) {
            smsDone(num, text, attempt, false);
        }
    }
    static void smsDone(final String num, final String text, final int attempt, boolean ok) {
        if (ok) { smsOk++; }
        else if (attempt < 3) { h.postDelayed(new Runnable() { public void run() { smsTo(num, text, attempt + 1); } }, 6000); return; }
        else { smsFail++; }
        if (smsOk + smsFail >= smsTotal) {
            note(smsFail == 0 ? T("SMS yuborildi: " + smsOk + " ta.", "SMS отправлено: " + smsOk + ".")
                : T("SMS: " + smsOk + " ta yuborildi, " + smsFail + " ta yuborilmadi.", "SMS: отправлено " + smsOk + ", не отправлено " + smsFail + "."));
        }
    }

    // ---------------------------------------------------------------- ovoz yozish
    /** secs soniyagacha yozadi, so'ng fayl SOS kontaktlariga yuboriladi. done: yozuv tugagach (asosiy oqimda emas). */
    public static void record(final int secs, final Runnable done) {
        if (curEv.length() == 0 || recording) { if (done != null) { done.run(); } return; }
        recording = true;
        recStop = false;
        final String ev = curEv;
        new Thread(new Runnable() { public void run() {
            File f = new File(recDir(), "r" + Long.toString(now(), 36) + ".m4a");
            MediaRecorder mr = null;
            boolean started = false, bad = false;
            long t0 = 0;
            try {
                PldnWakeService.holdFor(secs * 1000L + 5000);
                long w = SystemClock.elapsedRealtime();
                while (PldnWakeService.micOpen && SystemClock.elapsedRealtime() - w < 2500) { Thread.sleep(100); }
                mr = new MediaRecorder();
                mr.setAudioSource(MediaRecorder.AudioSource.MIC);
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                mr.setAudioEncodingBitRate(24000);
                mr.setAudioSamplingRate(16000);
                mr.setAudioChannels(1);
                mr.setOutputFile(f.getAbsolutePath());
                mr.prepare();
                mr.start();
                started = true;
                t0 = SystemClock.elapsedRealtime();
                while (SystemClock.elapsedRealtime() - t0 < secs * 1000L && !recStop && curEv.equals(ev)) { Thread.sleep(150); }
                mr.stop();
                started = false;
            } catch (Throwable e) {
                bad = true;
                if (started) { try { mr.stop(); } catch (Throwable x) { } }
            } finally {
                try { if (mr != null) { mr.release(); } } catch (Throwable e) { }
                recording = false;
            }
            int sec = t0 == 0 ? 0 : (int) Math.max(1, (SystemClock.elapsedRealtime() - t0) / 1000);
            if (f.exists() && f.length() > 1500) {
                try {
                    JSONObject j = new JSONObject();
                    j.put("kind", "voice"); j.put("ev", ev); j.put("file", f.getAbsolutePath()); j.put("sec", sec); j.put("partial", bad);
                    enqueue(j);
                } catch (Throwable e) { }
            } else { try { f.delete(); } catch (Throwable e) { } }
            if (done != null) { done.run(); }
        } }, "pldn-sos-rec").start();
    }
    public static void stopRecording() { recStop = true; }
}
