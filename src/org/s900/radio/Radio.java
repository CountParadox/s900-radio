package org.s900.radio;

import java.util.concurrent.*;

/**
 * Driver for the BXC200 module in the S900A+. A3 replaces it on the A3 Pro. key() is the only code that presses PTT, and it refuses unless the last confirmed
 * channel was built for transmit, and is either in the 70 cm amateur band or a voice UHF CB channel in narrow FM.
 */
class Radio {
    interface Events { void log(String s); void rssi(int v); void receiving(boolean on, String who); void info(String s); void tuned(int seq, boolean ok); void failed(String s); void silent(); void transmit(int status); }

    static final int VOLUME = 2, RSSI = 5, SQUELCH = 18, POWER = 23, GROUPS = 24, PRODUCT = 37, FIRMWARE = 38, BASEBAND = 39, LOCAL_ID = 36, TIMING = 4, CALL = 6, CHANNEL = 130;
    private static final int RX_STATUS = 193, WORK_STATUS = 204, TX_STATUS = 192;

    private final Events ev;
    private final ScheduledExecutorService cmd = Executors.newSingleThreadScheduledExecutor();
    private final BlockingQueue<Packet> replies = new LinkedBlockingQueue<>();
    private final BlockingQueue<Integer> work = new LinkedBlockingQueue<>();
    private volatile int fd = -1, pending;
    /** The tune request that the module last confirmed. Set on the reader thread, so call reports line up with it. */
    volatile int live;
    private volatile boolean run; private int missed;
    private Thread reader;

    Radio(Events ev) { this.ev = ev; }

    static boolean allowed(int type, int op) {
        if (type == Packet.READ) return op == VOLUME || op == RSSI || op == SQUELCH || op == POWER || op == PRODUCT || op == FIRMWARE || op == BASEBAND || op == LOCAL_ID;
        return type == Packet.WRITE && (op == VOLUME || op == SQUELCH || op == POWER || op == GROUPS || op == CHANNEL || op == TIMING || op == CALL || op == LOCAL_ID);
    }

    /** False while the module does not hold the user's DMR ID, on radios where that can be checked. */
    boolean idReady() { return true; }
    /** For a driver that replaces this one: ends the unused worker without touching any control. */
    void stopIdle() { cmd.shutdownNow(); }

    private int control(String name, int v) {
        int r = Port.control("/proc/" + name, Integer.toString(v));
        if (r != 0) ev.log("/proc/" + name + " = " + v + " failed, error " + -r);
        return r;
    }
    /** 0 low, 1 high. */
    volatile int power;
    private volatile boolean want, keyed, txOk, mic; private volatile long busyUntil;
    private void unkey() { want = false; control("dmr_int", 1); }

    static boolean band(long hz) { return hz >= 430000000 && hz <= 450000000; }
    /** UHF CB voice channels. Data channels 22 and 23 and reserved 61 to 63 are left out. */
    static boolean cb(long hz) { return hz >= 476425000 && hz <= 477412500 && (hz - 476425000) % 12500 == 0 && !(hz >= 476937500 && hz <= 476987500); }
    private static long txHz(byte[] ch) { return (ch[0] & 255L) << 24 | (ch[1] & 255L) << 16 | (ch[2] & 255L) << 8 | ch[3] & 255L; }
    static boolean transmits(byte[] ch) { long f = txHz(ch); return (ch[19] & 2) == 0 && (band(f) || cb(f) && ch[9] == 0 && ch[11] == 0); }

    /** Presses PTT. tg is the group to call on DMR, or 0 on FM. */
    void key(final long tg) {
        if (!txOk || !run) { ev.transmit(-1); return; }
        want = true;
        cmd.execute(new Runnable() { public void run() {
            if (!want || !run || !txOk) return;
            if (tg > 0) {
                byte[] b = new byte[10]; System.arraycopy(be32(tg), 0, b, 2, 4); // type 0, group call
                Packet p = ask(Packet.WRITE, CALL, b);
                if (p == null || p.u16(0) != 0) { want = false; ev.log("Call target refused"); ev.transmit(-2); return; }
            }
            if (!want) return;
            keyed = true; busyUntil = System.currentTimeMillis() + 185000; ev.log("PTT down" + (tg > 0 ? ", TG " + tg : ""));
            if (control("dmr_int", 0) != 0) { keyed = false; unkey(); ev.transmit(-3); return; }
            if (!want) unkey();
        } });
    }
    /** Releases PTT. Runs at once on the caller's thread and again behind any queued key press. */
    void release() {
        boolean was = keyed; unkey(); keyed = false; busyUntil = System.currentTimeMillis() + 1500;
        if (was) ev.log("PTT up");
        try { cmd.execute(new Runnable() { public void run() { if (!want) control("dmr_int", 1); } }); } catch (RejectedExecutionException e) { }
    }
    void identity(final int id) { cmd.execute(new Runnable() { public void run() {
        if (!run) return; Packet p = ask(Packet.WRITE, LOCAL_ID, be32(id)), q = ask(Packet.READ, LOCAL_ID, null);
        ev.log("DMR ID set: " + (p == null ? "no reply" : "result " + p.u16(0)) + ", module now says " + (q == null ? "?" : q.i32(0)));
    } }); }
    /** The module's own time limit backs up the app's. Other values are BiMR's defaults. */
    private void timing() { byte[] b = new byte[16]; put(b, 0, 120); put(b, 2, 3000); put(b, 4, 180); Packet p = ask(Packet.WRITE, TIMING, b); ev.log("Module time limit 180 s: " + (p == null ? "no reply" : "result " + p.u16(0))); }
    private static void put(byte[] b, int o, int v) { b[o] = (byte) (v >> 8); b[o + 1] = (byte) v; }

    void start(final Runnable ready) { cmd.execute(new Runnable() { public void run() {
        if (fd >= 0) return;
        unkey(); control("dmr_power", 0); control("dmr_download", 1); control("dmr", 0);
        int f = Port.open("/dev/ttyMT1", 57600);
        if (f < 0) { ev.log("Could not open /dev/ttyMT1, error " + -f); ev.failed("The radio port did not open"); return; }
        fd = f; run = true; work.clear(); replies.clear();
        reader = new Thread() { public void run() { readLoop(); } }; reader.start();
        sleep(200);
        control("dmr_power", 1);
        Integer s = null;
        try { s = work.poll(6, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
        ev.log(s == null ? "No power-on report within 6 s, trying anyway" : "Power-on report: " + s + (s == 0 ? " (OK)" : ""));
        Packet fw = ask(Packet.READ, FIRMWARE, null), bb = ask(Packet.READ, BASEBAND, null), pi = ask(Packet.READ, PRODUCT, null), id = ask(Packet.READ, LOCAL_ID, null);
        if (fw == null && pi == null) { ev.failed("The radio module did not answer"); return; }
        String t = "Firmware " + text(fw, 0, 64) + "   Baseband " + text(bb, 0, 64);
        if (pi != null && pi.data.length >= 136) {
            t += "\n" + text(pi, 0, 32) + "  " + text(pi, 96, 16) + "  " + text(pi, 112, 16) + "\nRange " + mhz(le(pi.data, 128)) + " to " + mhz(le(pi.data, 132)) + " MHz";
        }
        if (id != null) t += "\nDMR ID in the module: " + id.i32(0);
        ev.info(t); ev.log(t.replace('\n', ' '));
        write16(POWER, power); timing();
        ready.run();
        cmd.scheduleWithFixedDelay(new Runnable() { public void run() {
            if (!run || want || System.currentTimeMillis() < busyUntil) return;
            Packet p = ask(Packet.READ, RSSI, null);
            if (p != null) { missed = 0; ev.rssi(p.u16(0)); }
            else if (++missed == 4) { ev.log("No signal reply 4 times running"); ev.silent(); }
        } }, 500, 500, TimeUnit.MILLISECONDS);
    } }); }

    void set(final int op, final int v) { cmd.execute(new Runnable() { public void run() { if (run) write16(op, v); } }); }

    /** Tunes, then loads the talkgroups. seq comes back in tuned() so a scanner can ignore stale answers. */
    void tune(final byte[] channel, final long[] tgs, final String label, final int seq) { cmd.execute(new Runnable() { public void run() {
        if (!run || seq < pending) return;
        txOk = false; if (want || keyed) release();
        work.clear(); mic = false; speaker(false); pending = seq;
        ask(Packet.WRITE, CHANNEL, channel);
        Integer s = null;
        try { s = work.poll(2, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
        boolean ok = s != null && s == 192; txOk = ok && transmits(channel); if (txOk) write16(POWER, cb(txHz(channel)) ? 0 : power);
        if (tgs != null) {
            byte[] g = new byte[tgs.length * 4];
            for (int i = 0; i < tgs.length; i++) System.arraycopy(be32(tgs[i]), 0, g, i * 4, 4);
            Packet p = ask(Packet.WRITE, GROUPS, g);
            ev.log("Talkgroup list of " + tgs.length + ": " + (p == null ? "no reply" : p.u16(0) == 0 ? "OK" : "result " + p.u16(0)));
        }
        if (!ok) ev.log("Tune " + label + " not confirmed: " + s);
        ev.tuned(seq, ok);
    } }); }
    void speakerOff() { cmd.execute(new Runnable() { public void run() { if (run) speaker(false); } }); }

    private void write16(int op, int v) {
        Packet p = ask(Packet.WRITE, op, new byte[] { (byte) (v >> 8), (byte) v });
        ev.log("Set " + op + " = " + v + ": " + (p == null ? "no reply" : p.u16(0) == 0 ? "OK" : "result " + p.u16(0)));
    }
    private Packet ask(int type, int op, byte[] d) {
        if (!allowed(type, op)) throw new SecurityException("receive-only: command " + op);
        replies.clear();
        byte[] b = new Packet(type, op, d).encode();
        
        if (fd < 0 || Port.write(fd, b) < 0) return null;
        long end = System.currentTimeMillis() + 1000, left;
        try {
            while ((left = end - System.currentTimeMillis()) > 0) {
                Packet p = replies.poll(left, TimeUnit.MILLISECONDS);
                if (p != null && p.op == op) return p;
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return null;
    }

    private void readLoop() {
        byte[] b = new byte[512]; Packet.Decoder d = new Packet.Decoder(); int errors = 0;
        while (run) {
            int n = Port.read(fd, b, 250);
            if (n < 0) { ev.log("Port read error " + -n); if (++errors > 5) return; sleep(200); continue; }
            if (n == 0) continue;
            d.add(b, n);
            for (Packet p; (p = d.next()) != null; ) handle(p);
        }
    }
    private void handle(Packet p) {
        if (p.type == Packet.REPLY) {
            replies.add(p); return;
        }
        if (p.type != Packet.REPORT) return;
        int s = p.u16(0);
        if (p.op != WORK_STATUS || s != 192) ev.log("* report " + p.op + " status " + s + "  " + hex(p.data));
        if (p.op == WORK_STATUS) { if (s == 192) live = pending; work.add(s); }
        else if (p.op == TX_STATUS) {
            if (s == 0) { if (want) { if (!mic) { mic = true; control("dmr", path); } ev.transmit(0); } else { unkey(); ev.log("Unexpected transmit report, PTT released"); } }
            else if (s == 15) { mic = false; control("dmr", 0); keyed = false; busyUntil = 0; ev.transmit(15); }
            else if (s != 16 && s != 192 && s != 208 && s != 209) { unkey(); mic = false; control("dmr", 0); keyed = false; busyUntil = 0; ev.transmit(s); }
        }
        else if (p.op == RX_STATUS) {
            if (s == 0) {
                speaker(true);
                ev.receiving(true, p.data.length >= 16 ? p.i32(8) + ">" + p.i32(4) : null);
            } else if (s == 15 || s == 16 || s == 30 || s == 31) { speaker(false); ev.receiving(false, null); }
        }
    }
    /** What the transmitter listens to: 13 the microphone, 9 or 11 the phone's own sound. */
    private volatile int path = 13;
    void path(int p) { if (p != 9 && p != 11 && p != 13) return; path = p; if (mic && want) control("dmr", p); }
    /** Sound check only: moves the audio switch while idle. Uses only settings the stock app uses, and never keys the radio. */
    boolean probe(int p) { if (want || keyed || mic || !(p == 0 || p >= 9 && p <= 16)) return false; return control("dmr", p) == 0; }
    private volatile boolean quiet;
    /** Keeps the speaker off while the DMR finder runs. */
    void quiet(boolean q) { quiet = q; }
    private void speaker(boolean on) { if (want || mic) return; on &= !quiet; control("dmr", on ? 14 : 0); }

    void stop() {
        unkey(); txOk = false; run = false;
        cmd.shutdownNow();
        try { cmd.awaitTermination(1500, TimeUnit.MILLISECONDS); if (reader != null) reader.join(600); } catch (InterruptedException e) { }
        unkey(); control("dmr", 0); control("dmr_power", 0);
        if (fd >= 0) { Port.close(fd); fd = -1; }
        ev.log("Radio off");
    }

    static byte[] fm(int hz, int tx, boolean wide, int rxTone, int txTone) {
        byte[] b = common(32, hz, tx, 0, wide ? 1 : 0);
        if (tx != 0 && txTone >= 0) { b[21] = 1; b[23] = (byte) txTone; }
        if (rxTone >= 0) { b[27] = 1; b[29] = (byte) rxTone; }
        b[31] = 1; // de-emphasis
        return b;
    }
    static byte[] dmr(int hz, int tx, int colour, int slot) {
        byte[] b = common(28, hz, tx, 1, 0);
        b[21] = (byte) colour; b[23] = (byte) slot;
        return b;
    }
    /** tx of 0 makes a receive-only channel. */
    private static byte[] common(int size, int hz, int tx, int type, int band) {
        byte[] b = new byte[size]; boolean t = tx != 0 && (band(tx) || cb(tx) && type == 0 && band == 0);
        System.arraycopy(be32(t ? tx : hz), 0, b, 0, 4); System.arraycopy(be32(hz), 0, b, 4, 4);
        b[9] = (byte) type; b[11] = (byte) band; b[15] = 1;
        b[19] = (byte) (t ? 0 : 2); // receive only
        return b;
    }
    static byte[] be32(long v) { return new byte[] { (byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v }; }
    static long le(byte[] b, int o) { return (b[o] & 255L) | (b[o + 1] & 255L) << 8 | (b[o + 2] & 255L) << 16 | (b[o + 3] & 255L) << 24; }
    static String mhz(long v) { return v > 10000000 ? String.format(java.util.Locale.US, "%.3f", v / 1e6) : v + " (raw)"; }
    static String text(Packet p, int o, int max) {
        if (p == null) return "?";
        StringBuilder s = new StringBuilder();
        for (int i = o; i < p.data.length && i < o + max && p.data[i] != 0; i++) s.append(p.data[i] >= 32 ? (char) p.data[i] : '.');
        return s.toString();
    }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02X ", x)); return s.toString().trim(); }
    static void sleep(int ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
}
