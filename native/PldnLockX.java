// PLDN-FAYL: PldnLockX.java | versiya: sos-1.0 | satr: 573 | 5-dek-2026
package __PKG__;

import android.Manifest;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Pattern;

/**
 * PldnLock (4-bosqich) ustiga qo'shimchalar (asl fayl o'zgarmaydi):
 *  - har bir buyruq eshitilgach ovozda takrorlanadi va «ha/yo'q» bilan tasdiqlanadi;
 *    «yo'q» desa boshqa variantlar, so'ng qaytadan ayting, so'ng barcha eshitilgan variantlar birma-bir so'raladi;
 *  - SOS seansi: tasdiq oynasi, joylashuv/matn/ovoz yuborish, aytilgan so'zlarni qayta o'qish, keyingi buyruqqacha tinglash;
 *  - ovozli kod (raqamlab aytiladi), uzoq sukunatni kutish, mikrofon bo'shashini kutish.
 */
public class PldnLockX extends PldnLock {
    static final int M_SOS = 4, M_CODE = 5, M_ECHO = 6, M_SOSCD = 7;

    static final String SOS_RE = "sos|esos|es o es|yordam|yordamga muhtoj|qutqar\\p{L}*|help|help me|"
        + "\u043f\u043e\u043c\u043e\u0433\\p{L}*|\u043f\u043e\u043c\u043e\u0449\u044c|\u0441\u043f\u0430\u0441\\p{L}*";
    static final String STOP_RE = "toxtat\\p{L}*|tugat\\p{L}*|bekor\\p{L}*|stop|\u0445\u0432\u0430\u0442\u0438\u0442|\u043e\u0442\u0431\u043e\u0439|\u043e\u0442\u043c\u0435\u043d\\p{L}*";
    static final String SAFE_RE = "xavfsizman|hammasi yaxshi|hammasi joyida|\u0432\u0441\u0435 \u0445\u043e\u0440\u043e\u0448\u043e|\u044f \u0432 \u0431\u0435\u0437\u043e\u043f\u0430\u0441\u043d\u043e\u0441\u0442\u0438";
    static final String REC_RE = "yozib ol\\p{L}*|ovoz yoz\\p{L}*|\u0437\u0430\u043f\u0438\u0448\u0438\\p{L}*";
    static final String WRONG_RE = "notogri|xato|\u043d\u0435 \u0442\u0430\u043a|\u043d\u0435\u0432\u0435\u0440\u043d\\p{L}*";
    static final String NO_RE = "yoq|yoqq|notogri|bekor\\p{L}*|toxta\\p{L}*|no|\u043d\u0435\u0442|\u043d\u0435|\u043e\u0442\u043c\u0435\u043d\u0430|\u0441\u0442\u043e\u043f|\u043e\u0442\u043c\u0435\u043d\u0438\\p{L}*";
    static final String YES_RE = "ha|xa|haa|ok|okey|yaxshi|mayli|albatta|togri|bajar\\p{L}*|davom\\p{L}*|tasdiqla\\p{L}*|yubor\\p{L}*|qil|qiling|yes|"
        + "\u0434\u0430|\u0434\u0430\u0432\u0430\u0439|\u0430\u0433\u0430|\u0445\u043e\u0440\u043e\u0448\u043e|\u043e\u043a|\u0432\u0435\u0440\u043d\u043e";
    static final String SMSRE = "sms\\p{L}*|\u0441\u043c\u0441\\p{L}*";

    static final String[][] DW = {
        {"nol", "nul", "zero", "\u043d\u043e\u043b\u044c", "\u043d\u0443\u043b\u044c"},
        {"bir", "one", "\u043e\u0434\u0438\u043d"},
        {"ikki", "two", "\u0434\u0432\u0430"},
        {"uch", "three", "\u0442\u0440\u0438"},
        {"tort", "four", "\u0447\u0435\u0442\u044b\u0440\u0435"},
        {"besh", "five", "\u043f\u044f\u0442\u044c"},
        {"olti", "six", "\u0448\u0435\u0441\u0442\u044c"},
        {"yetti", "seven", "\u0441\u0435\u043c\u044c"},
        {"sakkiz", "eight", "\u0432\u043e\u0441\u0435\u043c\u044c"},
        {"toqqiz", "tokqiz", "nine", "\u0434\u0435\u0432\u044f\u0442\u044c"}
    };
    static final String[][] TW = {
        {"on", "\u0434\u0435\u0441\u044f\u0442\u044c"},
        {"yigirma", "\u0434\u0432\u0430\u0434\u0446\u0430\u0442\u044c"},
        {"ottiz", "\u0442\u0440\u0438\u0434\u0446\u0430\u0442\u044c"},
        {"qirq", "\u0441\u043e\u0440\u043e\u043a"},
        {"ellik", "\u043f\u044f\u0442\u044c\u0434\u0435\u0441\u044f\u0442"},
        {"oltmish", "\u0448\u0435\u0441\u0442\u044c\u0434\u0435\u0441\u044f\u0442"},
        {"yetmish", "\u0441\u0435\u043c\u044c\u0434\u0435\u0441\u044f\u0442"},
        {"sakson", "\u0432\u043e\u0441\u0435\u043c\u044c\u0434\u0435\u0441\u044f\u0442"},
        {"toqson", "\u0434\u0435\u0432\u044f\u043d\u043e\u0441\u0442\u043e"}
    };

    // takrorlab tasdiqlash holati
    ArrayList<String> echoC = new ArrayList<String>();
    ArrayList<String> heardAll = new ArrayList<String>();
    HashSet<String> rejected = new HashSet<String>();
    int echoI = 0;
    int takes = 0;
    boolean echoWalk = false;
    int busyRetry = 0;

    // SOS holati
    boolean sosOn = false;
    String sosPartial = "";
    boolean sosRecNoted = false;
    int sosErrN = 0;
    final ArrayList<String> sayQ = new ArrayList<String>();

    // ovozli kod
    Runnable codeOk = null, codeFail = null;
    int codeTries = 0;
    boolean codeVerified = false;

    public PldnLockX(PldnWakeService s) { super(s); }

    // =====================================================================
    //  UMUMIY
    // =====================================================================
    void resetEcho() {
        echoC = new ArrayList<String>();
        heardAll = new ArrayList<String>();
        rejected = new HashSet<String>();
        echoI = 0;
        takes = 0;
        echoWalk = false;
    }

    @Override
    void end() {
        super.end();
        sosOn = false;
        codeOk = null;
        codeFail = null;
        resetEcho();
    }

    @Override
    public void release() {
        super.release();
        sosOn = false;
    }

    /** 1: ha, 0: yo'q, -1: aniq emas */
    int yn(ArrayList<String> l) {
        for (String t : l) { String n = norm(t); if (n.length() > 0 && has(n, NO_RE)) { return 0; } }
        for (String t : l) { String n = norm(t); if (n.length() > 0 && has(n, YES_RE)) { return 1; } }
        return -1;
    }

    static String firstText(ArrayList<String> l) {
        for (String s : l) { if (s != null && s.trim().length() > 0) { return unify(s).trim(); } }
        return "";
    }

    void superCmd(ArrayList<String> one) { super.onCmd(one); }
    boolean superTry(String un, String n) { return super.tryCmd(un, n); }

    // =====================================================================
    //  TINGLASH: mikrofon bo'shashini kutish, uzoq sukunat, muqobil variantlar
    // =====================================================================
    @Override
    void listen(final int m) {
        mode = m;
        killRec();
        cancelTimeout();
        PldnWakeService.holdFor(m == M_SOS ? 60000 : 35000);
        if (!perm(Manifest.permission.RECORD_AUDIO)) { sayEnd(T("Mikrofon ruxsati yo'q.", "Нет доступа к микрофону.")); return; }
        if (!SpeechRecognizer.isRecognitionAvailable(svc)) { sayEnd(T("Telefonda ovoz tanish xizmati yo'q.", "Нет службы распознавания речи.")); return; }
        final int my = sid;
        waitMic(my, 0, new Runnable() { public void run() { startRec(m, my); } });
    }

    /** Uyg'otish xizmati mikrofonni yopmaguncha (eng ko'pi bilan 2,5 soniya) kutadi: «mikrofon band» xatosi chiqmasin. */
    void waitMic(final int my, final int n, final Runnable go) {
        if (!active || sid != my) { return; }
        if (!PldnWakeService.micOpen) { h.postDelayed(go, n == 0 ? 60 : 200); return; }
        if (n >= 25) { h.post(go); return; }
        h.postDelayed(new Runnable() { public void run() { waitMic(my, n + 1, go); } }, 100);
    }

    void startRec(final int m, final int my) {
        if (!active || sid != my) { return; }
        try {
            sr = SpeechRecognizer.createSpeechRecognizer(svc);
            sr.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) { }
                public void onBeginningOfSpeech() { }
                public void onRmsChanged(float v) { }
                public void onBufferReceived(byte[] b) { }
                public void onEndOfSpeech() { }
                public void onEvent(int t, Bundle b) { }
                public void onPartialResults(Bundle b) {
                    try {
                        ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (l != null && l.size() > 0 && mode == M_SOS) { sosPartial = l.get(0); }
                    } catch (Throwable e) { }
                }
                public void onError(final int code) {
                    h.post(new Runnable() { public void run() { if (active && sid == my) { onErr(code); } } });
                }
                public void onResults(Bundle b) {
                    final ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    h.post(new Runnable() {
                        public void run() {
                            if (active && sid == my) {
                                cancelTimeout();
                                onTexts(l == null ? new ArrayList<String>() : l);
                            }
                        }
                    });
                }
            });
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, ru ? "ru-RU" : "uz-UZ");
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, svc.getPackageName());
            // foydalanuvchi gapirayotganda yoki to'xtab qolganda shoshilib yopmaslik
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L);
            sr.startListening(i);
            long to = m == M_SOSCD ? 7000L : (m == M_SOS ? 30000L : 15000L);
            listenTimeout = new Runnable() { public void run() { if (active && sid == my) { killRec(); onErr(6); } } };
            h.postDelayed(listenTimeout, to);
        } catch (Throwable e) {
            sayEnd(T("Tinglashni boshlab bo'lmadi.", "Не удалось начать прослушивание."));
        }
    }

    @Override
    void onTexts(ArrayList<String> l) {
        busyRetry = 0;
        if (mode == M_ECHO) { onEcho(l); }
        else if (mode == M_SOS) { onSos(l); }
        else if (mode == M_SOSCD) { onSosCd(l); }
        else if (mode == M_CODE) { onCode(l); }
        else { super.onTexts(l); }
    }

    @Override
    void onErr(int code) {
        cancelTimeout();
        killRec();
        if (mode == M_SOS) { sosErr(code); return; }
        if (mode == M_SOSCD) {
            if (code == 8 && busyRetry < 2) { busyRetry++; h.postDelayed(g(new Runnable() { public void run() { listen(M_SOSCD); } }), 500); }
            else { beginSos(); }
            return;
        }
        if (mode == M_CODE) { codeErr(code); return; }
        if (mode == M_ECHO && (code == 6 || code == 7) && ynTries < 1) {
            ynTries++;
            say(T("Ha yoki yo'q deb ayting.", "Скажите «да» или «нет»."), new Runnable() { public void run() { listen(M_ECHO); } });
            return;
        }
        if (code == 8 && busyRetry < 2) {
            busyRetry++;
            final int m = mode;
            h.postDelayed(g(new Runnable() { public void run() { listen(m); } }), 600);
            return;
        }
        super.onErr(code);
    }

    // =====================================================================
    //  BUYRUQ: eshitganini takrorlab tasdiq olish
    // =====================================================================
    static boolean isSos(String raw) { return has(norm(raw), SOS_RE); }

    @Override
    void onCmd(ArrayList<String> texts) {
        ArrayList<String> raws = new ArrayList<String>();
        for (String t : texts) {
            if (t == null) { continue; }
            String u = unify(t).trim();
            String s = WAKE.matcher(u).replaceFirst("").trim().replaceAll("[.!?]+$", "").trim();
            if (s.length() > 0 && !raws.contains(s)) { raws.add(s); }
        }
        if (raws.isEmpty()) { super.onCmd(texts); return; }
        for (String s : raws) { if (isSos(s)) { startSos("voice"); return; } }
        // qo'ng'iroq va SMS o'zining to'liq tasdig'iga ega (ism, raqam, matn takrorlanadi)
        for (String s : raws) {
            String n = norm(s);
            if (has(n, CALLRE) || has(n, SMSRE)) { super.onCmd(texts); return; }
        }
        for (String s : raws) { if (!heardAll.contains(s)) { heardAll.add(s); } }
        echoC = new ArrayList<String>(raws);
        echoI = 0;
        echoWalk = false;
        ynTries = 0;
        askEcho();
    }

    void askEcho() {
        final String s = echoC.get(echoI);
        String q = echoWalk
            ? T("Balki «" + s + "» demoqchisiz?", "Может, «" + s + "»?")
            : T("Eshitdim: «" + s + "». To'g'rimi?", "Услышал: «" + s + "». Верно?");
        say(q, new Runnable() { public void run() { ynTries = 0; listen(M_ECHO); } });
    }

    void onEcho(ArrayList<String> l) {
        int y = yn(l);
        if (y == 1) {
            String chosen = echoC.get(echoI);
            resetEcho();
            ArrayList<String> one = new ArrayList<String>();
            one.add(chosen);
            superCmd(one);
            return;
        }
        if (y == 0) { echoNo(); return; }
        if (ynTries < 1) {
            ynTries++;
            say(T("Ha yoki yo'q deb ayting.", "Скажите «да» или «нет»."), new Runnable() { public void run() { listen(M_ECHO); } });
        } else {
            sayEnd(T("Tushunmadim, bekor qilindi.", "Не понял, отменено."));
        }
    }

    void echoNo() {
        rejected.add(echoC.get(echoI));
        if (echoI + 1 < echoC.size()) { echoI++; askEcho(); return; }
        if (echoWalk) {
            echoWalk = false;
            takes = 3;
            say(T("Sekinroq va aniqroq qayta ayting.", "Повторите медленнее и чётче."), new Runnable() { public void run() { listen(M_CMD); } });
            return;
        }
        takes++;
        if (takes == 1) {
            say(T("Qaytadan ayting.", "Повторите."), new Runnable() { public void run() { listen(M_CMD); } });
        } else if (takes == 2) {
            // barcha eshitilgan variantlar birma-bir so'raladi
            ArrayList<String> rest = new ArrayList<String>();
            for (String s : heardAll) { if (!rejected.contains(s) && rest.size() < 6) { rest.add(s); } }
            if (!rest.isEmpty()) {
                echoC = rest;
                echoI = 0;
                echoWalk = true;
                askEcho();
            } else {
                say(T("Sekinroq va aniqroq qayta ayting.", "Повторите медленнее и чётче."), new Runnable() { public void run() { listen(M_CMD); } });
            }
        } else {
            sayEnd(T("Tushunmadim, bekor qilindi.", "Не понял, отменено."));
        }
    }

    // =====================================================================
    //  OVOZLI KOD (raqamlab aytiladi)
    // =====================================================================
    static int digitOf(String w) {
        for (int d = 0; d < DW.length; d++) { for (String x : DW[d]) { if (x.equals(w)) { return d; } } }
        return -1;
    }
    static int tensOf(String w) {
        for (int t = 0; t < TW.length; t++) { for (String x : TW[t]) { if (x.equals(w)) { return (t + 1) * 10; } } }
        return -1;
    }
    /** «bir ikki 3 to'rt» -> «1234». */
    static String digits(String raw) {
        String[] ws = norm(raw).split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ws.length; i++) {
            String w = ws[i];
            if (w.length() == 0) { continue; }
            if (w.matches("[0-9]+")) { sb.append(w); continue; }
            int d = digitOf(w);
            if (d >= 0) { sb.append(d); continue; }
            int t = tensOf(w);
            if (t > 0) {
                int nd = i + 1 < ws.length ? digitOf(ws[i + 1]) : -1;
                if (nd >= 1) { sb.append(t + nd); i++; } else { sb.append(t); }
            }
        }
        return sb.toString();
    }
    static String spell(String d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length(); i++) { if (i > 0) { sb.append(' '); } sb.append(d.charAt(i)); }
        return sb.toString();
    }

    void askCode(Runnable ok, Runnable fail) {
        codeOk = ok;
        codeFail = fail;
        codeTries = 0;
        say(T("Kodni raqamlab ayting.", "Назовите код по цифрам."), new Runnable() { public void run() { listen(M_CODE); } });
    }

    void codeFailNow() {
        Runnable f = codeFail;
        codeFail = null;
        codeOk = null;
        if (f != null) { f.run(); } else { sayEnd(T("Kod noto'g'ri. Bekor qilindi.", "Код неверный. Отменено.")); }
    }

    void onCode(ArrayList<String> l) {
        String first = "";
        boolean match = false;
        for (String t : l) {
            String d = digits(t);
            if (d.length() == 0) { continue; }
            if (first.length() == 0) { first = d; }
            if (PldnSos.checkCode(svc, d)) { match = true; break; }
        }
        if (match) {
            Runnable r = codeOk;
            codeOk = null;
            codeFail = null;
            if (r != null) { r.run(); } else { end(); }
            return;
        }
        codeTries++;
        if (codeTries >= 3) { codeFailNow(); return; }
        String q = first.length() == 0
            ? T("Raqam eshitmadim. Qayta ayting.", "Цифр не услышал. Повторите.")
            : T("Men «" + spell(first) + "» deb eshitdim, bu kod emas. Qayta ayting.", "Услышал «" + spell(first) + "», это не код. Повторите.");
        say(q, new Runnable() { public void run() { listen(M_CODE); } });
    }

    void codeErr(int code) {
        codeTries++;
        if (code == 9 || codeTries >= 3) { codeFailNow(); return; }
        say(T("Eshitmadim. Qayta ayting.", "Не услышал. Повторите."), new Runnable() { public void run() { listen(M_CODE); } });
    }

    /** Qulflangan telefonda qo'ng'iroq/SMS: ovozli kod belgilangan bo'lsa, avval kod so'raladi. */
    @Override
    boolean tryCmd(final String un, final String n) {
        if (has(n, SOS_RE)) { startSos("voice"); return true; }
        if (!codeVerified && isLocked() && PldnSos.hasCode(svc) && (has(n, CALLRE) || has(n, SMSRE))) {
            askCode(new Runnable() {
                public void run() {
                    codeVerified = true;
                    try { superTry(un, n); } finally { codeVerified = false; }
                }
            }, null);
            return true;
        }
        return super.tryCmd(un, n);
    }

    // =====================================================================
    //  SOS SEANSI
    // =====================================================================
    /** src: "voice" (so'z bilan, bekor qilish oynasi), "distress" (uyg'otish so'zisiz), "button" (ilova tugmasi, darrov). */
    public void startSos(final String src) {
        try { cancelTimeout(); killRec(); if (tts != null) { tts.stop(); } } catch (Throwable e) { }
        disarm();
        active = true;
        sid++;
        mode = M_SOSCD;
        ru = "ru".equals(sp().getString("lang", "uz"));
        reAsked = false;
        ynTries = 0;
        busyRetry = 0;
        sosOn = false;
        sosPartial = "";
        sosRecNoted = false;
        sosErrN = 0;
        resetEcho();
        synchronized (sayQ) { sayQ.clear(); }
        PldnWakeService.holdFor(60000);
        PldnSos.init(svc);
        if (!PldnSos.configured(svc) || (PldnSos.userCount(svc) == 0 && PldnSos.phoneCount(svc) == 0)) {
            sayEnd(T("SOS kontaktlari sozlanmagan. Ilovada SOS bo'limiga kontakt qo'shing.", "Контакты SOS не настроены. Добавьте их в разделе SOS приложения."));
            return;
        }
        info("PLDN SOS", T("🆘 SOS eshitildi", "🆘 SOS услышан"));
        if ("button".equals(src)) { beginSos(); return; }
        say(T("SOS eshitildi. Yaqinlaringizga yuboriladi. Bekor qilish uchun «yo'q» deng.", "SOS услышан. Отправлю близким. Чтобы отменить, скажите «нет»."),
            new Runnable() { public void run() { listen(M_SOSCD); } });
    }

    void onSosCd(ArrayList<String> l) {
        if (yn(l) == 0) {
            if (PldnSos.hasCode(svc)) {
                askCode(new Runnable() { public void run() { sayEnd(T("SOS bekor qilindi.", "SOS отменён.")); } },
                    new Runnable() { public void run() { say(T("Kod noto'g'ri. SOS yuboriladi.", "Код неверный. SOS отправляется."), new Runnable() { public void run() { beginSos(); } }); } });
            } else {
                sayEnd(T("SOS bekor qilindi.", "SOS отменён."));
            }
            return;
        }
        beginSos();
    }

    void beginSos() {
        sosOn = true;
        mode = M_SOS;
        sosPartial = "";
        PldnSos.begin(svc, new PldnSos.Listener() {
            public void onNote(String t) {
                synchronized (sayQ) { sayQ.add(t); }
                info("PLDN SOS", t);
            }
        });
        say(T("SOS yuborilmoqda. Gapiring, men eshitaman.", "SOS отправляется. Говорите, я слушаю."), new Runnable() { public void run() { sosLoop(); } });
    }

    void flushSay(final Runnable then) {
        String t = null;
        synchronized (sayQ) {
            if (!sayQ.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (String s : sayQ) { if (sb.length() > 0) { sb.append(' '); } sb.append(s); }
                t = sb.toString();
                sayQ.clear();
            }
        }
        if (t == null) { then.run(); } else { say(t, then); }
    }

    void sosLoop() {
        if (!active || !sosOn) { return; }
        if (!PldnSos.active()) { sosOn = false; sayEnd(T("SOS to'xtatildi.", "SOS остановлен.")); return; }
        PldnWakeService.holdFor(60000);
        flushSay(new Runnable() { public void run() { listen(M_SOS); } });
    }

    void onSos(ArrayList<String> l) {
        sosPartial = "";
        sosErrN = 0;
        String best = firstText(l);
        if (best.length() == 0) { sosLoop(); return; }
        if (WAKE.matcher(best).find()) {
            String cmd = WAKE.matcher(best).replaceFirst("").trim().replaceAll("[.!?]+$", "").trim();
            String cn = norm(cmd);
            if (cn.length() == 0) { say(T("Eshityapman.", "Слушаю."), new Runnable() { public void run() { sosLoop(); } }); return; }
            if (has(cn, STOP_RE) || has(cn, SAFE_RE)) { requestStop(); return; }
            // boshqa buyruq: SOS tinglash tugaydi, buyruq bajariladi (SOS yuborish davom etadi)
            sosOn = false;
            ArrayList<String> one = new ArrayList<String>();
            one.add(best);
            mode = M_CMD;
            onCmd(one);
            return;
        }
        String n = norm(best);
        if (has(n, SAFE_RE) || (has(n, SOS_RE) && has(n, STOP_RE))) { requestStop(); return; }
        if (has(n, REC_RE)) {
            say(T("Yozib olaman.", "Записываю."), new Runnable() { public void run() { recordChunk(30); } });
            return;
        }
        if (has(n, WRONG_RE)) {
            PldnSos.text(T("(oldingi xabar noto'g'ri eshitilgan, e'tibor bermang)", "(предыдущее сообщение распознано неверно)"), false);
            say(T("Tushundim, kontaktlarga aytdim.", "Понял, сообщил контактам."), new Runnable() { public void run() { sosLoop(); } });
            return;
        }
        PldnSos.text(best, false);
        say(T("Eshitdim: «" + best + "». Yuborildi.", "Услышал: «" + best + "». Отправлено."), new Runnable() { public void run() { sosLoop(); } });
    }

    void requestStop() {
        if (PldnSos.hasCode(svc)) {
            askCode(new Runnable() { public void run() { stopSosNow(); } },
                new Runnable() { public void run() { say(T("Kod noto'g'ri. SOS davom etadi.", "Код неверный. SOS продолжается."), new Runnable() { public void run() { sosLoop(); } }); } });
        } else {
            stopSosNow();
        }
    }

    void stopSosNow() {
        sosOn = false;
        PldnSos.stopRecording();
        PldnSos.end();
        sayEnd(T("SOS to'xtatildi.", "SOS остановлен."));
    }

    /** Tanish xatosi: aloqa bo'lmasa eshitilgan qismi «uzilib qolgan» deb yuboriladi va ovoz yozib olinadi. */
    void sosErr(int code) {
        if (!active || !sosOn) { return; }
        String part = sosPartial;
        sosPartial = "";
        if (code == 6 || code == 7) {
            if (part.length() > 0) { PldnSos.text(part, true); }
            sosLoop();
            return;
        }
        if (code == 9) { sosOn = false; sayEnd(T("Mikrofon ruxsati yo'q.", "Нет доступа к микрофону.")); return; }
        if (part.length() > 0) { PldnSos.text(part, true); }
        if (code == 8 && sosErrN < 3) {
            sosErrN++;
            h.postDelayed(g(new Runnable() { public void run() { sosLoop(); } }), 700);
            return;
        }
        // aloqa yoki xizmat xatosi: ovozni yozib olamiz (keyin aloqa kelganda yuboriladi)
        if (!sosRecNoted) {
            sosRecNoted = true;
            say(T("Aloqa yo'q. Ovozingizni yozib olaman.", "Нет связи. Записываю ваш голос."), new Runnable() { public void run() { recordChunk(25); } });
        } else {
            recordChunk(25);
        }
    }

    void recordChunk(int secs) {
        killRec();
        cancelTimeout();
        PldnWakeService.holdFor(secs * 1000L + 8000);
        final Runnable go = g(new Runnable() { public void run() { sosLoop(); } });
        PldnSos.record(secs, new Runnable() { public void run() { h.post(go); } });
    }
}
