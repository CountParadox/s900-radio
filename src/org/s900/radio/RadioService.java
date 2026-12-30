package org.s900.radio;

import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Owns the radio, so receiving carries on with the screen off or in another app. All state changes on the main thread. */
public class RadioService extends Service implements Radio.Events {
    static RadioService me; static Runnable view;
    static final class Heard { long at, last; String channel, who; int count = 1; }

    final Handler ui = new Handler(Looper.getMainLooper());
    private Radio radio; private AudioTrack silence; private PowerManager.WakeLock lock; private PrintWriter file; private SharedPreferences prefs;
    boolean ready, receiving, scanning, confirmed; String error, info = "", who = "", zone = Db.MINE; int rssi = -1, squelch, volume, index = -1, seq;
    List<Channel> list = new ArrayList<>(); Channel now; final ArrayDeque<Heard> heard = new ArrayDeque<>();

    // Transmit works once a callsign is saved
    static final int LIMIT = 180; boolean teaching, askCb, sending, onAir; long sendStart; String txText = "";
    int dmrId() { return prefs.getInt("dmrid", 0); }
    void identity(String call, int id) { prefs.edit().putString("call", call).putInt("dmrid", id).apply(); if (ready && id > 0) radio.identity(id); if (now != null && ready) tune(now); }
    // Keys. The big side key and any taught key can be push to talk; each has its own debounce, and only one holds at a time.
    Keys keys = new Keys(); Keys.Learner learner; private String heldBy; private final Map<String, SideKey> logic = new HashMap<>(); private final Map<String, Runnable> settle = new HashMap<>(); private long sideAt;
    boolean sideOn() { return prefs.getBoolean("mainkey", false); }
    void setSide(boolean on) { prefs.edit().putBoolean("mainkey", on).apply(); drop(Keys.MAIN); log("Big side key " + (on ? "on" : "off")); changed(); }
    void setMain(String act) { drop(Keys.MAIN); prefs.edit().putString("mainact", act).apply(); log("Big side key does " + act); changed(); }
    void saveKeys() { prefs.edit().putString("keys", keys.save()).apply(); for (String k : new ArrayList<>(logic.keySet())) if (!k.equals(Keys.MAIN)) drop(k); StringBuilder b = new StringBuilder(); for (Keys.Key k : keys.all) b.append(k.signal).append('=').append(k.act).append(' '); log("Keys: " + b); hush(); }
    /** Forget a key's state, and stop transmitting if it was the one holding. */
    private void drop(String sig) { Runnable r = settle.remove(sig); if (r != null) ui.removeCallbacks(r); logic.remove(sig); if (sig.equals(heldBy)) { heldBy = null; ptt(false); } }
    /** The app left the screen: let go of anything whose release could now be missed. */
    void screenGone() { if (heldBy == null) ptt(false); else if (heldBy.startsWith("k:") && !KeyService.on) drop(heldBy); }
    void keysLost() { if (heldBy != null && heldBy.startsWith("k:")) drop(heldBy); }
    private final BroadcastReceiver side = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction(); if (Intent.ACTION_SCREEN_OFF.equals(a)) { keysLost(); return; }
        for (String[] x : Keys.CASTS) for (int k = 1; k < 3; k++) if (x[k].equals(a)) signal(x[0], k == 1); } };
    /** From the app or the accessibility service. True if the key is ours. */
    boolean keyCode(android.view.KeyEvent e) {
        String s = Keys.key(e.getKeyCode(), e.getScanCode()); if (keys.find(s) == null) return false;
        boolean down = e.getAction() == android.view.KeyEvent.ACTION_DOWN; if (!down || e.getRepeatCount() == 0) signal(s, down); return true;
    }
    void signal(String sig, boolean down) {
        long t = SystemClock.uptimeMillis();
        if (teaching) { if (learner != null) learner.add(sig, down, t); return; }
        String act; boolean up; if (sig.equals(Keys.MAIN)) { if (!sideOn()) return; act = prefs.getString("mainact", "ptt"); up = true; } else { Keys.Key k = keys.find(sig); if (k == null) { if (down) log("Signal " + sig + " is not taught"); return; } act = k.act; up = k.up; }
        log("Key " + sig + (down ? " down" : " up") + " +" + (t - sideAt) + " ms" + (sending ? ", sending" : "")); sideAt = t;
        if (!up || !act.equals("ptt") && !sig.equals(Keys.MAIN)) { if (down) run(act); return; }
        SideKey l = logic.get(sig); if (l == null) { l = new SideKey(); if (!sig.equals(Keys.MAIN)) l.wait = SideKey.QUICK; logic.put(sig, l); }
        Runnable r = settle.remove(sig); if (r != null) ui.removeCallbacks(r);
        act(sig, act, l, down ? l.down() : l.up());
        if (l.waiting()) { SideKey f = l; r = () -> { settle.remove(sig); act(sig, act, f, f.settled()); }; settle.put(sig, r); ui.postDelayed(r, l.wait); }
    }
    private void act(String sig, String act, SideKey l, int a) {
        if (!act.equals("ptt")) { if (a > 0) run(act); return; }
        if (a > 0) { if (picture != null) { txText = "Picture stopped"; ptt(false); return; } if (heldBy == null && !sending) { ptt(true); if (sending) heldBy = sig; } }
        else if (a < 0 && sig.equals(heldBy)) { log("PTT released by " + sig + (l.missed ? ": pressed again without a release, so stopping" : "")); heldBy = null; ptt(false); }
    }
    private long acted;
    private void run(String act) {
        if (act.equals("volup")) { level(Radio.VOLUME, 1); return; } if (act.equals("voldown")) { level(Radio.VOLUME, -1); return; }
        long t = SystemClock.uptimeMillis(); if (t - acted < 120) return; acted = t;
        if (sending || finding || !ready || list.isEmpty() && !act.equals("zone")) return;
        if (act.equals("next")) move(1); else if (act.equals("prev")) move(-1); else if (act.equals("scan")) toggleScan();
        else if (act.equals("tgup") || act.equals("tgdown")) { if (now == null || !now.dmr) { txText = "Talkgroups are only for DMR channels"; changed(); return; } List<Long> g = new ArrayList<>(Db.get(this).groups()); for (long x : Channel.VK) g.add(x); if (now.tg > 0 && !g.contains(now.tg)) { g.add(now.tg); Db.get(this).addGroup(now.tg); } long n = Keys.step(g, now.tg, act.equals("tgup") ? 1 : -1); txText = ""; if (n != now.tg) group(n); flash("TG " + Channel.groupName(now.tg)); }
        else if (act.equals("power")) { power(!high()); flash(high() ? "High power" : "Low power"); }
        else if (act.equals("monitor")) monitor();
        else if (act.equals("zone")) { List<String> z = Db.get(this).zones(); for (int i = 1, at = z.indexOf(zone); i <= z.size(); i++) { String n = z.get((at + i + z.size()) % z.size()); if (!Db.get(this).channels(n).isEmpty()) { scanning = false; setZone(n); break; } } }
    }
    boolean monitor;
    void monitor() { if (!ready || sending) return; monitor = !monitor; radio.set(Radio.SQUELCH, monitor ? 0 : squelch); log("Monitor " + monitor); flash(monitor ? "Squelch open" : "Squelch " + squelch); }

    // Two of the side buttons are also Android volume keys. While they have a radio job, this keeps them from changing the phone's volume too.
    private android.media.session.MediaSession session; private VolumeProvider knob;
    private void hush() { if (session != null) { Keys.Key a = keys.find("b:p1"), b = keys.find("b:p2"); session.setActive(Model.me == Model.A3PRO || a != null && !a.act.equals("none") || b != null && !b.act.equals("none")); } }
    private void knob() {
        knob = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 9, volume) { @Override public void onAdjustVolume(int d) { } @Override public void onSetVolumeTo(int v) { ui.post(() -> level(Radio.VOLUME, v - volume)); } };
        session = new android.media.session.MediaSession(this, "S900 Radio"); session.setPlaybackToRemote(knob);
        session.setPlaybackState(new android.media.session.PlaybackState.Builder().setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1).build()); hush();
    }
    /** A few words on the Radio tab about what a key just did. */
    String flash = ""; private final Runnable dim = () -> { flash = ""; changed(); };
    void flash(String t) { flash = t; ui.removeCallbacks(dim); ui.postDelayed(dim, 2000); changed(); }

    // The phone only powers its microphone while Android is recording, so record and discard during transmit
    private volatile boolean micOn;
    private void mic(boolean on) {
        if (on == micOn) return; micOn = on; if (!on) return;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { log("No microphone permission"); micOn = false; return; }
        new Thread(() -> {
            int n = Math.max(3200, AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)), peak = 0, reads = 0; AudioRecord r = null;
            try {
                r = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, n * 2);
                if (r.getState() != AudioRecord.STATE_INITIALIZED) { log("Microphone did not open"); return; }
                r.startRecording(); short[] b = new short[800];
                while (micOn) { int k = r.read(b, 0, b.length); if (k <= 0) break; reads++; for (int i = 0; i < k; i++) peak = Math.max(peak, Math.abs(b[i])); }
            } catch (RuntimeException e) { log("Microphone: " + e); }
            finally { if (r != null) { try { r.stop(); } catch (IllegalStateException e) { } r.release(); } log("Microphone was open for " + reads * 50 + " ms, Android heard a peak of " + peak); }
        }).start();
    }
    private String caller(String id) { String p = Db.get(this).person(id); return p == null ? "ID " + id : p + " (" + id + ")"; }
    String call() { return prefs.getString("call", ""); }
    void cbAccepted() { prefs.edit().putBoolean("cbok", true).apply(); txText = ""; log("CB notice accepted"); changed(); }
    boolean high() { return prefs.getBoolean("high", false); }
    void power(boolean high) { ptt(false); prefs.edit().putBoolean("high", high).apply(); radio.power = high ? 1 : 0; log("Power " + (high ? "high" : "low")); if (ready && now != null) tune(now); changed(); }
    /** Why PTT would not work now, or null. */
    String blocked() {
        if (!ready || now == null) return "The radio is not ready"; if (call().isEmpty()) return "Save your callsign in More"; if (teaching) return "Teaching a key"; if (scanning) return "Stop the scan first"; if (finding) return "Stop the finder first";
        String no = Model.me.refuses(now); if (no != null) return no;
        if (!now.canTransmit()) return now.zone.equals(Db.CB) ? "No voice on this CB channel" : "Outside 430 to 450 MHz"; if (now.dmr && now.tg == 0) return "Pick one talkgroup to transmit"; if (now.dmr && dmrId() == 0) return "Set your DMR ID in More"; if (now.dmr && confirmed && !radio.idReady()) return "The radio has not taken your DMR ID"; return confirmed ? null : TUNING;
    }
    static final String TUNING = "Still tuning"; long tunedAt;
    private final Runnable timeUp = () -> { if (sending) { String by = heldBy; ptt(false); txText = "Stopped at the " + LIMIT + " second limit"; if (by != null) { heldBy = null; if (by.equals(Keys.MAIN)) setSide(false); else { Keys.Key k = keys.find(by); if (k != null) { k.act = "none"; saveKeys(); } } if (!by.equals(PIC)) txText = "That PTT key was held for 3 minutes, so it is now off. See More."; } changed(); } };
    private final Runnable tick = new Runnable() { public void run() { if (sending) { changed(); ui.postDelayed(this, 500); } } };
    void ptt(boolean down) {
        if (down) {
            if (sending) return; String b = blocked(); if (b != null) { txText = b; changed(); return; }
            if (now.zone.equals(Db.CB) && !prefs.getBoolean("cbok", false)) { askCb = true; txText = "Read the CB notice first"; changed(); return; }
            sending = true; onAir = false; txText = ""; sendStart = System.currentTimeMillis(); if (silence != null) silence.pause(); radio.path(picture != null && picture.px != null ? ROUTES[route()][0] : 13); mic(true); radio.key(now.dmr ? now.tg : 0); ui.postDelayed(timeUp, LIMIT * 1000L); ui.postDelayed(tick, 500);
        } else { ui.removeCallbacks(timeUp); if (radio != null && sending) { radio.release(); mic(false); if (silence != null) silence.play(); } sending = onAir = false; heldBy = null; if (picture != null) { picture.stop = true; picture = null; } }
        changed();
    }
    @Override public void transmit(int st) { ui.post(() -> {
        if (st == 0) { onAir = sending; if (sending && picture != null) picture.begin(); }
        else if (st != 15 || sending) { boolean was = sending; ptt(false); if (st != 15) txText = st == 187 ? "The channel is busy" : st == 225 ? "The radio is too hot" : st == 226 ? "The transmitter did not lock" : st == 255 ? "The radio's time limit was reached" : "Transmit did not start (" + st + ")"; else if (was) txText = "The radio ended the transmission"; }
        changed(); }); }

    // SSTV: plays a picture as sound into the transmitter
    private static final String PIC = "picture"; Picture picture; private volatile boolean playing;
    /** Ways of getting the phone's sound to the transmitter: the radio's switch setting, the phone output, and a description. */
    static final int[][] ROUTES = { { 13, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }, { 9, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }, { 11, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }, { 9, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }, { 11, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }, { 9, AudioDeviceInfo.TYPE_WIRED_HEADPHONES }, { 11, AudioDeviceInfo.TYPE_WIRED_HEADPHONES } };
    static final String[] ROUTE = { "Loudspeaker into the microphone", "Earpiece output, switch 9", "Earpiece output, switch 11", "Speaker output, switch 9", "Speaker output, switch 11", "Headset output, switch 9", "Headset output, switch 11" };
    int route() { return !Model.me.soundRoutes ? 0 : Math.max(0, Math.min(ROUTES.length - 1, prefs.getInt("route", 0))); }
    private AudioDeviceInfo output(int type) { for (AudioDeviceInfo d : ((AudioManager) getSystemService(AUDIO_SERVICE)).getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (d.getType() == type || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES && d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADSET) return d; return null; }

    final class Picture {
        final int[] px; final int mode; final float gain; volatile boolean stop; volatile long done; volatile int step = -1; private boolean going;
        /** px null runs the route test instead. */
        Picture(int[] px, int mode, float gain) { this.px = px; this.mode = mode; this.gain = gain; }
        int percent() { return px == null ? 0 : (int) Math.min(99, done * 100 / (Sstv.seconds(mode) * (long) Sstv.RATE)); }
        String text() { return px == null ? step < 0 ? "Starting the test" : "Test " + (step + 1) + ":  " + (step + 1) + (step == 0 ? " beep" : " beeps") : "Sending picture  " + percent() + "%"; }
        /** Plays one sound over one route. Throws if the phone cannot. */
        private boolean play(AudioManager m, int r) throws InterruptedException {
            AudioDeviceInfo d = output(ROUTES[r][1]); if (d == null) { log("Route " + (r + 1) + ": the phone has no such output"); return px == null; }
            boolean ear = ROUTES[r][1] == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE; int mode0 = m.getMode(); boolean loud = m.isSpeakerphoneOn(); AudioTrack t = null; done = 0;
            try {
                for (int go = 0; go < 2; go++) { // some phones only use the earpiece in call mode
                    boolean callMode = go == 1; if (callMode) { m.setMode(AudioManager.MODE_IN_COMMUNICATION); m.setSpeakerphoneOn(false); }
                    int n = Math.max(16384, AudioTrack.getMinBufferSize(Sstv.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2);
                    t = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(callMode ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA).build()).setAudioFormat(new AudioFormat.Builder().setSampleRate(Sstv.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(n).build();
                    t.setPreferredDevice(d); t.setVolume(gain); radio.path(ROUTES[r][0]); t.play(); t.write(new short[4410], 0, 4410); Thread.sleep(250); AudioDeviceInfo got = t.getRoutedDevice(); int at = got == null ? -1 : got.getType();
                    log("Route " + (r + 1) + ": switch " + ROUTES[r][0] + ", asked for output " + d.getType() + ", got " + at + (callMode ? ", call mode" : "")); if (!ear || at == d.getType() || go == 1) break; t.release(); t = null;
                }
                AudioTrack a = t; Sstv.Out o = (b, k) -> { if (stop) return false; int w = a.write(b, 0, k); done += Math.max(0, w); return w == k && !stop; };
                boolean ok = px == null ? Sstv.beeps(r + 1, o) : Sstv.send(px, mode, o);
                if (ok) { t.stop(); long end = SystemClock.uptimeMillis() + 2000; while (!stop && (t.getPlaybackHeadPosition() & 0xFFFFFFFFL) < done + 4410 && SystemClock.uptimeMillis() < end) Thread.sleep(20); Thread.sleep(200); }
                return ok && !stop;
            } finally { if (t != null) { try { t.pause(); t.flush(); } catch (IllegalStateException e) { } t.release(); } if (ear) { m.setSpeakerphoneOn(loud); m.setMode(mode0); } }
        }
        void begin() {
            if (going) return; going = playing = true;
            new Thread(() -> {
                AudioManager m = (AudioManager) getSystemService(AUDIO_SERVICE); int[] st = { AudioManager.STREAM_MUSIC, AudioManager.STREAM_VOICE_CALL }, was = { m.getStreamVolume(st[0]), m.getStreamVolume(st[1]) }; boolean ok = false; String err = null;
                try {
                    m.requestAudioFocus(null, 3, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE); for (int x : st) m.setStreamVolume(x, m.getStreamMaxVolume(x), 0); Thread.sleep(300);
                    if (px != null) ok = play(m, route()); else { StringBuilder b = new StringBuilder("Phone outputs:"); for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) b.append(' ').append(d.getType()); log(b.toString()); ok = true; for (int r = 0; r < ROUTES.length && ok; r++) if (output(ROUTES[r][1]) != null) { step = r; ok = play(m, r); } }
                } catch (RuntimeException | InterruptedException e) { err = "" + e; }
                finally { try { for (int i = 0; i < 2; i++) m.setStreamVolume(st[i], was[i], 0); m.abandonAudioFocus(null); } catch (RuntimeException e) { log("Restoring volume: " + e); } playing = false; }
                boolean good = ok && !stop; String e = err; log((px == null ? "Route test " : "Picture ") + (good ? "finished" : e != null ? "failed: " + e : "stopped") + (px == null ? "" : ", route " + (route() + 1) + ", " + done + " samples") + ", level " + gain);
                ui.post(() -> { if (picture == Picture.this) { ptt(false); txText = good ? px == null ? "Test finished" : "Picture sent" : "The sound did not play"; if (px == null && good) tested = true; changed(); } });
            }).start();
        }
    }
    boolean tested;

    /** Plays a 1 kHz tone on each phone output at each switch setting and measures it with the microphone. Never transmits. */
    void soundCheck() {
        if (radio instanceof A3) { audioTest(); return; }
        if (sending || playing || !ready || receiving) { log("Sound check: radio busy"); return; } playing = true; log("Sound check starting. Nothing is transmitted."); flash("Sound check");
        new Thread(() -> {
            AudioManager m = (AudioManager) getSystemService(AUDIO_SERVICE); int was = m.getStreamVolume(3); AudioRecord rec = null; final int RR = 16000;
            try {
                for (String f : new String[] { "dmr", "dmr_int", "dmr_power", "dmr_download" }) { String t; try (BufferedReader r = new BufferedReader(new FileReader("/proc/" + f))) { t = r.readLine(); } catch (IOException e) { t = "" + e.getMessage(); } log("Reads back /proc/" + f + ": " + t); }
                StringBuilder o = new StringBuilder("Outputs:"); for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_ALL)) o.append(d.isSource() ? " in" : " out").append(d.getType()); log(o.toString());
                m.setStreamVolume(3, m.getStreamMaxVolume(3) * 3 / 4, 0); int n = Math.max(6400, AudioRecord.getMinBufferSize(RR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, n * 2); rec.startRecording();
                short[] tone = new short[Sstv.RATE]; for (int i = 0; i < tone.length; i++) tone[i] = (short) (Math.sin(2 * Math.PI * 1000 * i / Sstv.RATE) * 20000);
                for (int type : new int[] { AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_WIRED_HEADPHONES }) {
                    AudioDeviceInfo d = output(type); if (d == null) continue;
                    for (int p : new int[] { 0, 13, 9, 11, 14, 10, 12, 15, 16 }) {
                        if (sending || !radio.probe(p)) { log("Sound check stopped at switch " + p); return; }
                        AudioTrack t = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).setAudioFormat(new AudioFormat.Builder().setSampleRate(Sstv.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(tone.length * 2).build();
                        try { t.write(tone, 0, tone.length); t.setPreferredDevice(d); hear(rec, RR / 4); double quietly = hear(rec, RR / 4); t.play(); hear(rec, RR / 3); AudioDeviceInfo g = t.getRoutedDevice(); double loud = hear(rec, RR / 4);
                            log(String.format(Locale.US, "Sound check: output %d (got %d), switch %d: tone %.0f, before %.0f", type, g == null ? -1 : g.getType(), p, loud, quietly)); } finally { t.release(); }
                    }
                }
                log("Sound check finished");
            } catch (RuntimeException e) { log("Sound check: " + e); }
            finally { radio.probe(0); if (rec != null) { try { rec.stop(); } catch (IllegalStateException e) { } rec.release(); } m.setStreamVolume(3, was, 0); playing = false; }
        }).start();
    }
    /** A3 Pro: opens the squelch and measures the hiss from the speaker at each audio setting. */
    private void audioTest() {
        if (!ready || playing) { log("Audio test: radio busy"); return; } playing = true; log("Audio test starting. Nothing is transmitted."); flash("Audio test"); final int RR = 16000; final AudioRecord[] rec = new AudioRecord[1];
        try { rec[0] = new AudioRecord(MediaRecorder.AudioSource.MIC, RR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000); rec[0].startRecording(); } catch (RuntimeException e) { log("Audio test: " + e); if (rec[0] != null) rec[0].release(); playing = false; return; }
        ((A3) radio).audioTest(() -> { short[] b = new short[RR]; int got = 0; while (got < RR) { int k = rec[0].read(b, got, RR - got); if (k <= 0) break; got += k; } double x = 0; int from = got / 2; for (int i = from + 1; i < got; i++) { double d = b[i] - b[i - 1]; x += d * d; } return got == 0 ? -1 : Math.sqrt(x / Math.max(1, got - from)); },
            () -> { try { rec[0].stop(); } catch (IllegalStateException e) { } rec[0].release(); playing = false; log("Audio test finished"); });
    }
    /** Strength of 1 kHz in the next n microphone samples. */
    private static double hear(AudioRecord r, int n) { short[] b = new short[n]; int got = 0; while (got < n) { int k = r.read(b, got, n - got); if (k <= 0) break; got += k; } double x = 0, y = 0; for (int i = 0; i < got; i++) { x += b[i] * Math.cos(2 * Math.PI * i / 16); y += b[i] * Math.sin(2 * Math.PI * i / 16); } return got == 0 ? -1 : 2 * Math.hypot(x, y) / got; }
    /** Why a picture cannot be sent now, or null. */
    String noPicture() { if (now != null && now.dmr) return "SSTV needs an FM channel"; if (now != null && now.zone.equals(Db.CB)) return "SSTV is for amateur channels, not CB"; if (sending) return "Already transmitting"; if (playing) return "Finishing the last one"; if (receiving) return "The channel is in use"; return blocked(); }
    boolean sendPicture(Picture p) {
        String w = noPicture(); if (w != null) { txText = w; changed(); return false; }
        log((p.px == null ? "SSTV route test" : "SSTV " + Sstv.MODES[p.mode]) + " on " + Channel.mhz(now.tx)); picture = p; ptt(true); if (sending) heldBy = PIC; else picture = null; changed(); return sending;
    }

    // DMR finder
    boolean finding; int step, steps, revived; String findText = ""; int foundCc = -1; long foundTg; private int findHz, findSeq;
    static final long[][] BATCH = { Channel.VK, range(1, 16), range(17, 32), { 91, 100, 101, 110, 123, 143, 153, 200, 1000, 1234, 3100, 9990, 9998, 9999, 5050, 16777215 }, range(33, 48), range(84, 99) };
    private int[][] plan;

    private static long[] range(int a, int b) { long[] r = new long[b - a + 1]; for (int i = 0; i < r.length; i++) r[i] = a + i; return r; }

    @Override public IBinder onBind(Intent i) { return null; }
    static String version(Context c) { try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (android.content.pm.PackageManager.NameNotFoundException e) { return "?"; } }
    @Override public void onCreate() {
        final Thread.UncaughtExceptionHandler h = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> { try { Model.me.kill(); } catch (Throwable x) { } if (h != null) h.uncaughtException(t, e); });
        me = this; prefs = getSharedPreferences("s", 0); keys = Keys.load(prefs.getString("keys", ""));
        IntentFilter sf = new IntentFilter(Intent.ACTION_SCREEN_OFF); for (String[] x : Keys.CASTS) { sf.addAction(x[1]); sf.addAction(x[2]); } registerReceiver(side, sf); squelch = prefs.getInt("squelch", 3); volume = prefs.getInt("volume", Model.me.volume);
        try { File f = new File(getExternalFilesDir(null), "log.txt"); file = new PrintWriter(new FileWriter(f, f.length() < 2000000), true); } catch (IOException e) { file = null; }
        log("---- S900 Radio " + version(this) + " on " + Model.me.name);
        lock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "s900:radio"); lock.acquire();
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("radio", "Radio", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, note()); knob();
        zone = prefs.getString("zone", Db.MINE); list = Db.get(this).channels(zone);
        long id = prefs.getLong("channel", -1); index = 0; for (int i = 0; i < list.size(); i++) if (list.get(i).id == id) index = i;
        start();
    }
    void start() {
        if (radio != null) radio.stop();
        ready = receiving = scanning = false; error = null; monitor = false; silence(); radio = Model.me.driver(this); radio.power = high() ? 1 : 0;
        radio.start(() -> ui.post(() -> { ready = true; radio.set(Radio.SQUELCH, squelch); radio.set(Radio.VOLUME, volume); if (dmrId() > 0) radio.identity(dmrId()); if (index >= 0 && index < list.size()) tune(list.get(index)); changed(); }));
        changed();
    }
    @Override public int onStartCommand(Intent i, int f, int id) { if (i != null && "stop".equals(i.getAction())) { stopForeground(true); stopSelf(); } return START_NOT_STICKY; }
    @Override public void onDestroy() {
        ptt(false); unregisterReceiver(side); session.release();
        ui.removeCallbacksAndMessages(null); me = null;
        if (radio != null) radio.stop(); if (silence != null) silence.release(); if (lock.isHeld()) lock.release(); if (file != null) file.close();
        if (view != null) view.run();
    }

    private Notification note() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0), stop = PendingIntent.getService(this, 1, new Intent(this, RadioService.class).setAction("stop"), 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "radio") : new Notification.Builder(this);
        return b.setSmallIcon(getResources().getIdentifier("stat", "drawable", getPackageName())).setContentTitle(now == null ? "S900 Radio" : now.name).setContentText(now == null ? "Radio on" : (scanning ? "Scanning " + zone : Channel.mhz(now.hz) + " MHz"))
            .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null, "Turn radio off", stop).build()).build();
    }
    /** The stock app plays silence while receiving, which appears to keep the speaker amplifier awake. */
    private void silence() {
        if (silence != null) return;
        try {
            int n = 8000;
            silence = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(8000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build();
            silence.write(new short[n], 0, n); silence.setLoopPoints(0, n, -1); silence.play();
        } catch (RuntimeException e) { silence = null; log("Silent track: " + e); }
    }
    void changed() { if (view != null) view.run(); }

    // Channels
    void setZone(String z) { zone = z; list = Db.get(this).channels(z); index = 0; prefs.edit().putString("zone", z).apply(); if (!list.isEmpty()) select(0); else changed(); }
    void reload() {
        list = Db.get(this).channels(zone); index = -1;
        for (int i = 0; i < list.size(); i++) if (now != null && list.get(i).id == now.id) index = i;
        if (index < 0) index = 0;
        changed();
    }
    void select(int i) { if (list.isEmpty()) return; scanning = false; index = (i + list.size()) % list.size(); prefs.edit().putLong("channel", list.get(index).id).apply(); tune(list.get(index)); }
    void move(int d) { if (scanning) { scanNext(); return; } select(index + d); }
    void tune(Channel c) {
        if (sending) ptt(false);
        now = c; tunedAt = System.currentTimeMillis(); receiving = false; confirmed = false; who = ""; rssi = -1; ui.removeCallbacks(scan); seq++;
        if (ready) {
            int tx = !call().isEmpty() && !scanning && c.canTransmit() ? c.tx : 0;
            byte[] f = c.dmr ? Radio.dmr(c.hz, tx, c.cc, c.liveSlot()) : Radio.fm(c.hz, tx, c.wide, c.toneRx ? Channel.toneIndex(c.tone) : -1, c.tone > 0 ? Channel.toneIndex(c.tone) : -1);
            radio.tune(f, c.dmr ? c.groups() : null, Channel.mhz(c.hz), seq);
        }
        if (!scanning) { getSystemService(NotificationManager.class).notify(1, note()); log("Channel " + c.name + " " + Channel.mhz(c.hz) + " " + c.detail()); }
        changed();
    }
    void level(int op, int d) {
        if (op == Radio.SQUELCH) { monitor = false; squelch = Math.max(0, Math.min(9, squelch + d)); prefs.edit().putInt("squelch", squelch).apply(); if (ready) radio.set(op, squelch); }
        else { volume = Math.max(0, Math.min(9, volume + d)); prefs.edit().putInt("volume", volume).apply(); if (ready) radio.set(op, volume); AudioManager m = (AudioManager) getSystemService(AUDIO_SERVICE); log("Volume " + volume + ", phone media " + m.getStreamVolume(3) + " of " + m.getStreamMaxVolume(3)); flash("Volume " + volume + " of 9"); if (knob != null) knob.setCurrentVolume(volume); }
        changed();
    }

    // Scan: stop on a signal, move on three seconds after it ends
    private final Runnable scan = new Runnable() { public void run() { if (scanning && !receiving) scanNext(); } };
    void toggleScan() {
        if (!Model.me.scan) { flash("This radio cannot scan"); return; }
        if (sending) ptt(false);
        if (scanning) { scanning = false; ui.removeCallbacks(scan); changed(); getSystemService(NotificationManager.class).notify(1, note()); return; }
        int n = 0; for (Channel c : list) if (!c.skip) n++;
        if (n < 2 || !ready) return;
        scanning = true; getSystemService(NotificationManager.class).notify(1, note()); scanNext();
    }
    private void scanNext() { for (int i = 1; i <= list.size(); i++) { int k = (index + i) % list.size(); if (!list.get(k).skip) { index = k; tune(list.get(k)); return; } } }

    // DMR finder: step through colour codes and talkgroup batches until the module reports a call
    void find(int hz) {
        if (!Model.me.finder) return;
        scanning = false; finding = true; foundCc = -1; findHz = hz; step = -1; findSeq = seq + 1;
        List<int[]> p = new ArrayList<>();
        for (int sl = 0; sl < 3; sl++) p.add(new int[] { 1, 0, sl });
        for (int sl = 0; sl < 3; sl++) p.add(new int[] { 1, -1, sl });
        for (int b = 1; b < BATCH.length; b++) p.add(new int[] { 1, b, 0 });
        for (int b = 0; b < BATCH.length; b++) for (int c = 0; c < 16; c++) if (c != 1) p.add(new int[] { c, b, 0 });
        plan = p.toArray(new int[0][]); steps = plan.length; radio.quiet(true); nextFind();
    }
    private final Runnable findNext = this::nextFind;
    private void nextFind() {
        if (!finding) return;
        if (++step >= steps) { stopFind("Nothing matched. Hold PTT for the whole search, or read the settings from the other radio."); return; }
        int[] s = plan[step]; findText = "Trying colour code " + s[0] + ", step " + (step + 1) + " of " + steps + ".\nSignal " + rssi;
        seq++; radio.tune(Radio.dmr(findHz, 0, s[0], s[2]), s[1] < 0 ? null : BATCH[s[1]], "CC " + s[0] + " list " + s[1] + " slot " + s[2], seq); changed();
    }
    void stopFind(String t) { finding = false; ui.removeCallbacks(findNext); radio.quiet(false); findText = t; if (now != null) tune(now); changed(); }

    // Radio events arrive on its threads
    @Override public void log(String s) { Log.i("S900", s); PrintWriter f = file; if (f != null) f.println(new SimpleDateFormat("dd HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + s); }
    @Override public void rssi(int v) { ui.post(() -> { rssi = v; if (receiving && v != lastLogged) { lastLogged = v; log("Signal " + v); } changed(); }); }
    private int lastLogged = -1;
    @Override public void info(String s) { ui.post(() -> { info = s; changed(); }); }
    @Override public void failed(String s) { ui.post(() -> { error = s; ready = false; changed(); }); }
    /** The module can go quiet, for example if BiMR takes the port. Power-cycle it, but not forever. */
    @Override public void silent() { ui.post(() -> {
        if (!ready) return; ptt(false); ready = false;
        if (finding) { finding = false; ui.removeCallbacks(findNext); findText = "The radio stopped answering, so the search stopped."; }
        if (++revived > 3) { error = "The radio keeps going quiet"; changed(); return; }
        log("Restarting the module, attempt " + revived); start(); }); }
    void group(long g) { if (now == null || !now.dmr) return; now.tg = g; if (now.id != 0) Db.get(this).save(now); scanning = false; tune(now); }
    @Override public void tuned(int n, boolean ok) { ui.post(() -> {
        if (n != seq) return;
        confirmed = ok;
        if (finding && !ok) { stopFind("The radio stopped answering, so the search stopped."); silent(); }
        else if (finding) ui.postDelayed(findNext, 850);
        else if (scanning && !receiving) ui.postDelayed(scan, now != null && now.dmr ? 750 : 300);
        changed(); }); }
    @Override public void receiving(boolean on, String w) { final int at = radio == null ? 0 : radio.live; ui.post(() -> {
        if (finding) {
            int k = at - findSeq;
            if (on && w != null && k >= 0 && k < plan.length) { foundCc = plan[k][0]; foundTg = Long.parseLong(w.split(">")[1]); log("Finder: CC " + foundCc + " " + w); stopFind("Found: colour code " + foundCc + ", talkgroup " + foundTg + ", from " + caller(w.split(">")[0])); }
            return;
        }
        if (on == receiving) return;
        receiving = on;
        if (on) {
            ui.removeCallbacks(scan); who = w == null ? "" : caller(w.split(">")[0]) + "   TG " + w.split(">")[1];
            Heard h = heard.peekFirst(); long t = System.currentTimeMillis();
            if (h != null && now != null && h.channel.equals(now.name) && h.who.equals(who)) { h.last = t; h.count++; }
            else if (now != null) { h = new Heard(); h.at = h.last = t; h.channel = now.name; h.who = who; heard.addFirst(h); if (heard.size() > 30) heard.removeLast(); }
        } else if (scanning) ui.postDelayed(scan, 3000);
        changed(); }); }
}
