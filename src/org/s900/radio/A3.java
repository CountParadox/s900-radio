package org.s900.radio;

import java.util.Arrays;
import java.util.concurrent.*;

/**
 * Driver for the module in the Boxchip A3 Pro, a DM181S, which uses the NiceRF serial frame format. See docs/dm181s.md. A transmission is
 * started and ended by a serial command (6), and only key() sends the start. It refuses unless the last confirmed
 * channel is in the 70 cm amateur band, and is simplex if digital, because colour code and slot cannot be set here.
 * If the module does not confirm that it stopped, its power is cut. The text, alarm and remote commands are never sent.
 */
final class A3 extends Radio {
    static final String DIR = "/sys/kernel/infrared_ctrl/";
    static boolean here() { return new java.io.File(DIR + "digital_intercom").exists(); }

    static final int CHANNEL = 1, VOLUME = 2, STATUS = 4, SIGNAL = 5, CALLS = 6, FREQ = 13, SQUELCH = 18, TONE_TYPE = 19, TONE = 20, MONITOR = 21, POWER = 23, READY = 26, SET_ID = 42, ENCRYPT = 25, ENCRYPTED = 40, OWN_ID = 36, VERSION = 37;
    static boolean allowedA3(int op) { return op == CHANNEL || op == VOLUME || op == STATUS || op == SIGNAL || op == FREQ || op == SQUELCH || op == TONE_TYPE || op == TONE || op == MONITOR || op == OWN_ID || op == VERSION || op == POWER || op == SET_ID || op == ENCRYPT || op == ENCRYPTED || op == CALLS; }
    /** Which of the module's stored channels are used. 2 sends ordinary simplex DMR and 4 is FM. */
    static final int DIGITAL = 2, ANALOG = 4;

    /** Frame: 68, command, direction, status, checksum (BE), length (BE), data, 10. The checksum covers all of it. */
    static final class Frame {
        final int op, rw, st; final byte[] data;
        Frame(int op, int rw, int st, byte[] data) { this.op = op; this.rw = rw; this.st = st; this.data = data == null ? new byte[0] : data; }
        static int sum(byte[] b, int o, int n) {
            long s = 0; for (int i = 0; i < n; i += 2) s += (b[o + i] & 255) << 8 | (i + 1 < n ? b[o + i + 1] & 255 : 0);
            while (s >> 16 != 0) s = (s & 0xffff) + (s >> 16); return (int) ~s & 0xffff;
        }
        byte[] encode() {
            byte[] b = new byte[9 + data.length]; b[0] = 0x68; b[1] = (byte) op; b[2] = (byte) rw; b[3] = (byte) st; b[6] = (byte) (data.length >> 8); b[7] = (byte) data.length;
            System.arraycopy(data, 0, b, 8, data.length); b[b.length - 1] = 0x10; int c = sum(b, 0, b.length); b[4] = (byte) (c >> 8); b[5] = (byte) c; return b;
        }
    }
    static final class Decoder {
        private final byte[] b = new byte[2048]; private int n;
        void add(byte[] s, int len) { if (n + len > b.length) n = 0; System.arraycopy(s, 0, b, n, len); n += len; }
        void clear() { n = 0; }
        Frame next() {
            int o = 0;
            try {
                while (n - o >= 9) {
                    int len = (b[o + 6] & 255) << 8 | b[o + 7] & 255;
                    if (b[o] != 0x68 || len > 512) { o++; continue; }
                    if (n - o < 9 + len) return null;
                    if (b[o + 8 + len] != 0x10 || Frame.sum(b, o, 9 + len) != 0) { o++; continue; }
                    Frame f = new Frame(b[o + 1] & 255, b[o + 2] & 255, b[o + 3] & 255, Arrays.copyOfRange(b, o + 8, o + 8 + len)); o += 9 + len; return f;
                }
                return null;
            } finally { System.arraycopy(b, o, b, 0, n - o); n -= o; }
        }
    }

    private final Events ev; private final ScheduledExecutorService cmd = Executors.newSingleThreadScheduledExecutor();
    private final BlockingQueue<Frame> replies = new LinkedBlockingQueue<>(); private final CountDownLatch up = new CountDownLatch(1);
    private volatile int fd = -1, asked; private volatile boolean run, quiet, open, heard; private Thread reader; private int missed;
    // What the module was last told. It stores settings in its own memory, so unchanged ones are not sent again.
    private int channel = -1, tones = -1, sqWant = 2, sqNow = -1, volNow = -1; private boolean fmNow, monWant, monNow; private final long[] freq = { -1, -1 }; private boolean mute; private int powNow = -1;
    private volatile boolean want, keyed, air, txOk; volatile boolean idOk; /** The module confirmed that it holds the user's DMR ID. */ @Override boolean idReady() { return idOk; } private volatile long keyAt, stopAt;

    A3(Events ev) { super(ev); this.ev = ev; }

    private int control(String f, int v) { int r = Port.control(DIR + f, Integer.toString(v)); if (r != 0) ev.log(f + " = " + v + " failed, error " + -r); return r; }

    @Override void start(final Runnable ready) { cmd.execute(() -> {
        if (fd >= 0) return;
        control("dmr_state", 0); control("dmr_audio_sw", 0); control("digital_intercom", 0);
        int f = Port.open("/dev/ttyMT1", 115200); if (f < 0) { ev.log("Could not open /dev/ttyMT1, error " + -f); ev.failed("The radio port did not open"); return; }
        fd = f; run = true; reader = new Thread(this::readLoop); reader.start(); sleep(300); control("digital_intercom", 1);
        try { ev.log(up.await(8, TimeUnit.SECONDS) ? "Module ready" : "No ready report within 8 s, trying anyway"); } catch (InterruptedException e) { return; }
        Frame v = ask(VERSION, 1), id = ask(OWN_ID, 1); if (v == null) { ev.failed("The radio module did not answer"); return; }
        String t = "A3 Pro module, firmware " + hex(v.data) + "\nDMR ID in the module: " + (id == null || number(id.data, 0) < 0 ? "?" : number(id.data, 0)) + "\nDMR works on simplex only, with colour code 1. The colour code, receive groups and FM bandwidth cannot be changed from here.";
        ev.info(t); ev.log(t.replace('\n', ' ')); ready.run();
        cmd.scheduleWithFixedDelay(() -> { if (!run) return; if (want || keyed) { watch(); return; } Frame p = ask(SIGNAL, 1); if (p != null && p.data.length > 0) { missed = 0; ev.rssi(18 + 22 * Math.min(5, p.data[0] & 255)); } else if (++missed == 4) { ev.log("No signal reply 4 times running"); ev.silent(); } }, 700, 700, TimeUnit.MILLISECONDS);
    }); }

    /** Takes the app's own channel layout and turns it into this module's separate settings. */
    @Override void tune(final byte[] c, final long[] tgs, final String label, final int seq) { cmd.execute(() -> {
        if (!run || seq < asked) return;
        txOk = false; if (want || keyed) { release(); settle(); } asked = seq; listen(false); fmNow = c[9] == 0; int ch = fmNow ? ANALOG : DIGITAL; boolean ok = true;
        if (channel != ch) { ok = store(CHANNEL, ch); channel = ok ? ch : -1; sqNow = -1; monNow = false; }
        if (ok && fmNow && monNow) { store(MONITOR, 0xff); monNow = false; }
        if (ok && fmNow && sqNow != 2) sqNow = store(SQUELCH, 2) ? 2 : -1; // it refuses changes while it is receiving
        long hz = (c[4] & 255L) << 24 | (c[5] & 255L) << 16 | (c[6] & 255L) << 8 | c[7] & 255L; int k = fmNow ? 0 : 1;
        boolean t = sends(c); long tx = t ? txHz(c) : hz, both = hz << 32 | tx; // a receive-only channel gets the receive frequency on both sides
        if (ok && freq[k] != both) { byte[] b = new byte[8]; for (int i = 0; i < 8; i++) b[i] = (byte) ((i < 4 ? hz : tx) >> 8 * (i & 3)); ok = store(FREQ, b); freq[k] = ok ? both : -1; }
        if (ok && fmNow) { int r = c[27] == 1 ? c[29] & 255 : 255, s = t && c[21] == 1 ? c[23] & 255 : 255, w = r << 8 | s; if (tones != w) { boolean g = w == 0xffff || store(TONE, new byte[] { (byte) (r == 255 ? 0 : r), (byte) (s == 255 ? 0 : s) }); g &= store(TONE_TYPE, new byte[] { (byte) (r == 255 ? 0 : 1), (byte) (s == 255 ? 0 : 1) }); tones = g ? w : -1; if (!g) ev.log("Tone not accepted"); } squelch(); }
        if (ok && t && powNow != power) { boolean g = store(Radio.POWER, power == 1 ? 1 : 0xff); powNow = g ? power : -1; t = g; }
        if (ok && t && !fmNow) { store(ENCRYPT, 0xff); Frame e = ask(ENCRYPTED, 1); t = e != null && e.st == 0 && e.data.length == 1 && e.data[0] == 0; if (!t) ev.log("Encryption is not confirmed off, so DMR transmit is blocked"); }
        txOk = ok && t;
        if (ok) live = seq; else ev.log("Tune " + label + " was refused"); ev.tuned(seq, ok);
    }); }

    /** The app counts squelch and volume from 0 to 9. This module has volume 1 to 9 and a monitor mode. Of its squelch levels, 1 opens on plain noise and 2 does not. 0 stayed shut on noise too and was never seen to open, so it is not used. */
    static int level(int v) { return v <= 2 ? 1 : 2; }
    @Override void set(final int op, final int v) { cmd.execute(() -> {
        if (!run) return;
        if (op == Radio.VOLUME) { mute = v == 0; if (v > 0 && volNow != v) volNow = store(VOLUME, v) ? v : -1; if (heard) listen(true); }
        else if (op == Radio.SQUELCH) { monWant = v == 0; sqWant = level(v); if (fmNow && channel == ANALOG) squelch(); }
    }); }
    private void squelch() {
        if (monWant != monNow && store(MONITOR, monWant ? 1 : 0xff)) monNow = monWant;
        if (!monWant && sqNow != sqWant) sqNow = store(SQUELCH, sqWant) ? sqWant : -1;
    }

    private boolean store(int op, int v) { return store(op, new byte[] { (byte) v }); }
    private boolean store(int op, byte[] d) {
        for (int i = 0; i < 4 && run; i++) { Frame p = ask(op, d); if (p != null && p.st == 0) return true; ev.log("Set " + op + " " + hex(d) + ": " + (p == null ? "no reply" : "result " + p.st)); if (p != null && p.st != 1) break; sleep(200); }
        return false;
    }
    private Frame ask(int op, int v) { return ask(op, new byte[] { (byte) v }); }
    private Frame ask(int op, byte[] d) {
        if (!allowedA3(op)) throw new SecurityException("not allowed: command " + op);
        replies.clear(); if (!send(op, 1, d)) return null;
        long end = System.currentTimeMillis() + 900, left;
        try { while ((left = end - System.currentTimeMillis()) > 0) { Frame p = replies.poll(left, TimeUnit.MILLISECONDS); if (p != null && p.op == op) return p; } } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return null;
    }
    private final Object line = new Object();
    private boolean send(int op, int st, byte[] d) { synchronized (line) { return fd >= 0 && Port.write(fd, new Frame(op, 1, st, d).encode()) >= 0; } }
    private void readLoop() {
        byte[] b = new byte[512]; Decoder d = new Decoder(); int errors = 0;
        while (run) { int n = Port.read(fd, b, 250); if (n < 0) { ev.log("Port read error " + -n); if (++errors > 5) return; sleep(200); continue; } if (n == 0) continue; d.add(b, n); for (Frame f; (f = d.next()) != null; ) handle(f); }
    }
    private void handle(Frame f) {
        if (f.op == READY) { up.countDown(); return; }
        if (f.rw == 0) { replies.add(f); return; }
        if (f.op != CALLS) { ev.log("* report " + f.op + " status " + f.st + "  " + hex(f.data)); return; }
        if (f.st == 0x61) { if (!want) { ev.log("Unexpected transmit report, stopping it"); keyed = true; halt(); return; } air = true; ev.log("On the air"); ev.transmit(0); return; }
        if (f.st == 0x6D && keyed || air && (f.st == 0x62 || f.st == 0x6E || f.st == 0x6C)) {
            boolean own = !want; want = keyed = air = false; control("dmr_state", 0); ev.log("Off the air" + (f.st == 0x62 ? "" : ", status " + Integer.toHexString(f.st)));
            ev.transmit(f.st == 0x62 || own ? 15 : f.st == 0x6D ? 187 : f.st == 0x6E ? 255 : f.st); return;
        }
        if (f.st == 0x60) { String w = who(f.data); ev.log("* receiving " + hex(f.data)); listen(true); ev.receiving(true, w); }
        else if (f.st == 0x62 || f.st == 0x6F || f.st == 0x6E || f.st == 0x6C) { listen(false); ev.receiving(false, null); }
        else ev.log("* call report " + Integer.toHexString(f.st) + "  " + hex(f.data));
    }
    /** This module writes DMR numbers as decimal digits, two per byte, lowest pair first, in four bytes. Checked by decoding its signal: 67 45 23 01 is 1234567. */
    static byte[] digits(long id) { byte[] b = new byte[4]; for (int i = 0; i < 4; i++, id /= 100) b[i] = (byte) (id / 10 % 10 << 4 | id % 10); return b; }
    /** Reads such a number starting at byte i, or -1 if it is missing or not decimal. */
    static int number(byte[] d, int i) { if (d.length < i + 4) return -1; int n = 0; for (int k = i + 3; k >= i; k--) { int h = d[k] >> 4 & 15, l = d[k] & 15; if (h > 9 || l > 9) return -1; n = n * 100 + h * 10 + l; } return n; }
    /** Call type followed by the number: type 2 is a group call. */
    static byte[] group(long tg) { byte[] n = digits(tg); return new byte[] { 2, n[0], n[1], n[2], n[3] }; }
    /** Caller, from the call type and ID. FM sends filler. The module does not say which talkgroup it was. */
    static String who(byte[] d) { if (d.length < 5 || d[0] < 1 || d[0] > 4) return null; int id = number(d, 1); return id <= 0 ? null : id + ">?"; }

    /** Speaker path, from the radio's own kernel: state 2 connects the module to the speaker, audio switch 2 turns the amplifier on. */
    static int speakerState = 2, ampOn = 2;
    private synchronized void listen(boolean on) { heard = on; if (keyed) { open = false; return; } on &= !quiet && !mute; if (on == open) return; open = on; control("dmr_state", on ? speakerState : 0); control("dmr_audio_sw", on ? ampOn : 0); }
    @Override void quiet(boolean q) { quiet = q; }
    @Override void speakerOff() { listen(false); }

    /** Listening test: opens the squelch and tries each audio setting while the caller measures the noise. */
    interface Meter { double measure() throws InterruptedException; }
    void audioTest(final Meter m, final Runnable done) { cmd.execute(() -> {
        int was = volNow;
        try {
            if (!run || !fmNow || !store(VOLUME, 1) || !store(MONITOR, 1)) { ev.log("Audio test needs an FM channel"); return; } sleep(1200);
            for (int round = 1; round <= 2; round++) for (int s = 0; s < 4; s++) for (int a = 0; a <= 2; a += 2) { control("dmr_state", s); control("dmr_audio_sw", a); sleep(400); ev.log("Audio test " + round + ": state " + s + ", amplifier " + a + ", noise " + Math.round(m.measure())); }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        finally { control("dmr_state", 0); control("dmr_audio_sw", 0); open = false; volNow = was > 0 && store(VOLUME, was) ? was : 1; store(MONITOR, 0xff); monNow = false; squelch(); done.run(); }
    }); }

    private static long txHz(byte[] c) { return (c[0] & 255L) << 24 | (c[1] & 255L) << 16 | (c[2] & 255L) << 8 | c[3] & 255L; }
    static boolean sends(byte[] c) { long t = txHz(c), r = (c[4] & 255L) << 24 | (c[5] & 255L) << 16 | (c[6] & 255L) << 8 | c[7] & 255L; return Radio.transmits(c) && band(t) && (c[9] == 0 || t == r); }
    private static final byte[] NOBODY = new byte[5];

    /** Presses PTT. tg is the group to call on DMR, or 0 on FM. */
    @Override void key(final long tg) {
        if (!txOk || !run || tg > 0 && !idOk) { ev.transmit(-1); return; }
        want = true;
        cmd.execute(() -> {
            if (!want || !run || !txOk || keyed || fmNow != (tg == 0)) { if (want) { want = false; ev.transmit(-1); } return; }
            listen(false); control("dmr_state", 1); keyed = true; air = false; keyAt = System.currentTimeMillis(); stopAt = 0; ev.log("PTT down" + (tg > 0 ? ", TG " + tg : ""));
            replies.clear(); boolean sent = send(CALLS, 1, tg > 0 ? group(tg) : NOBODY);
            // The module does not acknowledge this command. It reports the start of the call, or answers only if something is wrong.
            Frame p = null; for (int i = 0; sent && i < 75 && want && !air && p == null; i++) { sleep(20); for (Frame q; (q = replies.poll()) != null; ) if (q.op == CALLS && q.st != 0) p = q; }
            if (want && !air) { ev.log("Transmit did not start: " + (p == null ? "no report" : "result " + p.st)); halt(); settle(); ev.transmit(p == null ? -3 : p.st == 1 ? 187 : -2); return; }
            if (!want) { halt(); settle(); }
        });
    }
    /** Sends the stop command at once, whatever else is queued. */
    private void halt() { want = false; if (stopAt == 0) stopAt = System.currentTimeMillis(); if (keyed) send(CALLS, 0xff, NOBODY); }
    /** Releases PTT, then checks behind any queued work that the module really stopped. */
    @Override void release() {
        boolean was = keyed; halt(); if (was) ev.log("PTT up");
        if (was) try { cmd.execute(() -> { if (!want) settle(); }); } catch (RejectedExecutionException e) { }
    }
    private void settle() {
        for (int i = 0; i < 4 && keyed; i++) { for (int j = 0; j < 10 && keyed; j++) sleep(50); if (!keyed) return; if (i == 1 && !air) { Frame p = ask(STATUS, 1); if (p != null && p.data.length > 0 && p.data[0] != 2) { keyed = false; control("dmr_state", 0); return; } } send(CALLS, 0xff, NOBODY); }
        if (keyed) cut();
    }
    private void cut() { ev.log("The module did not confirm that it stopped, so its power was cut"); control("digital_intercom", 0); control("dmr_state", 0); want = keyed = air = txOk = false; ev.silent(); }
    /** While keyed: gives up if transmitting never started, and backs up the app's own time limit. */
    private void watch() { long t = System.currentTimeMillis() - keyAt; if (keyed && want && (!air && t > 3000 || t > 185000)) { ev.log(air ? "Time limit" : "Transmit never started"); halt(); settle(); ev.transmit(air ? 255 : -3); } else if (keyed && !want) settle(); }

    @Override void identity(final int id) { cmd.execute(() -> {
        idOk = false; if (!run || id <= 0 || id > 0xffffff) return; Frame q = ask(OWN_ID, 1); ev.log("DMR ID before: " + (q == null ? "?" : hex(q.data)));
        if (q != null && matches(q.data, id)) { idOk = true; return; } Frame g = ask(SET_ID, digits(id)); q = ask(OWN_ID, 1); idOk = q != null && matches(q.data, id);
        ev.log("DMR ID " + id + (idOk ? " set" : " NOT set, " + (g == null ? "no reply" : "result " + g.st)) + ", module now says " + (q == null ? "?" : hex(q.data)));
    }); }
    static boolean matches(byte[] d, int id) { return d.length == 4 && number(d, 0) == id; }
    @Override void path(int p) { }
    @Override boolean probe(int p) { return false; }

    @Override void stop() {
        super.stopIdle(); txOk = false; halt(); run = false; cmd.shutdownNow();
        try { cmd.awaitTermination(1500, TimeUnit.MILLISECONDS); if (reader != null) reader.join(600); } catch (InterruptedException e) { }
        control("dmr_state", 0); control("dmr_audio_sw", 0); control("digital_intercom", 0); if (fd >= 0) { Port.close(fd); fd = -1; } ev.log("Radio off");
    }
}
