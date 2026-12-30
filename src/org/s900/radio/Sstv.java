package org.s900.radio;

/** Turns a picture into SSTV audio. No Android calls, so it can be checked against a separate decoder. */
final class Sstv {
    static final int RATE = 44100;
    static final String[] MODES = { "Robot 36", "Martin M1", "Scottie S1" };
    static final int[] VIS = { 8, 44, 60 }, LINES = { 240, 256, 256 };
    static final int W = 320;
    /** Whole seconds on air, with the lead-in. */
    static int seconds(int mode) { return mode == 0 ? 38 : mode == 1 ? 116 : 112; }

    interface Out { boolean write(short[] b, int n); }
    private final Out out; private final short[] buf = new short[4096]; private int n; private double phase, due, made; private boolean stop;
    private Sstv(Out o) { out = o; }

    /** Adds one tone. Time is kept as a running total so rounding never slants the picture. */
    private void tone(double hz, double ms) {
        due += ms * RATE / 1000;
        while (made < due && !stop) { phase += 2 * Math.PI * hz / RATE; if (phase > 2 * Math.PI) phase -= 2 * Math.PI; buf[n++] = (short) (Math.sin(phase) * 30000); made++; if (n == buf.length) flush(); }
    }
    private void flush() { if (n > 0 && !stop && !out.write(buf, n)) stop = true; n = 0; }
    private static double level(double v) { return 1500 + Math.max(0, Math.min(255, v)) * 800 / 255; }
    private void line(int[] px, int y, int shift, double ms) { for (int x = 0; x < W; x++) tone(level(px[y * W + x] >> shift & 255), ms / W); }

    /** px is 320 wide and LINES[mode] high. Returns false if the output refused more. */
    static boolean send(int[] px, int mode, Out o) {
        Sstv s = new Sstv(o); s.head(VIS[mode]);
        for (int y = 0; y < LINES[mode] && !s.stop; y++) { if (mode == 0) s.robot(px, y); else if (mode == 1) s.martin(px, y); else s.scottie(px, y); }
        s.tone(1500, 100); s.flush(); return !s.stop;
    }
    /** A number of beeps with a pause before and after, so that a listener can count them. */
    static boolean beeps(int count, Out o) { Sstv s = new Sstv(o); s.rest(300); for (int i = 0; i < count; i++) { s.tone(1500, 220); s.rest(180); } s.rest(500); s.flush(); return !s.stop; }
    private void rest(double ms) { due += ms * RATE / 1000; phase = 0; while (made < due && !stop) { buf[n++] = 0; made++; if (n == buf.length) flush(); } }

    private void head(int code) {
        for (int f : new int[] { 1900, 1500, 1900, 1500, 2300, 1500, 2300, 1500 }) tone(f, 100);
        tone(1900, 300); tone(1200, 10); tone(1900, 300); tone(1200, 30); int p = 0;
        for (int i = 0; i < 7; i++) { int b = code >> i & 1; p ^= b; tone(b == 1 ? 1100 : 1300, 30); }
        tone(p == 1 ? 1100 : 1300, 30); tone(1200, 30);
    }
    private void martin(int[] px, int y) { tone(1200, 4.862); tone(1500, .572); for (int c : new int[] { 8, 0, 16 }) { line(px, y, c, 146.432); tone(1500, .572); } }
    private void scottie(int[] px, int y) {
        if (y == 0) tone(1200, 9);
        tone(1500, 1.5); line(px, y, 8, 138.24); tone(1500, 1.5); line(px, y, 0, 138.24); tone(1200, 9); tone(1500, 1.5); line(px, y, 16, 138.24);
    }
    /** Robot 36 sends brightness on every line and the two colour differences on alternate lines, shared by each pair. */
    private void robot(int[] px, int y) {
        tone(1200, 9); tone(1500, 3);
        for (int x = 0; x < W; x++) { int c = px[y * W + x]; tone(level(16 + (65.738 * (c >> 16 & 255) + 129.057 * (c >> 8 & 255) + 25.064 * (c & 255)) / 256), 88.0 / W); }
        boolean red = y % 2 == 0; int a = y & ~1, b = Math.min(a + 1, LINES[0] - 1); tone(red ? 1500 : 2300, 4.5); tone(1900, 1.5);
        for (int x = 0; x < W; x += 2) {
            double r = 0, g = 0, u = 0; for (int k = 0; k < 4; k++) { int c = px[(k < 2 ? a : b) * W + x + (k & 1)]; r += (c >> 16 & 255) / 4.0; g += (c >> 8 & 255) / 4.0; u += (c & 255) / 4.0; }
            tone(level(red ? 128 + (112.439 * r - 94.154 * g - 18.285 * u) / 256 : 128 + (-37.945 * r - 74.494 * g + 112.439 * u) / 256), 44.0 / (W / 2));
        }
    }
}
