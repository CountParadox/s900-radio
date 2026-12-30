package org.s900.radio;

import java.util.Locale;

/** One saved channel. tx and tone are kept for later; this version only receives. */
final class Channel {
    long id; String zone = "My channels", name = "", note = ""; int hz, tx; boolean dmr, wide = true, toneRx, fav, skip; double tone;
    int cc = 1, slot = 2; long tg = 0;

    /** Talkgroup 0 means listen to all of these: the main VKDMR groups. A list of 32 stops the module answering, so keep it to 16. */
    static final long[] VK = { 1, 5, 8, 9, 13, 53, 99, 113, 505, 530, 1910, 3801, 3802, 3803, 3809, 3810 };
    static String groupName(long g) {
        if (g == 0) return Model.me.groupList ? "All VKDMR groups" : "Listen only"; if (g == 505) return "505  Australia calling"; if (g == 9) return "9  Local repeater"; if (g == 5) return "5  VK broadcasts"; if (g == 1) return "1  Worldwide calling";
        if (g == 13) return "13  Worldwide English"; if (g == 99) return "99  Simplex"; if (g == 8) return "8  Regional"; if (g == 3) return "3  USA"; if (g == 30) return "30  JOTA"; if (g == 80) return "80  UK chat"; if (g == 530) return "530  New Zealand";
        if (g == 1910) return "1910  AR NSW linked"; if (g == 1911) return "1911  Far North Queensland"; if (g >= 1921 && g <= 1924) return g + "  Scouts Victoria"; if (g == 3810) return "3810  WICEN"; if (g == 53 || g >= 3801 && g <= 3809) return g + "  VK chat";
        if (g == 113 || g == 123 || g == 143 || g == 153) return g + "  International chat"; return "" + g;
    }
    boolean canTransmit() { return zone.equals(Db.CB) ? Radio.cb(tx) : Radio.band(tx); }
    /** With a talkgroup chosen, "either slot" becomes the VKDMR slot: 2 for TG 505, otherwise 1. */
    int liveSlot() { return slot < 2 || tg == 0 ? slot : tg == 505 ? 1 : 0; }
    long[] groups() { return tg == 0 ? VK : new long[] { tg }; }

    /** The module takes a CTCSS tone as its position in this list. */
    static final double[] TONES = { 63, 67, 69.3, 71.9, 74.4, 77, 79.7, 82.5, 85.4, 88.5, 91.5, 94.8, 97.4, 100, 103.5, 107.2, 110.9, 114.8, 118.8, 123, 127.3, 131.8, 136.5, 141.3, 146.2, 151.4, 156.7, 159.8, 162.2, 165.5, 167.9, 171.3, 173.8, 177.3, 179.9, 183.5, 186.2, 189.9, 192.8, 196.6, 199.5, 203.5, 206.5, 210.7, 218.1, 225.7, 229.1, 233.6, 241.8, 250.3, 254.1 };
    static int toneIndex(double t) { for (int i = 0; i < TONES.length; i++) if (Math.abs(TONES[i] - t) < 0.06) return i; return -1; }

    static boolean inRange(long hz) { return hz >= 400000000 && hz <= 480000000; }
    static String mhz(long hz) { String s = String.format(Locale.US, "%.5f", hz / 1e6); return s.endsWith("0") ? s.substring(0, s.length() - 1) : s; }
    String detail() {
        if (dmr) return "DMR   CC " + cc + (!Model.me.slots ? "" : slot == 2 ? "   either slot" : "   slot " + (slot + 1)) + (tg != 0 ? "   TG " + tg : Model.me.groupList ? "   all VKDMR TGs" : "   no TG");
        return "FM" + (!Model.me.width ? "" : wide ? "   25 kHz" : "   12.5 kHz") + (tone > 0 ? "   " + toneText(tone) + (toneRx ? " required" : "") : "");
    }
    static String toneText(double t) { return String.format(Locale.US, "%.1f Hz", t); }

    /** The 80 Australian UHF CB channels: 1 to 40 on 25 kHz steps from 476.425, 41 to 80 half a step above them. */
    static Channel cb(int n) {
        Channel c = new Channel(); c.zone = Db.CB; c.wide = false; c.name = String.format(Locale.US, "CB %02d", n);
        c.hz = c.tx = 476425000 + 25000 * ((n - 1) % 40) + (n > 40 ? 12500 : 0);
        int m = (n - 1) % 40 + 1;
        if (n == 5 || n == 35) c.note = "Emergency only";
        else if (n == 11) c.note = "Calling";
        else if (n == 40) c.note = "Road";
        else if (n == 22 || n == 23) { c.note = "Data only"; c.skip = true; }
        else if (n >= 61 && n <= 63) { c.note = "Reserved"; c.skip = true; }
        else if (m <= 8) c.note = "Simplex or repeater output";
        else if (m >= 31 && m <= 38) c.note = "Repeater input";
        return c;
    }
}
