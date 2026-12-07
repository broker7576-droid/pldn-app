// PLDN-FAYL: PldnSosBridge.java | versiya: sos-1.0 | satr: 91 | 5-dek-2026
package __PKG__;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.webkit.JavascriptInterface;
import androidx.core.content.ContextCompat;
import org.json.JSONArray;
import org.json.JSONObject;

/** index.html uchun: window.PldnSos. Ovozli kod faqat shu qurilmada, bir tomonlama xesh ko'rinishida saqlanadi. */
public class PldnSosBridge {
    final Activity act;

    public PldnSosBridge(Activity a) {
        act = a;
        PldnSos.init(a);
    }

    boolean perm(String p) { return ContextCompat.checkSelfPermission(act, p) == PackageManager.PERMISSION_GRANTED; }

    /** {key, base, phones:[...], name, users} */
    @JavascriptInterface
    public String configure(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray ph = o.optJSONArray("phones");
            PldnSos.configure(act, o.optString("key", ""), o.optString("base", ""), ph == null ? new JSONArray() : ph, o.optString("name", ""), o.optInt("users", 0));
            return "ok";
        } catch (Throwable e) { return "err:" + e; }
    }

    @JavascriptInterface
    public String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("configured", PldnSos.configured(act));
            o.put("users", PldnSos.userCount(act));
            o.put("phones", PldnSos.phoneCount(act));
            o.put("wake", PldnWakeService.running);
            o.put("active", PldnSos.active());
            o.put("note", PldnSos.lastNote);
            o.put("line", PldnSos.hasWork() ? PldnSos.statusLine() : "");
            o.put("hasCode", PldnSos.hasCode(act));
            o.put("sms", perm(Manifest.permission.SEND_SMS));
            o.put("fine", perm(Manifest.permission.ACCESS_FINE_LOCATION));
            o.put("bg", Build.VERSION.SDK_INT < 29 || perm(Manifest.permission.ACCESS_BACKGROUND_LOCATION));
            o.put("mic", perm(Manifest.permission.RECORD_AUDIO));
            return o.toString();
        } catch (Throwable e) { return "{}"; }
    }

    /** "ok" (tinglash bilan), "ok-nolisten" (faqat yuborish), "noconfig" */
    @JavascriptInterface
    public String trigger() {
        try {
            if (!PldnSos.configured(act)) { return "noconfig"; }
            if (PldnWakeService.running) {
                Intent i = new Intent(act, PldnWakeService.class);
                i.setAction(PldnWakeService.ACT_SOS);
                act.startService(i);
                return "ok";
            }
            PldnSos.begin(act, null);
            return "ok-nolisten";
        } catch (Throwable e) { return "err:" + e; }
    }

    @JavascriptInterface
    public void stop() {
        try {
            PldnSos.end();
            PldnSos.stopRecording();
            Intent i = new Intent(act, PldnSosService.class);
            i.setAction(PldnSosService.ACT_STOP);
            act.startService(i);
        } catch (Throwable e) { }
    }

    @JavascriptInterface
    public boolean setCode(String code) { return PldnSos.setCode(act, code); }

    @JavascriptInterface
    public boolean hasCode() { return PldnSos.hasCode(act); }

    @JavascriptInterface
    public void clearCode() { PldnSos.clearCode(act); }
}
